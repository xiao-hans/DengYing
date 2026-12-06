package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.HOME_HOT_TITLE
import com.dengying.player.core.HomeSection
import com.dengying.player.core.HomeTab
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HttpClient
import com.dengying.player.domain.search.TitleKey
import com.dengying.player.platform.UrlCodec
import com.dengying.player.player.PlaybackProbe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.time.TimeSource

/**
 * 豆瓣 frodo 首页适配器。
 *
 * 数据来自微信小程序「豆瓣」使用的 frodo 接口：三个实时热榜合成 Banner + 双列宫格，
 * 四个 `recommend` 端点分别出电视剧/电影/动漫/综艺 rail。只做元信息发现，
 * 不含播放地址；详情由 UI 层的「同名资源搜索」桥接。
 *
 * 设计约束（docs/20 D.2）：
 * - 只发 1 个热榜批次 + 4 个 rail 请求，不额外拉详情；
 * - 最多 2 个请求并发，超时 6s/8s；
 * - 单版块失败只隐藏该版块，全部失败返回空列表交给上层回退。
 */
internal object DoubanHomeAdapter {

    private const val PATH_RECOMMEND = "recommend"
    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000
    private const val BASE = "https://frodo.douban.com/api/v2"

    private const val HOT_PER_COLLECTION = 6
    private const val HOT_LIMIT = 12
    private const val RAIL_COUNT = 20
    private const val RAIL_LIMIT = 14
    private const val MIN_SECTION_ITEMS = 4

    private val HOT_COLLECTIONS = listOf(
        "movie_real_time_hotest",
        "tv_real_time_hotest",
        "show_hot",
    )

    /** 版块顺序对齐 AH：电视剧 → 电影 → 动漫 → 综艺。 */
    private val RAILS = listOf(
        "电视剧" to "tv",
        "电影" to "movie",
        "动漫" to "tv",
        "综艺" to "tv",
    )

    fun homeTabs(): List<HomeTab> = listOf(HomeTab(name = "推荐", path = PATH_RECOMMEND))

    suspend fun homeSections(
        source: CmsSource,
        path: String,
        onPartial: (List<HomeSection>) -> Unit = {},
    ): List<HomeSection> {
        if (path != PATH_RECOMMEND) return emptyList()
        val gate = Semaphore(2)
        return coroutineScope {
            val hotDeferred = async {
                val groups = HOT_COLLECTIONS.map { collection ->
                    async { gate.withPermit { fetchCollection(collection) } }
                }.awaitAll()
                mergeHot(groups)
            }
            val railDeferreds = RAILS.map { (tag, type) ->
                async { gate.withPermit { fetchRail(type, tag) } }
            }

            val hot = hotDeferred.await()
            if (hot.size >= MIN_SECTION_ITEMS) {
                runCatching { onPartial(listOf(HomeSection(HOME_HOT_TITLE, hot.take(HOT_LIMIT)))) }
            }
            val rails = RAILS.mapIndexed { index, (tag, _) ->
                tag to railDeferreds[index].await()
            }
            buildSections(hot, rails)
        }
    }

    internal fun buildSections(
        hot: List<VideoItem>,
        rails: List<Pair<String, List<VideoItem>>>,
    ): List<HomeSection> {
        val out = ArrayList<HomeSection>(1 + rails.size)
        val enrichedHot = enrichHot(hot, rails)
        if (enrichedHot.size >= MIN_SECTION_ITEMS) {
            out += HomeSection(HOME_HOT_TITLE, enrichedHot.take(HOT_LIMIT))
        }
        for ((tag, items) in rails) {
            if (items.size >= MIN_SECTION_ITEMS) {
                out += HomeSection("${tag}推荐", items.take(RAIL_LIMIT))
            }
        }
        return out
    }

    /**
     * 热榜集合端点没有 `episodes_info`，同一部剧在 rail 里通常有真实集数标签。
     * 只用已拉到的数据回填，不额外发请求；电影没有集数时保留评分/榜位。
     */
    internal fun enrichHot(
        hot: List<VideoItem>,
        rails: List<Pair<String, List<VideoItem>>>,
    ): List<VideoItem> {
        if (hot.isEmpty()) return hot
        val labels = HashMap<String, String>()
        for ((_, items) in rails) {
            for (item in items) {
                val label = item.vod_remarks?.trim().orEmpty()
                if (label.isEmpty() || label == "热播") continue
                val key = TitleKey.of(item.vod_name, null)
                if (!labels.containsKey(key)) labels[key] = label
            }
        }
        if (labels.isEmpty()) return hot
        return hot.map { item ->
            val current = item.vod_remarks?.trim().orEmpty()
            if (current.isNotEmpty() && current != "热播") {
                item
            } else {
                labels[TitleKey.of(item.vod_name, null)]
                    ?.let { item.copy(vod_remarks = it) }
                    ?: item
            }
        }
    }

    internal fun hotUrl(collection: String): String =
        "$BASE/subject_collection/$collection/items" +
            "?count=$HOT_PER_COLLECTION&apikey=${SourceSecrets.DOUBAN_APIKEY}"

    internal fun recommendUrl(type: String, tag: String): String =
        "$BASE/$type/recommend?tags=${UrlCodec.encode(tag)}&sort=U" +
            "&count=$RAIL_COUNT&apikey=${SourceSecrets.DOUBAN_APIKEY}"

    private suspend fun fetchCollection(collection: String): List<VideoItem> {
        val r = get(hotUrl(collection))
        val result = parseSegment(r.status, r.body)
        probeSegment("hot:$collection", r, result)
        return result.items
    }

    private suspend fun fetchRail(type: String, tag: String): List<VideoItem> {
        val r = get(recommendUrl(type, tag))
        val result = parseSegment(r.status, r.body, typeName = tag)
        probeSegment("rail:$tag", r, result)
        return result.items
    }

    internal enum class SegmentStatus { SUCCESS, HTTP_ERROR, API_ERROR, INVALID_BODY }

    internal data class SegmentResult(
        val status: SegmentStatus,
        val code: Int? = null,
        val items: List<VideoItem> = emptyList(),
    )

    internal fun parseSegment(status: Int, body: String?, typeName: String = ""): SegmentResult {
        if (status !in 200..299) return SegmentResult(SegmentStatus.HTTP_ERROR)
        val root = JsonX.parseObject(body) ?: return SegmentResult(SegmentStatus.INVALID_BODY)
        val code = if (JsonX.has(root, "code")) {
            JsonX.str(root, "code").toIntOrNull() ?: return SegmentResult(SegmentStatus.INVALID_BODY)
        } else {
            null
        }
        if (code != null && code != 0) return SegmentResult(SegmentStatus.API_ERROR, code)
        if (JsonX.optArray(root, "subject_collection_items") == null &&
            JsonX.optArray(root, "items") == null && JsonX.optArray(root, "data") == null
        ) return SegmentResult(SegmentStatus.INVALID_BODY, code)
        return SegmentResult(SegmentStatus.SUCCESS, code, DoubanHomeParser.items(root, typeName))
    }

    private suspend fun get(url: String): Payload {
        val started = TimeSource.Monotonic.markNow()
        val r = HttpClient.get(
            url,
            mapOf(
                "User-Agent" to SourceSecrets.DOUBAN_MINI_UA,
                "Referer" to SourceSecrets.DOUBAN_REFERER,
                "Accept" to "application/json",
            ),
            CONNECT_MS, READ_MS,
        )
        return Payload(r.status, r.body, started.elapsedNow().inWholeMilliseconds)
    }

    /** 每段一条：耗时、HTTP 状态、豆瓣错误码；不打印 URL。 */
    private fun probeSegment(
        segment: String,
        payload: Payload,
        result: SegmentResult,
    ) {
        PlaybackProbe.note(
            "home-provider",
            "segment=$segment ms=${payload.elapsedMs} status=${payload.status} " +
                "code=${result.code ?: "none"} result=${result.status} items=${result.items.size}",
        )
    }

    private data class Payload(val status: Int, val body: String?, val elapsedMs: Long)

    /**
     * 电影/剧集两组交替合并，保证前 6 条 Banner 类型混合；综艺组排在后面。
     * 集合端点的 show_hot 没有 `cover_url`，避免它占用 16:9 Banner 位。
     */
    internal fun mergeHot(groups: List<List<VideoItem>>): List<VideoItem> {
        val seen = HashSet<String>()
        val out = ArrayList<VideoItem>()
        fun add(item: VideoItem) {
            val key = if (item.vod_id > 0L) {
                "${item._source}|${item.vod_id}"
            } else {
                "${item._source}|${item.vod_name}"
            }
            if (seen.add(key)) out += item
        }
        val primary = groups.take(2)
        val maxSize = primary.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxSize) {
            for (group in primary) {
                group.getOrNull(i)?.let(::add)
            }
        }
        for (group in groups.drop(2)) {
            for (item in group) add(item)
        }
        return out.take(HOT_LIMIT)
    }
}

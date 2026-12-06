package com.dengying.player.data.source.adapters

import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt

/**
 * 豆瓣 frodo 首页响应解析。
 *
 * 支持两类响应：
 * - `subject_collection` 集合端点：顶层数组字段 [COLLECTION_ITEMS]
 * - `{movie|tv}/recommend`：顶层数组字段 [ITEMS]
 *
 * 只做字段映射，不发请求、不做版块合成。`code 997/1062` 等错误体没有数组字段，
 * 统一返回空列表，由适配器决定是否回退。
 */
object DoubanHomeParser {

    const val SOURCE_KEY = "douban_home"

    private const val COLLECTION_ITEMS = "subject_collection_items"
    private const val ITEMS = "items"
    private const val DATA = "data"

    /** 解析响应中的条目；[typeName] 非空时写入 `type_name`（版块分类名）。 */
    fun items(root: JsonObject?, typeName: String = ""): List<VideoItem> {
        val arr = JsonX.optArray(root, COLLECTION_ITEMS)
            ?: JsonX.optArray(root, ITEMS)
            ?: JsonX.optArray(root, DATA)
            ?: return emptyList()

        val out = ArrayList<VideoItem>(arr.size)
        for (i in 0 until arr.size) {
            val o = JsonX.optObjectAt(arr, i) ?: continue
            val item = item(o, typeName)
            if (item.vod_name.isNotEmpty()) out += item
        }
        return out
    }

    private fun item(o: JsonObject, typeName: String): VideoItem {
        val pic = JsonX.optObject(o, "pic")
        val normal = JsonX.str(pic, "normal", "")
        val large = JsonX.str(pic, "large", "")
        val cover = JsonX.str(o, "cover_url", "")
        val poster = normal.ifEmpty { large }.ifEmpty { cover }
        val landscape = cover.ifEmpty { large }.ifEmpty { poster }

        val rating = JsonX.optObject(o, "rating")
        val ratingValue = JsonX.double(rating, "value", 0.0)
        val episodes = JsonX.str(o, "episodes_info", "")
        val rank = JsonX.int(o, "rank", 0)
        val comment = o["comment"]
            ?.takeIf { JsonX.isString(it) }
            ?.let { JsonX.textOf(it) }
            .orEmpty()
        val intro = JsonX.str(o, "intro", "")
        val subtitle = JsonX.str(o, "card_subtitle", "")

        return VideoItem(
            vod_id = JsonX.long(o, "id", 0L),
            vod_name = JsonX.str(o, "title", ""),
            vod_pic = poster,
            vod_pic_land = landscape,
            vod_subtitle = subtitle,
            vod_rating = if (ratingValue > 0.0) formatRating(ratingValue) else "",
            vod_genre = genreOf(subtitle),
            vod_badge = arrivalBadge(JsonX.str(o, "playable_date_info", "")),
            vod_remarks = when {
                episodes.isNotBlank() -> episodes
                // 有评分时角标显示评分；只有无评分条目才用榜位补位。
                rank > 0 && ratingValue <= 0.0 -> "热播"
                else -> null
            },
            vod_year = JsonX.str(o, "year", "").ifBlank { null },
            vod_content = intro.ifEmpty { comment }.ifBlank { null },
            type_name = typeName.ifBlank { typeLabel(JsonX.str(o, "type", "")) }.ifBlank { null },
            vod_uri = JsonX.str(o, "url", "").ifBlank { null },
            _source = SOURCE_KEY,
        )
    }

    private fun formatRating(v: Double): String {
        val rounded = (v * 10.0).roundToInt() / 10.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }

    /** `card_subtitle` 第三段是题材串；角标只取第一个类型，避免压住海报。 */
    private fun genreOf(cardSubtitle: String): String =
        cardSubtitle.split('/')
            .getOrNull(2)
            ?.trim()
            ?.split(' ')
            ?.firstOrNull { it.isNotBlank() }
            .orEmpty()

    /** 豆瓣 `playable_date_info` 只有近几天上架时才有值；超过 7 天不标。 */
    private fun arrivalBadge(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty() || !text.contains("上架")) return ""
        if (text.contains("今天") || text.contains("昨天") || text.contains("刚刚") || text.contains("新上架")) {
            return "新上架"
        }
        val days = Regex("""(\d+)天前""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (days != null && days <= 7) "新上架" else ""
    }

    /** 集合端点的 `type` 是英文枚举；首页标题需要中文分类名。 */
    private fun typeLabel(raw: String): String = when (raw) {
        "movie" -> "电影"
        "tv" -> "电视剧"
        "show" -> "综艺"
        "anime" -> "动漫"
        else -> raw
    }
}

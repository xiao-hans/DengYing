package com.dengying.player.ui.viewmodel

import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.net.NetPriority
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.core.CmsSource
import com.dengying.player.core.CmsSources
import com.dengying.player.core.HomeSection
import com.dengying.player.core.HomeTab
import com.dengying.player.core.SourceProtocol
import com.dengying.player.ui.UiDeps
import com.dengying.player.core.DiscoverItem
import com.dengying.player.core.DoubanRankingTag
import com.dengying.player.core.VideoItem
import com.dengying.player.data.source.discover.DiscoverAdapter
import com.dengying.player.domain.page.DetailCacheRules
import com.dengying.player.domain.page.ListBatch
import com.dengying.player.domain.search.DiscoverRules
import com.dengying.player.domain.search.TitleKey
import com.dengying.player.player.PlaybackProbe
import kotlinx.coroutines.launch

/**
 * 首页分类浏览与视频网格的 ViewModel。
 *
 * 按分类下标维护独立槽位状态（`cats`）与请求序号（`seqByCat`），以支持横向分页预组合并隔离过期响应；翻页失败时不推进页码，追加数据按 `TitleKey` 去重。
 */
class IndexViewModel(
    private val repo: SourceRepository,
    private val cache: PageCache,
    private val detailCache: LruCache<String, VideoItem>,
) : ViewModel() {

    /** 预取详情时最多取多少张卡片：再往后用户很少点，带宽反而拖慢网格本身 */
    private val PREFETCH_DETAIL_MAX = com.dengying.player.ui.pages.DISCOVER_BATCH

    /** 发现页跨导航状态（滚动位置/断点/解析缓存/当前批次），随 nav entry 存活。 */
    internal val discoverUi = com.dengying.player.ui.pages.DiscoverUiState()

    /** 每个分类当前在跑的预取协程，后台刷新换片单时要能停掉上一轮 */
    private val prefetchJobs = HashMap<Int, Job>()

    /**
     * 豆瓣卡片到可播正片命中结果的会话内 LRU 缓存。
     *
     * 仅缓存成功命中的结果而不缓存空结果，确保单次超时后再次点击仍可重新尝试匹配。
     */
    /** 单个分类的内容状态。 */
    data class CatState(
        val items: List<VideoItem> = emptyList(),
        /** 默认 true：还没发过请求的分类该显示加载态，而不是先闪一下「暂无内容」 */
        val loading: Boolean = true,
        val errMsg: String = "",
        val sourceName: String = "",
        val page: Int = 1,
        val hasMore: Boolean = true,
        val loadingMore: Boolean = false,
        val refining: Boolean = false,
        /** 当前分类对应的豆瓣发现层榜单，仅包含用于触发站内搜索的站外元数据，与可播放的网格列表 [items] 隔离存储。 */
        val ranking: List<DiscoverItem> = emptyList(),
        /** 是否已发起过首次加载（见 [onShown]） */
        val started: Boolean = false,
        /** 「推荐」页当前导航标签下的版块流数据，其余分类恒为空列表；与全量网格 [items] 分离存储以独立判断空态与加载状态。 */
        val sections: List<HomeSection> = emptyList(),
        /** 「推荐」页顶部的内容导航 tab（5G专区/推荐/电影…），其余分类恒为空表 */
        val homeTabs: List<HomeTab> = emptyList(),
        /** 「推荐」页当前选中的 tab path；空串 = 尚未选中 */
        val homeTabPath: String = "",
        /** 「推荐」页当前实际生效的首页源 key；空串 = 尚未加载 */
        val homeSourceKey: String = "",
    )

    data class UiState(
        val categories: List<String> = listOf(RECOMMEND) + CmsSources.HOME_CATEGORIES,
        val currentTab: Int = 0,
        val cats: Map<Int, CatState> = emptyMap(),
    ) {
        fun cat(idx: Int): CatState = cats[idx] ?: CatState()
    }

    var state by mutableStateOf(UiState())
        private set

    companion object {
        /** 首页第一 tab：天翼推荐版块流（见 [loadRecommend]） */
        const val RECOMMEND = "推荐"
    }

    /** 每个分类各自的请求序号：只作废**同一分类**的过期响应 */
    private val seqByCat = HashMap<Int, Int>()

    private fun beginReq(idx: Int): Int {
        val next = (seqByCat[idx] ?: 0) + 1
        seqByCat[idx] = next
        return next
    }

    private fun isLatest(idx: Int, seq: Int): Boolean = seqByCat[idx] == seq

    private fun setCat(idx: Int, f: (CatState) -> CatState) {
        state = state.copy(cats = state.cats + (idx to f(state.cat(idx))))
    }

    /**
     * 按分类名称缓存的豆瓣榜单结果（无论加载成败均记录，详见 [loadRanking]）。
     *
     * 必须声明在任何引用它的初始化器或 `init` 块之前，避免因 Kotlin 按声明顺序初始化而触发空指针异常。
     */
    private val rankingByCat = HashMap<String, List<DiscoverItem>>()

    /**
     * 推荐页各导航标签的版块流内存缓存（键格式为 `源key|path`，成败均记录），用于在切换标签时直接命中并避免界面闪烁。
     *
     * 必须声明在任何引用它的初始化器或 `init` 块之前。
     */
    private val sectionsByPath = HashMap<String, List<HomeSection>>()

    /** 推荐页的天翼源；未启用时返回 null，由调用方给引导文案而不是空白页 */
    private fun tv189Source() = enabledHomeSource("tv189")

    /** 豆瓣 frodo 首页源：只提供发现流，不含播放地址。 */
    private fun doubanSource() = enabledHomeSource("douban_home")?.takeIf { it.caps.home }

    /** 蓝光4k 首页：由 AhHomeAdapter 按分类现场合成。 */
    private fun ahHomeSource() = enabledHomeSource("ah_ap2233")?.takeIf { it.caps.home }

    /** 首页选源统一走源覆盖层，不用编译期静态 enabled。 */
    private fun enabledHomeSource(key: String) = CmsSources.byKey(key)?.takeIf(repo::isSourceEnabled)

    /** 按优先级（豆瓣 → 蓝光4k → 天翼视讯）选取推荐页的首选首页源，豆瓣提供发现流元信息，其余源作为内容与播放兜底。 */
    private fun homeSource() = doubanSource() ?: ahHomeSource() ?: tv189Source()

    /** 首页跨源回落链（首选源由调用方另传，这里只给后备）。 */
    private fun homeFallbackSources() = listOfNotNull(ahHomeSource(), tv189Source())

    private fun providerOf(src: CmsSource) = if (src.protocol == SourceProtocol.Douban) "douban" else "cms"

    private data class HomeFeed(
        val source: CmsSource,
        val tabs: List<HomeTab>,
        val tab: HomeTab,
        val sections: List<HomeSection>,
    )

    /**
     * 拉取推荐页首页内容并支持跨源回落，仅当所有候选源均无法获取导航标签时返回 `null`。
     *
     * 主源标签为空或有标签但无版块数据时均会尝试后备源；返回值中的 `source` 为实际生效的源，用于后续缓存键与详情预取。
     */
    private suspend fun fetchHomeFeed(
        primary: CmsSource,
        force: Boolean = false,
        reason: String = "cold",
        onPartial: (List<HomeSection>) -> Unit = {},
    ): HomeFeed? {
        var last: HomeFeed? = null
        val start = com.dengying.player.platform.Clock.nowMs()
        var attempt = 0
        val chain = (listOf(primary) + homeFallbackSources()).distinctBy { it.key }
        PlaybackProbe.note(
            "index-home-chain",
            "reason=$reason chain=${chain.joinToString(">") { it.key }}",
        )
        for (src in chain) {
            attempt++
            val tabsAt = com.dengying.player.platform.Clock.nowMs()
            val tabs = repo.fetchHomeTabs(src, force = force)
            val tabsMs = com.dengying.player.platform.Clock.nowMs() - tabsAt
            if (tabs.isEmpty()) {
                PlaybackProbe.note(
                    "index-home-stage",
                    "reason=$reason src=${src.key} attempt=$attempt tabs_ms=$tabsMs skip=tabs-empty",
                )
                continue
            }
            val tab = tabs.firstOrNull { it.name == "推荐" } ?: tabs.first()
            val sectionsAt = com.dengying.player.platform.Clock.nowMs()
            val sections = repo.fetchHomeSections(src, tab.path, force = force, onPartial = onPartial)
            val sectionsMs = com.dengying.player.platform.Clock.nowMs() - sectionsAt
            val feed = HomeFeed(src, tabs, tab, sections)
            last = feed
            PlaybackProbe.note(
                "index-home-stage",
                "reason=$reason src=${src.key} attempt=$attempt tabs_ms=$tabsMs " +
                    "sections_ms=$sectionsMs sections=${sections.size} " +
                    "elapsed=${com.dengying.player.platform.Clock.nowMs() - start}",
            )
            PlaybackProbe.note(
                "home-provider",
                "reason=$reason src=${src.key} provider=${providerOf(src)} sections=${sections.size}",
            )
            if (sections.isNotEmpty()) return feed
        }
        PlaybackProbe.note(
            "index-home-fallback",
            "reason=$reason attempts=$attempt result=${if (last == null) "none" else "empty"} " +
                "elapsed=${com.dengying.player.platform.Clock.nowMs() - start}",
        )
        return last
    }

    /**
     * 在指定分类页实际呈现给用户时触发按需加载，避免横向分页预组合相邻页面时产生无效请求。
     *
     * @param idx 目标分类索引
     */
    fun onShown(idx: Int) {
        val at = com.dengying.player.platform.Clock.nowMs()
        val wasStarted = state.cat(idx).started
        if (idx != state.currentTab) state = state.copy(currentTab = idx)
        if (!wasStarted) loadData(idx)
        loadRanking(idx)
        if (wasStarted && state.categories.getOrNull(idx) == RECOMMEND) {
            PlaybackProbe.note(
                "index-home-shown",
                "sections=${state.cat(idx).sections.size} " +
                    "ms=${com.dengying.player.platform.Clock.nowMs() - at}",
            )
        }
    }

    /** 后台预热所有未启动的内容分类数据（跳过已启动分类），为发现页混合片池提供聚合条目；重复调用无副作用。 */
    fun warmAllCategories() {
        for (i in 1 until state.categories.size) {
            if (!state.cat(i).started) loadData(i, forDiscover = true)
        }
    }

    /**
     * 在后台异步拉取指定分类的豆瓣发现层榜单并缓存至 [rankingByCat]，不阻塞首屏渲染。
     *
     * 每个分类无论成功或失败均只尝试请求一次，避免切换标签时频繁请求触发风控；失败时不展示榜单。
     *
     * @param idx 分类索引
     */
    private fun loadRanking(idx: Int) {
        val cat = state.categories[idx]
        if (rankingByCat.containsKey(cat)) {
            setCat(idx) { it.copy(ranking = rankingByCat[cat] ?: emptyList()) }
            return
        }
        val m = DoubanRankingTag.of(cat)
        if (m == null) {
            rankingByCat[cat] = emptyList()
            setCat(idx) { it.copy(ranking = emptyList()) }
            return
        }
        viewModelScope.launch {
            val feed = try {
                DiscoverAdapter.doubanRanking(m.first, m.second, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val shown = if (feed != null && feed.hasData) {
                PlaybackProbe.note(
                    "index-ranking",
                    "cat=$cat type=${m.first} tag=${m.second} " +
                        "n=${feed.items.size} shown=${DiscoverRules.rankingItems(feed).size}",
                )
                DiscoverRules.rankingItems(feed)
            } else {
                PlaybackProbe.note(
                    "index-ranking-skip",
                    "cat=$cat type=${m.first} tag=${m.second} err=${feed?.err ?: "exception"}",
                )
                emptyList()
            }
            rankingByCat[cat] = shown
            setCat(idx) { it.copy(ranking = shown) }
        }
    }

    /**
     * 以 [NetPriority.Background] 优先级预取首屏前 N 张卡片的详情并写入 `detailCache`，减少用户点击进入详情页的等待时间同时避免抢占前台请求带宽。
     */
    private fun prefetchDetails(
        idx: Int,
        items: List<VideoItem>,
        waitForFirstPlayableUrl: Boolean = false,
    ) {
        val targets = selectPrefetchTargets(
            items = items,
            detailCache = detailCache,
            maxCount = PREFETCH_DETAIL_MAX,
            isSourceEnabled = repo::isSourceEnabled,
        )
        if (targets.isEmpty()) return
        prefetchJobs[idx]?.cancel()
        prefetchJobs[idx] = viewModelScope.launch(NetPriority.Background) {
            if (waitForFirstPlayableUrl) {
                com.dengying.player.ui.AppStartupSignals.awaitFirstPlayableUrl(6_000)
            }
            for (it in targets) {
                val src = CmsSources.byKey(it._source ?: continue) ?: continue
                if (!DetailCacheRules.supportsDetailCache(src) || !repo.isSourceEnabled(src)) continue
                try {
                    val t0 = com.dengying.player.platform.Clock.nowMs()
                    val d = repo.fetchDetail(src, it.vod_id, it.vod_uri ?: "")
                    if (d != null) putMergedDetailCache(detailCache, src.key, it.vod_id, d)
                    PlaybackProbe.note(
                        "detail-prefetch",
                        "key=${src.key}/${it.vod_id} ok=${d != null}" +
                            " elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}",
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                }
            }
        }
    }

    /** 重新加载某分类第一页 */
    fun loadData(idx: Int, forDiscover: Boolean = false) {
        val cat = state.categories[idx]
        if (cat == RECOMMEND) {
            loadRecommend(idx)
            return
        }
        val seq = beginReq(idx)
        setCat(idx) { it.copy(started = true) }

        val cached = cache.get(cat, 1)
        if (cached != null && cached.isNotEmpty()) {
            val stale = cache.isStale(cat, 1)
            PlaybackProbe.note("index-cache-hit", "cat=$cat page=1 n=${cached.size} stale=$stale")
            setCat(idx) {
                it.copy(
                    items = cached,
                    loading = false,
                    errMsg = "",
                    page = 1,
                    hasMore = true,
                    loadingMore = false,
                )
            }
            seedDetailCacheInto(detailCache, cached)
            refreshInBackground(idx, seq, cat, forDiscover)
            prefetchDetails(idx, cached, waitForFirstPlayableUrl = forDiscover)
            return
        }

        setCat(idx) {
            it.copy(
                loading = true,
                errMsg = "",
                page = 1,
                hasMore = true,
                loadingMore = false,
            )
        }
        viewModelScope.launch {
            try {
                val t0 = com.dengying.player.platform.Clock.nowMs()
                var firstBatchAt = 0L
                val res = repo.fetchByCategory(repo.allSources(), cat, 1, onFirstBatch = { partial ->
                    if (!isLatest(idx, seq) || partial.size < ListBatch.FIRST_BATCH_MIN) {
                        return@fetchByCategory
                    }
                    firstBatchAt = com.dengying.player.platform.Clock.nowMs()
                    PlaybackProbe.note(
                        "index-first-batch",
                        "cat=$cat n=${partial.size} elapsed=${firstBatchAt - t0}",
                    )
                    seedDetailCacheInto(detailCache, partial)
                    setCat(idx) { it.copy(items = partial, loading = false, errMsg = "") }
                    prefetchDetails(idx, partial, waitForFirstPlayableUrl = forDiscover)
                })
                if (!isLatest(idx, seq)) return@launch
                PlaybackProbe.note(
                    "index-load",
                    "cat=$cat elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}" +
                        " firstBatch=${if (firstBatchAt > 0) firstBatchAt - t0 else -1}" +
                        " n=${res.items.size} ok=${res.hasData}",
                )

                if (res.hasData) {
                    seedDetailCacheInto(detailCache, res.items)
                    setCat(idx) {
                        it.copy(
                            items = res.items,
                            sourceName = res.sourceName,
                            hasMore = 1 < res.pageCount,
                            loading = false,
                        )
                    }
                    cache.put(cat, 1, res.items)
                    prefetchDetails(idx, res.items, waitForFirstPlayableUrl = forDiscover)
                } else {
                    setCat(idx) {
                        it.copy(
                            items = emptyList(),
                            hasMore = false,
                            errMsg = res.err ?: "该分类暂无内容",
                            loading = false,
                        )
                    }
                }
            } catch (e: Exception) {
                if (isLatest(idx, seq)) {
                    val msg = if (e is IllegalStateException) {
                        "应用初始化失败，请重启应用（${e.message}）"
                    } else {
                        "网络异常，请检查连接"
                    }
                    com.dengying.player.platform.Log.w("DY/Index", "loadData failed: ${e::class.simpleName ?: "Exception"}: ${e.message}", e)
                    setCat(idx) { it.copy(items = emptyList(), errMsg = msg, loading = false) }
                }
            }
        }
    }

    /**
     * 在缓存命中后执行后台静默刷新，不修改加载状态指示器。
     *
     * 仅当返回片单的 `vod_id` 序列（成员或顺序）发生变化时才更新列表，避免无变更时触发重组打断滚动位置。
     */
    private fun refreshInBackground(
        idx: Int,
        seq: Int,
        cat: String,
        forDiscover: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                val res = repo.fetchByCategory(repo.allSources(), cat, 1)
                if (!isLatest(idx, seq)) return@launch
                if (!res.hasData || res.items.isEmpty()) return@launch
                val changed = res.items.map { it.vod_id } != state.cat(idx).items.map { it.vod_id }
                PlaybackProbe.note("index-bg-refresh", "cat=$cat changed=$changed")
                seedDetailCacheInto(detailCache, res.items)
                if (changed) {
                    setCat(idx) {
                        it.copy(
                            items = res.items,
                            sourceName = res.sourceName,
                            hasMore = 1 < res.pageCount,
                        )
                    }
                    cache.put(cat, 1, res.items)
                } else {
                    cache.touch(cat, 1)
                }
                prefetchDetails(idx, state.cat(idx).items, waitForFirstPlayableUrl = forDiscover)
            } catch (e: Exception) {
                PlaybackProbe.note("index-bg-refresh-failed", e::class.simpleName ?: "Exception")
            }
        }
    }

    /**
     * 清空指定分类的缓存并强制重新加载数据。
     *
     * @param idx 分类索引
     */
    fun refresh(idx: Int) {
        if (state.categories[idx] == RECOMMEND) {
            refreshRecommend(idx)
            return
        }
        if (state.cat(idx).refining) return
        val seq = beginReq(idx)
        val cat = state.categories[idx]
        setCat(idx) { it.copy(refining = true, errMsg = "") }
        viewModelScope.launch {
            cache.invalidateAll()
            runCatching { repo.clearClassCache() }
            try {
                val t0 = com.dengying.player.platform.Clock.nowMs()
                var firstBatchAt = 0L
                val res = repo.fetchByCategory(repo.allSources(), cat, 1, onFirstBatch = { partial ->
                    if (!isLatest(idx, seq) || partial.size < ListBatch.FIRST_BATCH_MIN) {
                        return@fetchByCategory
                    }
                    firstBatchAt = com.dengying.player.platform.Clock.nowMs()
                    PlaybackProbe.note(
                        "index-refresh-first",
                        "cat=$cat n=${partial.size} elapsed=${firstBatchAt - t0}",
                    )
                    seedDetailCacheInto(detailCache, partial)
                    setCat(idx) {
                        it.copy(
                            items = partial,
                            refining = false,
                            loading = false,
                            errMsg = "",
                            page = 1,
                            loadingMore = false,
                        )
                    }
                    prefetchDetails(idx, partial)
                })
                if (!isLatest(idx, seq)) return@launch
                PlaybackProbe.note(
                    "index-refresh",
                    "cat=$cat elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}" +
                        " firstBatch=${if (firstBatchAt > 0) firstBatchAt - t0 else -1}" +
                        " n=${res.items.size}",
                )
                if (res.hasData) {
                    seedDetailCacheInto(detailCache, res.items)
                    setCat(idx) {
                        it.copy(
                            items = res.items,
                            sourceName = res.sourceName,
                            hasMore = 1 < res.pageCount,
                            page = 1,
                            loadingMore = false,
                            loading = false,
                        )
                    }
                    cache.put(cat, 1, res.items)
                    prefetchDetails(idx, res.items)
                } else {
                    setCat(idx) {
                        it.copy(
                            errMsg = res.err ?: "该分类暂无内容",
                            page = 1,
                            loadingMore = false,
                            loading = false,
                        )
                    }
                }
            } catch (e: Exception) {
                if (isLatest(idx, seq)) {
                    setCat(idx) {
                        it.copy(
                            errMsg = if (e is IllegalStateException) "应用初始化失败，请重启应用"
                            else "网络异常，请检查连接",
                        )
                    }
                }
            } finally {
                if (isLatest(idx, seq)) setCat(idx) { it.copy(refining = false) }
            }
        }
    }

    /** 点 tab / 滑到某一页：只记当前下标，加载由 [onShown] 负责 */
    fun selectTab(idx: Int) {
        if (idx == state.currentTab) return
        state = state.copy(currentTab = idx)
    }

    /**
     * 执行推荐页首次加载：依次拉取导航标签、按名称默认选中「推荐」（未匹配时取首个）并加载对应版块流。
     *
     * 版块流仅保留仓库 TTL 与 [sectionsByPath] 两级内存缓存，不写入磁盘缓存。
     */
    private fun loadRecommend(idx: Int) {
        val seq = beginReq(idx)
        val src = homeSource()
        if (src == null) {
            setCat(idx) {
                it.copy(
                    started = true,
                    loading = false,
                    hasMore = false,
                    errMsg = "推荐暂时没有内容。去“我的”打开更多片源后下拉重试。",
                )
            }
            return
        }
        setCat(idx) { it.copy(started = true, loading = true, errMsg = "") }
        viewModelScope.launch {
            try {
                val t0 = com.dengying.player.platform.Clock.nowMs()
                val feed = fetchHomeFeed(src, reason = "cold", onPartial = { early ->
                    if (isLatest(idx, seq) && early.isNotEmpty()) {
                        PlaybackProbe.note(
                            "index-home-partial",
                            "reason=cold sections=${early.size} cards=${early.sumOf { it.items.size }} " +
                                "elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}",
                        )
                        setCat(idx) { it.copy(sections = early, items = emptyList(), loading = false, errMsg = "") }
                    }
                })
                if (!isLatest(idx, seq)) return@launch
                if (feed == null) {
                    setCat(idx) {
                        it.copy(loading = false, hasMore = false, errMsg = "推荐页暂时拉不到内容，请下拉重试")
                    }
                    return@launch
                }
                val sections = feed.sections
                sectionsByPath["${feed.source.key}|${feed.tab.path}"] = sections
                PlaybackProbe.note(
                    "index-recommend",
                    "source=${feed.source.key} tabs=${feed.tabs.size} sections=${sections.size} " +
                        "elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}",
                )
                PlaybackProbe.note(
                    "index-home-first",
                    "reason=cold src=${feed.source.key} sections=${sections.size} " +
                        "cards=${sections.sumOf { it.items.size }} " +
                        "elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}",
                )
                setCat(idx) {
                    it.copy(
                        homeTabs = feed.tabs,
                        homeTabPath = feed.tab.path,
                        homeSourceKey = feed.source.key,
                        sections = sections,
                        items = emptyList(),
                        loading = false,
                        hasMore = false,
                        errMsg = if (sections.isEmpty()) "版块暂时没有内容" else "",
                    )
                }
                val recommendItems = sections.flatMap { it.items }
                seedDetailCacheInto(detailCache, recommendItems)
                prefetchDetails(idx, recommendItems)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isLatest(idx, seq)) {
                    val msg = if (e is IllegalStateException) "应用初始化失败，请重启应用（${e.message}）"
                    else "网络异常，请检查连接"
                    com.dengying.player.platform.Log.w(
                        "DY/Index",
                        "loadRecommend failed: ${e::class.simpleName ?: "Exception"}: ${e.message}",
                        e,
                    )
                    setCat(idx) { it.copy(sections = emptyList(), errMsg = msg, loading = false, hasMore = false) }
                }
            }
        }
    }

    /**
     * 在推荐页内切换内容导航标签，命中 [sectionsByPath] 时直接展示，否则发起异步拉取。
     *
     * 不递增分类请求序号以免作废在途的下拉刷新请求，仅通过对比回调时当前路径与发起时路径是否一致来丢弃过期响应。
     */
    fun selectHomeTab(idx: Int, tab: HomeTab) {
        val cur = state.cat(idx)
        if (cur.homeTabPath == tab.path) return
        val src = enabledHomeSource(cur.homeSourceKey) ?: homeSource() ?: return
        val path = tab.path
        setCat(idx) { it.copy(homeTabPath = path) }
        val cached = sectionsByPath["${src.key}|$path"]
        if (cached != null) {
            setCat(idx) {
                it.copy(sections = cached, loading = false, errMsg = if (cached.isEmpty()) "版块暂时没有内容" else "")
            }
            return
        }
        setCat(idx) { it.copy(sections = emptyList(), loading = true, errMsg = "") }
        viewModelScope.launch {
            try {
                val sections = repo.fetchHomeSections(src, path)
                sectionsByPath["${src.key}|$path"] = sections
                if (state.cat(idx).homeTabPath != path) return@launch
                setCat(idx) {
                    it.copy(
                        sections = sections,
                        loading = false,
                        errMsg = if (sections.isEmpty()) "版块暂时没有内容" else "",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (state.cat(idx).homeTabPath == path) {
                    setCat(idx) { it.copy(loading = false, errMsg = "网络异常，请检查连接") }
                }
            }
        }
    }

    /** 下拉刷新推荐页：强制直拉网络（跳过仓库 TTL 与失败负缓存）并切回默认 tab。 */
    private fun refreshRecommend(idx: Int) {
        if (state.cat(idx).refining) return
        val seq = beginReq(idx)
        val src = homeSource()
        if (src == null) {
            setCat(idx) { it.copy(refining = false, errMsg = "推荐暂时没有内容。去“我的”打开更多片源后下拉重试。") }
            return
        }
        setCat(idx) { it.copy(refining = true, errMsg = "") }
        viewModelScope.launch {
            try {
                val t0 = com.dengying.player.platform.Clock.nowMs()
                val feed = fetchHomeFeed(src, force = true, reason = "refresh")
                if (!isLatest(idx, seq)) return@launch
                if (feed == null) {
                    setCat(idx) { it.copy(refining = false, sections = emptyList(), errMsg = "推荐页暂时拉不到内容") }
                    return@launch
                }
                val sections = rotateRefreshed(state.cat(idx).sections, feed.sections)
                PlaybackProbe.note(
                    "index-home-first",
                    "reason=refresh src=${feed.source.key} sections=${sections.size} " +
                        "cards=${sections.sumOf { it.items.size }} " +
                        "elapsed=${com.dengying.player.platform.Clock.nowMs() - t0}",
                )
                sectionsByPath["${feed.source.key}|${feed.tab.path}"] = sections
                setCat(idx) {
                    it.copy(
                        homeTabs = feed.tabs,
                        homeTabPath = feed.tab.path,
                        homeSourceKey = feed.source.key,
                        sections = sections,
                        errMsg = if (sections.isEmpty()) "版块暂时没有内容" else "",
                        refining = false,
                        loading = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isLatest(idx, seq)) {
                    setCat(idx) { it.copy(refining = false, errMsg = "网络异常，请检查连接") }
                }
            }
        }
    }

    /** 刷新时轮换版块展示条目顺序，将每个版块当前前置的条目移至末尾，使固定编排的首页每次刷新都能呈现不同条目。 */
    private fun rotateRefreshed(
        previous: List<HomeSection>,
        fetched: List<HomeSection>,
    ): List<HomeSection> {
        val prevByTitle = previous.associateBy { it.title }
        return fetched.map { section ->
            val before = prevByTitle[section.title] ?: return@map section
            val items = section.items
            if (items.size < 2) return@map section
            val step = min(3, items.size / 2)
            val offset = if (
                items.take(before.items.size) == before.items
            ) {
                0
            } else {
                val pos = items.indexOfFirst { it.vod_id == before.items.first().vod_id }
                if (pos < 0) 0 else pos
            }
            val start = (offset + step) % items.size
            if (start == 0) return@map section
            HomeSection(title = section.title, items = items.drop(start) + items.take(start))
        }
    }

    /** 加载某分类的下一页（带并发锁，防止重复触发） */
    fun loadMore(idx: Int) {
        if (state.categories[idx] == RECOMMEND) return
        val s = state.cat(idx)
        if (s.loading || s.loadingMore || !s.hasMore) return
        val seq = beginReq(idx)
        val cat = state.categories[idx]
        val nextPage = s.page + 1
        setCat(idx) { it.copy(loadingMore = true) }
        viewModelScope.launch(NetPriority.Background) {
            try {
                val t0 = com.dengying.player.platform.Clock.nowMs()
                var moreFirstBatchAt = 0L
                val res = repo.fetchByCategory(repo.allSources(), cat, nextPage, onFirstBatch = { partial ->
                    if (!isLatest(idx, seq) || partial.size < ListBatch.FIRST_BATCH_MIN) {
                        return@fetchByCategory
                    }
                    moreFirstBatchAt = com.dengying.player.platform.Clock.nowMs()
                    PlaybackProbe.note(
                        "index-more-first",
                        "cat=$cat page=$nextPage n=${partial.size} " +
                            "elapsed=${moreFirstBatchAt - t0}",
                    )
                    val cur = state.cat(idx).items
                    val exist = HashSet<String>()
                    for (it in cur) exist.add(TitleKey.ofRaw(it.vod_name, it.vod_year))
                    val merged = cur.toMutableList()
                    for (it in partial) {
                        val k = TitleKey.ofRaw(it.vod_name, it.vod_year)
                        if (exist.add(k)) merged.add(it)
                    }
                    setCat(idx) { it.copy(items = merged) }
                })
                if (!isLatest(idx, seq)) return@launch
                PlaybackProbe.note(
                    "index-more",
                    "cat=$cat page=$nextPage elapsed=${com.dengying.player.platform.Clock.nowMs() - t0} " +
                        "n=${res.items.size} pageCount=${res.pageCount}",
                )

                if (res.hasData && res.items.isNotEmpty()) {
                    val cur = state.cat(idx).items
                    val exist = HashSet<String>()
                    for (it in cur) exist.add(TitleKey.ofRaw(it.vod_name, it.vod_year))
                    val merged = cur.toMutableList()
                    for (it in res.items) {
                        val k = TitleKey.ofRaw(it.vod_name, it.vod_year)
                        if (exist.add(k)) merged.add(it)
                    }
                    setCat(idx) {
                        it.copy(
                            items = merged,
                            page = nextPage,
                            hasMore = nextPage < res.pageCount,
                        )
                    }
                    cache.put(cat, nextPage, res.items)
                } else {
                    setCat(idx) { it.copy(hasMore = false) }
                }
            } catch (e: Exception) {
            } finally {
                setCat(idx) { it.copy(loadingMore = false) }
            }
        }
    }
}

internal fun putMergedDetailCache(
    detailCache: LruCache<String, VideoItem>,
    sourceKey: String,
    vodId: Long,
    item: VideoItem,
) {
    val key = UiDeps.detailCacheKey(sourceKey, vodId)
    val existing = detailCache.get(key)
    val merged = DetailCacheRules.mergeForCache(existing, item)
    if (merged !== existing) {
        detailCache.put(key, merged)
    }
}

/**
 * 同步将列表或版块中可承接详情的条目写入 [detailCache]。
 * 写入经过 [DetailCacheRules.mergeForCache]，不会覆盖已有完整剧集的缓存条目。
 */
internal fun seedDetailCacheInto(
    detailCache: LruCache<String, VideoItem>,
    items: List<VideoItem>,
) {
    for (item in items) {
        val srcKey = item._source ?: continue
        if (item.vod_id <= 0) continue
        val src = CmsSources.byKey(srcKey) ?: continue
        if (!DetailCacheRules.supportsDetailCache(src)) continue
        putMergedDetailCache(detailCache, srcKey, item.vod_id, item)
    }
}

/**
 * 筛选需要后台预取详情的卡片：排除不承接详情的源（如 `SourceProtocol.Douban`）与停用源，
 * 并跳过缓存里已有非空 `vod_play_url` 的条目，让真实前 N 张分类卡进入预取。
 */
internal fun selectPrefetchTargets(
    items: List<VideoItem>,
    detailCache: LruCache<String, VideoItem>,
    maxCount: Int,
    isSourceEnabled: (CmsSource) -> Boolean,
): List<VideoItem> =
    items.asSequence()
        .filter { it._source != null && it.vod_id > 0 }
        .filter { item ->
            val src = CmsSources.byKey(item._source!!) ?: return@filter false
            DetailCacheRules.supportsDetailCache(src) && isSourceEnabled(src)
        }
        .filter { item ->
            detailCache.get(UiDeps.detailCacheKey(item._source!!, item.vod_id))
                ?.vod_play_url.isNullOrBlank()
        }
        .take(maxCount)
        .toList()

/**
 * 从同名搜索结果中挑选可播放条目，供仅含元信息的首页条目跳转使用。
 * 优先选择同名正片并排除预告与花絮；若无合适正片则返回 `null` 以回退到搜索页。
 */
internal fun pickHomeBridgeHit(
    hits: List<VideoItem>,
    title: String,
    year: Int? = null,
): VideoItem? = pickPlayable(hits, title, year, strict = false)
    ?: pickDetailFallback(hits, title, year)

private fun pickDetailFallback(hits: List<VideoItem>, title: String, year: Int?): VideoItem? {
    var best: VideoItem? = null
    var bestRank = Int.MAX_VALUE
    for (item in hits) {
        if (!item.vod_play_url.isNullOrBlank()) continue
        val source = CmsSources.byKey(item._source) ?: continue
        if (source.playGap != null || !source.caps.detail) continue
        if (item.vod_id <= 0 && item.vod_uri.isNullOrBlank()) continue
        val rank = TitleKey.bridgeHitRank(title, year ?: 0, item.vod_name, TitleKey.yearOf(item)) ?: continue
        if (rank < bestRank) {
            best = item
            bestRank = rank
            if (rank == 0) break
        }
    }
    return best
}

internal fun pickHomeBridgeHitStrict(
    hits: List<VideoItem>,
    title: String,
    year: Int? = null,
): VideoItem? = pickPlayable(hits, title, year, strict = true)

/** 只认精确同名正片；用于跨源搜索提前返回，不能拿近似结果抢跑。 */
internal fun pickExactPlayable(
    hits: List<VideoItem>,
    title: String,
    year: Int? = null,
): VideoItem? = pickPlayable(hits, title, year, strict = false)

internal fun pickExactPlayableStrict(
    hits: List<VideoItem>,
    title: String,
    year: Int? = null,
): VideoItem? = pickPlayable(hits, title, year, strict = true)

/**
 * 统一桥接挑选：严格模式只接受 rank 0；宽松模式按 0 → 1 → 2 取最优，
 * 预告/花絮/括号装饰及错季候选由 [TitleKey.bridgeHitRank] 拒绝。
 */
internal fun pickPlayable(
    hits: List<VideoItem>,
    title: String,
    year: Int? = null,
    strict: Boolean = false,
): VideoItem? {
    val y = year ?: 0
    var best: VideoItem? = null
    var bestRank = Int.MAX_VALUE
    for (item in hits) {
        if (item.vod_play_url.isNullOrBlank()) continue
        val rank = TitleKey.bridgeHitRank(title, y, item.vod_name, TitleKey.yearOf(item)) ?: continue
        if (strict && rank != 0) continue
        if (rank < bestRank) {
            best = item
            bestRank = rank
            if (rank == 0) break
        }
    }
    return best
}

internal const val HOME_BRIDGE_TIMEOUT_MS = 4000L

internal val HOME_BRIDGE_FIRST_WAVE =
    setOf("jyzy", "huyazy", "hhzy", "baofeng", "tv189", "lzi", "ah_wencai", "ah_duboku")

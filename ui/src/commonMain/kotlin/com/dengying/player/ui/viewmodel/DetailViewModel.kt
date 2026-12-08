package com.dengying.player.ui.viewmodel

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dengying.player.core.CmsSources
import com.dengying.player.core.Episode
import com.dengying.player.core.FavoriteItem
import com.dengying.player.core.HistoryItem
import com.dengying.player.core.PlayLine
import com.dengying.player.core.VideoItem
import com.dengying.player.core.capsOf
import com.dengying.player.core.chooseDefaultLineIndex
import com.dengying.player.core.parsePlayLines
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.NetPriority
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.source.adapters.DoubanHomeParser
import com.dengying.player.data.store.Store
import com.dengying.player.domain.playback.HistoryWritePolicy
import com.dengying.player.domain.playback.ResumeDecide
import com.dengying.player.domain.search.SearchNotice
import com.dengying.player.domain.search.TitleKey
import com.dengying.player.platform.Clock
import com.dengying.player.platform.Log
import com.dengying.player.platform.ioDispatcher
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.ui.UiDeps
import com.dengying.player.ui.navigation.Routes
import com.dengying.player.ui.pages.DiscoverHandoff
import com.dengying.player.ui.pages.DiscoverPlaybackRules
import com.dengying.player.ui.pages.DiscoverUrlCache
import com.dengying.player.ui.prefs.PlaybackPrefs
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * 一条跨源候选（FR-417 换源）。
 *
 * 顶层类型而非 [DetailViewModel] 的内部类：候选缓存挂在 `UiDeps` 上，
 * 生命周期是整进程，不属于任何一个详情页实例。
 */
data class AltItem(
    val sourceKey: String,
    val sourceName: String,
    val vodId: Long,
    val vodName: String,
    /**
     * 该源正片集数；-1 = 还没探测到。
     *
     * 【为什么要预拉集数】换源要「点一下就换」，就不能在点击那一刻才发现
     * 目标源只有 1 集试看线。候选上屏后由 [DetailViewModel.prefetchAltDetails]
     * 后台补全，既让 chip 能标「全 24 集」，也让自动选源有依据。
     */
    val epCount: Int = -1,
)

/**
 * 详情页 —— 影片信息 + 线路/剧集选择 + 收藏（FR-305/306/307/308/309/417/506）
 *
 * 三处「不得静默」的语义在这里落地：
 *  - FR-305：来源 key 不在清单时**直接报错**，不回落第一项（否则会打开别家的同号片）
 *  - FR-309：解析不出剧集时给提示且**不渲染空网格**（死胡同）
 *  - FR-506：从观看记录进入时线路就绪即自动起播；该集失效则停在本页并说明下一步
 */
class DetailViewModel(
    private val vodId: Long,
    private val source: String,
    private val name: String,
    private val pic: String,
    private val vodUri: String,
    private val resumeEpisode: Int,
    private val autoPlayRequested: Boolean,
    /** 发现页平滑交接：发现页预览引擎当前已播到的位置；-1 = 无交接。 */
    private val handoffStartAtMs: Long = -1L,
    /** 豆瓣首页卡年份；0 = 未提供，桥接时走标题兜底。 */
    private val bridgeYear: Int = 0,
    private val repo: SourceRepository,
    private val store: Store,
    private val engineHost: PlayerEngineHost,
    /**
     * 应用级依赖，只为拿进程级的 [UiDeps.altSourceCache]。
     *
     * 候选缓存不能挂在 VM 上：VM 绑定 NavBackStackEntry，退出详情页即销毁，
     * 缓存跟着没了（真机实测同片进出 3 次、3 次全量重搜）。
     */
    private val deps: UiDeps,
    private val live: Boolean = false,
    private val liveUrl: String = "",
    private val liveHeaders: String = "",
) : ViewModel() {
    data class UiState(
        /** 当前详情所指向的源 key；换源后同步更新，供“播放源”选中态回显。 */
        val sourceKey: String = "",
        val item: VideoItem? = null,
        val lines: List<PlayLine> = emptyList(),
        val lineIdx: Int = 0,
        val loading: Boolean = true,
        val faved: Boolean = false,
        val errMsg: String = "",
        val altSources: List<AltItem> = emptyList(),
        val altLoading: Boolean = false,
        /**
         * 正在切换到的源名；非空 = 页面**保留上一源的影片信息**，只有选集区在等新源。
         *
         * 换源不再把 state 重建成 `UiState(loading = true)`：那会让整页回到骨架屏，
         * 用户看到的是"点了个源，然后详情页重新加载一遍"。
         */
        val switchingTo: String = "",
        val descOrder: Boolean = false,
        val playGap: String = "",
        val resumeNotice: String = "",
        val epNotice: String = "",
        val epShowGrid: Boolean = true,
        val lastHistory: HistoryItem? = null,
        /**
         * 会话正在播（或正在解析/缓冲）的**真实集序号**；-1 = 本片没有在播的集。
         *
         * 【为什么要有】选集网格原先只高亮 [isResumeEp]（历史续播点，进页时读一次），
         * 用户点集内嵌播放后没有任何选中态——"点了哪一集"在 UI 上不可见。
         * 由 init 里的会话 collect 维护，且校验 vodId+source 属于本片，防串台。
         */
        val playingEp: Int = -1,
        /** 本片已建立的下载任务，按真实集序号索引；详情页用于显示进度/完成态。 */
        val downloads: Map<Int, DownloadCenter.Item> = emptyMap(),
        /** 下载动作的一次性反馈（加入成功、平台不支持、地址解析失败等）。 */
        val downloadMsg: String = "",
    )

    var state by mutableStateOf(UiState(sourceKey = source))
        private set

    /** FR-506：本次进入是否需要在线路就绪后自动起播 */
    private var autoPlay = autoPlayRequested

    /** FR-506：自动起播只应发生一次，避免页面重载后反复跳转 */
    private var autoPlayed = false

    /**
     * 发现页交接位置是否已消费。
     *
     * 只对「进来后的第一次起播」生效：之后手动换集要按 0/历史恢复，
     * 否则每次换集都会跳回发现页看到的那一刻。
     */
    private var handoffUsed = false

    /** 本页是否真的从发现页接手了那台预览引擎；决定返回时是否要交还原位播放。 */
    private var adoptedFromDiscovery = false

    /**
     * 发现页 → 详情的交接是否还在窗口内（DVP §10/§11）。
     *
     * 窗口内：不自动换源、不打断会话设置媒体——发现页正在播的那条流还在被接管，
     * 此时换源等于把交接目标换掉，用户看到黑屏 + 重新缓冲。更好的源等交接落定再换。
     * 清除点见 [attachInlineSurface] / [restoreInlinePosition]。
     */
    private var handoffPending = false

    /**
     * 跨源候选是否已「全部源跑完」（DVP §10）。
     *
     * 跨源搜索有 6s 预算，到点只交快照；快照里没出现的好源不代表不存在。把快照
     * 当最终结论有两个后果：慢源里更完整的线路永远选不上；快源临时失败就提前
     * 报「看不了」。所以自动选源只在完整列表到达后判定（见 [maybeAutoPickBestSource]）。
     */
    private var altListFinal = false

    /** 导航副作用：需要跳到播放页 */
    var pendingPlayerRoute by mutableStateOf<String?>(null)
        private set

    // FR-711 纯屏幕形态：true = 内嵌位铺满全屏。只表示**屏幕形态**，不表示播放状态
    // ——会话、引擎、进度一概不动。状态机独立成类的原因见 [ScreenFullscreenState]。
    private val screenFullscreen =
        ScreenFullscreenState {
            com.dengying.player.playback.PlaybackSession
                .currentState()
                .hasSession
        }

    /** 内嵌位当前是否处于全屏形态（FR-711）。 */
    val screenOnlyFullscreen: Boolean get() = screenFullscreen.active

    private var curSource = source
    private var curVodId = vodId
    private var curName = name
    private var curPic = pic
    private var curVodUri = vodUri
    private var resumeEp = resumeEpisode

    /** 详情请求序号：换源会并发起第二次 [loadDetail] 而旧协程仍在跑，旧结果不得覆盖新状态 */
    private var detailSeq = 0

    /** 「打开详情页」的时刻，用于量出内容真正上屏的耗时（探针 detail-content） */
    private val openAtMs = Clock.nowMs()

    /** detail-content 只在整个 VM 生命周期里打一次（缓存命中 + 网络回来会写两遍 state） */
    private var contentShown = false

    // 【内嵌位状态 = 会话状态】单会话架构：session 是唯一事实源，
    // 内嵌位与全屏页都从它读。
    //
    // 【声明顺序是硬约束】init 块里的 session collect（见下）会读写本属性——
    // Kotlin 属性按声明顺序初始化，本声明若放在 init 之后，播放中的会话在
    // 构造期同步发来首帧（hasSession=true 不过滤）时，mutableStateOf 的
    // delegate 还是 null → NPE 崩详情页（真机 20:26 实录：播放中退出再点
    // 海报必现）。必须先于 init。
    var inlineState by mutableStateOf(InlineState())
        private set

    /** 内嵌播放器引擎；为 null 表示未开始播放（必须在 init 之前声明，避免收集器触发时委托尚未初始化） */
    var inlineEngine: com.dengying.player.player.PlayerEngine? by mutableStateOf(null)
        private set

    /**
     * **预解析**的首集地址（FR-705）。
     *
     * 【为什么要预解析】真机探针显示：点击剧集后才开始解析，
     * 要串行跑「token 换链 → 分享页解析 → 跨源搜索」，
     * `[inline-alt-sources] n=5` 之后十几秒无输出，用户等不及返回
     * 触发 `JobCancellationException`——**从头到尾没有画面**。
     *
     * 用户在详情页浏览（看简介、挑剧集）通常有几秒，这段时间足够预解析。
     * 点击时直接用已就绪的地址，就是"秒播"。
     *
     * 只预解析**首集**（最可能被点的那个），不做全部——全集预解析会打爆网络。
     *
     * 【声明顺序是硬约束，同 [inlineState]】`init` 里的 `loadDetail()` 命中缓存时
     * **同步**走到 [adoptDiscoverHandoff]，写入 `preResolved` / `preResolveIdx`。
     * 这三行声明若留在 init 之后，构造期的属性初始化器会在其后覆盖掉交接写入
     * （真机 22:45 实测：`detail-adopt-handoff idx=0` 之后 `playInline` 读到
     * `preIdx=-1` → 交接地址没交给会话 → 进详情闪一次"正在解析播放地址…"）。
     * 必须先于 init。
     */
    private val preResolveSlot = PreResolveSlot(DiscoverUrlCache.store)

    /** 剧集点击/切源序号：用户等待在途预解析期间若发生切源/再点，旧起播回调必须丢弃 */
    private var pendingPlaySeq = 0

    private var homeBridgeRequest: Long? = null

    init {
        if (live) {
            // 直播直达：编译期预置地址，不过详情接口、不解析、不换源。
            // 先建立会话再切全屏形态：ScreenFullscreenState.enter() 要求 hasSession。
            com.dengying.player.playback.PlaybackSession.play(
                repo = repo,
                rawUrl = liveUrl,
                title = name,
                vodName = name,
                vodId = vodId,
                source = source,
                vodUri = "",
                episodeIndex = 0,
                episodeName = "",
                preHeaders = liveHeaders,
                live = true,
            )
            enterScreenFullscreen()
        } else if (source == DoubanHomeParser.SOURCE_KEY) {
            loadHomeBridge()
        } else {
            loadDetail()
        }
        viewModelScope.launch {
            while (true) {
                refreshDownloadsNow()
                delay(1000)
            }
        }
        // 【内嵌位状态 = 会话状态】单会话架构：session 是唯一事实源，
        // 内嵌位与全屏页都从它读。这里把 session 的 StateFlow 映射进本页 UiState。
        viewModelScope.launch {
            com.dengying.player.playback.PlaybackSession.state.collect { s ->
                // 只在本页显示会话（hasSession 且标题匹配本片）时同步，
                // 避免别的片的会话串到本页内嵌位
                if (!s.hasSession) {
                    // 会话结束/换片：清掉"正在播"高亮，否则网格会一直亮着上一部片的集
                    if (state.playingEp != -1) state = state.copy(playingEp = -1)
                    return@collect
                }
                // 【引擎换了必须跟着换渲染面】会话可能把引擎从主引擎切到发现页
                // 预览引擎（交接接管），而本页的 inlineEngine 是在 attachInlineSurface
                // 那一刻定下的。不跟着换，InlinePlayer 仍绑在旧引擎上：
                // 用户看到的画面在新引擎里播，播放/暂停按钮却发给旧引擎——
                // 真机就是「按暂停没反应、视频自己一直在播」（docs/04 §16.99）。
                com.dengying.player.playback.PlaybackSession.engineOrNull()?.let { live ->
                    if (inlineSurfaceAttached && live !== inlineEngine) {
                        bindInlineEngine(live)
                        PlaybackProbe.note("inline-rebind", "eng=${live.hashCode()}")
                    }
                }
                // 选中态只认本片的会话（vodId+source 双校验）。
                // 每秒都有进度帧，必须带变化判断，否则整页每秒重组一次。
                val playingEp = if (s.vodId == curVodId && s.source == curSource) s.episodeIndex else -1
                if (state.playingEp != playingEp) state = state.copy(playingEp = playingEp)
                if (!DiscoverPlaybackRules.shouldActivateInlineSession(
                        sessionBelongsToPage = playingEp >= 0,
                        adoptedFromDiscovery = adoptedFromDiscovery,
                        displayEngineActive = displayEngineActive,
                    )
                ) {
                    return@collect
                }
                inlineState =
                    inlineState.copy(
                        active = true,
                        title = if (playingEp >= 0) s.title else inlineState.title,
                        episodeName = if (playingEp >= 0) s.episodeName else inlineState.episodeName,
                        episodeIndex = if (playingEp >= 0) s.episodeIndex else inlineState.episodeIndex,
                        live = if (playingEp >= 0) s.live else inlineState.live,
                        resolving = playingEp >= 0 && s.status == com.dengying.player.playback.PlaybackSession.Status.Resolving,
                        isPlaying = playingEp >= 0 && s.status == com.dengying.player.playback.PlaybackSession.Status.Playing,
                        curTime = if (playingEp >= 0) s.curTime else inlineState.curTime,
                        totalTime = if (playingEp >= 0) s.totalTime else inlineState.totalTime,
                        buffering = playingEp >= 0 && s.buffering,
                        status =
                            if (playingEp >= 0) {
                                when (s.status) {
                                    com.dengying.player.playback.PlaybackSession.Status.Resolving -> "正在解析播放地址…"
                                    com.dengying.player.playback.PlaybackSession.Status.Buffering -> "正在缓冲…"
                                    else -> ""
                                }
                            } else {
                                ""
                            },
                        errMsg = if (playingEp >= 0) s.errMsg else "",
                    )
            }
        }
    }

    /**
     * 豆瓣首页卡只有元信息，没有可播地址，也没有详情能力。
     *
     * 点击后路由直接进入本页；这里用片名跨源找一条同名可播线路，命中后
     * 原地切到该源加载详情。匹配过程只表现为详情页自己的骨架/加载态，
     * 不再在首页弹「正在匹配片源」。
     */
    private fun loadHomeBridge() {
        PlaybackProbe.note("detail-home-bridge", "start")
        state = state.copy(loading = true, errMsg = "")
        fun applyHomeBridgeHit(hit: VideoItem, cacheLabel: String) {
            val hitSource = hit._source
            if (hitSource.isNullOrBlank()) {
                PlaybackProbe.note("detail-home-bridge", "hit=true source=missing cache=$cacheLabel")
                state = state.copy(loading = false, errMsg = "匹配到的片源缺少来源标识")
                return
            }
            PlaybackProbe.note("detail-home-bridge", "hit=true source=$hitSource cache=$cacheLabel")
            curSource = hitSource
            curVodId = hit.vod_id
            curName = hit.vod_name
            curPic = hit.vod_pic
            curVodUri = hit.vod_uri ?: ""
            resumeEp = -1
            state =
                state.copy(
                    sourceKey = hitSource,
                    item = null,
                    lines = emptyList(),
                    lineIdx = 0,
                    loading = true,
                    errMsg = "",
                )
            loadDetail(refetchAlts = true)
        }
        homeBridgeRequest = HomeBridgeRequests.start(viewModelScope) { request ->
            val title = curName.trim()
            if (title.isEmpty()) {
                state = state.copy(loading = false, errMsg = "片名为空，无法匹配片源")
                return@start
            }
            val keyword = TitleKey.searchKeyword(title)

            val cached = HomeBridgeCache.get(title, bridgeYear)
            val repository = repo
            var bridgeResult: Deferred<VideoItem?>? = null
            val hit =
                cached
                    ?: run {
                        val result = HomeBridgeSearch.flights.request(title, bridgeYear) { onPartial ->
                            repository.searchAllTiered(
                                sources = repository.effectiveSources(),
                                keyword = keyword,
                                onPartial = onPartial,
                                firstWaveKeys = HOME_BRIDGE_FIRST_WAVE,
                            )
                        }
                        bridgeResult = result
                        awaitHomeBridge(result, HOME_BRIDGE_TIMEOUT_MS)
                    }
            if (!HomeBridgeRequests.isCurrent(request)) return@start
            if (hit == null) {
                PlaybackProbe.note("detail-home-bridge", "hit=false")
                var applied = false
                bridgeResult?.attach { lateHit ->
                    if (applied || !HomeBridgeRequests.isCurrent(request)) return@attach
                    if (curName.trim() != title) return@attach
                    applied = true
                    applyHomeBridgeHit(lateHit, "late")
                }
                // 先挂晚到回填、再落终态：晚到命中可以覆盖这条错误提示，
                // 但 4s 内没有结果时页面必须退出 loading，不能永久转圈。
                state = state.copy(loading = false, errMsg = "未找到可播片源，请返回搜索")
                return@start
            }
            applyHomeBridgeHit(hit, if (cached == null) "miss" else "hit")
        }
    }

    fun loadDetail(refetchAlts: Boolean = true) {
        // 过期响应守卫：换源会再调一次本函数，旧协程可能在之后才返回，
        // 若不认账就会把**上一部片**的详情写到新源的状态上。
        val seq = ++detailSeq
        val t0 = Clock.nowMs()
        PlaybackProbe.note("detail-open", "key=${UiDeps.detailCacheKey(curSource, curVodId)}")
        state = state.copy(loading = true, errMsg = "")
        viewModelScope.launch {
            var altsLaunched = false
            fun launchAltsIfNeeded() {
                if (altsLaunched) return
                altsLaunched = true
                if (refetchAlts) {
                    viewModelScope.launch { loadAltSources() }
                } else {
                    PlaybackProbe.note("detail-sources-refetch", "skip=true")
                }
            }

            try {
                // 不跨源兜底：源 key 已不在清单（改源/改名）时直接报错，
                // 避免用同号 vod_id 取到别的片子（FR-305）
                val src = CmsSources.byKey(curSource)
                if (src == null) {
                    state = state.copy(errMsg = "来源已变更，请返回重进", loading = false)
                    return@launch
                }
                val gap = src.playGap ?: ""
                state = state.copy(playGap = gap)

                // 能力位前置判定：只支持搜索的源必须明确提示「点不进去」，
                // 不得发一次注定失败的请求后只报「加载失败」（FR-108/FR-309）
                if (!capsOf(src).detail) {
                    state =
                        state.copy(
                            errMsg = "${src.name} 仅支持搜索，未开放详情。请从其他源打开同一部片",
                            loading = false,
                        )
                    launchAltsIfNeeded()
                    return@launch
                }

                // 【秒开】同一部片（同一源）在本进程内拉过就直接用。
                // 场景：换源失败退回、从收藏/历史点回来、返回后重进——每次都重打
                // 网络是不必要的，而详情在一次会话里几乎不会变。
                // 缓存命中只是**先画**，网络照发（stale-while-revalidate），
                // 拿到新结果再覆盖一次；两者内容相同则无可见变化。
                val cacheKey = UiDeps.detailCacheKey(curSource, curVodId)
                val cached = deps.detailCache.get(cacheKey)
                val hasCachedPlayable = hasPlayableCachedDetail(cached)
                var localIoLaunched = false

                fun launchLocalIo() {
                    if (localIoLaunched) return
                    localIoLaunched = true
                    // 【收藏态/历史态：挪到内容显示之后，且两者并发】
                    // 它们各自要读一次本地存储并全量解析 JSON（Store.kt:221 / :410）。
                    // 之前串行排在 loading=false 之前，用户盯着整屏转圈等两次磁盘 IO；
                    // 而这两项只影响一个星标和剧集高亮，晚到几十毫秒无感。
                    launch {
                        val tFav = Clock.nowMs()
                        val f = store.isFavorite(curVodId, curSource)
                        val favMs = Clock.nowMs() - tFav
                        if (seq == detailSeq) state = state.copy(faved = f)
                        PlaybackProbe.note("detail-local-io", "fav_ms=$favMs")
                    }
                    launch {
                        val tHis = Clock.nowMs()
                        val h = store.getLastEpisode(curVodId, curSource)
                        val hisMs = Clock.nowMs() - tHis
                        if (seq == detailSeq) state = state.copy(lastHistory = h)
                        PlaybackProbe.note("detail-local-io", "his_ms=$hisMs")
                    }
                }

                if (cached != null) {
                    PlaybackProbe.note("detail-cache-hit", "key=$cacheKey")
                    applyDetail(cached, seq)
                    if (hasCachedPlayable) {
                        // 命中完整缓存：立即退掉 loading、并并发启动收藏/历史 IO 与跨源搜索，
                        // 不被 SWR 的 fetchDetail() 串行挡住 1.3–1.9 秒。
                        state = state.copy(loading = false)
                        launchLocalIo()
                        launchAltsIfNeeded()
                        tryAutoPlay()
                    }
                }

                val item =
                    if (hasCachedPlayable) {
                        withContext(NetPriority.Background) {
                            repo.fetchDetail(src, curVodId, curVodUri)
                        }
                    } else {
                        repo.fetchDetail(src, curVodId, curVodUri)
                    }
                if (seq != detailSeq) return@launch
                PlaybackProbe.note(
                    "detail-net",
                    "ok=${item != null} elapsed=${Clock.nowMs() - t0} hit=${cached != null}",
                )
                if (item != null) {
                    // 【别用空线路覆盖满线路】发现页的简化条目大多只有一条线路，
                    // 有的源在缺 vod_uri 时甚至连线路都解析不出来。若网络结果比
                    // 缓存少，保留缓存的线路字段，否则详情页会从「10 条线路」
                    // 退化成「1 条」甚至空列表。
                    val merged =
                        if (
                            item.vod_play_url.isNullOrBlank() &&
                            !cached?.vod_play_url.isNullOrBlank()
                        ) {
                            PlaybackProbe.note("detail-merge-lines", "from=cache")
                            item.copy(
                                vod_play_url = cached?.vod_play_url,
                                vod_play_from = cached?.vod_play_from ?: item.vod_play_from,
                                vod_uri = item.vod_uri ?: cached?.vod_uri,
                            )
                        } else {
                            item
                        }
                    deps.detailCache.put(cacheKey, merged)
                    applyDetail(merged, seq)
                } else if (cached == null) {
                    state =
                        state.copy(
                            errMsg = "详情加载失败：${src.name} 无数据或请求失败，试试返回重进",
                        )
                }

                launchLocalIo()
            } catch (e: Exception) {
                if (seq == detailSeq) state = state.copy(errMsg = "详情加载失败")
            }
            if (seq != detailSeq) return@launch

            // 【候选搜索放在详情之后（无完整缓存时）】曾与冷启详情同时发起，
            // 但真机实测（docs/04 §16.34）会抢主详情带宽；当命中完整缓存时
            // 上面已并发提前启动，此处幂等跳过。
            launchAltsIfNeeded()

            state = state.copy(loading = false)
            // FR-309：刷新剧集状态
            refreshEpState()
            // FR-506：线路就绪即直达该集续播
            tryAutoPlay()
        }
    }

    /**
     * 把拿到的 [item] 落到状态上并触发首集预解析。
     *
     * **只要 item 到手就立刻写 state**，不再等收藏态/历史态那次本地 IO——
     * 界面据此从整屏转圈切到真实内容（DetailScreen 的 `when` 首分支就是 item != null）。
     */
    private fun applyDetail(
        item: VideoItem,
        seq: Int,
    ) {
        if (seq != detailSeq) return
        val lines = parsePlayLines(item.vod_play_from ?: "", item.vod_play_url ?: "")
        // FR-316：默认选「集数最多」的正片线路，而不是固定第 0 条。部分源把
        // 预告/花絮或只有几集的试看线排在前面，固定 lineIdx=0 会一进页就点不开正片。
        // 用户手动选过线就尊重用户，网络刷新不得覆盖。
        val picked =
            if (linePickedByUser) {
                if (lines.isEmpty()) 0 else minOf(state.lineIdx, lines.size - 1)
            } else {
                chooseDefaultLineIndex(lines)
            }
        state = state.copy(item = item, lines = lines, lineIdx = picked, switchingTo = "")
        refreshEpState()
        if (!contentShown) {
            contentShown = true
            PlaybackProbe.note(
                "detail-content",
                "name=${item.vod_name.take(20)} lines=${lines.size} lineIdx=$picked " +
                    "elapsed=${Clock.nowMs() - openAtMs}",
            )
        }
        // FR-705：详情就绪后**立即后台预解析首集**。
        // 用户在浏览详情（看简介、挑剧集）时，地址已经准备好了，
        // 点击时就不用等解析链（那是"点了没反应"的主因）。
        // 缓存命中后网络结果再回来会走第二遍，已有解析结果就不重复打解析链。
        //
        // playGap 源（如 AH 的 ap2233）首集必然解析失败：预解析只会白占
        // 6~7 秒带宽并拖慢后面的跨源搜索。等自动换到可播源后再预解析。
        //
        // 【发现页平滑交接】从发现页点进来时，卡片里正在播的那条地址就是
        // 我们要的地址——直接拿它当首集预解析结果，等于「零等待」：
        // 起播时同媒体幂等路径接管预览引擎，不解链、不重建 MediaSource，
        // 画面才会连续地从卡片位置平移到详情播放位。
        if (!adoptDiscoverHandoff() && !currentSourceHasPlayGap() &&
            preResolveSlot.resolved == null && !preResolveSlot.resolving
        ) {
            startPreResolve()
        }
    }

    /**
     * 消费发现页交接过来的地址（见 [DiscoverHero]）。
     *
     * 只在本页首次加载、且发现页确实传了地址时生效；返回 true 表示
     * 首集地址已就绪，调用方不要再起解析链。
     */
    private fun adoptDiscoverHandoff(): Boolean {
        val h =
            DiscoverHandoff.take() ?: run {
                PlaybackProbe.note("detail-handoff-miss", "empty")
                return false
            }
        if (h.url.isBlank()) {
            PlaybackProbe.note("detail-handoff-miss", "url-blank")
            return false
        }
        // 串号保护：交接的片/源必须与本页一致，否则当普通进入处理。
        if (h.vodId != curVodId || h.source != curSource) {
            PlaybackProbe.note("detail-handoff-miss", "vod=${h.vodId != curVodId} src=${h.source != curSource}")
            // 交接作废：撤掉壳层的保护标记，否则发现页预览不会被「表面归零」停掉。
            engineHost.setHandoffInProgress(false)
            return false
        }
        val preview = engineHost.previewEngineIfAny()
        if (preview == null || preview.currentUrl != h.url) {
            PlaybackProbe.note("detail-handoff-miss", "reason=preview-mismatch len=${h.url.length}")
            engineHost.setHandoffInProgress(false)
            return false
        }
        // 【有旧会话也必须交接】旧实现在「会话已存在」时直接放弃交接：只要用户
        // 之前播过任何东西（详情页返回、播放页回来都算），会话就一直活着，
        // 于是交接 100% 失效 → 详情页冷启解析+setMedia，用户眼前正在播的那一帧
        // 被掐掉（真机探针 `[detail-handoff-miss] session-exists`，docs/04 §16.99）。
        // 现在把地址照常交给会话，由 PlaybackSession.play 决定「接管预览引擎还是换引擎」，
        // 页面层不再替它做判断。
        com.dengying.player.playback.PlaybackSession.engineOrNull()?.let {
            PlaybackProbe.note("detail-handoff-with-session", "eng=${it.hashCode()}")
        }
        preResolveSlot.seedHandoff(h.url, h.headers, episodeIdx = 0)
        handoffPending = true
        adoptedFromDiscovery = true
        PlaybackProbe.note(
            "detail-adopt-handoff",
            "len=${h.url.length} pos=${h.positionMs} idx=${preResolveSlot.idx}",
        )
        return true
    }

    /** 当前源是否声明了播放链缺口（非空 = 该源当前不可播，见 PlaybackSession 门禁） */
    private fun currentSourceHasPlayGap(): Boolean = !CmsSources.byKey(curSource)?.playGap.isNullOrEmpty()

    /**
     * 跨源候选（FR-417）—— 带缓存的搜索。
     *
     * 【加载速度：两处】
     * 1. **并发**：调用点已提前到 [loadDetail] 一开始，与主详情同时跑，
     *    不再串行地等主详情拉完。
     * 2. **缓存**：同一部片反复进出详情（换源失败返回、从收藏再点进来）
     *    会重复搜一轮全源。用进程内缓存记住结果，命中即上屏、不发请求。
     */
    suspend fun loadAltSources() {
        val title = state.item?.vod_name ?: curName
        if (title.isEmpty() || curSource.isEmpty()) return

        // 不再用页面级 altSourceCache：跨源搜索的缓存归 SourceRepository 管，
        // 只有「全部源跑完」的结果才落缓存。页面再存一份会在超时快照上形成
        // 第二层残留缓存，导致之后进同一部片也永远只看到几个快源。
        state = state.copy(altLoading = true)
        val expectedTitle = title
        // 代际令牌：换源/重进详情会重新发一轮搜索，旧一轮的 onBatch/onFinal
        // 可能迟到（共享任务不随页面取消），必须按代际丢弃，否则会把旧源的
        // 集数写回新页面。
        val mySeq = ++altSeq
        try {
            val t0 = Clock.nowMs()

            // 分批上屏：先到的源立即给用户可点的换线选项，不再等齐 12+ 源。
            // 每次回调都做标题守卫，避免切片/换源后旧片候选落到新详情页。
            //
            // [final] = 「全部源跑完」的最终列表（DVP §10）：允许空列表（跑完却零
            // 候选也是真结论），并把 [altListFinal] 打开——自动选源只认这个信号，
            // 不拿 6s 快照做判断。
            fun applyAlts(
                alts: List<com.dengying.player.data.source.SourceRepository.AltCandidate>,
                final: Boolean,
            ) {
                if (mySeq != altSeq) return
                if (state.item?.vod_name != expectedTitle && curName != expectedTitle) return
                // 逐批上屏时会整表替换：把已探测到的集数按 (源, vodId) 带过去，
                // 否则第二批到来就把第一批的「全 24 集」清回 -1。
                val probed = state.altSources.associate { (it.sourceKey to it.vodId) to it.epCount }
                val mapped = ArrayList<AltItem>(alts.size)
                for (a in alts) {
                    val s = CmsSources.byKey(a.sourceKey) ?: continue
                    mapped +=
                        AltItem(
                            sourceKey = a.sourceKey,
                            sourceName = s.name,
                            vodId = a.vodId,
                            vodName = a.vodName,
                            // 当前源在本页已经有选集数据，别等候选探测再写一遍 -1
                            epCount =
                                probed[a.sourceKey to a.vodId]
                                    ?: if (a.sourceKey == curSource) currentEpCount().takeIf { it > 0 } ?: -1 else -1,
                        )
                }
                // 分批途中的空列表按「还没搜到」处理；最终列表的空是真结论
                if (mapped.isEmpty() && !final) return
                com.dengying.player.player.PlaybackProbe.note(
                    if (final) "alt-final" else "alt-batch",
                    "title=$expectedTitle n=${mapped.size}",
                )
                val hasAltCandidate = final || mapped.any { it.sourceKey != curSource }
                state = state.copy(altSources = mapped, altLoading = !hasAltCandidate)
                prefetchAltDetails(mapped)
                if (final) {
                    altListFinal = true
                    viewModelScope.launch { maybeAutoPickBestSource() }
                } else if (pickPhase == PickPhase.None && mapped.any { it.epCount > 0 }) {
                    // 早选：首批里已经有带集数的候选就先换，不等 14~22s 的全源结论；
                    // 漏选/选到次优由最终阶段的唯一一次升级兜底。
                    viewModelScope.launch { maybeAutoPickBestSource() }
                }
            }

            fun onBatch(alts: List<com.dengying.player.data.source.SourceRepository.AltCandidate>) {
                applyAlts(alts, final = false)
            }

            // 最终回调可能跑在跨源搜索的 altScope 线程上，统一切回 viewModelScope
            // 再改状态（分批回调沿用既有行为，不动）。
            fun onFinal(alts: List<com.dengying.player.data.source.SourceRepository.AltCandidate>) {
                viewModelScope.launch { applyAlts(alts, final = true) }
            }

            val alts =
                repo.findAltSources(
                    repo.allSources(),
                    curSource,
                    title,
                    onBatch = ::onBatch,
                    onFinal = ::onFinal,
                )
            onBatch(alts)
            com.dengying.player.player.PlaybackProbe.note(
                "alt-sources-loaded",
                "title=$title n=${alts.size} elapsed=${Clock.nowMs() - t0}",
            )
            // 缓存由 SourceRepository 在「全部源跑完」时统一写；这里只负责展示。
        } catch (e: Exception) {
            // 候选失败不影响主详情
        }
        // 新一轮搜索已经开始时不要替它关 loading
        if (mySeq == altSeq) state = state.copy(altLoading = false)
    }

    /**
     * 候选源详情预拉（FR-635）。
     *
     * 候选只带 (source, vodId, 名称)，不知道每个源有多少集。换源要「点一下
     * 立刻换」，就不能等点击那一刻才发现目标源只有 1 集试看线；进详情页后
     * 直接把候选的详情拉回来，既让 chip 标出「全 24 集」，也让自动选源有依据，
     * 还顺手把详情写进 [UiDeps.detailCache]——点击换源命中缓存即上屏。
     *
     * 【限并发】候选一次 12+ 条，全并发会重演 docs/04 §16.34 的带宽争抢
     * （主详情被拖到 1~3s）。这里闸门 3 路，且排在主详情之后启动。
     */
    private fun prefetchAltDetails(alts: List<AltItem>) {
        val targets =
            alts.filter {
                it.epCount < 0 && it.sourceKey != curSource &&
                    CmsSources.byKey(it.sourceKey)?.let { s -> capsOf(s).detail } == true
            }
        if (targets.isEmpty()) return
        viewModelScope.launch(NetPriority.Background) {
            val gate = Semaphore(ALT_PREFETCH_CONCURRENCY)
            for (a in targets) {
                launch { gate.withPermit { prefetchOne(a) } }
            }
        }
    }

    private suspend fun prefetchOne(a: AltItem) {
        val src = CmsSources.byKey(a.sourceKey) ?: return
        val key = UiDeps.detailCacheKey(a.sourceKey, a.vodId)
        val cached = deps.detailCache.get(key)
        val item =
            cached ?: runCatching {
                kotlinx.coroutines.withTimeout(ALT_PREFETCH_TIMEOUT_MS) {
                    kotlinx.coroutines.withContext(ioDispatcher) { repo.fetchDetail(src, a.vodId, "") }
                }
            }.getOrNull() ?: run {
                PlaybackProbe.note("alt-prefetch-miss", "src=${a.sourceKey} reason=fetch")
                return
            }
        if (cached == null) deps.detailCache.put(key, item)
        val eps = maxEpisodesOf(item)
        if (eps <= 0) {
            PlaybackProbe.note("alt-prefetch-miss", "src=${a.sourceKey} reason=no-episodes")
            return
        }
        // 页面已经换到别的片/别的源：只落缓存，不写这个页面的状态
        if (state.item?.vod_name != a.vodName && curName != a.vodName) return
        state =
            state.copy(
                altSources =
                    state.altSources.map {
                        if (it.sourceKey == a.sourceKey && it.vodId == a.vodId) it.copy(epCount = eps) else it
                    },
            )
        PlaybackProbe.note("alt-prefetch", "src=${a.sourceKey} eps=$eps cached=${cached != null}")
        maybeAutoPickBestSource()
    }

    /** 详情里「正片最多的一条线路」有多少集；0 = 没有剧集 */
    private fun maxEpisodesOf(item: VideoItem): Int =
        parsePlayLines(item.vod_play_from ?: "", item.vod_play_url ?: "")
            .maxOfOrNull { it.episodes.size } ?: 0

    /** 当前页面所挂源的集数（取最多的一条线路） */
    private fun currentEpCount(): Int = state.lines.maxOfOrNull { it.episodes.size } ?: 0

    /**
     * 自动选中「最完整且首集可播」的源（FR-635）。
     *
     * 每来一个候选源集数就判一次：判定本身在 [rankedSwitchTargets]（纯函数、
     * 有单测），这里只负责把候选网络验证一遍再换。
     *
     * 【为什么不直接换第一名】候选集数多不等于能播：分享页/失效线路照样
     * 解析不出 m3u8。按优先级试前 [ALT_AUTO_PICK_TRIES] 名，谁的首集真能
     * 解析就换谁；失败过的源记进 [autoPickTried]，下一批候选不再重复试。
     */
    private suspend fun maybeAutoPickBestSource() {
        if (sourcePickedByUser || linePickedByUser) return
        if (autoPickedBestSource && pickPhase == PickPhase.Final) return
        // 【交接窗口内不换源】发现页打进详情的那条流还在被接管，此时换源等于
        // 把交接目标换掉——用户看到的是黑屏 + 重新缓冲。更好的源等窗口结束再换。
        if (handoffPending) return

        if (pickPhase == PickPhase.None) {
            pickFirstSource()
            return
        }
        // 早选只在「最终列表」到达时复审一次：快照缺慢源，不能拿它证明早选错了。
        if (!altListFinal) return
        maybeUpgradePick()
    }

    private fun candidateFacts(): List<SourceFacts> = state.altSources.map { SourceFacts(it.sourceKey, it.epCount) }

    /**
     * 第一次自动选源。
     *
     * 首批候选就能先选：等全源跑完（14~22s）再换，用户已经看了一半残集。
     * 代价是可能选到次优，由 [maybeUpgradePick] 在最终列表上补一次升级。
     * 集数未知（-1）的候选不参与——[rankedSwitchTargets] 已把 <=0 过滤掉。
     */
    private suspend fun pickFirstSource() {
        if (pickRunning) return
        pickRunning = true
        try {
            pickFirstSourceLocked()
        } finally {
            pickRunning = false
        }
    }

    private suspend fun pickFirstSourceLocked() {
        // 进入时记代际：firstEpPlayable 会挂起几秒，期间别的回调可能已经换过源，
        // 那时 curSource 已经变了，再用旧 targets 继续试就会连跳（蓝光4k → 暴风 → 量子）。
        val seq = pickSeq
        val hasGap = currentSourceHasPlayGap()
        // 声明的 playGap 不一定对本片成立：真机出现过 蓝光4k → 暴风 → 瓜皮 →
        // 量子 连跳三页，每一跳都用「源有缺口」否掉上一跳刚校验过能播的源。
        // 先花一次解析确认当前源自己的首集能不能播；能播就不换。
        if (hasGap && currentSourceActuallyPlayable()) return
        val known =
            rankedSwitchTargets(
                currentKey = curSource,
                currentEpCount = currentEpCount(),
                currentHasGap = hasGap,
                candidates = candidateFacts(),
            ).filterNot { it in autoPickTried }
        // playGap 源对本片必然播不了：已探测到集数的候选先试，全都不行时
        // 再按源速顺序试「集数未知」的候选，否则候选详情集体超时会锁死在
        // 不能播的源上（真机 `alt-prefetch` 一条都没有的场景）。
        val targets =
            if (hasGap) {
                known +
                    unprobedGapFallback(curSource, candidateFacts())
                        .filterNot { it in autoPickTried }
            } else {
                known
            }
        if (targets.isEmpty()) return
        for (k in targets.take(ALT_AUTO_PICK_TRIES)) {
            autoPickTried += k
            if (seq != pickSeq || sourcePickedByUser || linePickedByUser) return
            val a = state.altSources.firstOrNull { it.sourceKey == k } ?: continue
            if (!firstEpPlayable(a)) continue
            if (seq != pickSeq) return
            pickPhase = if (altListFinal) PickPhase.Final else PickPhase.Early
            autoPickedKey = k
            autoPickedEps = a.epCount
            autoPickedBestSource = true
            PlaybackProbe.note(
                "detail-auto-pick",
                "from=$curSource to=$k eps=${a.epCount} phase=$pickPhase",
            )
            switchToSource(a, automatic = true)
            return
        }
        // 一条都没换成功时留探针，避免下次只能靠猜（源名与试过的数量够定位）
        if (altListFinal && hasGap) {
            PlaybackProbe.note(
                "detail-auto-pick",
                "from=$curSource to=none gap=true tried=${autoPickTried.size}",
            )
        }
    }

    /**
     * 当前源首集是否真能解析出地址（对 playGap 源的「声明 vs 实际」复核）。
     *
     * 每页只算一次：一次详情页生命周期内结论不会变，重复解析只会让自动选源
     * 多花几秒。
     */
    private suspend fun currentSourceActuallyPlayable(): Boolean {
        gapProbePlayable?.let { return it }
        val name = CmsSources.byKey(curSource)?.name ?: curSource
        val playable = firstEpPlayable(
            AltItem(
                sourceKey = curSource,
                sourceName = name,
                vodId = curVodId,
                vodName = curName,
                epCount = currentEpCount(),
            ),
        )
        gapProbePlayable = playable
        PlaybackProbe.note("detail-gap-probe", "src=$curSource playable=$playable")
        return playable
    }

    /**
     * 早选之后的唯一一次升级（FR-635）。
     *
     * 只认最终列表：早选时慢源还没回来，拿快照升级会在两个「差不多全」的源
     * 之间来回跳。判定见 [shouldUpgradeAutoPick]。
     */
    private suspend fun maybeUpgradePick() {
        if (autoPickUpgrades >= 1) return
        if (pickRunning) return
        pickRunning = true
        try {
            upgradePickLocked()
        } finally {
            pickRunning = false
        }
    }

    private suspend fun upgradePickLocked() {
        val seq = pickSeq
        // 已起播就不再换台：用户正在看的东西不能被自动切走
        val played = inlineEngine != null
        val fromEps = maxOf(autoPickedEps, currentEpCount())
        val targets =
            state.altSources
                .asSequence()
                .filter {
                    it.sourceKey != curSource && it.sourceKey != autoPickedKey &&
                        it.epCount > 0 && it.sourceKey !in autoPickTried
                }.filter { shouldUpgradeAutoPick(fromEps, it.epCount, played, sourcePickedByUser, autoPickUpgrades) }
                .sortedByDescending { it.epCount }
                .take(ALT_AUTO_PICK_TRIES)
                .toList()
        for (a in targets) {
            autoPickTried += a.sourceKey
            if (seq != pickSeq || sourcePickedByUser || linePickedByUser) return
            if (!firstEpPlayable(a)) continue
            if (seq != pickSeq) return
            pickPhase = PickPhase.Final
            autoPickUpgrades++
            autoPickedKey = a.sourceKey
            autoPickedEps = a.epCount
            autoPickedBestSource = true
            PlaybackProbe.note(
                "detail-auto-upgrade",
                "from=$curSource to=${a.sourceKey} eps=$fromEps->${a.epCount}",
            )
            switchToSource(a, automatic = true)
            return
        }
    }

    /** 该候选源首集能否解析出可播地址（换源前的一次真实校验） */
    private suspend fun firstEpPlayable(a: AltItem): Boolean {
        val s = CmsSources.byKey(a.sourceKey) ?: return false
        return runCatching {
            val u = kotlinx.coroutines.withContext(ioDispatcher) { repo.fetchAltPlayUrl(s, a.vodId, 0) }
            u.isNotEmpty() &&
                com.dengying.player.data.net.HlsUtil
                    .resolvePlayUrlOrFail(u)
                    .resolved
        }.getOrDefault(false)
    }

    /**
     * FR-417 / FR-635：换源——跳到目标源的同名影片详情。
     *
     * 【不再整页重建 state】旧实现 `state = UiState(loading = true, ...)` 会把
     * 影片信息、候选源列表一起清空，界面立刻退回骨架屏，用户看到的就是
     * 「点了个源，然后详情页又加载一遍」。现在只清与播放相关的那部分：
     * 标题/海报/简介留着（[UiState.item]），选集区等新源详情回来再替换，
     * 期间 [UiState.switchingTo] 让界面明说"正在切换"。
     *
     * 目标源详情若已在 [UiDeps.detailCache]（候选预拉过），[loadDetail] 会
     * 同步命中缓存，用户感知就是点一下直接换好。
     */
    fun switchToSource(
        target: AltItem,
        automatic: Boolean = false,
    ) {
        if (!automatic) {
            // 用户手动换源：之后一律不再自动选源/升级，用户的选择优先
            sourcePickedByUser = true
            autoPickedBestSource = true
            linePickedByUser = false
        }
        // 旧源上正在跑的选源循环作废，否则它醒过来会接着旧 targets 再跳一次
        pickSeq++
        pendingPlaySeq++
        // 旧源的预解析结果与在途句柄作废
        preResolveSlot.invalidate()
        // 候选列表按片名跨源共享：换源不重搜（见 loadDetail(refetchAlts)），
        // 所以 [altListFinal] 保持有效，chip 不会在换源后短暂消失。
        curSource = target.sourceKey
        curVodId = target.vodId
        curName = target.vodName
        curVodUri = ""
        resumeEp = -1
        // 同名片才保留旧信息：不同片（跨源同名搜到别的条目）宁可显示骨架，也不能让人看着上一部的海报
        val keepItem = state.item?.takeIf { it.vod_name == target.vodName }
        state =
            state.copy(
                sourceKey = target.sourceKey,
                item = keepItem,
                lines = emptyList(),
                lineIdx = 0,
                loading = keepItem == null,
                errMsg = "",
                epNotice = "",
                resumeNotice = "",
                switchingTo = CmsSources.byKey(target.sourceKey)?.name ?: target.sourceKey,
            )
        loadDetail(refetchAlts = false)
    }

    /**
     * 收藏翻转（FR-507）。
     *
     * 写成功才翻转界面：`toggleFavorite` 返回「是否已落盘」，不是新收藏态。
     */
    fun onToggleFav() {
        val it = state.item
        val fav =
            FavoriteItem(
                vod_id = curVodId,
                vod_name = it?.vod_name ?: curName,
                vod_pic = it?.vod_pic ?: curPic,
                source = curSource,
                vod_uri = curVodUri,
                addTime = Clock.nowMs(),
            )
        val wasFav = state.faved
        viewModelScope.launch {
            if (store.toggleFavorite(fav)) {
                state = state.copy(faved = !wasFav)
                // FR-509：收藏超容量会淘汰最旧的——淘汰发生了就必须让用户知道
                val dropNotice = store.takeFavoriteDropNotice()
                if (dropNotice.isNotEmpty()) state = state.copy(resumeNotice = dropNotice)
            } else {
                state = state.copy(resumeNotice = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    fun selectLine(idx: Int) {
        // FR-316：手动选线优先，之后详情刷新不得覆盖
        linePickedByUser = true
        pendingPlaySeq++
        preResolveSlot.invalidate()
        state = state.copy(lineIdx = idx)
        // FR-309：不同线路的剧集数可能不同，切线路后重算状态
        refreshEpState()
        if (!currentSourceHasPlayGap()) startPreResolve()
    }

    fun toggleOrder() {
        state = state.copy(descOrder = !state.descOrder)
    }

    private fun refreshEpState() {
        val st = SearchNotice.decideEpisodeState(state.lines.size, currentEps().size)
        state = state.copy(epNotice = st.notice, epShowGrid = st.showGrid)
    }

    fun currentEps(): List<Episode> {
        if (state.lines.isEmpty()) return emptyList()
        val idx = minOf(state.lineIdx, state.lines.size - 1)
        return state.lines[idx].episodes
    }

    /** 显示顺序的剧集列表（正序=原始顺序；倒序=反转显示） */
    fun displayEps(): List<Episode> {
        val eps = currentEps()
        return if (!state.descOrder) eps else eps.reversed()
    }

    /** 显示序号 → 真实序号（倒序时反转回来，保证播放器换集/续播定位一致） */
    fun epRealIndex(displayIdx: Int): Int {
        val n = currentEps().size
        return if (state.descOrder) n - 1 - displayIdx else displayIdx
    }

    /** 是否为「上次看到的一集」（历史进入时高亮） */
    fun isResumeEp(idx: Int): Boolean {
        val h = state.lastHistory
        return if (h != null) idx == h.episodeIndex else idx == resumeEp
    }

    /**
     * 内嵌播放态（FR-705）。
     *
     * 与"点剧集跳播放页"并存：点剧集**就地播放**（内嵌），
     * 内嵌态点全屏键才进全屏播放页并带上当前进度。
     *
     * 【D6 单会话架构】内嵌位与全屏页共用同一个全局引擎
     * （`PlaybackEngineHolder` 唯一实例），本页只是它的视图宿主。
     * 初版注释写的"用独立的引擎实例"是 D6 改造前的旧设计，已按现状改正。
     */
    data class InlineState(
        val active: Boolean = false,
        val title: String = "",
        val isPlaying: Boolean = false,
        val curTime: Long = 0,
        val totalTime: Long = 0,
        val buffering: Boolean = false,
        val errMsg: String = "",
        /** 进行中的状态文案（"正在换源…"等）。**必须有**：换源耗时数秒，静默等于没反应 */
        val status: String = "",
        /** 页面正在退出：只留黑底，不画占位图形（修"返回后残留"） */
        val hidden: Boolean = false,
        val episodeName: String = "",
        /**
         * 当前集下标（DVP §3）。渲染面 key 要用它：换集时集名可能相同（"第01集"/
         * "01"）或为空（试看线），只按集名做 key 会让渲染面不重建，引擎换了但
         * Surface 还挂在旧视图上——表现为换集黑屏。
         */
        val episodeIndex: Int = 0,
        val live: Boolean = false,
        val resolving: Boolean = false,
        val zoomMode: com.dengying.player.ui.platform.VideoZoomMode = com.dengying.player.ui.platform.VideoZoomMode.FIT,
    )

    /**
     * 后台预解析首集地址（FR-705）。
     *
     * 只做**首集**：它是最可能被点击的那个。全集预解析会打爆网络，收益也不成比例。
     * 解析失败也不报错——用户点的时候会走正常链路并看到明确提示。
     */
    private fun startPreResolve() {
        val eps = currentEps()
        if (eps.isEmpty()) return
        preResolveSlot.start(
            scope = viewModelScope,
            source = curSource,
            vodId = curVodId,
            episodeIdx = 0,
            cacheEligible = !linePickedByUser,
            onDone = { ok, elapsed, cacheHit ->
                PlaybackProbe.note(
                    "pre-resolve",
                    "ok=$ok elapsed=$elapsed cache=${if (cacheHit) "hit" else "miss"}",
                )
            },
            onFailed = { e ->
                PlaybackProbe.note("pre-resolve-failed", e::class.simpleName ?: "Exception")
            },
        ) {
            resolveForInline(eps[0].url, quiet = true)
        }
    }

    /** 交接窗口里「只显示」的那台预览引擎；守卫重复写 [inlineState]（见 attachInlineSurface） */
    private var previewDisplayEngine: com.dengying.player.player.PlayerEngine? = null

    /**
     * 内嵌位是否已经绑过一次渲染面（[attachInlineSurface] 走过）。
     *
     * 【为什么需要】会话状态收集器在 `init` 里就订阅了，**构造期**会立刻收到一次
     * 当前状态；此时 `inlineListener` 还是 null（声明在 init 之后），跟着会话换引擎
     * 就会 `addListener(null)` → 启动即崩（真机 `NullPointerException:
     * method Media3Engine.addListener, parameter listener`，docs/04 §16.99）。
     * 组合期的 `attachInlineSurface` 才是真正绑定入口，只有它跑过之后才允许跟换。
     */
    private var inlineSurfaceAttached = false

    /**
     * 内嵌位当前是否已经接上可显示的播放器。
     *
     * 非交接的普通详情入口在选集前不显示任何引擎（避免旧片最后一帧）；此时
     * `inlineEngine` 为 null，`active` 必须保持 false，让 `InlinePlayer` 画空态。
     * 会话 collect 会先于 `attachInlineSurface` 运行，不能只看会话存在就置激活态。
     */
    private var displayEngineActive: Boolean = false

    /**
     * 会话属于本片时，内嵌位是否可以直接挂播放器渲染面。
     *
     * 发现页交接进来时会话已持有同一台预览引擎，画面必须连续；普通详情入口
     * 若在选集前就挂上全局引擎，渲染面会保留上一次播放的最后一帧，直到新片
     * 首帧到达（用户看到的就是“新详情占位显示旧视频”）。普通入口只允许
     * [playInline] 明确建立本片会话后再显示播放器。
     */
    private val canShowSessionEngine: Boolean
        get() =
            adoptedFromDiscovery ||
                com.dengying.player.playback.PlaybackSession.currentState().let { state ->
                    state.hasSession && state.vodId == curVodId && state.source == curSource
                }

    /**
     * 【视图宿主绑定】把会话的引擎接到本页内嵌位（FR-711）。
     *
     * 单会话架构下引擎归 `PlaybackSession` 所有，本页**只借用**它来显示。
     * 初版重构时漏了这一步——会话在播、内嵌位却是空态
     * （用户反馈"占位符没内容啊"的直接原因）。
     *
     * 由 UI 在组合期间调用（见 `DisposableEffect`）；会话空闲时是 no-op。
     */
    fun attachInlineSurface() {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        val sessionEngine =
            com.dengying.player.playback.PlaybackSession
                .engineOrNull()
                ?.takeIf { canShowSessionEngine }
        // 【交接窗口先显示发现页那台引擎】用户要的效果是「视频平移进内嵌位」：
        // 会话此刻还没建立（playInline 要等选集/点击流程），若这里直接早退，
        // 内嵌位会先画一帧「选择下方剧集开始播放」的空态占位，再被视频顶掉
        // —— 真机/模拟器上就是「先进详情短暂空白、然后才播」。
        // 预览引擎是**同一条视频的同一台播放器**，把它先交给内嵌位渲染，
        // 画面从第一帧起就是发现页那一帧（会话随后接管同一对象，不会重建）。
        val display = sessionEngine ?: if (handoffPending) engineHost.previewEngineIfAny() else null
        if (!s.hasSession && display == null) return
        if (display != null && !s.hasSession) {
            // 只显示、不管播放：进度/总时长/播放态直接读引擎，避免 InlinePlayer
            // 因为 `totalTime <= 0` 又叠一层缓冲转圈。
            // 只在「第一次挂上这台引擎」时写一次：attachInlineSurface 由组合期
            // 调用，每次重组都会进来，无守卫会不停写 inlineState → 重组 → 再写。
            if (display !== previewDisplayEngine) {
                previewDisplayEngine = display
                displayEngineActive = true
                inlineState =
                    inlineState.copy(
                        active = true,
                        isPlaying = display.isPlaying,
                        curTime = display.currentPosition,
                        totalTime = display.duration.takeIf { it > 0 } ?: inlineState.totalTime,
                        buffering = false,
                        hidden = false,
                    )
                PlaybackProbe.note(
                    "inline-attach-preview",
                    "eng=${display.hashCode()} playing=${display.isPlaying}",
                )
            }
        } else {
            previewDisplayEngine = null
            displayEngineActive = false
        }
        // 会话已经建起来 = 发现页那条流已被接管（或走了正常解析），交接窗口结束：
        // 壳层恢复正常「表面归零就暂停」，本页解除自动换源封锁。
        if (handoffPending && s.hasSession) {
            handoffPending = false
            PlaybackProbe.note("detail-handoff-settled", "status=${s.status}")
            viewModelScope.launch { maybeAutoPickBestSource() }
        }
        // 会话可能接管了发现页的预览引擎（平滑交接），此时必须显示会话的引擎，
        // 而不是宿主主实例——否则画面全黑（时间轴照走）。
        // 非发现页入口且当前会话不是本片时，绝不把宿主主引擎借给本页：
        // 那台引擎可能还留着上一部片的最后一帧。空态/缓冲态由 InlinePlayer 绘制。
        val e = display ?: sessionEngine ?: return
        // 走到这里 = 组合期绑定入口已经执行过，之后允许会话换引擎时跟着换（见字段说明）
        inlineSurfaceAttached = true
        if (inlineEngine !== e) bindInlineEngine(e)
        if (!surfaceRegistered) {
            surfaceRegistered = true
            engineHost.surfaceActive()
        }
        // 【顺序是硬的】先登记本页表面，再解除交接窗口。反过来的话，发现页表面
        // 归零的那一刻（切页瞬间）壳层看到「无表面 + 交接已结束」就把预览引擎
        // 暂停掉——再进详情时先停一下、等会话重新 play 才动（用户看到的
        // 「暂停一会、图标还是播放」正是这个窗口）。会话还没建立时更不允许解除：
        // 那时没有任何一方会把它重新拉起来。
        if (s.hasSession) engineHost.setHandoffInProgress(false)
        PlaybackProbe.note("inline-surface-bind", "status=${s.status}")
    }

    /**
     * 详情页是否已登记为"活跃播放表面"。
     *
     * 【为什么用独立标志而不是"engine 是否非空"】真机踩坑：旧路由式全屏
     * （FR-711 改造前）会把 `inlineEngine` 置 null，之后 `releaseInline()`
     * 里 `if (e != null)` 判断失败 → 计数没减 → 泄漏 → 引擎永不暂停
     * （"返回首页还有声音"）。改造后本页不再置空引擎，但注销仍须无条件减
     * ——与字段是否被清无关。
     *
     * 用独立标志记录"我登记过"，注销时无条件减——与字段是否被清无关。
     */
    private var surfaceRegistered = false

    /** 用户手动选过线路：网络刷新不得把选择覆盖回默认线路（FR-316） */
    private var linePickedByUser = false

    /**
     * 已经自动换过一次源：同一详情页内不再重复跳。
     *
     * 换源后候选列表会按新源重算（[loadAltSources] 会用新 curSource 再搜一轮），
     * 不设这个闸门就会在两个「集数相同」的源之间来回跳。
     */
    private var autoPickedBestSource = false

    /** 首集校验失败过的候选源（源 key）：下一批候选不再花一次请求重试 */
    private val autoPickTried = HashSet<String>()

    /** 自动选源的阶段：早选（首批候选）/ 最终（全源跑完）。 */
    private enum class PickPhase { None, Early, Final }

    private var pickPhase = PickPhase.None

    /** 早选落定的源与当时集数；升级判定以它为基准，不读换源后被清空的 [UiState.lines]。 */
    private var autoPickedKey = ""
    private var autoPickedEps = 0

    /** 自动升级次数，上限 1（见 [shouldUpgradeAutoPick]）。 */
    private var autoPickUpgrades = 0
    /** playGap 源「声明 vs 首集实际可播」的复核结果；null = 还没算 */
    private var gapProbePlayable: Boolean? = null

    /** 用户手动换过源：之后所有自动选源/升级直接 return。 */
    private var sourcePickedByUser = false

    /** 候选搜索代际：重新搜索时递增，旧回调据此丢弃。 */
    private var altSeq = 0

    /** 自动选源代际：每次换源递增，挂起中的选源循环据此放弃，避免连跳多源。 */
    private var pickSeq = 0

    /** 同一时刻只允许一个自动选源循环（多个回调会并发触发）。 */
    private var pickRunning = false

    /** 内嵌播放的当前集真实序号（切全屏时带过去） */
    private var inlineEpisodeIndex = 0

    private var inlineSaveTick = 0

    /** 内嵌播放上次成功落盘的位置；`-1` = 当前集还没写过 */
    private var inlineLastSavedPositionMs = -1L

    /**
     * 进度上报循环的 Job。
     *
     * 用单例保证"只有一个循环在跑"——见 `onPlaying` 里的说明：
     * 初版每次 `onPlaying` 都启一个新循环，在状态抖动时无限累积。
     */
    private var progressJob: kotlinx.coroutines.Job? = null

    /** VM 已销毁：销毁后不得再往单例引擎上挂监听器（B-7 回归形态） */
    private var cleared = false

    /**
     * 本媒体会话是否已恢复过续播位置。
     *
     * ## 【关键守卫】真机"快速暂停又恢复、一直往复"的根因
     *
     * `onReady` 在播放器**每次**到达 READY 时都会触发。初版在这里
     * 无条件调 `restoreInlinePosition()` → `seekTo(历史位置)`：
     *
     * ```
     * READY → onReady → seekTo → BUFFERING → READY → onReady → seekTo → …
     * ```
     *
     * 探针记录到 150 对 `BUFFERING ↔ READY` 交替，且这部片有历史记录
     * （位置 > 3 秒），所以每次 READY 都往回 seek——用户看到的就是
     * "画面反复跳回、快速暂停又恢复"。
     *
     * **恢复续播必须每次媒体会话只做一次**。新会话（点剧集/换集）时复位。
     */
    private var inlinePositionRestored = false

    /**
     * 点剧集：**就地播放**（FR-705）。
     *
     * 与 [playEpisode] 的分工：
     *  - 本方法：在详情页内嵌位播放，不跳页
     *  - [playEpisode]：跳全屏播放页（内嵌态点全屏键时走它）
     */

    /**
     * 点剧集：**发起会话**（FR-705 + D6 单会话架构）。
     *
     * 【FR-710 可点性】调用前提是 `displayEps` 非空（UI 层已保证）——
     * 即主线路给出了剧集地址就**可点**，不等资源站搜索；
     * 解析/换源由会话负责并显示状态。
     *
     * 【不再自己解析/建引擎】初版在本方法里跑解析链、建引擎、setMedia——
     * 与全屏页各一套，产生了交接类全部问题。现在只调 [PlaybackSession.play]，
     * 解析/换源/引擎操作都在会话内。
     */
    fun playInline(
        realIdx: Int,
        restart: Boolean = false,
    ) {
        // 【先落探针再判早退】真机反馈"点击剧集没反应"——必须先能区分
        // "点击没到达"与"到达了但被早退条件挡住"，否则无法定位。
        PlaybackProbe.note(
            "inline-click-enter",
            "idx=$realIdx item=${state.item != null} eps=${currentEps().size} " +
                "loading=${state.loading} err=${state.errMsg.take(40)}",
        )

        val it =
            state.item ?: run {
                PlaybackProbe.note("inline-early-return", "reason=item-null")
                return
            }
        val eps = currentEps()
        if (realIdx < 0 || realIdx >= eps.size) {
            PlaybackProbe.note("inline-early-return", "reason=idx-out-of-range size=${eps.size}")
            return
        }
        val ep = eps[realIdx]
        // 【发现页平滑交接】同一片从发现页点进来时，路由带了预览引擎的
        // 当前位置。用该位置向会话申请续播，不重新从 0 起播；会话的同媒体
        // 幂等路径（sameMedia）不会重建 MediaSource，画面无重新加载空档。
        // 只在首次自动播放消费一次，之后手动换集仍按 0/历史恢复。
        // 【只第 1 集消费交接位置】发现页看到的就是第 1 集，那一刻的进度套到别的
        // 集上会跳到不相干的时刻；所以只认 `realIdx == 0`，且只消费一次。
        val handoffMs =
            if (realIdx == 0 && handoffStartAtMs >= 0L && !handoffUsed) {
                handoffUsed = true
                handoffStartAtMs
            } else {
                -1L
            }
        val localUrl =
            DownloadCenter
                .itemFor(curSource, curVodId, realIdx)
                ?.takeIf { it.canPlay }
                ?.let { DownloadCenter.localPlayUrl(it) }
                .orEmpty()
        val isLocal = localUrl.isNotEmpty()
        if (isLocal) {
            PlaybackProbe.note("inline-local-file", "idx=$realIdx len=${localUrl.length}")
        }

        val myPlaySeq = ++pendingPlaySeq
        fun startPlaybackSession(
            preUrl: String?,
            preHdrs: String,
        ) {
            // 会话重置续播恢复标志（新集新会话语义）
            inlinePositionRestored = false
            // 【交接集不恢复历史进度】画面已经在播发现页那一刻的位置了；再让
            // [restoreInlinePosition] 按历史/第 0 秒恢复一次，用户会看到画面被拽回去。
            // 交接集直接沿用引擎里的位置，等于把"恢复"这一步也算做完了。
            if (handoffMs >= 0L || restart) inlinePositionRestored = true
            // 【历史条目按集记账】这里曾漏赋值，导致内嵌播放无论点哪集都写 episodeIndex=0；
            // 续播/alt 拉流也同用一个序号，必须与本次点击的集一致。
            inlineEpisodeIndex = realIdx
            inlineSaveTick = 0
            inlineLastSavedPositionMs = -1L

            com.dengying.player.playback.PlaybackSession.play(
                repo = repo,
                rawUrl = if (isLocal) localUrl else ep.url,
                // 新全屏顶栏自己拼「片名 + 集名」，这里只留片名，否则真机出现
                // 「恶魔纹章 第01集 第01集」双份集名。旧播放页/投屏仍用 vodName。
                title = it.vod_name,
                vodName = it.vod_name,
                vodId = curVodId,
                source = curSource,
                vodUri = curVodUri,
                episodeIndex = realIdx,
                episodeName = ep.name,
                preResolved = preUrl,
                preHeaders = preHdrs,
                localFile = isLocal,
                startAtMs = handoffMs.coerceAtLeast(0L),
            )
        }

        if (!isLocal) {
            val ready =
                preResolveSlot.readyFor(realIdx)
                    ?: preResolveSlot.cachedFor(curSource, curVodId, realIdx, cacheEligible = !linePickedByUser)
            if (ready != null) {
                startPlaybackSession(ready.first, ready.second)
                return
            }
            val inflight = preResolveSlot.activeInFlightFor(realIdx)
            if (inflight != null) {
                PlaybackProbe.note("inline-await-preresolve", "idx=$realIdx")
                com.dengying.player.playback.PlaybackSession.cancelForSwitch()
                inlineState =
                    inlineState.copy(
                        active = true,
                        resolving = true,
                        isPlaying = false,
                        curTime = 0L,
                        totalTime = 0L,
                        buffering = false,
                        title = it.vod_name,
                        episodeName = ep.name,
                        episodeIndex = realIdx,
                        status = "正在解析播放地址…",
                        errMsg = "",
                    )
                viewModelScope.launch {
                    val resolved = runCatching { inflight.await() }.getOrNull()
                    if (myPlaySeq != pendingPlaySeq || cleared) return@launch
                    startPlaybackSession(resolved?.first, resolved?.second ?: "")
                }
                return
            }
        }

        startPlaybackSession(null, "")
    }

    /**
     * 长按剧集：解析当前集地址并交给离线下载中心。
     *
     * 这里**不复用** [resolveForInline] 的跨源兜底：内嵌播放允许临时换到别的源，
     * 但下载记录必须与本页的 source/vodId/集号严格一致，否则「我的下载」里
     * 会出现来源错配的条目，后续也无法按详情页状态回显。
     */
    fun downloadEpisode(realIdx: Int) {
        val item = state.item ?: return
        val eps = currentEps()
        if (realIdx !in eps.indices) return
        if (!DownloadCenter.isAvailable()) {
            state = state.copy(downloadMsg = "当前平台暂不支持离线下载")
            return
        }
        val existing = DownloadCenter.itemFor(curSource, curVodId, realIdx)
        if (existing?.status == DownloadCenter.Status.DONE) {
            state = state.copy(downloadMsg = "该集已下载，可在「我的下载」离线播放")
            return
        }
        if (existing != null &&
            (
                existing.status == DownloadCenter.Status.QUEUED ||
                    existing.status == DownloadCenter.Status.RUNNING
            )
        ) {
            state = state.copy(downloadMsg = "该集正在下载")
            return
        }
        if (existing?.status == DownloadCenter.Status.FAILED) {
            val retried = DownloadCenter.retry(existing.id)
            state = state.copy(
                downloadMsg = if (retried) "已重新加入下载，可在「我的下载」查看" else "重试失败，请稍后再试",
            )
            return
        }

        val ep = eps[realIdx]
        val vodName = item.vod_name
        val vodPic = item.vod_pic
        PlaybackProbe.note(
            "download-resolve",
            "src=$curSource idx=$realIdx urlLen=${ep.url.length} " +
                "hasScheme=${ep.url.contains("://")}",
        )
        state = state.copy(downloadMsg = "正在解析下载地址…")
        viewModelScope.launch {
            val resolved = runCatching { resolveDownloadUrl(ep.url) }.getOrNull()
            PlaybackProbe.note("download-resolve-out", "ok=${resolved != null}")
            if (resolved == null) {
                state = state.copy(downloadMsg = "地址解析失败，换源或稍后再试")
                return@launch
            }
            val ok =
                DownloadCenter.enqueue(
                    DownloadCenter.Request(
                        vodId = curVodId,
                        source = curSource,
                        vodName = vodName,
                        vodPic = vodPic,
                        episodeIndex = realIdx,
                        episodeName = ep.name,
                        url = resolved.first,
                        headers = parseHeaders(resolved.second),
                        rawEpisodeUrl = ep.url,
                    ),
                )
            state =
                state.copy(
                    downloadMsg = if (ok) "已加入下载，可在「我的下载」查看" else "加入下载失败，请重试",
                )
            refreshDownloadsNow()
        }
    }

    private suspend fun resolveDownloadUrl(raw: String): Pair<String, String>? {
        val src = CmsSources.byKey(curSource) ?: return null
        PlaybackProbe.note(
            "download-resolve-step",
            "token=${capsOf(src).token} rawLen=${raw.length} hasScheme=${raw.contains("://")}",
        )
        var url = raw
        var headers = ""
        if (capsOf(src).token) {
            val r = repo.resolveSourcePlay(src, curVodId, raw, "")
            if (r.url.isNotEmpty()) {
                url = r.url
                headers = r.headers
            }
        }
        if (headers.isEmpty()) {
            val outcome =
                com.dengying.player.data.net.HlsUtil
                    .resolvePlayUrlOrFail(url)
            PlaybackProbe.note(
                "download-resolve-hls",
                "resolved=${outcome.resolved} outLen=${outcome.url.length}",
            )
            if (!outcome.resolved) return null
            url = outcome.url
        }
        return url to headers
    }

    private fun parseHeaders(json: String): Map<String, String> {
        if (json.isBlank()) return emptyMap()
        val o = JsonX.parseObject(json) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (k in JsonX.keys(o)) {
            val v = JsonX.str(o, k, "")
            if (v.isNotEmpty()) out[k] = v
        }
        return out
    }

    private fun refreshDownloadsNow() {
        val mine =
            DownloadCenter
                .snapshot()
                .asSequence()
                .filter { it.source == curSource && it.vodId == curVodId }
                .associateBy { it.episodeIndex }
        if (state.downloads != mine) state = state.copy(downloads = mine)
    }

    /**
     * 内嵌位是否存在 offset 方向的相邻集（offset=-1 上一集 / +1 下一集）。
     *
     * 会话的 [PlaybackSession.State.episodeIndex] 是 `currentEps()` 的真实下标，
     * 与全屏页 `hasEp()` 同一口径；没有会话时一律不可切。
     */
    fun inlineHasEp(offset: Int): Boolean {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (!s.hasSession) return false
        val idx = s.episodeIndex + offset
        return idx in currentEps().indices
    }

    /**
     * 内嵌态切上/下一集（用户反馈"没有上下集按钮功能"的修法）。
     *
     * 与点网格走同一个 [playInline] 入口：解析/换集全在会话内，内嵌位只是
     * 视图宿主。越界不动作（按钮已置灰，这里再守一道，防无障碍/手势通道越界）。
     */
    fun inlineSwitchEpisode(offset: Int) {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (!s.hasSession) return
        val target = s.episodeIndex + offset
        if (target !in currentEps().indices) return
        PlaybackProbe.note("inline-switch-ep", "from=${s.episodeIndex} offset=$offset to=$target")
        playInline(target)
    }

    /**
     * 内嵌播放的地址解析：分享页 → m3u8；token 型源先换链。
     *
     * @return (最终地址, 请求头 JSON)；解析失败返回 null
     */

    /**
     * @param quiet 预解析模式：**不改 UI 状态**（用户还没点，不该看到"正在换源…"）
     */
    private suspend fun resolveForInline(
        raw: String,
        quiet: Boolean = false,
    ): Pair<String, String>? {
        val src = CmsSources.byKey(curSource)
        var url = raw
        var headers = ""
        if (src != null && capsOf(src).token) {
            val r = repo.resolveSourcePlay(src, curVodId, raw, "")
            if (r.url.isNotEmpty()) {
                url = r.url
                headers = r.headers
            }
        }
        if (headers.isEmpty()) {
            val outcome =
                com.dengying.player.data.net.HlsUtil
                    .resolvePlayUrlOrFail(url)
            if (!outcome.resolved) {
                // 【内嵌播放也要有换线兜底】真机探针：`inline-resolve-done ok=false`，
                // 因为 jyzy 源的剧集地址是**分享页**，静态正则提取不到。
                // 全屏播放页有 `autoSwitchLine` 兜底所以能播；内嵌播放初版没有，
                // 于是解析失败就停住——用户看到的是"点了没反应"。
                PlaybackProbe.note("inline-resolve-failed-try-switch", "quiet=$quiet")
                if (!quiet) inlineState = inlineState.copy(status = "主线路不可用，正在换源…")
                val alt = resolveInlineByAltSource()
                if (alt != null) {
                    if (!quiet) inlineState = inlineState.copy(status = "正在连接…")
                    return alt
                }
                return null
            }
            url = outcome.url
        }
        return url to headers
    }

    /**
     * 内嵌播放的跨源兜底：**并发**找同名资源的其他源。
     *
     * ## 为什么要并发（真机反馈"点剧集没反应"的直接原因）
     *
     * 初版串行遍历候选源，每个要「搜索 → 详情 → 取集」三次请求。探针记录到
     * `[inline-alt-sources] n=5` 之后长时间无输出，最后用户等不及返回，
     * 协程被取消（`JobCancellationException`）——**从头到尾没有任何画面**。
     *
     * 5 个候选串行 × 每源约 2-3 秒 = 十几秒。这在内嵌预览场景完全不可接受。
     * 改为并发：总耗时约等于最慢的那个候选，通常 2-3 秒内出结果。
     *
     * ## 并发安全的取舍
     *
     * 用 `async` 并发、**取第一个成功的结果**即可返回；其余协程随作用域取消。
     * 不追求"探测最健康的那个"——内嵌位是快速预览，能播就行，
     * 逐个体检会让用户白等（那是全屏播放页的策略，那里用户可以接受等待）。
     */
    private suspend fun resolveInlineByAltSource(): Pair<String, String>? {
        val vodName = state.item?.vod_name ?: curName
        if (vodName.isEmpty() || curSource.isEmpty()) return null

        // 候选列表含当前源自己，内联兜底要剔掉，否则会试回同一个源
        val alts =
            repo
                .findAltSources(repo.allSources(), curSource, vodName)
                .filter { it.sourceKey != curSource }
        PlaybackProbe.note("inline-alt-sources", "n=${alts.size}")
        if (alts.isEmpty()) return null

        // 并发试所有候选，谁先成功用谁
        return kotlinx.coroutines.coroutineScope {
            val deferred =
                alts.map { alt ->
                    async(ioDispatcher) {
                        val altSrc = CmsSources.byKey(alt.sourceKey) ?: return@async null
                        val u = repo.fetchAltPlayUrl(altSrc, alt.vodId, inlineEpisodeIndex)
                        if (u.isEmpty()) return@async null
                        val outcome =
                            com.dengying.player.data.net.HlsUtil
                                .resolvePlayUrlOrFail(u)
                        if (!outcome.resolved) return@async null
                        PlaybackProbe.note(
                            "inline-alt-hit",
                            "src=${alt.sourceKey} urlLen=${outcome.url.length}",
                        )
                        outcome.url to ""
                    }
                }
            // 【谁先完成用谁】原写法是 `for (d in deferred) d.await()`——按**列表顺序**
            // 逐个等，于是第 1 个候选若最慢，第 3 个候选早就成功了也照样要等第 1 个
            // 失败才轮到它。注释写的"先完成的先返回"在代码里从未成立。
            // 用 select 等"最早完成且非空"的那个，其余立即取消。
            val pending = deferred.toMutableList()
            while (pending.isNotEmpty()) {
                val r =
                    runCatching {
                        kotlinx.coroutines.selects.select<Pair<String, String>?> {
                            pending.forEach { d -> d.onAwait { it } }
                        }
                    }.getOrNull()
                if (r != null) {
                    // 取消其余候选——它们已经没用了，留着白耗流量
                    deferred.forEach { if (it.isActive) it.cancel() }
                    return@coroutineScope r
                }
                pending.removeAll { it.isCompleted }
            }
            null
        }
    }

    /**
     * 内嵌位引擎监听器。
     *
     * **必须是字段、只创建一次**：[bindInlineEngine] 切换/注销时按同一实例调
     * [com.dengying.player.player.PlayerEngine.removeListener]。引擎是进程级单例，
     * 若每次绑定都新建匿名对象，旧监听器会永久留在引擎的列表里——离页后仍收到
     * `onPlaying/onCompleted`，触发换集或历史落盘（与 `PlayerViewModel.engineListener`
     * 同一坑，B-7）。
     *
     * 【为什么它曾经是"死代码"】本监听器原以匿名对象形式写在 `bindInlineListener(eng)`
     * 里，而该函数**没有任何调用点**：内嵌位的 `inlineState` 只由会话 collect 镜像，
     * `onReady/onPlaying/onPaused` 从未回调 → 进度循环永不启动 → `saveInlineHistory`
     * 与 `onCleared` 兜底全部在 3 秒门槛前早退 → **内嵌播放从不写观看历史**，
     * 续播位置也从不恢复（模拟器探针 `history-save` / `inline-restore-pos` 恒无输出）。
     * 现在由 [attachInlineSurface] / [resumeInlineIfPlaying] 经 [bindInlineEngine] 统一挂上。
     */
    private val inlineListener =
        object : com.dengying.player.player.PlayerListener {
            private fun isSwitching(): Boolean =
                inlineState.resolving ||
                    com.dengying.player.playback.PlaybackSession.currentState().status ==
                        com.dengying.player.playback.PlaybackSession.Status.Resolving

            override fun onReady(durationMs: Long) {
                if (isSwitching()) return
                inlineState =
                    inlineState.copy(
                        totalTime = durationMs,
                        buffering = false,
                        errMsg = "",
                    )
                viewModelScope.launch { restoreInlinePosition() }
            }

            override fun onPlaying() {
                if (isSwitching()) return
                inlineState = inlineState.copy(isPlaying = true, buffering = false)
                // 【进度循环只能启动一次】真机踩坑：`onPlaying` 在播放状态抖动时
                // （`BUFFERING ↔ READY` 振荡导致 `isPlaying` 反复变化）会被反复调用，
                // 而初版每次都 `launch { while(true) {...} }` ——
                // **每触发一次就多一个永不退出的循环**，形成正反馈：
                // 更多循环 → 更多 `currentPosition` 读取 → 更多状态更新 → 更多抖动。
                //
                // 用 `progressJob` 保证只有一个循环在跑：已存在就不重复启动。
                if (progressJob?.isActive == true) return
                progressJob =
                    viewModelScope.launch {
                        while (true) {
                            kotlinx.coroutines.delay(1000)
                            if (isSwitching()) continue
                            val e = inlineEngine ?: break
                            if (!e.isPlaying) continue
                            val pos = e.currentPosition
                            inlineState = inlineState.copy(curTime = pos)
                            // 3 秒门槛前不写；过门槛后先立刻写一次，再每 5 tick 一次
                            if (!HistoryWritePolicy.shouldWrite(pos)) continue
                            inlineSaveTick++
                            if (inlineLastSavedPositionMs < 0L || inlineSaveTick % 5 == 0) {
                                saveInlineHistory()
                            }
                        }
                    }
            }

            override fun onPaused() {
                inlineState = inlineState.copy(isPlaying = false)
                if (isSwitching()) return
                // FR-408：暂停补写一次，别等 5 秒周期
                if (HistoryWritePolicy.shouldWrite(
                        inlineState.curTime,
                        inlineLastSavedPositionMs,
                    )
                ) {
                    viewModelScope.launch { saveInlineHistory() }
                }
            }

            override fun onBuffering(active: Boolean) {
                if (isSwitching()) return
                inlineState = inlineState.copy(buffering = active)
            }

            override fun onCompleted() {
                if (isSwitching()) return
                inlineState = inlineState.copy(isPlaying = false)
                viewModelScope.launch { saveInlineHistory() }
            }

            override fun onError(
                kind: com.dengying.player.player.PlaybackErrorKind,
                code: Int,
                message: String,
            ) {
                if (isSwitching()) return
                PlaybackProbe.note("inline-error", "kind=$kind code=$code msg=${message.take(80)}")
                inlineState =
                    inlineState.copy(
                        buffering = false,
                        errMsg = "播放失败，可换线路或全屏播放",
                    )
            }

            override fun onVideoSize(
                width: Int,
                height: Int,
            ) {
                // 内嵌位固定 16:9，尺寸变化不影响布局，无需处理
            }
        }

    /**
     * 绑定 / 解绑内嵌位引擎（`eng == null` 表示解绑）。
     *
     * 【解绑必须放行】[releaseInline] 与 [onCleared] 靠它注销监听器；已销毁的 VM
     * 则不得再往单例引擎上挂（否则页面销毁后仍会被重新 addListener，B-7 回归）。
     * 解绑时顺手停掉进度循环，避免离页后仍每秒读引擎、每 5 tick 写历史。
     */
    private fun bindInlineEngine(eng: com.dengying.player.player.PlayerEngine?) {
        if (cleared && eng != null) return
        val prev = inlineEngine
        if (prev === eng) return
        if (prev != null) {
            prev.removeListener(inlineListener)
            progressJob?.cancel()
            progressJob = null
        }
        inlineEngine = eng
        displayEngineActive = eng != null && (canShowSessionEngine || handoffPending)
        if (eng != null) eng.addListener(inlineListener)
    }

    /** FR-405 同一口径：小于 3 秒视为从头。**每次媒体会话只执行一次**（守卫见字段说明） */
    private suspend fun restoreInlinePosition() {
        if (inlinePositionRestored) return
        inlinePositionRestored = true
        if (curVodId == 0L || curSource.isEmpty()) return
        // 【只认自己这一集】引擎与监听器都是进程级单例：全屏播放页在本页之上继续播时，
        // 本页同样会收到 `onReady`（会话换集/preview 升级都会重新就绪）。此时把位置
        // 拉回本页记的续播点，用户看到的就是"播放中画面突然跳回上次的位置"
        // （ResumeRestore 记录过同一现象）。会话已经指向别的集、或引擎已播到
        // 3 秒之后，都视为"不是本次内嵌起播"，不插手。
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        val cur = inlineEngine?.currentPosition ?: 0L
        val owns =
            com.dengying.player.domain.playback.InlineSessionGate.ownsEpisode(
                vodId = curVodId,
                source = curSource,
                episodeIndex = inlineEpisodeIndex,
                sessionVodId = s.vodId,
                sessionSource = s.source,
                sessionEpisodeIndex = s.episodeIndex,
            )
        if (!com.dengying.player.domain.playback.InlineSessionGate.canRestoreInline(
                hasSession = s.hasSession,
                ownsEpisode = owns,
                enginePositionMs = cur,
            )
        ) {
            PlaybackProbe.note(
                "inline-restore-skip",
                "pos=$cur vod=${s.vodId} ep=${s.episodeIndex} mine=$inlineEpisodeIndex",
            )
            return
        }
        val pos = store.getEpisodePosition(curVodId, curSource, inlineEpisodeIndex)
        val apply =
            com.dengying.player.domain.playback.ResumeRestore.apply(
                storedMs = pos,
                manualSeekOccurred = false,
            )
        PlaybackProbe.note("inline-restore-pos", "pos=$pos applied=${apply.shouldSeek} why=${apply.reason}")
        if (apply.shouldSeek) inlineEngine?.seekTo(apply.targetMs)
    }

    /** FR-507：内嵌播放同样落盘观看记录 */
    private suspend fun saveInlineHistory() {
        if (curVodId == 0L || curSource.isEmpty()) return
        // 【只写自己这一集】引擎与监听器都是进程级单例：播放页在本页之上继续播时，
        // 本页的进度循环同样被驱动（读的是同一个引擎）。会话已经切到别的 vod/集号时
        // 再写，历史条目就会变成「旧集号 + 别集进度」。会话已结束（hasSession=false）
        // 不拦——离页前的最后一次补写往往发生在 stop 之后。
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        val owns =
            com.dengying.player.domain.playback.InlineSessionGate.ownsEpisode(
                vodId = curVodId,
                source = curSource,
                episodeIndex = inlineEpisodeIndex,
                sessionVodId = s.vodId,
                sessionSource = s.source,
                sessionEpisodeIndex = s.episodeIndex,
            )
        if (!com.dengying.player.domain.playback.InlineSessionGate.canWriteHistory(
                hasSession = s.hasSession,
                ownsEpisode = owns,
            )
        ) {
            PlaybackProbe.note(
                "history-skip",
                "reason=session-other-ep vod=${s.vodId} source=${s.source} " +
                    "ep=${s.episodeIndex} mine=$inlineEpisodeIndex",
            )
            return
        }
        val pos = inlineState.curTime
        if (!HistoryWritePolicy.shouldWrite(pos, inlineLastSavedPositionMs)) return
        val eps = currentEps()
        val epName = eps.getOrNull(inlineEpisodeIndex)?.name ?: ""
        val item =
            HistoryItem(
                vod_id = curVodId,
                vod_name = state.item?.vod_name ?: curName,
                vod_pic = state.item?.vod_pic ?: curPic,
                source = curSource,
                vod_uri = curVodUri,
                episodeIndex = inlineEpisodeIndex,
                episodeName = epName,
                position = pos,
                duration = inlineState.totalTime,
                updateTime = Clock.nowMs(),
            )
        val ok = store.saveHistory(item)
        if (ok) inlineLastSavedPositionMs = pos
        PlaybackProbe.note(
            "history-save",
            "vod=$curVodId source=$curSource ep=$inlineEpisodeIndex pos=$pos result=${if (ok) "ok" else "fail"} via=inline",
        )
    }

    fun inlineEpisodeCount(): Int =
        if (live) {
            1
        } else {
            state.lines
                .getOrNull(state.lineIdx)
                ?.episodes
                ?.size ?: 0
        }

    fun setInlineZoomMode(mode: com.dengying.player.ui.platform.VideoZoomMode) {
        inlineState = inlineState.copy(zoomMode = mode)
    }

    fun toggleInlinePlay() {
        if (inlineState.live) return // 直播不可暂停（计划红线）
        val e = inlineEngine ?: return
        // 【必须走会话】会话的 playIntent 是唯一真源：直连引擎 pause() 时
        // 会话不知道用户暂停过，后台换源/试看升级收尾会再 play() 一次，
        // 真机表现就是「按了暂停，视频自己又播起来」（docs/04 §16.99）。
        val sessionEngine =
            com.dengying.player.playback.PlaybackSession
                .engineOrNull()
        if (inlineState.isPlaying) {
            com.dengying.player.playback.PlaybackSession
                .pause()
            if (sessionEngine == null) e.pause()
        } else {
            com.dengying.player.playback.PlaybackSession
                .resume()
            if (sessionEngine == null) e.play()
        }
        PlaybackProbe.note(
            "inline-toggle",
            "via=session wasPlaying=${inlineState.isPlaying} sess=${sessionEngine?.hashCode()} eng=${e.hashCode()}",
        )
    }

    fun seekInline(positionMs: Long) {
        if (inlineState.live) return // 直播不可 seek
        inlineEngine?.seekTo(positionMs)
        inlineState = inlineState.copy(curTime = positionMs)
    }

    /**
     * 内嵌态点全屏键（FR-711：**纯屏幕形态切换，零播放操作**）。
     *
     * 同一会话、同一引擎、同一个 [com.dengying.player.ui.components.InlinePlayer]
     * 实例，只是布局从 16:9 内嵌变为铺满全屏——不重新解析、不 setMedia、
     * 不 pause、不交接引擎、不跳 PLAYER 路由、不新建 PlayerViewModel。
     *
     * 【历史】初版（路由式全屏）在这里构造 `Routes.player(...)` 跳独立播放页，
     * 由此产生过一串真机问题："又触发一次缓存"、"直接不播放"、"返回不恢复"、
     * 表面计数泄漏。单会话架构下这些操作全部不存在；2026-11-15 设计进一步把
     * 「切全屏」还原为「换屏幕形态」（`docs/superpowers/specs/
     * 2026-11-15-screen-only-fullscreen-design.md`）。
     *
     * 平台方向/系统栏的请求不在这里做——VM 不持有平台类型，由 UI 层
     * （[com.dengying.player.ui.pages.DetailScreen]）与本调用成对执行。
     */
    fun enterScreenFullscreen() {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (!s.hasSession) return
        val before = screenFullscreen.active
        screenFullscreen.enter()
        if (!before) {
            // 【探针口径】验收看三样：切形态前后 pos 连续、enginePlaying 不变、
            // 无 player-adopt-session / startEngine 新增。
            PlaybackProbe.note(
                "fullscreen-screen-only",
                "enter pos=${s.curTime} headers=${s.headers.isNotEmpty()} ep=${s.episodeIndex}",
            )
        }
    }

    /** 退出全屏形态（返回键或「退出全屏」键）。幂等；未进入时 no-op。 */
    fun exitScreenFullscreen() {
        val before = screenFullscreen.active
        screenFullscreen.exit()
        if (before) {
            val s =
                com.dengying.player.playback.PlaybackSession
                    .currentState()
            PlaybackProbe.note(
                "fullscreen-screen-only",
                "exit pos=${s.curTime} status=${s.status}",
            )
        }
    }

    // ---- FR-711 全屏形态扩展：倍速 + 投屏（2026-11-15 用户反馈补齐）----

    /**
     * 内嵌/全屏形态共用的当前倍速。只做**回显**：真实速度状态在引擎里
     * （`PlaybackSession.setSpeed` 直写），这里不镜像引擎事件，避免双状态漂移。
     * 边界：换集后引擎若重置速度，本值不会自动跟随——与全屏播放页同口径
     * （`PlayerViewModel.state.speed` 也是写时回填），已知可接受。
     */
    var inlineSpeed by mutableStateOf(1f)
        private set

    /**
     * 全屏形态倍速面板的选择回调：写会话速度 + 回填回显值。
     * 【命名】不能叫 `setInlineSpeed`——与 [inlineSpeed] 属性 setter 的 JVM
     * 签名撞名（Platform declaration clash），取 `apply` 前缀避开。
     */
    fun applyInlineSpeed(v: Float) {
        inlineSpeed = v
        com.dengying.player.playback.PlaybackSession
            .setSpeed(v)
        PlaybackProbe.note("inline-speed", "v=$v")
    }

    /** 长按内嵌画面任意位置前的倍速；null = 当前没有进行中的加速。 */
    private var boostPrevSpeed: Float? = null

    fun beginInlineBoost() {
        if (boostPrevSpeed != null) return
        val from = inlineSpeed
        val target = PlaybackPrefs.boostSpeed
        boostPrevSpeed = from
        applyInlineSpeed(target)
        PlaybackProbe.note("inline-boost-start", "from=$from to=$target")
    }

    fun endInlineBoost() {
        val from = boostPrevSpeed ?: return
        boostPrevSpeed = null
        applyInlineSpeed(from)
        PlaybackProbe.note("inline-boost-end", "to=$from")
    }

    /**
     * 全屏形态「投屏」键：**升级到播放页**，投屏 UI 全量复用，不复制状态机。
     *
     * ## 为什么不把投屏面板搬进详情页
     *
     * 设备发现/连接/停止回落的状态机都在 `PlayerViewModel`（castController
     * 经 `UiDeps` 注入，GMS Cast 通道 + FR-418..423 全套口径）。详情页复制它
     * 是两份会漂移的同一逻辑；升级到播放页则是走既有交接，零新机制。
     *
     * ## 会话连续性（FR-705 口径）
     *
     * 用 `playEpisode(realIdx, startAtMs = 会话进度, overrideUrl = 已解析地址,
     * overrideHeaders = 配套头)`——播放页 init 看到 `hasSession && url 相同`
     * 走 **adopt**（`player-adopt-session`），不重解析、不暂停；这正是
     * 2026-11-15 设计保留的「其余写入点不动」中的既有通道。
     *
     * 【守卫】会话与当前详情条目不同源（`vodId`/`source` 不匹配）时不升级——
     * 此时 `playEpisode` 的 realIdx 会映射到错误线路的集列表。该边界下投屏键
     * no-op，用户退全屏后经正常路径重进即可。与旧 `toFullscreen` 同一校验口径。
     */
    fun openPlayerForCast() {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        val sameItem = s.hasSession &&
            s.vodId == curVodId &&
            s.source == curSource &&
            s.episodeIndex == inlineEpisodeIndex
        if (!sameItem) {
            // 【真机 2026-11-30】会话被别的条目占着（历史里点过别片）、或干脆没有会话时，
            // 旧实现直接 return —— 详情页内嵌全屏的「投屏」变成静默空转：
            // 点了没任何反馈，用户只会得出"投屏坏了"。
            //
            // 这里不再依赖 `inlineUrl`（它在单会话架构下从未被赋值，整棵树里始终为空，
            // 照它判空等于永远 return）：直接让 playEpisode 用本页自己的线路与集序号
            // 重新解析地址，再升级到播放页。代价是一次解析，换来投屏键在详情态永远有出口。
            val pos = if (inlineLastSavedPositionMs >= 0) inlineLastSavedPositionMs else 0L
            PlaybackProbe.note(
                "fullscreen-cast-escalate",
                "fallback-page-line pos=$pos ep=$inlineEpisodeIndex",
            )
            playEpisode(
                realIdx = inlineEpisodeIndex,
                startAtMs = pos,
            )
            // 【一次性意图：进播放页就把投屏面板打开】
            // 用户在详情页点的是「投屏」，升级到播放页只完成了一半——
            // 若不在落地时自动展开面板，他还得在播放页再点一次同一个键，
            // 这一跳就白跳了。记在 CastOpenIntent 上，由播放页 init 消费一次并清空。
            // 必须写在 playEpisode 之后：它内部才更新 ep 列表，序号口径以它为准。
            CastOpenIntent.record(
                vodId = curVodId,
                source = curSource,
                episodeIndex = inlineEpisodeIndex,
            )
            exitScreenFullscreen()
            return
        }
        PlaybackProbe.note(
            "fullscreen-cast-escalate",
            "pos=${s.curTime} ep=${s.episodeIndex} urlLen=${s.url.length}",
        )
        playEpisode(
            realIdx = s.episodeIndex,
            startAtMs = s.curTime,
            overrideUrl = s.url,
            overrideHeaders = s.headers,
        )
        // 同上：详情页的投屏键升级后，播放页要直接把面板打开（一次性意图）。
        // 这条分支走 adopt，播放页会接管现有会话，落地即投屏态，面板本不该再弹——
        // 但用户点的就是「投屏」，先展开面板让他确认/换设备，比默默回到已投屏态更符合预期。
        CastOpenIntent.record(
            vodId = curVodId,
            source = curSource,
            episodeIndex = s.episodeIndex,
        )
        // 从播放页返回详情时落回竖屏内嵌形态，避免「返回后横屏铺满 + 详情内容
        // 挤在旁边」的错版（方向由 NavGraph 的 fullscreen.exit() 兜底收敛）。
        exitScreenFullscreen()
    }

    /**
     * 回到详情页时恢复内嵌位（修"返回后内嵌位全黑"）。
     *
     * ## 真机反馈"几乎每次恢复播放历史记录时都这样"的根因
     *
     * 从观看记录进入详情页时 `autoPlay = true` → `tryAutoPlay()` → `playEpisode()`
     * **直接跳播放页**（不走内嵌路径），所以 `inlineUrl` **始终是空的**。
     *
     * 之后详情页退到后台 → `ON_STOP` → `clearInlineUi()` 置 `hidden = true`；
     * 从播放页返回 → `ON_START` → 本方法见 `inlineUrl` 为空 → **直接 return**，
     * `hidden` 再也没被清掉 → **内嵌位全黑、没有占位图形、没有控制栏**。
     *
     * 而手动点剧集时走内嵌路径（`inlineUrl` 有值），能正常恢复——
     * 这就是"偶现"的确切来源：**只在这条路径上 hidden 无人复位**。
     *
     * ## 修法
     *
     * `hidden` 只是"转场中不画占位"的**瞬时**状态，回到前台必须**无条件清掉**。
     * 恢复会话是"锦上添花"，清 hidden 是"必须做"——两者不能绑在一个条件里。
     */
    fun resumeInlineIfPlaying() {
        // 第一件事：无条件复位 hidden（与是否能恢复会话无关）
        if (inlineState.hidden) {
            inlineState = inlineState.copy(hidden = false)
            PlaybackProbe.note("inline-hidden-cleared")
        }

        // 【FR-711 单会话】内嵌位的"会话"就是全局 PlaybackSession。
        // 从全屏返回时 session 还在播 → 直接把它画进内嵌位，继续播。
        // 初版读自己的 inlineUrl/inlineState——那套交接字段在单会话架构下已废弃，
        // 这也是"返回不恢复"多次修不好的根源。
        //
        // 【先落探针再判早退】真机（2026-10-31）出现过 hidden-cleared 之后
        // 既无 inline-resumed 也无 skip 证据的返回，两处早退分不清是哪条挡的。
        // 与 playInline 同一口径：必须能区分"没进来"与"进来了被挡"。
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (!s.hasSession) {
            PlaybackProbe.note(
                "inline-resume-skip",
                "reason=no-session status=${s.status} urlEmpty=${s.url.isEmpty()}",
            )
            return
        }
        if (!canShowSessionEngine) {
            PlaybackProbe.note(
                "inline-resume-skip",
                "reason=session-not-for-page vod=${s.vodId} source=${s.source}",
            )
            return
        }

        val e = engineHost.peek()
        if (e == null) {
            PlaybackProbe.note("inline-resume-skip", "reason=engine-null")
            return
        }
        bindInlineEngine(e)
        if (!surfaceRegistered) {
            surfaceRegistered = true
            engineHost.surfaceActive()
        }
        val enginePlaying = e.isPlaying
        inlineState =
            inlineState.copy(
                active = true,
                hidden = false,
                isPlaying = enginePlaying,
                curTime = e.currentPosition,
                totalTime = if (e.duration > 0) e.duration else inlineState.totalTime,
                status = "",
                errMsg = "",
            )
        if (enginePlaying) {
            runCatching { e.play() }
        }
        PlaybackProbe.note(
            "inline-resumed",
            "pos=${e.currentPosition} enginePlaying=$enginePlaying sessionStatus=${s.status}",
        )
    }

    /**
     * **同步**清空内嵌播放的 UI 状态（不动引擎）。
     *
     * 【为什么与 [releaseInline] 分开】真机反馈"返回首页后占位符残留约 0.5 秒"：
     * 页面退出转场期间它仍在组合中、仍在渲染，而原来的 `releaseInline`
     * 把"清状态"和"释放引擎"都放在协程里串行执行，清状态被推迟到转场之后。
     *
     * 拆成两步：本方法**立即**把 UI 状态归零（下一帧就不再画占位），
     * 引擎释放交给 [releaseInline] 异步做。UI 与资源释放解耦，
     * 用户看不到残留，解码器也照样被回收。
     */
    fun clearInlineUi() {
        // 【只置 hidden，不清空状态】真机反馈"返回首页后占位符残留约 0.5 秒"：
        // `onDispose` 要等 NavHost 退出转场**结束**才触发，那段时间详情页仍在组合中。
        // 若把状态清成空态，`engine == null` 分支会画出占位图形（▶ + 文案）——
        // 那正是用户看到的"残留"。
        //
        // 置 hidden 后占位图形不画，黑底保留（视频位置本来就是黑的，视觉无跳变）。
        inlineState = inlineState.copy(hidden = true)
    }

    /**
     * 详情页真正销毁时：**结束会话**（FR-711）。
     *
     * 单会话架构下的规则：
     *  - 全屏页在播（会话由它接管）→ 不动会话，只注销本页表面
     *  - 没有全屏页（用户直接返回首页）→ 会话该停——**这就是"返回首页声音停"的实现点**
     *
     * 探针证据（修"返回首页还有声音"时的记录）：
     * `inline-release engine=false` —— 字段被提前清空导致判断失效。
     * 现在不再依赖任何"引擎引用是否为空"的推断，直接问会话："全屏页接管了吗？"
     */
    fun releaseInline() {
        homeBridgeRequest?.let(HomeBridgeRequests::cancel)
        homeBridgeRequest = null
        val previewForDiscovery = engineHost.previewEngineIfAny()
        val handoffToDiscovery =
            adoptedFromDiscovery &&
                DiscoverPlaybackRules.shouldResumeDiscoveryAfterDetail(
                    adoptedFromDiscovery = adoptedFromDiscovery,
                    previewMediaAvailable = previewForDiscovery?.currentUrl?.isNotBlank() == true,
                )
        bindInlineEngine(null)
        inlineSurfaceAttached = false
        previewDisplayEngine = null
        pendingPlaySeq++
        preResolveSlot.invalidate()

        // 注销本页表面（无条件——详情页确实不再显示了）
        if (surfaceRegistered) {
            surfaceRegistered = false
            engineHost.surfaceInactive()
            PlaybackProbe.note(
                "inline-surface-inactive",
                "count=${engineHost.surfaceCount()}",
            )
        }

        // 会话归属判断：播放页活着（它的 surfaceActive 未注销）→ 由它接管，不动会话；
        // 否则本页是最后的宿主 → 结束会话（内部 pause，"返回首页声音停"）。
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (s.hasSession && engineHost.surfaceCount() == 0) {
            com.dengying.player.playback.PlaybackSession
                .stop()
        }

        if (handoffToDiscovery && previewForDiscovery != null) {
            // 详情会话已结束，但发现页原位那台预览引擎还持有同一条流；返回时
            // 显式恢复播放。交接窗口不能留：发现页重新挂上表面后若再次滑走，
            // 壳层必须照常执行「表面归零就暂停」，否则后台留声。
            previewForDiscovery.play()
            PlaybackProbe.note("detail-return-preview-resumed", "")
        } else {
            engineHost.setHandoffInProgress(false)
        }
        adoptedFromDiscovery = false
    }

    /**
     * 暂停内嵌播放（**保留会话**）。
     *
     * 用于"转场开始"这个时机：立刻静音，但不清会话——
     * 用户从全屏页返回时还能恢复原会话继续看。
     */
    fun pauseInline() {
        // 同样走会话，保证 playIntent 记下「用户要暂停」，后台收尾不会复播。
        if (com.dengying.player.playback.PlaybackSession
                .engineOrNull() != null
        ) {
            com.dengying.player.playback.PlaybackSession
                .pause()
        } else {
            inlineEngine?.pause()
        }
        inlineState = inlineState.copy(isPlaying = false)
        PlaybackProbe.note(
            "inline-pause",
            "eng=${inlineEngine?.hashCode()} sess=${com.dengying.player.playback.PlaybackSession.engineOrNull()?.hashCode()}",
        )
    }

    fun consumeInlineError() {
        if (inlineState.errMsg.isNotEmpty()) {
            inlineState = inlineState.copy(errMsg = "")
        }
    }

    /**
     * 播放指定集并**跳到全屏播放页**（FR-506）。
     *
     * 现存调用方只剩投屏升级（[openPlayerForCast]）：播放页的投屏状态机
     * 是全量实现，升级过去复用，返回后落回竖屏内嵌形态。
     * 历史直达已改走 [playInline] + [enterScreenFullscreen]（纯屏幕形态，
     * 2026-11-15）；内嵌全屏键也不经本方法（单会话形态切换）。
     *
     * @param realIdx 真实集序号（非显示序号；倒序显示由调用方先换算）
     * @param startAtMs 起播位置。0 = 从头；内嵌态切全屏时传入当前进度（FR-705）
     * @param overrideUrl 已解析好的地址。内嵌态切全屏时传入——
     *   **必须传**，否则播放页拿到分享页地址要重新解析（真机反馈"点全屏又触发一次缓存"）
     * @param overrideHeaders 与 `overrideUrl` 配套的请求头
     */
    fun playEpisode(
        realIdx: Int,
        startAtMs: Long = 0L,
        overrideUrl: String = "",
        overrideHeaders: String = "",
    ) {
        val it = state.item ?: return
        val eps = currentEps()
        if (realIdx < 0 || realIdx >= eps.size) return
        val ep = eps[realIdx]
        // 有 overrideUrl 时用它（已解析），否则用原始地址
        val playUrl = overrideUrl.ifEmpty { ep.url }
        val isLocal = playUrl.startsWith("file://", ignoreCase = true)
        // 【写文件，不依赖日志】vivo 会全量过滤本应用日志，探针文件是唯一可读通道
        com.dengying.player.player.PlaybackProbe.note(
            "detail-playEpisode",
            "idx=$realIdx name=${ep.name} urlLen=${playUrl.length} vodId=$curVodId " +
                "source=$curSource startAtMs=$startAtMs overridden=${overrideUrl.isNotEmpty()}",
        )
        Log.w(
            "DY/Detail",
            "playEpisode idx=$realIdx name=${ep.name} url=${ep.url.take(60)} " +
                "vodId=$curVodId source=$curSource",
        )

        // 同源其他线路的完整 URL：给播放页做自动换线候选
        val altUrls = ArrayList<String>()
        if (!isLocal) {
            state.lines.forEachIndexed { li, line ->
                if (li != state.lineIdx && line.episodes.size > realIdx) {
                    altUrls += line.episodes[realIdx].url
                }
            }
        }

        pendingPlayerRoute =
            Routes.player(
                // 【用已解析地址】内嵌态切全屏时传的是 `overrideUrl`（已解析的 68 字节地址）。
                // 若这里仍传 `ep.url`（原始分享页地址），播放页会重新跑解析链——
                // 真机反馈"点全屏好像又触发了一次缓存"就是这个原因。
                url = playUrl,
                title = "${it.vod_name} ${ep.name}",
                vodId = curVodId,
                source = curSource,
                vodName = it.vod_name,
                vodPic = it.vod_pic,
                vodUri = curVodUri,
                lineFrom = state.lines.getOrNull(state.lineIdx)?.name ?: "",
                episodeIndex = realIdx,
                episodeName = ep.name,
                altUrls = altUrls,
                epUrls = eps.map { e -> e.url },
                epNames = eps.map { e -> e.name },
                startAtMs = startAtMs,
                headersJson = overrideHeaders,
                localFile = isLocal,
            )
    }

    fun consumePlayerRoute() {
        pendingPlayerRoute = null
    }

    /**
     * FR-506：从观看记录直达该集续播。
     *
     * 判定交给纯函数 [ResumeDecide.decideResume]。三种结局：
     *  - 直达播放
     *  - 拿不到线路：停在详情页并提示换线路
     *  - 集序号越界（源改版）：停在详情页并提示换线路，**不静默播别的集**
     */
    private fun tryAutoPlay() {
        if (autoPlayed) return
        val d = ResumeDecide.decideResume(autoPlay, currentEps().size, resumeEp)
        // 详情整体失败时已有 errMsg 说明问题，不再叠一条同类提示
        if (d.notice.isNotEmpty() && state.item != null) {
            state = state.copy(resumeNotice = d.notice)
        }
        if (d.verdict == ResumeDecide.Verdict.Play) {
            // 发现页带过来的进度：autoPlayed 此刻还没置 true（就是本次自动起播），
            // 只看路由是否带了有效位置。
            val handoff = handoffStartAtMs >= 0L
            autoPlayed = true
            // FR-711 修订（用户反馈）：历史直达只进详情页内嵌续播，**不**自动
            // 进纯屏幕全屏形态。用户要全屏再自己点全屏键；自动 enter 会把
            // 「想回详情看简介/选集」的路径塞进横屏，体感像被劫持。
            // 播放仍由会话发起（playInline → PlaybackSession.play），续播位置
            // 由会话的历史恢复逻辑接管（与手动点集完全同口径，不经 VM 传值）。
            if (handoff) inlinePositionRestored = true // 发现页已带进度，跳过历史二次定位
            playInline(d.episodeIndex)
            return
        }
        if (autoPlay) autoPlayed = true
    }

    fun consumeNotice() {
        if (state.resumeNotice.isNotEmpty()) state = state.copy(resumeNotice = "")
    }

    /**
     * FR-408：离开详情页时兜底落盘内嵌进度。
     *
     * 内嵌播放没有独立播放页，`onCleared` 是「离页」唯一稳定时机；
     * 正常路径的 3 秒首写 / 5 tick / onPaused 补写已经覆盖大部分场景，
     * 这里只补最后一段。仍遵守 3 秒门槛，且写失败只进探针不弹错。
     */
    override fun onCleared() {
        homeBridgeRequest?.let(HomeBridgeRequests::cancel)
        homeBridgeRequest = null
        super.onCleared()
        cleared = true
        if (curVodId == 0L || curSource.isEmpty()) {
            bindInlineEngine(null)
            return
        }
        val pos = inlineState.curTime
        if (!HistoryWritePolicy.shouldWrite(pos, inlineLastSavedPositionMs)) {
            bindInlineEngine(null)
            return
        }
        // 【先快照再解绑】解绑会停掉进度循环，但不改 inlineState；这里用快照写最后一段。
        bindInlineEngine(null)
        val vodId = curVodId
        val source = curSource
        val epIndex = inlineEpisodeIndex
        val item =
            HistoryItem(
                vod_id = vodId,
                vod_name = state.item?.vod_name ?: curName,
                vod_pic = state.item?.vod_pic ?: curPic,
                source = source,
                vod_uri = curVodUri,
                episodeIndex = epIndex,
                episodeName = currentEps().getOrNull(epIndex)?.name ?: "",
                position = pos,
                duration = inlineState.totalTime,
                updateTime = Clock.nowMs(),
            )
        kotlinx.coroutines.CoroutineScope(ioDispatcher).launch {
            val ok = store.saveHistoryBlocking(item)
            PlaybackProbe.note(
                "history-save",
                "vod=$vodId source=$source ep=$epIndex pos=$pos result=${if (ok) "ok" else "fail"} via=detail-onCleared",
            )
        }
    }
}

/**
 * FR-711 纯屏幕形态状态机：只回答「详情页内嵌位是否处于全屏形态」。
 *
 * 【为什么独立成类】[DetailViewModel] 构造需要完整数据面（SourceRepository /
 * Store / UiDeps），JVM 单测拉不起整个 VM；而形态切换的行为约束（进入守卫、
 * 幂等、默认值、重建后保持）是本次修复的核心，必须可测。状态机自身零依赖，
 * 守卫经注入的 lambda 判定，VM 持有一个实例并把
 * [DetailViewModel.screenOnlyFullscreen] 代理给它。
 *
 * 【它绝不表示播放状态】会话、引擎、进度一概不读不写；「有没有会话」只作为
 * 进入守卫——无会话时全屏键本就不可见，这里是双保险。
 */
internal class ScreenFullscreenState(
    private val hasSession: () -> Boolean,
) {
    var active by mutableStateOf(false)
        private set

    /** 无会话不进入；已进入时重复进入是幂等 no-op。 */
    fun enter() {
        if (active || !hasSession()) return
        active = true
    }

    /** 未进入时退出是 no-op；重复退出安全。 */
    fun exit() {
        if (!active) return
        active = false
    }
}

/** 候选详情预拉的同时并发数：主详情优先，别重演 docs/04 §16.34 的带宽争抢 */
private const val ALT_PREFETCH_CONCURRENCY = 3

/** 单条候选预拉超时：超时视为该源不参与自动选源（不影响它作为手动 chip） */
private const val ALT_PREFETCH_TIMEOUT_MS = 6_000L

/** 自动选源最多验证几个候选的首集（每个一次网络请求） */
private const val ALT_AUTO_PICK_TRIES = 3

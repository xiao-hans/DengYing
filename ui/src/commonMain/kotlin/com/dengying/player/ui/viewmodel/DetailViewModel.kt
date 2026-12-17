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
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.ui.UiDeps
import com.dengying.player.ui.navigation.Routes
import com.dengying.player.ui.pages.DiscoverHandoff
import com.dengying.player.ui.pages.DiscoverPlaybackRules
import com.dengying.player.ui.pages.DiscoverReturnHandoff
import com.dengying.player.ui.pages.DiscoverUrlCache
import com.dengying.player.ui.prefs.PlaybackPrefs
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val PLAYER_HANDOFF_CONFIRM_TIMEOUT_MS = 2_500L

/**
 * 跨源换源的单条候选源条目。
 *
 * 作为顶层类型供进程级候选缓存与 [DetailViewModel] 共享。
 */
data class AltItem(
    val sourceKey: String,
    val sourceName: String,
    val vodId: Long,
    val vodName: String,
    /** 该候选源的正片集数，`-1` 表示尚未探测，由 [DetailViewModel.prefetchAltDetails] 后台补全。 */
    val epCount: Int = -1,
    /** 候选源声明的年份；0 = 未知。仅用于详情页年份隔离，不进入序列化链路。 */
    val year: Int = 0,
)

/**
 * 详情页 ViewModel，负责影片信息加载、线路与剧集选择、跨源换源、收藏与内嵌播放控制。
 *
 * 来源 key 无效时直接报错而不回退；剧集解析为空时给出明确提示；从观看记录进入且线路就绪时自动起播，失效时停留在当前页提示。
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
    /** 应用级依赖容器，用于访问生命周期跨越单个详情页的进程级缓存（如 [UiDeps.altSourceCache]）。 */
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
        /** 跨源候选搜索是否已收口（成功、失败或超时兜底），true 后不再显示「查找中」。 */
        val altComplete: Boolean = false,
        /** 正在切换的目标源名称；非空时页面保留当前影片信息，仅选集区等待新源就绪。 */
        val switchingTo: String = "",
        val descOrder: Boolean = false,
        val playGap: String = "",
        val resumeNotice: String = "",
        val epNotice: String = "",
        val epShowGrid: Boolean = true,
        val lastHistory: HistoryItem? = null,
        /**
         * 当前会话正在播放或解析缓冲的真实集序号，`-1` 表示本片暂无在播剧集。
         *
         * 随播放会话状态实时同步，并校验归属当前影片后用于高亮选集网格。
         */
        val playingEp: Int = -1,
        /** 本片已建立的下载任务，按真实集序号索引；详情页用于显示进度/完成态。 */
        val downloads: Map<Int, DownloadCenter.Item> = emptyMap(),
        /** 下载动作的一次性反馈（加入成功、平台不支持、地址解析失败等）。 */
        val downloadMsg: String = "",
    )

    var state by mutableStateOf(UiState(sourceKey = source))
        private set

    /** 本次进入详情页在线路就绪后是否需要自动起播。 */
    private var autoPlay = autoPlayRequested

    /** 标记自动起播是否已执行，确保单次进入仅自动起播一次。 */
    private var autoPlayed = false

    /**
     * 标记发现页交接的播放位置是否已被消费。
     *
     * 仅对首次起播生效，后续手动换集按常规进度或从头播放。
     */
    private var handoffUsed = false

    /** 会话确实接管了发现页预览引擎且仍属于本页。 */
    private val adoptedFromDiscovery: Boolean
        get() =
            com.dengying.player.playback.PlaybackSession.currentState().let { s ->
                s.hasSession && s.adoptedPreview && s.vodId == curVodId && s.source == curSource
            }

    /**
     * 标记发现页向详情页的播放交接是否仍在进行中。
     *
     * 窗口期内禁止自动换源或重置会话媒体，交接落定后由 [attachInlineSurface] 或 [restoreInlinePosition] 清除。
     */
    private var handoffPending = false

    /** 标记跨源候选搜索是否已全部完成（区别于超时截断的阶段快照），供 [maybeAutoPickBestSource] 判定选源时机。 */
    private var altListFinal = false

    /** 候选搜索是否已收口，防止迟到的 onBatch 把加载态重新点亮。 */
    private var altComplete = false

    /** 全页唯一的候选详情预拉闸门，跨批次复用，避免每批都新建信号量造成并发翻倍。 */
    private val altPrefetchGate = Semaphore(ALT_PREFETCH_CONCURRENCY)
    private val altPrefetchSeen = HashSet<String>()
    private val altPrefetchLate = HashSet<String>()
    private var altPrefetchGapCount = 0
    private var altFinalWatchdog: Job? = null

    /** 导航副作用：需要跳到播放页 */
    var pendingPlayerRoute by mutableStateOf<String?>(null)
        private set

    private val screenFullscreen =
        ScreenFullscreenState {
            com.dengying.player.playback.PlaybackSession
                .currentState()
                .hasSession
        }

    /** 内嵌播放器当前是否处于全屏形态。 */
    val screenOnlyFullscreen: Boolean get() = screenFullscreen.active

    /** 投屏升级跳转播放页时推迟退出全屏，待页面离屏后再收敛回内嵌态，避免导航前夕先切竖屏再切横屏。 */
    private var pendingExitFullscreenOnLeave = false

    private var curSource = source
    private var curVodId = vodId
    private var curName = name
    private var curPic = pic
    private var curVodUri = vodUri
    private var resumeEp = resumeEpisode

    /** 入口标题与年份：海报/搜索/发现页的原始名，作为本页身份基准。 */
    private val homeTitle = name.trim()
    private val homeYear = bridgeYear

    /** 已启动候选搜索的身份（不是布尔），同身份重放不再重复起搜。 */
    private var altsLaunchedFor: String? = null

    /** 已启动候选搜索的年份桶；与 altsLaunchedFor 一起判定是否需要按真实年份补搜（M6）。 */
    private var altsLaunchedYear: Int = -1

    /** 当前候选发布链路接受的身份；换身份后旧航班的迟到回调据此丢弃。 */
    private var altExpectedIdentity: String? = null

    /** 当前候选发布链路接受的年份桶键（identity + bucket）；换桶后旧回调丢弃（M6）。 */
    private var altExpectedBucketKey: String? = null

    /** 页面实际发起过的会话归属（用于判断 PlaybackSession 是否由本页启动/接管）。 */
    private var detailStartedSession: Boolean = false

    /** 是否正在把播放会话交接给独立全屏 Player 路由（不按普通返回收尾）。 */
    private var handedOffToPlayer: Boolean = false

    /** 本轮 Player 路由交接的确认令牌（见 PlayerRouteHandoff，M8）。 */
    private var playerHandoffToken: Long = 0L

    /** Player 路由未挂载看门狗（M8）。 */
    private var playerHandoffWatchdog: Job? = null

    /** 普通返回交接是否已经发布，防止重复 releaseInline 发布空快照覆盖（O4）。 */
    private var returnPayloadPublished: Boolean = false

    /** 已为当前会话引擎执行过恢复同步的引擎；重复调用时幂等跳过（O5）。 */
    private var inlineResumedFor: PlayerEngine? = null

    /** 详情请求序号：换源会并发起第二次 [loadDetail] 而旧协程仍在跑，旧结果不得覆盖新状态 */
    private var detailSeq = 0

    /** 「打开详情页」的时刻，用于量出内容真正上屏的耗时（探针 detail-content） */
    private val openAtMs = Clock.nowMs()

    /** detail-content 只在整个 VM 生命周期里打一次（缓存命中 + 网络回来会写两遍 state） */
    private var contentShown = false

    var inlineState by mutableStateOf(InlineState())
        private set

    /** 内嵌播放器引擎；为 null 表示未开始播放（必须在 init 之前声明，避免收集器触发时委托尚未初始化） */
    var inlineEngine: com.dengying.player.player.PlayerEngine? by mutableStateOf(null)
        private set

    /**
     * 首集直链预解析槽位，在用户浏览详情期间后台解析首集地址以实现点击即播。
     *
     * 声明顺序必须位于 `init` 之前，避免构造期初始化覆盖同步缓存命中时写入的交接状态。
     */
    private val preResolveSlot = PreResolveSlot(DiscoverUrlCache.store)

    /** 剧集点击/切源序号：用户等待在途预解析期间若发生切源/再点，旧起播回调必须丢弃 */
    private var pendingPlaySeq = 0

    private var homeBridgeRequest: Long? = null

    /** 为仅有元信息的首页条目跨源匹配同名可播片源，命中后原地切源并加载详情。 */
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
            refreshDownloadsNow()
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
            val keyword =
                TitleKey.altQueryPlan(title, bridgeYear).firstOrNull()?.text
                    ?: TitleKey.searchKeyword(title)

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
                state = state.copy(loading = false, errMsg = "未找到可播片源，请返回搜索")
                return@start
            }
            applyHomeBridgeHit(hit, if (cached == null) "miss" else "hit")
        }
    }

    fun loadDetail(refetchAlts: Boolean = true) {
        val seq = ++detailSeq
        val t0 = Clock.nowMs()
        PlaybackProbe.note("detail-open", "key=${UiDeps.detailCacheKey(curSource, curVodId)}")
        state = state.copy(loading = true, errMsg = "")
        viewModelScope.launch {
            try {
                val src = CmsSources.byKey(curSource)
                if (src == null) {
                    state = state.copy(errMsg = "来源已变更，请返回重进", loading = false)
                    finishHandoffWithoutPlayback("source-missing")
                    return@launch
                }
                val gap = src.playGap ?: ""
                state = state.copy(playGap = gap)

                if (!capsOf(src).detail) {
                    state =
                        state.copy(
                            errMsg = "${src.name} 仅支持搜索，未开放详情。请从其他源打开同一部片",
                            loading = false,
                        )
                    launchAltsIfNeeded(refetch = refetchAlts)
                    finishHandoffWithoutPlayback("detail-unsupported")
                    return@launch
                }

                // 详情能力校验通过后立即并行搜候选，不等详情网络返回。
                if ((state.item?.vod_name ?: curName).isNotBlank()) {
                    launchAltsIfNeeded(refetch = refetchAlts)
                }

                val cacheKey = UiDeps.detailCacheKey(curSource, curVodId)
                val cached = deps.detailCache.get(cacheKey)
                val hasCachedPlayable = hasPlayableCachedDetail(cached)
                var localIoLaunched = false

                fun launchLocalIo() {
                    if (localIoLaunched) return
                    localIoLaunched = true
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
                        state = state.copy(loading = false)
                        launchLocalIo()
                        launchAltsIfNeeded(refetch = refetchAlts)
                        tryAutoPlay()
                        settleHandoffAfterAutoPlay()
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
                    finishHandoffWithoutPlayback("detail-null")
                }

                launchLocalIo()
            } catch (e: Exception) {
                if (seq == detailSeq) state = state.copy(errMsg = "详情加载失败")
                if (seq == detailSeq) finishHandoffWithoutPlayback("detail-error")
            }
            if (seq != detailSeq) return@launch

            launchAltsIfNeeded(refetch = refetchAlts)

            state = state.copy(loading = false)
            refreshEpState()
            tryAutoPlay()
            settleHandoffAfterAutoPlay()
        }
    }

    /** 将获取到的 [item] 立即更新至页面状态并触发首集预解析，不阻塞于本地收藏与历史记录读取。 */
    private fun applyDetail(
        item: VideoItem,
        seq: Int,
    ) {
        if (seq != detailSeq) return
        val lines = parsePlayLines(item.vod_play_from ?: "", item.vod_play_url ?: "")
        val picked =
            if (linePickedByUser) {
                if (lines.isEmpty()) 0 else minOf(state.lineIdx, lines.size - 1)
            } else {
                chooseDefaultLineIndex(lines)
            }
        state = state.copy(item = item, lines = lines, lineIdx = picked, switchingTo = "")
        pruneAltSourcesByYear()
        refreshEpState()
        if (!contentShown) {
            contentShown = true
            PlaybackProbe.note(
                "detail-content",
                "name=${item.vod_name.take(20)} lines=${lines.size} lineIdx=$picked " +
                    "elapsed=${Clock.nowMs() - openAtMs}",
            )
        }
        if (!adoptDiscoverHandoff() && !currentSourceHasPlayGap() &&
            preResolveSlot.resolved == null && !preResolveSlot.resolving
        ) {
            startPreResolve()
        }
    }

    /** 详情年份到达后清掉不兼容候选；早先按 y0 启动的航班可能带回任意年份。 */
    private fun pruneAltSourcesByYear() {
        val year = altYear()
        if (year <= 0) return
        val before = state.altSources
        val kept =
            before.filter { it.year <= 0 || TitleKey.yearCompatible(year, it.year) }
        if (kept.size != before.size) {
            state = state.copy(altSources = kept)
            PlaybackProbe.note("alt-year-prune", "n=${before.size - kept.size}")
        }
    }

    /**
     * 消费发现页交接的直链地址；仅在首次加载且存在交接数据时生效。
     *
     * @return 首集地址已就绪时返回 `true`，调用方无需再发起解析。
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
        if (h.vodId != curVodId || h.source != curSource) {
            PlaybackProbe.note("detail-handoff-miss", "vod=${h.vodId != curVodId} src=${h.source != curSource}")
            engineHost.setHandoffInProgress(false)
            return false
        }
        val preview = engineHost.previewEngineIfAny()
        if (preview == null || preview.currentUrl != h.url) {
            PlaybackProbe.note("detail-handoff-miss", "reason=preview-mismatch len=${h.url.length}")
            engineHost.setHandoffInProgress(false)
            return false
        }
        com.dengying.player.playback.PlaybackSession.engineOrNull()?.let {
            PlaybackProbe.note("detail-handoff-with-session", "eng=${it.hashCode()}")
        }
        preResolveSlot.seedHandoff(h.url, h.headers, episodeIdx = 0)
        handoffPending = true
        PlaybackProbe.note(
            "detail-adopt-handoff",
            "len=${h.url.length} pos=${h.positionMs} idx=${preResolveSlot.idx}",
        )
        return true
    }

    /** 详情页未建立任何可播会话时收尾发现页交接：暂停预览并清掉交接标记，保证不残留隐形音频。 */
    private fun finishHandoffWithoutPlayback(reason: String) {
        val s = com.dengying.player.playback.PlaybackSession.currentState()
        val ownsSession =
            s.hasSession &&
                ((s.vodId == curVodId && s.source == curSource) || detailStartedSession)
        if (ownsSession) return
        val hadHandoff = handoffPending || engineHost.isHandoffInProgress()
        handoffPending = false
        if (hadHandoff) {
            engineHost.previewEngineIfAny()
                ?.takeIf { it !== com.dengying.player.playback.PlaybackSession.engineOrNull() }
                ?.pause()
            engineHost.setHandoffInProgress(false)
            DiscoverHandoff.clear()
            PlaybackProbe.note("detail-handoff-abandoned", "reason=$reason")
        }
    }

    private fun settleHandoffAfterAutoPlay() {
        if (!handoffPending) return
        val s = com.dengying.player.playback.PlaybackSession.currentState()
        val owns =
            s.hasSession &&
                ((s.vodId == curVodId && s.source == curSource) || detailStartedSession)
        if (owns) return
        finishHandoffWithoutPlayback(if (autoPlay) "autoplay-did-not-start" else "autoplay-skipped")
    }

    /** 当前源是否声明了播放链缺口（非空 = 该源当前不可播，见 PlaybackSession 门禁） */
    private fun currentSourceHasPlayGap(): Boolean = !CmsSources.byKey(curSource)?.playGap.isNullOrEmpty()

    /** 当前页面的目标年份：入口年份优先，其次详情年份。 */
    private fun altYear(): Int =
        homeYear.takeIf { it > 0 } ?: state.item?.let { TitleKey.yearOf(it) } ?: 0

    /** 本页仍有效的身份；用于只释放无关航班，保留入口名与当前源名的写法变体。 */
    private fun pageIdentities(): Set<String> =
        setOfNotNull(
            TitleKey.altIdentity(homeTitle, homeYear),
            TitleKey.altIdentity(curName, altYear()),
            state.item?.vod_name?.let { TitleKey.altIdentity(it, altYear()) },
        )

    /**
     * 按身份启动候选搜索；同一身份只启动一次，标题写法变化不重复起搜。
     */
    private fun launchAltsIfNeeded(
        titleOverride: String? = null,
        refetch: Boolean = true,
    ) {
        if (!refetch) {
            PlaybackProbe.note("detail-sources-refetch", "skip=true")
            return
        }
        val title =
            titleOverride?.takeIf { it.isNotBlank() }
                ?: state.item?.vod_name?.takeIf { it.isNotBlank() }
                ?: curName.takeIf { it.isNotBlank() }
                ?: return
        val year = altYear()
        val id = TitleKey.altIdentity(title, year) ?: return
        if (altsLaunchedFor == id && altsLaunchedYear == year) {
            PlaybackProbe.note("detail-sources-refetch", "skip=true identity=$id year=$year")
            return
        }
        val yearUpgrade = altsLaunchedFor == id && altsLaunchedYear != year
        PlaybackProbe.note("detail-sources-refetch", "start identity=$id year=$year upgrade=$yearUpgrade")
        altsLaunchedFor = id
        altsLaunchedYear = year
        viewModelScope.launch { loadAltSources(title) }
    }

    /**
     * 加载当前影片的跨源候选列表。
     *
     * 与 [loadDetail] 并发启动并优先复用进程级缓存；只接受当前页面身份的回调。
     */
    suspend fun loadAltSources(titleOverride: String? = null) {
        val title =
            titleOverride?.takeIf { it.isNotBlank() }
                ?: state.item?.vod_name?.takeIf { it.isNotBlank() }
                ?: curName
        val year = altYear()
        val expected =
            TitleKey.altIdentity(title, year)
                ?: run {
                    state = state.copy(altLoading = false, altComplete = true)
                    return
                }
        if (curSource.isEmpty()) return
        val bucketKey = TitleKey.altFlightKey(expected, year)

        val mySeq = ++altSeq
        val previousBucket = altExpectedBucketKey
        val bucketChanged = previousBucket != bucketKey
        altsLaunchedFor = expected
        altsLaunchedYear = year
        altExpectedIdentity = expected
        altExpectedBucketKey = bucketKey
        if (bucketChanged || state.altSources.isEmpty()) {
            altListFinal = false
            altComplete = false
            altPrefetchSeen.clear()
            altPrefetchLate.clear()
            altPrefetchGapCount = 0
            state =
                state.copy(
                    altSources =
                        if (bucketChanged) {
                            state.altSources.filter { c ->
                                c.year <= 0 || year <= 0 || TitleKey.yearCompatible(year, c.year)
                            }
                        } else {
                            state.altSources
                        },
                    altLoading = true,
                    altComplete = false,
                )
        }
        altFinalWatchdog?.cancel()
        if (!altComplete) {
            altFinalWatchdog = viewModelScope.launch {
                delay(ALT_FINAL_WATCHDOG_MS)
                if (mySeq == altSeq && altExpectedBucketKey == bucketKey && !altComplete) {
                    altComplete = true
                    altLoadingUiComplete()
                }
            }
        }
        try {
            val t0 = Clock.nowMs()

            fun applyAlts(
                alts: List<com.dengying.player.data.source.SourceRepository.AltCandidate>,
                final: Boolean,
            ) {
                if (mySeq != altSeq) return
                if (altComplete && !final) return
                if (altExpectedIdentity != expected) return
                if (altExpectedBucketKey != bucketKey) return
                val filtered =
                    alts.filter { c ->
                        year <= 0 || c.year <= 0 || TitleKey.yearCompatible(year, c.year)
                    }
                if (filtered.size != alts.size) {
                    PlaybackProbe.note(
                        "alt-year-drop",
                        "title=${title.take(40)} n=${alts.size - filtered.size}",
                    )
                }
                val probed = state.altSources.associate { (it.sourceKey to it.vodId) to it.epCount }
                val merged = LinkedHashMap<String, AltItem>(filtered.size)
                for (a in filtered) {
                    val s = CmsSources.byKey(a.sourceKey) ?: continue
                    val oldEp = probed[a.sourceKey to a.vodId] ?: -1
                    val epCount =
                        oldEp.takeIf { it > 0 }
                            ?: if (a.sourceKey == curSource) currentEpCount().takeIf { it > 0 } ?: -1 else -1
                    merged[a.sourceKey] =
                        AltItem(
                            sourceKey = a.sourceKey,
                            sourceName = s.name,
                            vodId = a.vodId,
                            vodName = a.vodName,
                            epCount = epCount,
                            year = a.year,
                        )
                }
                // 阶段快照绝不回退已上屏的更大集合（乱序/缩水 batch 与 6s 快照共用此规则）。
                for (old in state.altSources) {
                    if (!merged.containsKey(old.sourceKey)) merged[old.sourceKey] = old
                }
                val mapped = merged.values.toList()
                if (mapped.isEmpty() && !final) return
                PlaybackProbe.note(
                    if (final) "alt-final" else "alt-batch",
                    "title=$title n=${mapped.size}",
                )
                state = state.copy(altSources = mapped, altLoading = !final, altComplete = final)
                if (final) {
                    altComplete = true
                    altListFinal = true
                    altFinalWatchdog?.cancel()
                    viewModelScope.launch { maybeAutoPickBestSource() }
                } else if (pickPhase == PickPhase.None && mapped.any { it.sourceKey != curSource }) {
                    viewModelScope.launch { maybeAutoPickBestSource() }
                }
                prefetchAltDetails(mapped, final)
            }

            fun onBatch(alts: List<com.dengying.player.data.source.SourceRepository.AltCandidate>) {
                if (!viewModelScope.isActive) return
                if (mySeq != altSeq || altExpectedBucketKey != bucketKey) return
                viewModelScope.launch { applyAlts(alts, final = false) }
            }

            fun onFinal(alts: List<com.dengying.player.data.source.SourceRepository.AltCandidate>) {
                if (!viewModelScope.isActive) return
                if (mySeq != altSeq || altExpectedBucketKey != bucketKey) return
                viewModelScope.launch { applyAlts(alts, final = true) }
            }

            repo.releaseAltSearch(pageIdentities())
            val alts =
                repo.findAltSources(
                    repo.allSources(),
                    curSource,
                    title,
                    year,
                    onBatch = ::onBatch,
                    onFinal = ::onFinal,
                )
            applyAlts(alts, final = false)
            PlaybackProbe.note(
                "alt-sources-loaded",
                "title=$title n=${alts.size} elapsed=${Clock.nowMs() - t0}",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PlaybackProbe.note("alt-sources-error", "title=$title ${e::class.simpleName}")
            if (mySeq == altSeq && altExpectedBucketKey == bucketKey && !altComplete) {
                altComplete = true
                altLoadingUiComplete()
            }
        }
    }

    private fun altLoadingUiComplete() {
        altFinalWatchdog?.cancel()
        altListFinal = true
        state = state.copy(altLoading = false, altComplete = true)
        viewModelScope.launch { maybeAutoPickBestSource() }
    }

    /**
     * 后台预拉候选源详情以补全集数信息并写入 [UiDeps.detailCache]。
     *
     * 在主详情加载之后以最多 3 路并发执行，避免与主请求争抢带宽。
     */
    private fun prefetchAltDetails(alts: List<AltItem>, final: Boolean) {
        if (!viewModelScope.isActive) return
        val currentHasGap = currentSourceHasPlayGap()
        val targets =
            alts.filter {
                if (it.epCount >= 0 || it.sourceKey == curSource) return@filter false
                val src = CmsSources.byKey(it.sourceKey) ?: return@filter false
                if (!capsOf(src).detail) return@filter false
                val key = "${it.sourceKey}:${it.vodId}"
                if (altPrefetchSeen.contains(key)) return@filter false
                if (!final && altPrefetchLate.contains(key)) return@filter false
                val eligible =
                    final ||
                        (currentHasGap && src.playGap == null &&
                            altPrefetchGapCount < ALT_PREFETCH_GAP_EARLY)
                if (!eligible) {
                    altPrefetchLate.add(key)
                    return@filter false
                }
                altPrefetchLate.remove(key)
                altPrefetchSeen.add(key)
                if (!final && currentHasGap && src.playGap == null) altPrefetchGapCount++
                true
            }
        if (targets.isEmpty()) return
        for (a in targets) {
            viewModelScope.launch(NetPriority.Background) {
                altPrefetchGate.withPermit { prefetchOne(a) }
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
     * 根据已探测的候选源集数自动尝试切换至最完整且首集可播的片源。
     *
     * 依据 [rankedSwitchTargets] 排序并最多校验前 [ALT_AUTO_PICK_TRIES] 名候选的首集可播性，失败源记入 [autoPickTried] 避免重复尝试。
     */
    private suspend fun maybeAutoPickBestSource() {
        if (sourcePickedByUser || linePickedByUser) return
        if (autoPickedBestSource && pickPhase == PickPhase.Final) return
        if (handoffPending) return

        if (pickPhase == PickPhase.None) {
            pickFirstSource()
            return
        }
        if (!altListFinal) return
        maybeUpgradePick()
    }

    private fun candidateFacts(): List<SourceFacts> = state.altSources.map { SourceFacts(it.sourceKey, it.epCount) }

    /**
     * 基于首批已探测集数的候选执行初次自动选源，不等待全部源搜索完成。
     *
     * 集数未知的候选不参与此次选择，后续可由 [maybeUpgradePick] 在完整结果上升级。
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
        val seq = pickSeq
        val hasGap = currentSourceHasPlayGap()
        if (hasGap && currentSourceActuallyPlayable()) return
        val known =
            rankedSwitchTargets(
                currentKey = curSource,
                currentEpCount = currentEpCount(),
                currentHasGap = hasGap,
                candidates = candidateFacts(),
            ).filterNot { it in autoPickTried }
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
        if (altListFinal && hasGap) {
            PlaybackProbe.note(
                "detail-auto-pick",
                "from=$curSource to=none gap=true tried=${autoPickTried.size}",
            )
        }
    }

    /** 核验当前源首集是否实际可解析出播放地址，单次详情页生命周期内仅探测一次并缓存结论。 */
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

    /** 在完整候选列表就绪后尝试执行最多一次自动选源升级，具体条件见 [shouldUpgradeAutoPick]。 */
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
     * 切换至目标候选源加载同名影片详情。
     *
     * 切换期间保留当前 [UiState.item] 基本信息并通过 [UiState.switchingTo] 展示过渡状态；若目标详情已缓存于 [UiDeps.detailCache] 则同步命中。
     */
    fun switchToSource(
        target: AltItem,
        automatic: Boolean = false,
    ) {
        if (!automatic) {
            sourcePickedByUser = true
            autoPickedBestSource = true
            linePickedByUser = false
        }
        pickSeq++
        pendingPlaySeq++
        preResolveSlot.invalidate()
        val targetId = TitleKey.altIdentity(target.vodName, altYear())
        val identityChanged = targetId != null && targetId != altsLaunchedFor
        curSource = target.sourceKey
        curVodId = target.vodId
        refreshDownloadsNow()
        curName = target.vodName
        curVodUri = ""
        resumeEp = -1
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
        if (identityChanged) {
            state =
                state.copy(
                    altSources = emptyList(),
                    altComplete = false,
                )
            altPrefetchSeen.clear()
        }
        loadDetail(refetchAlts = identityChanged)
    }

    /** 切换当前影片的收藏状态，仅在本地持久化写入成功后更新界面状态。 */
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
                val dropNotice = store.takeFavoriteDropNotice()
                if (dropNotice.isNotEmpty()) state = state.copy(resumeNotice = dropNotice)
            } else {
                state = state.copy(resumeNotice = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    fun selectLine(idx: Int) {
        linePickedByUser = true
        pendingPlaySeq++
        preResolveSlot.invalidate()
        state = state.copy(lineIdx = idx)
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
     * 详情页内嵌播放器的 UI 状态。
     *
     * 内嵌位与全屏播放页共用 `PlaybackEngineHolder` 的全局单实例引擎，本页仅作为视图宿主。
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
        /** 当前播放剧集的索引下标，用作渲染面视图 key 以保证跨集切换时正确重建 Surface。 */
        val episodeIndex: Int = 0,
        val live: Boolean = false,
        val resolving: Boolean = false,
        val zoomMode: com.dengying.player.ui.platform.VideoZoomMode = com.dengying.player.ui.platform.VideoZoomMode.FIT,
    )

    /** 在后台静默预解析首集播放地址，失败时不展示错误提示（点击播放时再按常规链路解析并提示）。 */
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
     * 标记内嵌位是否已通过 [attachInlineSurface] 完成首次渲染面绑定。
     *
     * 用于防止构造期 `init` 收集会话状态时因监听器尚未初始化而触发空指针或提前换绑。
     */
    private var inlineSurfaceAttached = false

    /**
     * 标记内嵌位当前是否已接入可显示的播放器实例。
     *
     * 非交接进入时选集前保持为 `false` 以展示空态，避免残留上一部影片的最后一帧画面。
     */
    private var displayEngineActive: Boolean = false

    /**
     * 判断内嵌位在会话属于本片时是否可直接挂载播放器渲染面。
     *
     * 发现页交接进入时允许直接连续渲染，普通入口需在 [playInline] 显式建立本片会话后才激活。
     */
    private val canShowSessionEngine: Boolean
        get() {
            if (handoffPending) return true
            val s = com.dengying.player.playback.PlaybackSession.currentState()
            return s.hasSession &&
                ((s.vodId == curVodId && s.source == curSource) || adoptedFromDiscovery)
        }

    /**
     * 将 `PlaybackSession` 持有的全局引擎绑定到本页内嵌渲染位；会话空闲时为空操作。
     *
     * 由 UI 在组合期间通过 `DisposableEffect` 调用。
     */
    fun attachInlineSurface() {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        val sessionEngine =
            com.dengying.player.playback.PlaybackSession
                .engineOrNull()
                ?.takeIf { canShowSessionEngine }
        val display = sessionEngine ?: if (handoffPending) engineHost.previewEngineIfAny() else null
        if (!s.hasSession && display == null) return
        if (display != null && !s.hasSession) {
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
        if (handoffPending && s.hasSession) {
            handoffPending = false
            PlaybackProbe.note("detail-handoff-settled", "status=${s.status}")
            viewModelScope.launch { maybeAutoPickBestSource() }
        }
        val e = display ?: sessionEngine ?: return
        inlineSurfaceAttached = true
        if (inlineEngine !== e) bindInlineEngine(e)
        if (!surfaceRegistered) {
            surfaceRegistered = true
            engineHost.surfaceActive()
        }
        if (s.hasSession) {
            com.dengying.player.playback.PlaybackSession.engineOrNull()?.let {
                engineHost.pauseEnginesExcept(it)
            }
            engineHost.setHandoffInProgress(false)
        }
        PlaybackProbe.note("inline-surface-bind", "status=${s.status}")
    }

    /**
     * 标记详情页是否已向播放会话登记为活跃渲染表面。
     *
     * 独立于引擎引用是否置空维护，确保释放时成对注销活跃表面计数。
     */
    private var surfaceRegistered = false

    /** 标记用户是否已手动切换过线路；为 `true` 时网络刷新不得将当前线路覆盖回默认线路。 */
    private var linePickedByUser = false

    /** 标记当前详情页是否已执行过自动换源，防止 [loadAltSources] 重算候选列表后在多个同集数源之间循环切换。 */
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

    /** 当前正在运行的进度上报协程任务句柄，用于确保同一时刻仅有一个上报循环在执行。 */
    private var progressJob: kotlinx.coroutines.Job? = null

    /** 标记 ViewModel 是否已销毁，销毁后禁止再向单例播放器引擎注册监听器。 */
    private var cleared = false

    /** 标记当前媒体会话是否已恢复过续播位置，防止播放器多次触发 READY 状态时重复执行定位；开启新会话或换集时重置。 */
    private var inlinePositionRestored = false

    /** 在详情页内嵌位就地播放剧集，不跳转页面；跳转全屏播放页则由 [playEpisode] 处理。 */

    /**
     * 发起剧集内嵌播放会话，调用前提是 `displayEps` 非空。
     *
     * 具体地址解析、自动换源及播放器引擎操作均委托给 [PlaybackSession.play] 在会话内部完成。
     */
    fun playInline(
        realIdx: Int,
        restart: Boolean = false,
    ) {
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
        // 发现页首集入口：本轮详情来自某张发现卡（含未解析出直链的卡），且本页尚未发生过交接起播。
        // 用构造原始 vodId/source 判定，兼容详情页自动换源后 curSource 已变的场景。
        val preferPreviewEngine =
            realIdx == 0 &&
                handoffMs < 0L &&
                !live &&
                DiscoverReturnHandoff.isAwaiting(vodId, source)

        val myPlaySeq = ++pendingPlaySeq
        fun startPlaybackSession(
            preUrl: String?,
            preHdrs: String,
        ) {
            inlinePositionRestored = false
            if (handoffMs >= 0L || restart) inlinePositionRestored = true
            inlineEpisodeIndex = realIdx
            inlineSaveTick = 0
            inlineLastSavedPositionMs = -1L

            detailStartedSession = true
            if (!surfaceRegistered) {
                surfaceRegistered = true
                engineHost.surfaceActive()
            }
            com.dengying.player.playback.PlaybackSession.play(
                repo = repo,
                rawUrl = if (isLocal) localUrl else ep.url,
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
                year = altYear(),
                preferPreviewEngine = preferPreviewEngine,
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
     * 解析指定剧集地址并提交至离线下载中心。
     *
     * 不使用 [resolveForInline] 的跨源兜底策略，确保下载记录的源、视频 ID 与集号与当前详情页严格一致。
     */
    /** 仅测试注入：替换下载链接解析逻辑，验证下载解析期间换源不串味。 */
    internal var resolveDownloadForTest: (suspend (source: String, vodId: Long, raw: String) -> Pair<String, String>?)? = null

    fun downloadEpisode(realIdx: Int) {
        val item = state.item ?: return
        val eps = currentEps()
        if (realIdx !in eps.indices) return
        if (!DownloadCenter.isAvailable()) {
            state = state.copy(downloadMsg = "当前平台暂不支持离线下载")
            return
        }
        val targetSource = curSource
        val targetVodId = curVodId
        val existing = DownloadCenter.itemFor(targetSource, targetVodId, realIdx)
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
            if (DownloadCenter.retry(existing.id)) {
                state = state.copy(downloadMsg = "已重新加入下载，可在「我的下载」查看")
                refreshDownloadsNow()
                return
            }
        }

        val ep = eps[realIdx]
        val vodName = item.vod_name
        val vodPic = item.vod_pic
        PlaybackProbe.note(
            "download-resolve",
            "src=$targetSource idx=$realIdx urlLen=${ep.url.length} " +
                "hasScheme=${ep.url.contains("://")}",
        )
        state = state.copy(downloadMsg = "正在解析下载地址…")
        viewModelScope.launch {
            val resolved =
                runCatching {
                    resolveDownloadForTest?.invoke(targetSource, targetVodId, ep.url)
                        ?: resolveDownloadUrl(targetSource, targetVodId, ep.url)
                }.getOrNull()
            PlaybackProbe.note("download-resolve-out", "ok=${resolved != null}")
            if (resolved == null) {
                if (curSource == targetSource && curVodId == targetVodId) {
                    state = state.copy(downloadMsg = "地址解析失败，换源或稍后再试")
                }
                return@launch
            }
            val ok =
                DownloadCenter.enqueue(
                    DownloadCenter.Request(
                        vodId = targetVodId,
                        source = targetSource,
                        vodName = vodName,
                        vodPic = vodPic,
                        episodeIndex = realIdx,
                        episodeName = ep.name,
                        url = resolved.first,
                        headers = parseHeaders(resolved.second),
                        rawEpisodeUrl = ep.url,
                    ),
                )
            if (curSource == targetSource && curVodId == targetVodId) {
                state =
                    state.copy(
                        downloadMsg = if (ok) "已加入下载，可在「我的下载」查看" else "加入下载失败，请重试",
                    )
            }
            refreshDownloadsNow()
        }
    }

    private suspend fun resolveDownloadUrl(
        targetSource: String,
        targetVodId: Long,
        raw: String,
    ): Pair<String, String>? {
        val src = CmsSources.byKey(targetSource) ?: return null
        PlaybackProbe.note(
            "download-resolve-step",
            "token=${capsOf(src).token} rawLen=${raw.length} hasScheme=${raw.contains("://")}",
        )
        var url = raw
        var headers = ""
        if (capsOf(src).token) {
            val r = repo.resolveSourcePlay(src, targetVodId, raw, "")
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
     * 判断内嵌播放位在指定偏移方向是否存在相邻剧集，无活跃会话时返回 `false`。
     *
     * @param offset 剧集偏移量，`-1` 表示上一集，`1` 表示下一集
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
     * 在内嵌播放状态下切换至上/下一集，内部委托 [playInline] 执行并忽略越界偏移。
     *
     * @param offset 剧集偏移量，`-1` 表示上一集，`1` 表示下一集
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

    /** 并发检索同名资源的其他可用源作为内嵌播放兜底，返回首个解析成功的源与播放地址；无可用结果时返回 `null`。 */
    private suspend fun resolveInlineByAltSource(): Pair<String, String>? {
        val vodName = state.item?.vod_name?.takeIf { it.isNotBlank() } ?: curName
        if (vodName.isEmpty() || curSource.isEmpty()) return null
        val year = altYear()

        val alts =
            repo
                .findAltSources(repo.allSources(), curSource, vodName, year)
                .filter { it.sourceKey != curSource }
        PlaybackProbe.note(
            "inline-alt-sources",
            "n=${alts.size} id=${TitleKey.altIdentity(vodName, year)} y=$year",
        )
        if (alts.isEmpty()) return null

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
            val pending = deferred.toMutableList()
            while (pending.isNotEmpty()) {
                val r =
                    runCatching {
                        kotlinx.coroutines.selects.select<Pair<String, String>?> {
                            pending.forEach { d -> d.onAwait { it } }
                        }
                    }.getOrNull()
                if (r != null) {
                    deferred.forEach { if (it.isActive) it.cancel() }
                    return@coroutineScope r
                }
                pending.removeAll { it.isCompleted }
            }
            null
        }
    }

    /**
     * 内嵌播放位使用的单例播放器引擎监听器，由 [attachInlineSurface] 与 [resumeInlineIfPlaying] 经 [bindInlineEngine] 统一绑定。
     *
     * 必须保持为单一字段实例，以便在切换或注销时按同一引用从全局引擎中精确移除，避免离页后监听器泄漏。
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
            }
        }

    /**
     * 绑定或解绑内嵌位播放器引擎。
     *
     * 解绑时同步停止进度上报循环并注销监听器；若当前 ViewModel 已销毁，则拒绝再向单例引擎注册监听器。
     *
     * @param eng 要绑定的引擎实例，传 `null` 表示解绑当前引擎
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

    /** 恢复当前媒体会话的续播位置，每个会话仅执行一次；历史进度小于 3 秒时视为从头播放。 */
    private suspend fun restoreInlinePosition() {
        if (inlinePositionRestored) return
        inlinePositionRestored = true
        if (curVodId == 0L || curSource.isEmpty()) return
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

    /** 将当前内嵌播放的进度持久化写入观看历史记录。 */
    private suspend fun saveInlineHistory() {
        if (curVodId == 0L || curSource.isEmpty()) return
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
        if (inlineState.live) return
        val e = inlineEngine ?: return
        val sessionEngine =
            com.dengying.player.playback.PlaybackSession
                .engineOrNull()
        val shouldPause = e.isPlaying || e.playWhenReady
        if (shouldPause) {
            com.dengying.player.playback.PlaybackSession
                .pause()
            if (sessionEngine !== e) e.pause()
            inlineState = inlineState.copy(isPlaying = false)
        } else {
            engineHost.pauseEnginesExcept(e)
            if (sessionEngine === e) {
                com.dengying.player.playback.PlaybackSession
                    .resume()
            } else {
                e.play()
            }
        }
        PlaybackProbe.note(
            "inline-toggle",
            "via=session shouldPause=$shouldPause uiPlaying=${inlineState.isPlaying} sess=${sessionEngine?.hashCode()} eng=${e.hashCode()}",
        )
    }

    fun seekInline(positionMs: Long) {
        if (inlineState.live) return
        val e = inlineEngine
        val sessionEngine =
            com.dengying.player.playback.PlaybackSession
                .engineOrNull()
        if (sessionEngine != null && (e == null || sessionEngine === e)) {
            com.dengying.player.playback.PlaybackSession
                .seekTo(positionMs)
        } else {
            e?.seekTo(positionMs)
        }
        inlineState = inlineState.copy(curTime = positionMs)
    }

    /**
     * 将内嵌播放器切换为全屏布局形态，保持当前会话、引擎与 [com.dengying.player.ui.components.InlinePlayer] 实例不变，不中断或重建播放。
     *
     * 平台屏幕方向与系统栏的切换需由 UI 层 [com.dengying.player.ui.pages.DetailScreen] 配合执行。
     */
    fun enterScreenFullscreen() {
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (!s.hasSession) return
        val before = screenFullscreen.active
        screenFullscreen.enter()
        if (!before) {
            PlaybackProbe.note(
                "fullscreen-screen-only",
                "enter pos=${s.curTime} headers=${s.headers.isNotEmpty()} ep=${s.episodeIndex}",
            )
        }
    }

    /** 退出全屏形态（返回键或「退出全屏」键）。幂等；未进入时 no-op。 */
    fun exitScreenFullscreen() {
        pendingExitFullscreenOnLeave = false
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

    /** 在详情页已离屏或从播放页返回时收敛投屏升级推迟的全屏态；未挂起时为空操作。 */
    fun consumeDeferredFullscreenExit() {
        if (!pendingExitFullscreenOnLeave) return
        pendingExitFullscreenOnLeave = false
        exitScreenFullscreen()
    }

    /**
     * 内嵌与全屏形态共用的当前倍速回显值，实际倍速由 `PlaybackSession.setSpeed` 直接写入引擎。
     *
     * 换集后若引擎重置倍速，此回显值不会自动同步更新。
     */
    var inlineSpeed by mutableStateOf(1f)
        private set

    /**
     * 应用倍速设置，同步更新会话播放速度与 [inlineSpeed] 回显值。
     *
     * 命名采用 `apply` 前缀以避免与 [inlineSpeed] 属性 setter 产生 JVM 签名冲突。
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
     * 从内嵌全屏态升级跳转至独立播放页以复用投屏能力，通过传入已解析地址与进度无缝接管当前会话。
     *
     * 若当前会话的 `vodId` 或 `source` 与详情页条目不匹配，则不执行跳转。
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
            val pos = if (inlineLastSavedPositionMs >= 0) inlineLastSavedPositionMs else 0L
            PlaybackProbe.note(
                "fullscreen-cast-escalate",
                "fallback-page-line pos=$pos ep=$inlineEpisodeIndex",
            )
            playEpisode(
                realIdx = inlineEpisodeIndex,
                startAtMs = pos,
            )
            if (pendingPlayerRoute != null) {
                CastOpenIntent.record(
                    vodId = curVodId,
                    source = curSource,
                    episodeIndex = inlineEpisodeIndex,
                )
                pendingExitFullscreenOnLeave = true
            }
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
        if (pendingPlayerRoute != null) {
            CastOpenIntent.record(
                vodId = curVodId,
                source = curSource,
                episodeIndex = s.episodeIndex,
            )
            pendingExitFullscreenOnLeave = true
        }
    }

    /**
     * 在页面回到前台或从独立播放页返回时恢复内嵌播放位显示并同步会话引擎（M4/O2/O5）。
     *
     * 冷启动没有本页会话/会话未就绪时为空操作，不触碰 hidden/deferred 全屏退出；
     * `handedOffToPlayer` 仅在确认从 Player 返回时通过 [onPlayerReturned] 清除。
     */
    fun resumeInlineIfPlaying() {
        if (pendingPlayerRoute != null) {
            PlaybackProbe.note("inline-resume-skip", "reason=pending-player-route")
            return
        }
        val s =
            com.dengying.player.playback.PlaybackSession
                .currentState()
        if (!s.hasSession ||
            s.status == com.dengying.player.playback.PlaybackSession.Status.Resolving ||
            s.status == com.dengying.player.playback.PlaybackSession.Status.Error
        ) {
            PlaybackProbe.note(
                "inline-resume-skip",
                "reason=no-session-or-unready status=${s.status} urlEmpty=${s.url.isEmpty()}",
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
        val e = com.dengying.player.playback.PlaybackSession.engineOrNull() ?: engineHost.peek()
        if (e == null) {
            PlaybackProbe.note("inline-resume-skip", "reason=engine-null")
            return
        }
        if (inlineResumedFor === e &&
            !inlineState.hidden &&
            !pendingExitFullscreenOnLeave &&
            inlineSurfaceAttached &&
            inlineEngine === e
        ) {
            PlaybackProbe.note("inline-resume-skip", "reason=idempotent eng=${e.hashCode()}")
            return
        }
        consumeDeferredFullscreenExit()
        if (inlineState.hidden) {
            inlineState = inlineState.copy(hidden = false)
            PlaybackProbe.note("inline-hidden-cleared")
        }
        if (handedOffToPlayer) onPlayerReturned()
        returnPayloadPublished = false
        if (s.vodId == curVodId && s.source == curSource) {
            inlineEpisodeIndex = s.episodeIndex
        }
        inlineSurfaceAttached = true
        bindInlineEngine(e)
        engineHost.pauseEnginesExcept(e)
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
        inlineResumedFor = e
        PlaybackProbe.note(
            "inline-resumed",
            "pos=${e.currentPosition} enginePlaying=$enginePlaying sessionStatus=${s.status}",
        )
    }

    /** 独立 Player 路由已确认接管并返回本页：结束交接窗口并恢复普通返回语义。 */
    private fun onPlayerReturned() {
        handedOffToPlayer = false
        playerHandoffWatchdog?.cancel()
        playerHandoffWatchdog = null
        PlayerRouteHandoff.clear(playerHandoffToken)
        playerHandoffToken = 0L
        PlaybackProbe.note(
            "detail-player-returned",
            "hasSession=${com.dengying.player.playback.PlaybackSession.currentState().hasSession}",
        )
    }

    /** 初始组合是否处于「从独立播放页返回且没有待处理 Player 路由」状态（M4）。 */
    fun canResumeInlineFromPlayer(): Boolean {
        if (pendingPlayerRoute != null) return false
        val s = com.dengying.player.playback.PlaybackSession.currentState()
        if (!s.hasSession ||
            s.status == com.dengying.player.playback.PlaybackSession.Status.Resolving ||
            s.status == com.dengying.player.playback.PlaybackSession.Status.Error
        ) {
            return false
        }
        val pageOwned = (s.vodId == curVodId && s.source == curSource) || adoptedFromDiscovery
        if (!pageOwned) return false
        return handedOffToPlayer && PlayerRouteHandoff.isConfirmed(playerHandoffToken)
    }

    /** 同步重置内嵌播放器的 UI 显示状态而不立即释放底层引擎，避免页面退出转场期间渲染残留；资源释放由 [releaseInline] 负责。 */
    fun clearInlineUi() {
        consumeDeferredFullscreenExit()
        inlineState = inlineState.copy(hidden = true)
        inlineResumedFor = null
    }

    /** 在详情页销毁时清理内嵌播放资源并按归属/去向决定 detach、停止或静音（M1/M9/O4）。 */
    fun releaseInline() {
        if (returnPayloadPublished) {
            PlaybackProbe.note("detail-return-handoff", "skip=true reason=already-published")
            return
        }
        homeBridgeRequest?.let(HomeBridgeRequests::cancel)
        homeBridgeRequest = null
        val handedToPlayer = handedOffToPlayer
        val session = com.dengying.player.playback.PlaybackSession.currentState()
        val sessionEngine = com.dengying.player.playback.PlaybackSession.engineOrNull()
        val preview = engineHost.previewEngineIfAny()
        val awaitingDiscover = DiscoverReturnHandoff.isAwaiting(vodId, source)
        val payload = if (!handedToPlayer) buildReturnPayload(session, sessionEngine, preview) else null

        val ownsPageSession =
            session.hasSession &&
                (detailStartedSession ||
                    (session.vodId == curVodId && session.source == curSource) ||
                    (session.vodId == vodId && session.source == source))
        val canDetachKeepPlaying =
            ownsPageSession &&
                sessionEngine != null &&
                sessionEngine === preview &&
                awaitingDiscover &&
                payload != null &&
                payload.hasMedia &&
                payload.episodeIndex == 0 &&
                payload.wasPlaying &&
                payload.resolvedUrl.isNotBlank() &&
                sessionEngine.currentUrl == payload.resolvedUrl

        bindInlineEngine(null)
        inlineSurfaceAttached = false
        previewDisplayEngine = null
        inlineResumedFor = null
        pendingPlaySeq++
        preResolveSlot.invalidate()

        if (handedToPlayer) {
            if (surfaceRegistered) {
                surfaceRegistered = false
                engineHost.surfaceInactive()
                PlaybackProbe.note("inline-surface-inactive", "count=${engineHost.surfaceCount()}")
            }
            PlaybackProbe.note("detail-player-release", "hasSession=${session.hasSession}")
            return
        }

        if (canDetachKeepPlaying) {
            com.dengying.player.playback.PlaybackSession.detachKeepingEnginePlaying()
            PlaybackProbe.note(
                "detail-return-keep-preview",
                "pos=${payload?.positionMs} origin=discover ep=0 kept=true",
            )
            if (surfaceRegistered) {
                surfaceRegistered = false
                engineHost.surfaceInactive()
                PlaybackProbe.note("inline-surface-inactive", "count=${engineHost.surfaceCount()}")
            }
            engineHost.setHandoffInProgress(false)
            DiscoverHandoff.clear()
        } else {
            engineHost.setHandoffInProgress(false)
            if (surfaceRegistered) {
                surfaceRegistered = false
                engineHost.surfaceInactive()
                PlaybackProbe.note("inline-surface-inactive", "count=${engineHost.surfaceCount()}")
            }
            if (ownsPageSession) {
                com.dengying.player.playback.PlaybackSession.stop()
                preview?.takeIf { it !== sessionEngine }?.pause()
                sessionEngine?.pause()
            } else {
                engineHost.pauseEnginesExcept(null)
                preview?.pause()
            }
            DiscoverHandoff.clear()
        }
        DiscoverReturnHandoff.clearAwaiting()

        if (payload != null && !returnPayloadPublished) {
            returnPayloadPublished = true
            DiscoverReturnHandoff.publish(
                originVodId = vodId,
                originSource = source,
                source = payload.source,
                vodId = payload.vodId,
                resolvedUrl = payload.resolvedUrl,
                headers = payload.headers,
                positionMs = payload.positionMs,
                episodeIndex = payload.episodeIndex,
                wasPlaying = payload.wasPlaying,
                keptPlaying = canDetachKeepPlaying,
                previewOnly = payload.previewOnly,
                hasMedia = payload.hasMedia,
            )
            PlaybackProbe.note(
                "detail-return-handoff",
                "hasMedia=${payload.hasMedia} ep=${payload.episodeIndex} pos=${payload.positionMs} " +
                    "playing=${payload.wasPlaying} kept=$canDetachKeepPlaying " +
                    "origin=${if (awaitingDiscover) "discover" else "other"} len=${payload.resolvedUrl.length}",
            )
        }
    }

    private data class ReturnSnapshot(
        val source: String,
        val vodId: Long,
        val resolvedUrl: String,
        val headers: String,
        val positionMs: Long,
        val episodeIndex: Int,
        val wasPlaying: Boolean,
        val previewOnly: Boolean,
        val hasMedia: Boolean,
    )

    private fun buildReturnPayload(
        session: com.dengying.player.playback.PlaybackSession.State,
        sessionEngine: PlayerEngine?,
        preview: PlayerEngine?,
    ): ReturnSnapshot {
        val ownsPageSession =
            session.hasSession &&
                (detailStartedSession ||
                    (session.vodId == curVodId && session.source == curSource) ||
                    (session.vodId == vodId && session.source == source))
        if (ownsPageSession) {
            val status = session.status
            val usable =
                status != com.dengying.player.playback.PlaybackSession.Status.Resolving &&
                    status != com.dengying.player.playback.PlaybackSession.Status.Error
            val engineUrl = sessionEngine?.currentUrl?.takeIf { it.isNotBlank() } ?: ""
            if (usable && engineUrl.isNotEmpty()) {
                return ReturnSnapshot(
                    source = session.source,
                    vodId = session.vodId,
                    resolvedUrl = engineUrl,
                    headers = session.headers,
                    positionMs = sessionEngine!!.currentPosition.coerceAtLeast(0L),
                    episodeIndex = session.episodeIndex,
                    wasPlaying = sessionEngine.playWhenReady || sessionEngine.isPlaying,
                    previewOnly = session.isPreview,
                    hasMedia = true,
                )
            }
            return ReturnSnapshot(
                source = session.source,
                vodId = session.vodId,
                resolvedUrl = "",
                headers = "",
                positionMs = sessionEngine?.currentPosition?.coerceAtLeast(0L) ?: 0L,
                episodeIndex = session.episodeIndex,
                wasPlaying = false,
                previewOnly = session.isPreview,
                hasMedia = false,
            )
        }
        val previewEng = previewDisplayEngine ?: preview ?: inlineEngine
        val url = previewEng?.currentUrl?.takeIf { it.isNotBlank() }.orEmpty()
        val previewUsable =
            handoffPending && url.isNotEmpty() &&
                session.status != com.dengying.player.playback.PlaybackSession.Status.Resolving &&
                session.status != com.dengying.player.playback.PlaybackSession.Status.Error
        if (previewUsable) {
            val seedHeaders = preResolveSlot.readyFor(0)?.second ?: ""
            val playing = previewEng!!.playWhenReady || previewEng.isPlaying
            return ReturnSnapshot(
                source = curSource,
                vodId = curVodId,
                resolvedUrl = url,
                headers = seedHeaders,
                positionMs = previewEng.currentPosition.coerceAtLeast(0L),
                episodeIndex = 0,
                wasPlaying = playing,
                previewOnly = url.contains("end=300"),
                hasMedia = true,
            )
        }
        return ReturnSnapshot(
            source = curSource,
            vodId = curVodId,
            resolvedUrl = "",
            headers = "",
            positionMs = 0L,
            episodeIndex = 0,
            wasPlaying = false,
            previewOnly = false,
            hasMedia = false,
        )
    }

    /** 暂停当前内嵌播放但保留会话状态，用于页面转场时静音并在返回后恢复播放。 */
    fun pauseInline() {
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
     * 跳转至独立全屏播放页播放指定剧集（当前主要用于 [openPlayerForCast] 投屏升级）。
     *
     * @param realIdx 剧集在源列表中的真实索引（倒序展示时需由调用方预先换算）
     * @param startAtMs 起播位置（毫秒），`0` 表示从头播放
     * @param overrideUrl 已解析的直链地址；传入可避免播放页重新解析分享页地址
     * @param overrideHeaders 与 `overrideUrl` 配套的 HTTP 请求头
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
        val playUrl = overrideUrl.ifEmpty { ep.url }
        val isLocal = playUrl.startsWith("file://", ignoreCase = true)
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

        val altUrls = ArrayList<String>()
        if (!isLocal) {
            state.lines.forEachIndexed { li, line ->
                if (li != state.lineIdx && line.episodes.size > realIdx) {
                    altUrls += line.episodes[realIdx].url
                }
            }
        }

        beginPlayerHandoff()
        pendingPlayerRoute =
            Routes.player(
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

    private fun beginPlayerHandoff() {
        handedOffToPlayer = true
        engineHost.setHandoffInProgress(true)
        playerHandoffToken = PlayerRouteHandoff.begin()
        PlaybackProbe.note("detail-player-handoff", "token=$playerHandoffToken")
        playerHandoffWatchdog?.cancel()
        playerHandoffWatchdog = viewModelScope.launch {
            delay(PLAYER_HANDOFF_CONFIRM_TIMEOUT_MS)
            if (handedOffToPlayer && !PlayerRouteHandoff.isConfirmed(playerHandoffToken)) {
                PlaybackProbe.note("detail-player-handoff-timeout", "token=$playerHandoffToken")
                cancelPlayerHandoff("timeout")
            }
        }
    }

    private fun cancelPlayerHandoff(reason: String) {
        if (!handedOffToPlayer) return
        handedOffToPlayer = false
        playerHandoffWatchdog?.cancel()
        playerHandoffWatchdog = null
        PlayerRouteHandoff.clear(playerHandoffToken)
        playerHandoffToken = 0L
        pendingPlayerRoute = null
        engineHost.setHandoffInProgress(false)
        DiscoverHandoff.clear()
        PlaybackProbe.note("detail-player-handoff-cancelled", "reason=$reason")
        if (!cleared) {
            val s = com.dengying.player.playback.PlaybackSession.currentState()
            if (s.hasSession &&
                s.status != com.dengying.player.playback.PlaybackSession.Status.Error &&
                s.status != com.dengying.player.playback.PlaybackSession.Status.Resolving
            ) {
                inlineResumedFor = null
                resumeInlineIfPlaying()
            }
        }
    }

    /**
     * 处理从观看历史进入详情页时的自动续播逻辑。
     *
     * 具体分支由 [ResumeDecide.decideResume] 判定：可匹配时直达播放，无线路或集序号越界时停留在详情页并提示切换线路。
     */
    private fun tryAutoPlay() {
        if (autoPlayed) return
        val d = ResumeDecide.decideResume(autoPlay, currentEps().size, resumeEp)
        if (d.notice.isNotEmpty() && state.item != null) {
            state = state.copy(resumeNotice = d.notice)
        }
        if (d.verdict == ResumeDecide.Verdict.Play) {
            val handoff = handoffStartAtMs >= 0L
            autoPlayed = true
            if (handoff) inlinePositionRestored = true
            playInline(d.episodeIndex)
            return
        }
        if (autoPlay) autoPlayed = true
    }

    fun consumeNotice() {
        if (state.resumeNotice.isNotEmpty()) state = state.copy(resumeNotice = "")
    }

    /** ViewModel 销毁时兜底保存内嵌播放进度并清理资源；遵守 3 秒最小记录门槛，写入失败仅记录日志不弹窗提示。 */
    override fun onCleared() {
        altFinalWatchdog?.cancel()
        playerHandoffWatchdog?.cancel()
        playerHandoffWatchdog = null
        homeBridgeRequest?.let(HomeBridgeRequests::cancel)
        homeBridgeRequest = null
        super.onCleared()
        cleared = true
        val playerTookOver =
            handedOffToPlayer && PlayerRouteHandoff.isConfirmed(playerHandoffToken)
        handedOffToPlayer = false
        engineHost.setHandoffInProgress(false)
        DiscoverHandoff.clear()
        DiscoverReturnHandoff.clearAwaiting()
        if (!playerTookOver) {
            val s = com.dengying.player.playback.PlaybackSession.currentState()
            if (s.hasSession) {
                com.dengying.player.playback.PlaybackSession.stop()
                engineHost.pauseEnginesExcept(null)
                PlaybackProbe.note("detail-cleared-session-stop", "hasSession=true")
            }
        }
        bindInlineEngine(null)
        if (curVodId == 0L || curSource.isEmpty()) return
        val pos = inlineState.curTime
        if (!HistoryWritePolicy.shouldWrite(pos, inlineLastSavedPositionMs)) return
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

    /** 仅供单测模拟 ViewModel 销毁（onCleared 为 protected）。 */
    internal fun clearForTest() { onCleared() }

    // 置于全部成员属性声明之后：Android Main.immediate 下 init 会同步触发协程到 maybeAutoPickBestSource 等方法，
    // 防止在类其余字段尚未初始化时访问到 null 引用。
    init {
        if (live) {
            detailStartedSession = true
            if (!surfaceRegistered) {
                surfaceRegistered = true
                engineHost.surfaceActive()
            }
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
            DownloadCenter.itemsFlow.collect {
                refreshDownloadsNow()
            }
        }
        viewModelScope.launch {
            com.dengying.player.playback.PlaybackSession.state.collect { s ->
                if (!s.hasSession) {
                    if (state.playingEp != -1) state = state.copy(playingEp = -1)
                    return@collect
                }
                com.dengying.player.playback.PlaybackSession.engineOrNull()?.let { live ->
                    if (inlineSurfaceAttached && live !== inlineEngine) {
                        bindInlineEngine(live)
                        PlaybackProbe.note("inline-rebind", "eng=${live.hashCode()}")
                    }
                }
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
}

/**
 * 管理详情页内嵌位是否处于全屏布局形态的无依赖状态机，不读写播放器会话、引擎或进度。
 *
 * @param hasSession 进入全屏前的会话存在性守卫回调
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

/** 候选源详情预拉的最大并发数，用于避免与主详情请求争抢网络带宽。 */
private const val ALT_PREFETCH_CONCURRENCY = 3

/** 当前源不可播时，允许在 final 前早预拉的候选数（支撑 FR-317 自动逃逸） */
private const val ALT_PREFETCH_GAP_EARLY = 2

/** 候选搜索收口兜底：预算快照与硬截止都失效时，避免「查找中」永久悬挂 */
private const val ALT_FINAL_WATCHDOG_MS = 20_000L

/** 单条候选预拉超时：超时视为该源不参与自动选源（不影响它作为手动 chip） */
private const val ALT_PREFETCH_TIMEOUT_MS = 6_000L

/** 自动选源最多验证几个候选的首集（每个一次网络请求） */
private const val ALT_AUTO_PICK_TRIES = 3

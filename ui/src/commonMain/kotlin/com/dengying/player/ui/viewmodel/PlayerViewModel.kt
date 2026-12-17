package com.dengying.player.ui.viewmodel

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.time.TimeSource
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.data.net.HlsUtil
import com.dengying.player.core.CmsSources
import com.dengying.player.core.capsOf
import com.dengying.player.domain.playback.CastUtil
import com.dengying.player.domain.playback.HlsVariants
import com.dengying.player.domain.playback.HistoryWritePolicy
import com.dengying.player.domain.playback.ResumeRestore
import com.dengying.player.domain.playback.SeekPreview
import com.dengying.player.domain.ui.UrlGuard
import com.dengying.player.core.HistoryItem
import com.dengying.player.player.PlaybackErrorKind
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerListener
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.platform.Clock
import com.dengying.player.platform.Log
import com.dengying.player.platform.ioDispatcher
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.CastDevice
import com.dengying.player.playback.cast.CastEvent
import com.dengying.player.playback.cast.CastMedia
import com.dengying.player.playback.cast.DisconnectCause
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.ui.prefs.PlaybackPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * 详情页至播放页的「进入即自动投屏」一次性意图。
 * 通过 `vodId`、`source` 与 `episodeIndex` 做严格匹配，任一字段不符即作废，防止跨页串用。
 */
internal object CastOpenIntent {
    internal data class Payload(
        val vodId: Long,
        val source: String,
        val episodeIndex: Int,
    )

    private var payload: Payload? = null

    fun record(vodId: Long, source: String, episodeIndex: Int) {
        payload = Payload(vodId, source, episodeIndex)
    }

    /** 取一次即清空，避免返回后重复触发。 */
    fun take(): Payload? = payload.also { payload = null }

    fun clear() {
        payload = null
    }
}

/** 详情页 → 独立 Player 路由交接的确认令牌（M8）。 */
internal object PlayerRouteHandoff {
    private var nextToken: Long = 0L
    private var activeToken: Long = 0L
    private var confirmedToken: Long = 0L

    fun begin(): Long {
        activeToken = ++nextToken
        confirmedToken = 0L
        return activeToken
    }

    fun confirm() {
        if (activeToken != 0L) confirmedToken = activeToken
    }

    fun isConfirmed(token: Long): Boolean = token != 0L && confirmedToken == token

    fun clear(token: Long) {
        if (activeToken == token) {
            activeToken = 0L
            if (confirmedToken == token) confirmedToken = 0L
        }
    }

    internal fun resetForTest() {
        nextToken = 0L
        activeToken = 0L
        confirmedToken = 0L
    }
}

/**
 * 设备发现多久没有结果就给出终态提示。
 *
 * 6–8 秒：足够 GMS 路由发现与 DLNA 组播各出一轮；再久用户只会以为界面卡死。
 */
private const val CAST_DISCOVERY_TIMEOUT_MS = 7_000L

/**
 * 播放页状态管理与控制逻辑，负责媒体解析、起播、续播、进度落盘、清晰度切换、自动连播与投屏联动。
 * 路由地址与适配器返回地址均经 [UrlGuard] 校验；起播前探测连通性，失败时按同源他线至跨源同名顺序自动换线。
 * 按内容标识与集序号恢复续播（不足 3 秒视为从头），周期性落盘进度并在退出时补写。
 */
class PlayerViewModel(
    private val params: PlayerParams,
    private val repo: SourceRepository,
    private val store: Store,
    private val engineHost: PlayerEngineHost,
    /**
     * 是否为 debug 构建，由 [com.dengying.player.ui.UiDeps.isDebug] 注入。
     * 仅用于控制调试期分享页原始 HTML 落盘等诊断行为。
     */
    private val isDebug: Boolean,
    /** 投屏控制通道，由宿主注入平台实现；默认为 [NoopCastController]，用于无投屏能力或测试环境。 */
    private val castController: CastController = NoopCastController,
    /** 清晰度换档前的可达性探测函数，默认使用 [HlsUtil.probeReachability]，支持在测试中注入替代实现。 */
    private val probeReachability: suspend (String) -> HlsUtil.ReachResult =
        HlsUtil::probeReachability,
    /** 是否在初始化时自动挂载播放器引擎并启动解析链，生产环境为 `true`；测试传入 `false` 以手动调用 [attachEngine]。 */
    private val startOnInit: Boolean = true,
    /** 投屏态是否启动常驻进度更新循环，生产环境为 `true`；测试使用虚拟时钟时可传 `false` 以避免空转。 */
    private val startCastTicker: Boolean = true,
) : ViewModel() {

    data class PlayerParams(
        val url: String,
        val title: String,
        val vodId: Long,
        val source: String,
        val vodName: String,
        val vodPic: String,
        val vodUri: String,
        val lineFrom: String,
        val episodeIndex: Int,
        val episodeName: String,
        val altUrls: List<String>,
        val epUrls: List<String>,
        val epNames: List<String>,
        /** 指定起播位置（毫秒），`0` 表示未指定并回退至历史续播点（见 [restorePosition]）。 */
        val startAtMs: Long = 0L,
        /**
         * 适配器换链产出的请求头 JSON。
         * 非空时表示当前地址为已换链的直出地址（如内嵌切全屏传入），将跳过解析链直接起播。
         */
        val headersJson: String = "",
        /**
         * 是否指向本地离线文件（`file://` URL）。
         * 为 `true` 时跳过 [UrlGuard]、分享页解析、token 换链、变体抓取与自动换线，直接交由引擎播放。
         */
        val localFile: Boolean = false,
        /** HLS 直播：短窗口结束不算本集看完，播放器保持待机等待下一段。 */
        val live: Boolean = false,
    )

    data class UiState(
        val title: String = "",
        val isPlaying: Boolean = false,
        val curTime: Long = 0,
        val totalTime: Long = 0,
        val prepared: Boolean = false,
        val errMsg: String = "",
        val status: String = "正在准备…",
        val buffering: Boolean = false,
        val hasVideoTrack: Boolean = false,
        val videoW: Int = 0,
        val videoH: Int = 0,
        val speed: Float = 1.0f,
        val showSpeedSheet: Boolean = false,
        val variants: List<HlsVariants.Variant> = emptyList(),
        val selectedVariant: String = "",
        val showQualitySheet: Boolean = false,
        val curEpIndex: Int = 0,
        /** 是否为受限试看链接，为 `true` 时在界面提示「详情页可看全片」。 */
        val isPreview: Boolean = false,
        val controlsVisible: Boolean = true,
        val autoNext: Boolean = true,
        val dragging: Boolean = false,
        val dragValue: Long = 0,
        /** 是否正在进行手势滑动 seek（用于控制目标时间浮层显示）。 */
        val seeking: Boolean = false,
        /** 手势滑动 seek 的目标位置（毫秒）。 */
        val seekTarget: Long = 0,
        /** 本次手势滑动 seek 按下瞬间的起始播放位置（毫秒），用于在拖动过程中稳定计算时间差值。 */
        val seekStartMs: Long = 0,
        val castEnabled: Boolean = false,
        val castBlockReason: String = "",
        val castMsg: String = "",
        val castLink: CastUtil.CastabilityKind = CastUtil.CastabilityKind.NotCastable,
        /** 已发现的可投屏设备列表；列表为空且 [showCastSheet] 为 `true` 时表示正在搜索。 */
        val castDevices: List<CastDevice> = emptyList(),
        /** 本轮设备发现是否已超时且无可用设备，用于区分「仍在搜索」与「未发现设备」状态。 */
        val castDiscoveryTimedOut: Boolean = false,
        /** 设备选择面板是否展开。 */
        val showCastSheet: Boolean = false,
        /** 是否已建立投屏会话；true 时顶栏按钮变「停止投屏」。 */
        val castConnected: Boolean = false,
        /**
         * 是否处于投屏握手窗口期（远端会话已建立但尚未收到 `HandoffStarted`）。
         * 此期间禁用本机播放与拖动操作，避免双端同时出声或污染续播位置。
         */
        val castHandshaking: Boolean = false,
        /** 投屏期间远端播放是否处于暂停状态，用于驱动控制栏在独立于本机 [isPlaying] 下的播放/暂停图标状态。 */
        val castPaused: Boolean = false,
        /** 一次性轻提示文案，短时展示后自动清空且不遮挡控制层（区别于常驻错误浮层 [errMsg]）。 */
        val noticeMsg: String = "",
    )

    var state by mutableStateOf(UiState())
        private set

    /** 播放画面缩放模式，按「保留比例 → 裁剪铺满 → 拉伸铺满」循环。 */
    var zoomMode by mutableStateOf(com.dengying.player.ui.platform.VideoZoomMode.FIT)
        private set

    fun cycleZoomMode() {
        zoomMode = when (zoomMode) {
            com.dengying.player.ui.platform.VideoZoomMode.FIT ->
                com.dengying.player.ui.platform.VideoZoomMode.COVER
            com.dengying.player.ui.platform.VideoZoomMode.COVER ->
                com.dengying.player.ui.platform.VideoZoomMode.FILL
            com.dengying.player.ui.platform.VideoZoomMode.FILL ->
                com.dengying.player.ui.platform.VideoZoomMode.FIT
        }
        scheduleHide()
    }

    fun zoomLabel(): String = when (zoomMode) {
        com.dengying.player.ui.platform.VideoZoomMode.FIT -> "保留比例"
        com.dengying.player.ui.platform.VideoZoomMode.COVER -> "裁剪铺满"
        com.dengying.player.ui.platform.VideoZoomMode.FILL -> "拉伸铺满"
    }

    /**
     * 供 UI 层绑定的播放器引擎窄接口。
     * 使用 `mutableStateOf` 持有以在引擎异步就绪或重建时触发视图重组并完成绑定。
     */
    var engine: PlayerEngine? by mutableStateOf(null)
        private set

    /** 集中更新 [engine] 引用并处理旧引擎解绑与新引擎监听器挂载。 */
    private fun bindEngine(e: PlayerEngine?) {
        if (cleared && e != null) return
        val prev = engine
        if (prev === e) return
        if (prev != null) {
            prev.removeListener(engineListener)
            progressLoop.stop()
        }
        engine = e
        if (e != null) e.addListener(engineListener)
    }

    /**
     * 播放器引擎状态监听器单例。
     * 保持同一实例引用，以便在 [bindEngine] 切换或注销引擎时通过 [PlayerEngine.removeListener] 正确解绑，避免监听器泄漏。
     */
    private val engineListener = object : PlayerListener {
        override fun onReady(durationMs: Long) {
            Log.w("DY/Player", "engine ready duration=$durationMs")
            PlaybackProbe.note("engine-ready", "duration=$durationMs")
            state = state.copy(
                prepared = true,
                totalTime = durationMs,
                status = "",
                errMsg = "",
                buffering = false,
                isPreview = com.dengying.player.playback.PlaybackSession.currentState().isPreview,
            )
            restorePosition()
            pendingSeekTargetMs = 0L
            state = state.copy(controlsVisible = true)
            scheduleHide()
        }

        override fun onPlaying() {
            Log.w("DY/Player", "engine playing")
            state = state.copy(isPlaying = true, status = "", buffering = false)
            lastSaveTick = 0
            progressLoop.start()
        }

        override fun onPaused() {
            progressLoop.stop()
            state = state.copy(isPlaying = false)
            saveHistoryOnPause()
        }

        override fun onBuffering(active: Boolean) {
            state = state.copy(buffering = active)
        }

        override fun onCompleted() {
            progressLoop.stop()
            state = state.copy(isPlaying = false)
            if (params.live) {
                PlaybackProbe.note("live-window-ended")
                return
            }
            viewModelScope.launch { this@PlayerViewModel.onCompleted() }
        }

        override fun onError(kind: PlaybackErrorKind, code: Int, message: String) {
            Log.w("DY/Player", "engine error kind=$kind code=$code msg=$message")
            PlaybackProbe.note("engine-error", "code=$code msg=${message.take(100)}")
            progressLoop.stop()

            val fatal = kind != PlaybackErrorKind.Network

            if (!fatal) {
                state = state.copy(status = "网络抖动，正在重试…")
                PlaybackProbe.note("error-recoverable", "code=$code")
                return
            }

            val headerUnsupported =
                com.dengying.player.playback.PlaybackHeaderPolicy.headersUnsupported(startedHeaders, engine)
            state = state.copy(
                status = "",
                errMsg = if (headerUnsupported) {
                    com.dengying.player.playback.PlaybackHeaderPolicy.UNSUPPORTED_ERROR
                } else {
                    "播放失败（解码错误或地址失效）"
                },
            )
            switchLineOnPlaybackError(headerUnsupported)
        }

        override fun onVideoSize(width: Int, height: Int) {
            Log.w("DY/Player", "videoSize ${width}x$height")
            state = state.copy(
                videoW = width,
                videoH = height,
                hasVideoTrack = width > 0 && height > 0,
            )
        }
    }

    /** 进度推进循环（每 5 个时间回调落盘一次），详见 [PlaybackProgressLoop]。 */

    /** 投屏起点的媒体位置（毫秒）。 */
    private var castBasePosMs = 0L

    /**
     * 投屏起点时刻（毫秒，基于 [TimeSource.Monotonic] 单调时钟）；负数表示当前无投屏进度基准。
     * 采用单调时钟可避免系统墙钟校时或跳变导致续播点计算偏差。
     */
    private var castBaseAtMs = -1L

    /** 远端被暂停的时刻（毫秒，单调时钟）；负数表示远端在播。 */
    private var castPausedAtMs = -1L

    /** 单调时钟原点（VM 级）。 */
    private val castClockOrigin = TimeSource.Monotonic.markNow()

    private fun castNowMs(): Long = castClockOrigin.elapsedNow().inWholeMilliseconds

    /**
     * 根据投屏起点与单调时钟推算远端当前播放位置（毫秒）。
     * 采用本地时钟推算而非高频轮询接收端位置接口，以减少网络往返开销并满足断开续播精度要求。
     */
    private fun castPositionMs(): Long {
        if (castBaseAtMs < 0L) return state.curTime
        val clock = if (castPausedAtMs >= 0L) castPausedAtMs else castNowMs()
        val elapsed = (clock - castBaseAtMs).coerceAtLeast(0L)
        val pos = castBasePosMs + elapsed
        val total = state.totalTime
        return if (total > 0L) pos.coerceIn(0L, total) else pos.coerceAtLeast(0L)
    }

    /**
     * 建立投屏进度基准。
     *
     * @param remoteStartMs 接收端实际起播位置（毫秒）；负数表示未知，按本机当前位置算。
     */
    private fun beginCastClock(remoteStartMs: Long) {
        castBasePosMs = if (remoteStartMs >= 0L) remoteStartMs else state.curTime
        castBaseAtMs = castNowMs()
        castPausedAtMs = -1L
    }

    /** 通道不支持远端遥控时的统一文案（当前两路都实现了，仅作兜底）。 */
    private val remoteUnsupportedMsg = "当前投屏通道不支持遥控，请用电视遥控器操作"

    /** 投屏态的一次进度推进：与点播态同样遵守 3 秒门槛与 5 tick 落盘节流。 */
    private suspend fun tickCastProgress() {
        if (state.dragging) return
        val pos = castPositionMs()
        state = state.copy(curTime = pos)
        if (!HistoryWritePolicy.shouldWrite(pos)) return
        lastSaveTick++
        if (lastSavedPositionMs < 0L || lastSaveTick % 5 == 0) persistHistory()
    }

    /**
     * 将远端投屏位置与 `curTime` 对齐至 [target]（供进度条拖动与手势 seek 共用）。
     * 同步平移投屏进度基准，避免后续 [castPositionMs] 按旧起点回算位置。
     */
    private fun seekCastTo(target: Long) {
        val ok = castController.seekTo(target)
        castBasePosMs = target
        castBaseAtMs = castNowMs()
        if (castPausedAtMs >= 0L) castPausedAtMs = castBaseAtMs
        PlaybackProbe.note("cast-seek", "target=$target ok=$ok")
        if (!ok) state = state.copy(castMsg = remoteUnsupportedMsg)
    }

    private val progressLoop = PlaybackProgressLoop(viewModelScope, onTick = ::onProgressTick)

    private suspend fun onProgressTick() {
        if (state.castConnected) {
            tickCastProgress()
            return
        }
        val eng = engine ?: run {
            progressLoop.stop()
            return
        }
        if (!eng.isPlaying) return
        if (state.dragging) return
        val pos = eng.currentPosition
        if (!SeekPreview.shouldAdoptEnginePosition(pos, pendingSeekTargetMs)) {
            return
        }
        state = state.copy(curTime = pos)
        if (pendingSeekTargetMs > 0L) pendingSeekTargetMs = 0L
        if (!HistoryWritePolicy.shouldWrite(pos)) return
        lastSaveTick++
        if (lastSavedPositionMs < 0L || lastSaveTick % 5 == 0) persistHistory()
    }

    private var resolvedUrl = params.url
    private var resolvedHeaders = ""
    /**
     * 变体清单所属的集序号，`-1` 表示尚未加载。
     * 换集时仅清空清单而不重置此标记，以便 [applyQuality] 识别并拦截跨集的旧档位切换。
     */
    private var variantsEpIndex: Int = -1
    private var engineReady = false
    private var urlReady = false
    private var starting = false
    private var lastSaveTick = 0
    /** 上次成功落盘的位置；`-1` = 当前集还没写过。换集/播完/seek 后重置 */
    private var lastSavedPositionMs = -1L
    private var hideTimerJob: kotlinx.coroutines.Job? = null

    /** 单轮设备发现的超时计时 `Job`（见 [startCastDiscoveryTimeout]），支持在重新搜索、选中设备、关闭面板或断开时随时取消。 */
    private var castDiscoverJob: kotlinx.coroutines.Job? = null

    /**
     * 待消费的「进入播放页自动展开投屏面板」意图。
     * 由于初始化时媒体地址尚未解析，先暂存该标记，待 [refreshCastability] 首次判定可投屏后再触发展开。
     */
    private var pendingAutoCastSheet = false

    /**
     * 标识投屏会话是否处于建立或断开途中（覆盖 `selectDevice` 至 `HandoffStarted` 及断开过程）。
     * 弥补 [UiState.castHandshaking] 未覆盖的初始连接窗口，供 [dismissCastSheet] 判断关闭面板时是否可停止设备发现。
     */
    private var castSessionPending = false

    /**
     * 记录关闭面板时因投屏会话在途而被推迟的 `stopDiscovery()` 请求。
     * 会话结果到达后由 [stopDiscoveryAfterSession] 补停设备发现，防止状态残留导致后续无法重新发起发现。
     */
    private var castStopDiscoveryDeferred = false

    /** 缓存的变体清单判据（`shouldShowPicker` 每次重组都算一遍没必要） */
    var showQualityEntry: Boolean = false
        private set

    /** 已知主机集合从源清单现算（清单是编译期常量且规模小，缓存反而要处理失效） */
    private fun guardUrl(url: String): UrlGuard.Result =
        UrlGuard.checkPlayUrl(url, UrlGuard.hostsOf(CmsSources.apiHosts()))

    /**
     * 第一步：解析地址（分享页 → m3u8 → 主列表下钻）+ 可达性探测 + 自动换线。
     */
    fun resolveUrl() {
        viewModelScope.launch {
            val raw = currentUrl
            if (params.localFile && raw.startsWith("file://", ignoreCase = true)) {
                PlaybackProbe.note("local-file-play", "len=${raw.length}")
                resolvedUrl = raw
                resolvedHeaders = ""
                startedUrl = ""
                startedHeaders = ""
                urlReady = true
                state = state.copy(status = "正在准备…", errMsg = "")
                refreshCastability()
                startEngine()
                return@launch
            }
            val switching = currentUrl != params.url
            val src = CmsSources.byKey(params.source)
            if (src != null && !capsOf(src).token && !src.playGap.isNullOrEmpty()) {
                PlaybackProbe.note("playGap-hit", "source=${src.key}")
                state = state.copy(errMsg = PLAYBACK_UNAVAILABLE_TEXT, status = "")
                return@launch
            }
            val tokenNeedsSwap = src != null && capsOf(src).token &&
                (switching || params.headersJson.isEmpty())
            val alreadyResolved = !tokenNeedsSwap && (
                (!switching && params.headersJson.isNotEmpty()) ||
                    !HlsUtil.isSharePage(raw)
                )
            if (alreadyResolved) {
                PlaybackProbe.note(
                    "resolve-skip-already-resolved",
                    "switching=$switching headers=${params.headersJson.isNotEmpty()} " +
                        "isShare=${HlsUtil.isSharePage(raw)} len=${raw.length}",
                )
                val gate0 = guardUrl(raw)
                if (!gate0.allowed) {
                    state = state.copy(errMsg = gate0.notice, status = "")
                    return@launch
                }
                resolvedUrl = raw
                resolvedHeaders = if (switching) "" else params.headersJson
                startedUrl = ""
                startedHeaders = ""
                urlReady = true
                state = state.copy(status = "正在准备…")
                refreshCastability()
                startEngine()
                startBackgroundVariantsIfWanted(raw, fromSource = false)
                return@launch
            }

            com.dengying.player.player.PlaybackProbe.note(
                "resolve-enter",
                "len=${raw.length} source=${params.source} vodId=${params.vodId} switching=$switching",
            )
            if (!tokenNeedsSwap) {
                val gate = guardUrl(raw)
                if (!gate.allowed) {
                    com.dengying.player.player.PlaybackProbe.note("SEC005-reject", "verdict=${gate.verdict}")
                    state = state.copy(errMsg = gate.notice, status = "")
                    return@launch
                }
            }
            resolvedUrl = raw
            startedUrl = ""
            startedHeaders = ""
            state = state.copy(status = "正在解析播放地址…")

            if (src != null && capsOf(src).token) {
                try {
                    val r = repo.resolveSourcePlay(src, params.vodId, raw, params.lineFrom)
                    PlaybackProbe.note(
                        "token-swap",
                        "src=${src.key} inLen=${raw.length} outLen=${r.url.length} " +
                            "headers=${r.headers.isNotEmpty()} preview=${r.previewOnly}",
                    )
                    if (r.url.isNotEmpty()) {
                        val g2 = guardUrl(r.url)
                        if (!g2.allowed) {
                            state = state.copy(errMsg = g2.notice, status = "")
                            return@launch
                        }
                        resolvedUrl = r.url
                        resolvedHeaders = r.headers
                    } else {
                        if (!src.playGap.isNullOrEmpty()) {
                            state = state.copy(errMsg = PLAYBACK_UNAVAILABLE_TEXT, status = "")
                            return@launch
                        }
                    }
                } catch (e: Exception) {
                    Log.w("DY/Player", "source resolve ${src.key} failed")
                }
                if (!resolvedUrl.startsWith("http")) {
                    PlaybackProbe.note("token-swap-empty", "src=${src.key} inLen=${raw.length}")
                    state = state.copy(status = "正在寻找可用线路…")
                    if (autoSwitchLine()) return@launch
                    state = state.copy(
                        status = "",
                        errMsg = "该集在当前线路解析失败，请换条线路或稍后重试",
                    )
                    return@launch
                }
            }

            try {
                val fromSource = resolvedHeaders.isNotEmpty()

                val isSharePage = HlsUtil.isSharePage(resolvedUrl)

                if (!fromSource && isSharePage) {
                    PlaybackProbe.note("before-resolveSharePage", "urlLen=${resolvedUrl.length}")
                    val outcome = HlsUtil.resolvePlayUrlOrFail(resolvedUrl)
                    PlaybackProbe.note(
                        "after-resolveSharePage",
                        "resolved=${outcome.resolved} len=${outcome.url.length}",
                    )
                    if (!outcome.resolved) {
                        val facts = HlsUtil.inspectSharePage(resolvedUrl)
                        PlaybackProbe.note(
                            "sharePage-unresolved",
                            "htmlLen=${facts.htmlLen} m3u8=${facts.hasM3u8} mp4=${facts.hasMp4} " +
                                "iframe=${facts.hasIframe} playerKw=${facts.hasPlayerKeyword} " +
                                "script=${facts.hasScript}",
                        )
                        if (isDebug) {
                            PlaybackProbe.dumpSharePage(resolvedUrl)
                        }
                        state = state.copy(status = "正在寻找可用线路…")
                        if (autoSwitchLine()) return@launch
                        state = state.copy(
                            status = "",
                            errMsg = "该线路地址解析失败，候选线路均不可用",
                        )
                        return@launch
                    }
                    resolvedUrl = outcome.url
                } else {
                    PlaybackProbe.note(
                        "skip-resolveSharePage",
                        "fromSource=$fromSource isSharePage=$isSharePage",
                    )
                }

                if (fromSource) {
                    urlReady = true
                    state = state.copy(status = "正在准备…")
                    refreshCastability()
                    startEngine()
                    startBackgroundVariantsIfWanted(resolvedUrl, fromSource = true)
                    return@launch
                }

                PlaybackProbe.note("probe-deferred-start", "urlLen=${resolvedUrl.length}")
                state = state.copy(status = "正在准备…")
                urlReady = true
                refreshCastability()
                startEngine()
                startBackgroundProbe()
                startBackgroundVariantsIfWanted(resolvedUrl, fromSource = false)
                return@launch
            } catch (e: Exception) {
                PlaybackProbe.note(
                    "resolve-exception",
                    "${e::class.simpleName ?: "Exception"}: ${e.message?.take(120)}",
                )
                urlReady = true
                state = state.copy(status = "正在准备…")
                refreshCastability()
                startEngine()
                startBackgroundVariantsIfWanted(raw, fromSource = false)
            }
        }
    }

    /**
     * 异步执行后台线路可达性探测，不阻塞起播流程。
     * 探测结果缓存在 [lastProbe] 中供 [switchLineOnPlaybackError] 辅助归因，异常时静默忽略。
     */
    private fun startBackgroundProbe() {
        viewModelScope.launch {
            val url = resolvedUrl
            try {
                val t0 = Clock.nowMs()
                val probe = kotlinx.coroutines.withContext(ioDispatcher) {
                    HlsUtil.probeReachability(url)
                }
                lastProbe = probe
                PlaybackProbe.note(
                    "bg-probe",
                    "elapsed=${Clock.nowMs() - t0} m3u8=${probe.m3u8Ok} " +
                        "seg=${probe.segOk} host=${probe.segHost}",
                )
            } catch (e: Exception) {
                PlaybackProbe.note("bg-probe-failed", e::class.simpleName ?: "Exception")
            }
        }
    }

    /** 最近一次后台探测结果（诊断用，不参与起播准入） */
    private var lastProbe: HlsUtil.ReachResult? = null

    /** 判据与调度的分离：非 m3u8 且非换链来源时不抓，省一次必然超时的往返 */
    private fun startBackgroundVariantsIfWanted(url: String, fromSource: Boolean) {
        val wants = HlsVariants.wantsVariants(url, fromSource)
        if (!wants) {
            PlaybackProbe.note("skip-loadVariants", "not-m3u8")
            return
        }
        startBackgroundVariants(url)
    }

    /**
     * 在起播后异步抓取清晰度变体清单，避免阻塞首帧解码。
     * 结果返回时若当前剧集或地址已变更则丢弃，防止旧集档位覆盖当前剧集。
     */
    private fun startBackgroundVariants(url: String) {
        viewModelScope.launch {
            val epIndex = state.curEpIndex
            try {
                val t0 = Clock.nowMs()
                val variants = kotlinx.coroutines.withContext(ioDispatcher) {
                    HlsUtil.loadVariants(url)
                }
                PlaybackProbe.note(
                    "bg-variants",
                    "elapsed=${Clock.nowMs() - t0} count=${variants.size}",
                )
                if (HlsVariants.isStale(url, resolvedUrl) || epIndex != state.curEpIndex) {
                    PlaybackProbe.note("bg-variants-stale", "urlChanged=${HlsVariants.isStale(url, resolvedUrl)}")
                    return@launch
                }
                variantsEpIndex = epIndex
                showQualityEntry = HlsVariants.shouldShowPicker(variants)
                state = state.copy(
                    variants = variants,
                    selectedVariant = variants.firstOrNull()?.url ?: "",
                )
            } catch (e: Exception) {
                PlaybackProbe.note("bg-variants-failed", e::class.simpleName ?: "Exception")
            }
        }
    }

    /**
     * 播放器发生不可恢复错误时触发自动换线。
     * 单次播放会话内最多执行一轮自动换线，换线后仍失败则展示错误提示；手动换集、换档或重试时会重置该限制。
     */
    private fun switchLineOnPlaybackError(headerUnsupported: Boolean = false) {
        if (switchTried) {
            PlaybackProbe.note("switch-already-tried")
            return
        }
        switchTried = true
        viewModelScope.launch {
            PlaybackProbe.note("auto-switch-on-error")
            val ok = autoSwitchLine()
            if (!ok) {
                state = state.copy(
                    status = "",
                    errMsg = if (headerUnsupported) {
                        com.dengying.player.playback.PlaybackHeaderPolicy.UNSUPPORTED_ERROR
                    } else {
                        "该线路不可播，候选线路均不可用"
                    },
                )
            }
        }
    }

    /**
     * 本次播放会话是否已自动换过线。
     *
     * 只在用户显式动作（换集/换档/重试）时重置，给出一条明确的恢复路径。
     */
    private var switchTried = false

    /**
     * 按同源其他线路至跨源同名资源的顺序尝试自动换线。
     * 每个候选均需通过解析与可达性探测链路。
     *
     * @return 找到可用线路并更新 `resolvedUrl` 后返回 `true`，否则返回 `false`
     */
    private suspend fun autoSwitchLine(): Boolean {
        val candidates = ArrayList<String>()

        val cur = CmsSources.byKey(params.source)
        val sameSrcToken = cur != null && capsOf(cur).token
        for (u in params.altUrls) {
            if (u.isEmpty() || u == currentUrl) continue
            if (sameSrcToken && cur != null) {
                val r = repo.resolveSourcePlay(cur, params.vodId, u, params.lineFrom)
                if (r.url.isNotEmpty() &&
                    !com.dengying.player.playback.PlaybackHeaderPolicy.headersUnsupported(r.headers, engine)
                ) {
                    candidates += r.url
                }
            } else {
                candidates += u
            }
        }

        val vodName = params.vodName
        if (vodName.isNotEmpty() && params.source.isNotEmpty()) {
            state = state.copy(status = "正在寻找备用线路…")
            val alts = repo.findAltSources(repo.allSources(), params.source, vodName)
                .filter { it.sourceKey != params.source }
            for (alt in alts) {
                val src = CmsSources.byKey(alt.sourceKey) ?: continue
                val u = repo.fetchAltPlayUrl(src, alt.vodId, state.curEpIndex)
                if (u.isNotEmpty()) candidates += u
            }
        }

        var i = 0
        for (cand in candidates) {
            i++
            state = state.copy(status = "自动切换线路 $i/${candidates.size}…")
            try {
                val curUrl = HlsUtil.resolvePlayUrl(cand)
                val p2 = HlsUtil.probeReachability(curUrl)
                PlaybackProbe.note(
                    "switch-probe",
                    "i=$i/${candidates.size} m3u8=${p2.m3u8Ok} seg=${p2.segOk}",
                )
                if (p2.m3u8Ok) {
                    resolvedUrl = curUrl
                    urlReady = true
                    state = state.copy(
                        status = "正在准备…",
                        errMsg = "",
                        prepared = false,
                        buffering = false,
                    )
                    refreshCastability()
                    startEngine()
                    return true
                }
            } catch (e: Exception) {
            }
        }
        return false
    }

    fun attachEngine() {
        if (cleared) return
        if (engine != null) return
        bindEngine(engineHost.engine())
    }

    /**
     * 幂等启动播放器起播流程。
     * 以 `startedUrl` 记录已交付引擎的地址作为幂等判据，并使用 `starting` 短临界区配合 `try/finally` 防止重入。
     */
    private fun startEngine() {
        if (cleared) return
        if (!urlReady) return
        if (engine == null) {
            attachEngine()
        }
        val eng = engine ?: run {
            PlaybackProbe.note("startEngine-no-engine")
            return
        }
        engineHost.pauseEnginesExcept(eng)

        if (startedUrl == resolvedUrl) {
            val pending = consumePendingResume()
            if (pending > 0L) eng.seekTo(pending)
            PlaybackProbe.note(
                "startEngine-skip-setMedia-resume-play",
                "pending=$pending",
            )
            eng.play()
            return
        }
        if (starting) {
            PlaybackProbe.note("startEngine-skip-inflight")
            return
        }

        val targetUrl = resolvedUrl
        val targetHeaders = resolvedHeaders
        val resume = resumePositionOrZero()
        starting = true
        val startId = ++startSeq
        viewModelScope.launch {
            try {
                state = state.copy(status = "正在初始化播放器…")
                PlaybackProbe.note(
                    "startEngine",
                    "urlLen=${targetUrl.length} headers=${targetHeaders.isNotEmpty()} resume=$resume",
                )
                com.dengying.player.data.cache.MediaCache.warmUp()
                if (cleared || resolvedUrl != targetUrl) {
                    PlaybackProbe.note("startEngine-aborted-url-changed", "len=${targetUrl.length}")
                    return@launch
                }
                if (com.dengying.player.playback.PlaybackHeaderPolicy.headersUnsupported(targetHeaders, eng)) {
                    PlaybackProbe.note("player-headers-unsupported", "len=${targetHeaders.length}")
                    state = state.copy(noticeMsg = com.dengying.player.playback.PlaybackHeaderPolicy.UNSUPPORTED_NOTICE)
                    clearNoticeLater()
                }
                eng.setMedia(targetUrl, targetHeaders, resume)
                eng.setSpeed(state.speed)
                eng.play()
                startedUrl = targetUrl
                startedHeaders = targetHeaders
                com.dengying.player.playback.PlaybackSession.registerPlayback(
                    url = targetUrl,
                    headers = targetHeaders,
                    title = state.title,
                    vodName = params.vodName,
                    vodId = params.vodId,
                    source = params.source,
                    vodUri = params.vodUri,
                    episodeIndex = state.curEpIndex,
                    episodeName = currentEpName,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaybackProbe.note("startEngine-exception", "${e::class.simpleName ?: "Exception"}: ${e.message?.take(120)}")
                if (!cleared) state = state.copy(status = "", errMsg = "播放器初始化失败，请重试")
            } finally {
                if (startSeq == startId) starting = false
                if (!cleared && urlReady && resolvedUrl.isNotEmpty() && resolvedUrl != targetUrl) {
                    PlaybackProbe.note("startEngine-restart-latest", "len=${resolvedUrl.length}")
                    startEngine()
                }
            }
        }
    }

    /** 起播代际（见 [startEngine] 的 finally，防止旧起播复位新起播的 starting） */
    private var startSeq: Long = 0L

    /**
     * 当前已交给播放器的地址。
     *
     * 换集/换档时会被重置（那时地址变了，需要重新 setMedia）。
     */
    private var startedUrl: String = ""

    /** 与 [startedUrl] 成对：真正交给引擎的请求头。回退时必须一起恢复，不能只还地址。 */
    private var startedHeaders: String = ""

    /**
     * 当前剧集的解析入口地址。
     * 初始值为路由传入地址，换集时同步更新为目标剧集地址（如 token 换链令牌）供 [resolveUrl] 解析。
     */
    private var currentUrl: String = params.url

    /** 当前集名：会话登记 / 历史落盘 / 标题都用它，换集后不再等于 `params.episodeName` */
    private var currentEpName: String = params.episodeName

    /** 当前集的显式起播位置：首集=路由 startAtMs，换集后=0（新集从头播） */
    private var epStartAtMs: Long = params.startAtMs

    /** 换集后置 true：本次起播由用户显式换集触发，不读历史续播点（历史按影片存，不分集） */
    private var resumeSuppressed: Boolean = false

    /** 按影片、线路与集数精确恢复历史续播位置，避免跨集误跳。 */
    /**
     * 计算传给引擎 `setMedia` 的初始起播位置（毫秒）。
     * 优先使用换档暂存进度 [pendingResumeMs]，其次使用路由显式传入的 [PlayerParams.startAtMs]，未指定时返回 `0` 并由 [restorePosition] 在就绪后异步 seek。
     */
    private fun resumePositionOrZero(): Long {
        val pending = consumePendingResume()
        return if (pending > 0L) pending else epStartAtMs
    }

    private fun restorePosition() {
        val load = if (resumeSuppressed) {
            ResumeRestore.Load(false, "episode-switch")
        } else {
            ResumeRestore.shouldLoad(
                startAtMs = epStartAtMs,
                vodId = params.vodId,
                source = params.source,
                alreadyRequested = resumeRestoreRequested,
            )
        }
        PlaybackProbe.note(
            "resume-restore-check",
            "startAtMs=$epStartAtMs vodId=${params.vodId} source=${params.source} " +
                "requested=$resumeRestoreRequested manualSeek=$manualSeekOccurred " +
                "suppressed=$resumeSuppressed load=${load.shouldLoad} why=${load.reason}",
        )
        if (!load.shouldLoad) return
        resumeRestoreRequested = true
        viewModelScope.launch {
            val pos = store.getEpisodePosition(params.vodId, params.source, state.curEpIndex)
            val apply = ResumeRestore.apply(pos, manualSeekOccurred)
            if (apply.shouldSeek) {
                PlaybackProbe.note("resume-restore", "ep=${state.curEpIndex} pos=${apply.targetMs}")
                engine?.seekTo(apply.targetMs)
            }
        }
    }

    /** 持久化当前观看进度；若写入失败则更新错误提示，确保续播失败状态对用户可见。 */
    private suspend fun persistHistory() {
        if (params.vodId == 0L || params.source.isEmpty()) return
        val pos = state.curTime
        if (!HistoryWritePolicy.shouldWrite(pos, lastSavedPositionMs)) return
        val item = HistoryItem(
            vod_id = params.vodId,
            vod_name = params.vodName.ifEmpty { state.title },
            vod_pic = params.vodPic,
            source = params.source,
            vod_uri = params.vodUri,
            episodeIndex = state.curEpIndex,
            episodeName = currentEpName,
            position = pos,
            duration = state.totalTime,
            updateTime = Clock.nowMs(),
        )
        val ok = store.saveHistory(item)
        if (ok) {
            lastSavedPositionMs = pos
        } else {
            state = state.copy(errMsg = state.errMsg.ifEmpty { "本地存储不可用，观看记录未保存" })
        }
        PlaybackProbe.note(
            "history-save",
            "vod=${params.vodId} source=${params.source} ep=${state.curEpIndex} pos=$pos result=${if (ok) "ok" else "fail"}",
        )
    }

    /** 在暂停播放时补写一次观看历史；若进度处于 3 秒门槛内或位置未变化则跳过写入。 */
    private fun saveHistoryOnPause() {
        if (!HistoryWritePolicy.shouldWrite(state.curTime, lastSavedPositionMs)) return
        viewModelScope.launch { persistHistory() }
    }

    fun togglePlay() {
        if (state.castHandshaking) {
            state = state.copy(castMsg = "投屏握手中，请稍候")
            return
        }
        if (state.castConnected) {
            toggleCastPlay()
            return
        }
        val e = engine ?: return
        if (state.isPlaying) {
            e.pause()
        } else {
            engineHost.pauseEnginesExcept(e)
            e.play()
        }
    }

    /**
     * 切换投屏态下的播放与暂停状态，并维护本地单调时钟进度基准。
     *
     * 暂停时冻结当前推算位置 [castPausedAtMs]，恢复播放时以冻结位置作为新起点。
     */
    private fun toggleCastPlay() {
        val now = castNowMs()
        if (state.castPaused) {
            if (!castController.resume()) {
                state = state.copy(castMsg = remoteUnsupportedMsg)
                return
            }
            if (castPausedAtMs >= 0L) {
                castBasePosMs = castPositionMs()
                castBaseAtMs = now
                castPausedAtMs = -1L
            }
            state = state.copy(castPaused = false, isPlaying = true, castMsg = "已恢复投屏播放")
        } else {
            val pos = castPositionMs()
            if (!castController.pause()) {
                state = state.copy(castMsg = remoteUnsupportedMsg)
                return
            }
            castPausedAtMs = now
            state = state.copy(curTime = pos, castPaused = true, isPlaying = false, castMsg = "已暂停投屏播放")
        }
    }

    fun onDragStart() {
        if (state.castHandshaking) return
        manualSeekOccurred = true
        state = state.copy(dragging = true, dragValue = state.curTime)
    }

    fun onDrag(value: Long) {
        if (state.castHandshaking) return
        manualSeekOccurred = true
        state = state.copy(dragValue = value)
    }

    /** 结束进度条或手势拖动，触发单次 seek 并恢复读取真实播放进度。 */
    fun onDragEnd() {
        if (state.castHandshaking) {
            state = state.copy(dragging = false)
            return
        }
        manualSeekOccurred = true
        if (state.castConnected) seekCastTo(state.dragValue) else engine?.seekTo(state.dragValue)
        state = state.copy(dragging = false, curTime = state.dragValue)
    }

    /** 手势滑动 seek 的起始进度（毫秒），与进度条拖动共用 `dragging` 与 `dragValue` 状态以避免互斥冲突。 */
    private var seekStartMs = 0L

    /**
     * 已提交但尚未由引擎确认的 seek 目标进度（毫秒），`0` 表示无待生效请求。
     *
     * 配合 `SeekPreview.shouldAdoptEnginePosition` 防止缓冲期间进度条回跳到旧位置。
     */
    private var pendingSeekTargetMs = 0L

    /** 滑动 seek 开始：记下起点，进入拖动态 */
    fun onSeekStart() {
        if (state.castHandshaking) return
        manualSeekOccurred = true
        seekStartMs = state.curTime
        cancelHide()
        state = state.copy(
            dragging = true,
            seeking = true,
            seekStartMs = seekStartMs,
            dragValue = state.curTime,
            seekTarget = state.curTime,
            controlsVisible = true,
        )
        PlaybackProbe.note("seek-start", "from=${state.curTime} controls=shown")
    }

    /**
     * 根据手势滑动位移更新 seek 预览进度，待拖动结束时再提交实际 seek。
     *
     * @param deltaX 累计横向位移（像素）
     * @param viewWidth 画面宽度（像素）
     */
    fun onSeekDrag(deltaX: Float, viewWidth: Float) {
        if (params.live) return
        if (viewWidth <= 0f || state.totalTime <= 0) return
        val target = SeekPreview.targetOf(
            fromMs = seekStartMs,
            deltaX = deltaX,
            viewWidth = viewWidth,
            totalMs = state.totalTime,
        )
        state = state.copy(dragValue = target, seekTarget = target)
    }

    /** 松手：真正 seek 并复位拖动/滑动态 */
    fun onSeekCommit() {
        if (state.castHandshaking) {
            onSeekCancel()
            return
        }
        val target = state.dragValue
        if (state.castConnected) {
            seekCastTo(target)
        } else {
            engine?.seekTo(target)
            pendingSeekTargetMs = target
        }
        PlaybackProbe.note("seek-commit", "target=$target delta=${target - seekStartMs} cast=${state.castConnected}")
        state = state.copy(
            dragging = false,
            seeking = false,
            curTime = target,
            seekTarget = target,
        )
        scheduleHide()
    }

    /** 手势取消（被父容器拦截等）：放弃本次 seek，回到原位置 */
    fun onSeekCancel() {
        PlaybackProbe.note("seek-cancel")
        pendingSeekTargetMs = 0L
        state = state.copy(
            dragging = false,
            seeking = false,
            dragValue = seekStartMs,
            seekTarget = seekStartMs,
        )
    }

    /** 长按加速前的倍速；null = 当前没有进行中的长按加速。 */
    private var boostPrevSpeed: Float? = null

    /**
     * 长按画面任意位置：临时切到设置里的长按倍速。
     *
     * 重复调用幂等；松手由 [endBoost] 恢复进入前的速度。
     */
    fun beginBoost() {
        if (boostPrevSpeed != null) return
        val from = state.speed
        val target = PlaybackPrefs.boostSpeed
        boostPrevSpeed = from
        state = state.copy(speed = target, showSpeedSheet = false)
        engine?.setSpeed(target)
        cancelHide()
        PlaybackProbe.note("gesture-boost-start", "from=$from to=$target")
    }

    fun endBoost() {
        val from = boostPrevSpeed ?: return
        boostPrevSpeed = null
        setSpeed(from)
        PlaybackProbe.note("gesture-boost-end", "to=$from")
    }

    /** 设置当前播放会话的倍速，不跨集持久化。 */
    fun setSpeed(v: Float) {
        state = state.copy(speed = v, showSpeedSheet = false)
        engine?.setSpeed(v)
        scheduleHide()
    }

    fun toggleSpeedSheet() {
        state = state.copy(showSpeedSheet = !state.showSpeedSheet, showQualitySheet = false)
        if (state.showSpeedSheet) cancelHide() else scheduleHide()
    }

    fun toggleQualitySheet() {
        state = state.copy(showQualitySheet = !state.showQualitySheet, showSpeedSheet = false)
        if (state.showQualitySheet) cancelHide() else scheduleHide()
    }

    /** 返回当前选中的清晰度档位标签。 */
    fun qualityLabel(): String {
        val v = state.variants.firstOrNull { it.url == state.selectedVariant }
            ?: state.variants.firstOrNull()
        return v?.let { HlsVariants.variantLabel(it) } ?: ""
    }

    /**
     * 切换清晰度档位，探测目标地址可用后重建引擎并保留当前播放进度。
     *
     * 若新档位不可达则保留原档位并提示用户，不静默回退。
     */
    fun applyQuality(url: String) {
        if (url.isEmpty() || url == state.selectedVariant) return
        if (variantsEpIndex != -1 && variantsEpIndex != state.curEpIndex) {
            PlaybackProbe.note(
                "quality-reject-stale-episode",
                "variantEp=$variantsEpIndex curEp=${state.curEpIndex}",
            )
            return
        }
        if (state.variants.isNotEmpty() && state.variants.none { it.url == url }) {
            PlaybackProbe.note("quality-reject-unknown-variant", "len=${url.length}")
            return
        }
        qualitySwitchJob?.cancel()
        val seq = ++qualitySwitchSeq
        switchTried = false
        val keep = state.curTime
        val keepTotal = state.totalTime
        val previousUrl = startedUrl
        val previousHeaders = startedHeaders
        val previousVariant = state.selectedVariant
        state = state.copy(
            showQualitySheet = false,
            selectedVariant = url,
            status = "正在切换清晰度…",
            errMsg = "",
        )

        qualitySwitchJob = viewModelScope.launch {
            engineHost.surfaceInactive()
            try {
                bindEngine(null)
                urlReady = false
                state = state.copy(prepared = false, buffering = false)

                val reachable = try {
                    val probe = probeReachability(url)
                    probe.m3u8Ok && (probe.segOk || probe.segHost.isEmpty())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    PlaybackProbe.note("quality-probe-failed", e::class.simpleName ?: "Exception")
                    false
                }
                ensureActive()
                if (cleared || seq != qualitySwitchSeq) {
                    PlaybackProbe.note("quality-switch-stale", "seq=$seq latest=$qualitySwitchSeq")
                    return@launch
                }

                if (reachable) {
                    resolvedUrl = url
                    state = state.copy(curTime = keep, totalTime = 0, prepared = false, status = "")
                    urlReady = true
                    pendingResumeMs = keep
                } else if (previousUrl.isEmpty()) {
                    state = state.copy(
                        selectedVariant = previousVariant,
                        curTime = keep,
                        totalTime = keepTotal,
                        prepared = false,
                        status = "正在准备…",
                        errMsg = "",
                    )
                    resolveUrl()
                } else {
                    resolvedUrl = previousUrl
                    resolvedHeaders = previousHeaders
                    urlReady = true
                    pendingResumeMs = keep
                    state = state.copy(
                        selectedVariant = previousVariant,
                        curTime = keep,
                        totalTime = keepTotal,
                        prepared = true,
                        status = "",
                        errMsg = "",
                        buffering = false,
                        noticeMsg = "该清晰度暂时不可用，已回退原档位",
                    )
                    clearNoticeLater()
                }
                startEngine()
            } finally {
                if (!cleared) engineHost.surfaceActive()
            }
        }
    }

    /** 换档 Job：新换档/换集都要先取消它，旧探测结果不得覆盖新选择。 */
    private var qualitySwitchJob: Job? = null

    /** 换档代际：兜底丢弃"已取消但探测仍返回"的旧结果。 */
    private var qualitySwitchSeq: Long = 0L

    private var noticeJob: Job? = null

    /** 轻提示自动消失；常驻错误浮层只用于真正不可恢复的失败。 */
    private fun clearNoticeLater() {
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(3_000)
            if (state.noticeMsg.isNotEmpty()) state = state.copy(noticeMsg = "")
        }
    }

    /** 换档/换集后待恢复的进度（引擎重建时塞给 setMedia） */
    private var pendingResumeMs: Long = 0
    /** 历史续播点每集只恢复一次；重缓冲后的 READY 不得覆盖用户的新 seek。 */
    private var resumeRestoreRequested: Boolean = false
    private var manualSeekOccurred: Boolean = false

    /** 取出并清空待恢复进度；只应由起播路径调用。 */
    private fun consumePendingResume(): Long {
        val v = pendingResumeMs
        pendingResumeMs = 0
        return v
    }

    fun hasEp(offset: Int): Boolean {
        if (params.epUrls.isEmpty()) return false
        val t = state.curEpIndex + offset
        return t >= 0 && t < params.epUrls.size
    }

    /**
     * 处理本集播放完成事件：先落盘完播进度，再按连播开关与剧集列表决定是否切至下一集。
     *
     * 必须在切集前完成历史落盘，避免写入新集序号。
     */
    private suspend fun onCompleted() {
        state = state.copy(curTime = if (state.totalTime > 0) state.totalTime else state.curTime)
        persistHistory()
        if (!state.autoNext) return
        if (!hasEp(1)) return
        switchEpisode(1)
    }

    /** 切换到相邻剧集：落盘当前集进度、释放旧引擎并启动新播放会话。 */
    fun switchEpisode(offset: Int) {
        if (!hasEp(offset)) return
        switchTried = false
        val target = state.curEpIndex + offset
        if (params.epUrls.getOrNull(target).isNullOrEmpty()) {
            state = state.copy(errMsg = "该集地址缺失，请换条线路试试", status = "")
            return
        }
        viewModelScope.launch {
            qualitySwitchJob?.cancel()
            qualitySwitchSeq++
            persistHistory()
            engineHost.surfaceInactive()
            bindEngine(null)
            starting = false
            urlReady = false

            val epUrl = params.epUrls[target]
            val epName = params.epNames.getOrElse(target) { "" }
            currentUrl = epUrl
            currentEpName = epName
            epStartAtMs = 0
            resumeSuppressed = true
            state = state.copy(
                errMsg = "",
                prepared = false,
                curTime = 0,
                totalTime = 0,
                curEpIndex = target,
                title = if (params.vodName.isNotEmpty()) "${params.vodName} $epName" else epName,
                buffering = false,
                variants = emptyList(),
                selectedVariant = "",
                showQualitySheet = false,
            )
            showQualityEntry = false
            lastSaveTick = 0
            lastSavedPositionMs = -1L
            resolvedUrl = epUrl
            resolvedHeaders = ""
            startedUrl = ""
            startedHeaders = ""
            pendingResumeMs = 0
            resumeRestoreRequested = false
            manualSeekOccurred = false
            resolveUrl()
        }
    }

    fun setAutoNext(on: Boolean) {
        state = state.copy(autoNext = on)
        viewModelScope.launch { store.setAutoNext(on) }
    }

    fun toggleControls() {
        state = state.copy(controlsVisible = !state.controlsVisible)
        if (!state.controlsVisible) {
            state = state.copy(showSpeedSheet = false, showQualitySheet = false)
            cancelHide()
        } else {
            scheduleHide()
        }
    }

    fun scheduleHide() {
        cancelHide()
        hideTimerJob = viewModelScope.launch {
            delay(4000)
            if (state.dragging || state.seeking) {
                PlaybackProbe.note("hide-skip", "dragging=${state.dragging} seeking=${state.seeking}")
                return@launch
            }
            state = state.copy(controlsVisible = false, showSpeedSheet = false, showQualitySheet = false)
        }
    }

    private fun cancelHide() {
        hideTimerJob?.cancel()
        hideTimerJob = null
    }

    /** 重试：区分失败阶段——解析/探测失败重走全链路；播放器错误只重建引擎 */
    fun retry() {
        qualitySwitchJob?.cancel()
        qualitySwitchSeq++
        switchTried = false
        state = state.copy(errMsg = "", status = "正在重试…", prepared = false)
        viewModelScope.launch {
            engineHost.surfaceInactive()
            bindEngine(null)
            startedUrl = ""
            startedHeaders = ""
            if (urlReady) startEngine() else resolveUrl()
        }
    }

    /**
     * 基于 [CastUtil] 重新计算当前播放源与投屏通道的可用性。
     *
     * `castEnabled` 仅反映源与通道是否就绪，不包含连接中状态；通道不可用时禁用入口并给出原因。
     */
    private fun refreshCastability() {
        val fromChain = resolvedHeaders.isNotEmpty() || params.source.isNotEmpty()
        val c = CastUtil.decideCastability(resolvedUrl, resolvedHeaders.isNotEmpty(), fromChain)
        val sourceEnabled = CastUtil.isCastEntryEnabled(c)
        val channelAvailable = castController.isAvailable()
        state = state.copy(
            castEnabled = sourceEnabled && channelAvailable,
            castBlockReason = when {
                !sourceEnabled -> CastUtil.castBlockText(c.reason)
                !channelAvailable -> "投屏不可用：请确认手机与电视连接在同一 Wi-Fi"
                else -> ""
            },
            castLink = c.kind,
        )
        if (pendingAutoCastSheet && state.castEnabled) {
            pendingAutoCastSheet = false
            PlaybackProbe.note("cast-auto-open", "ep=${params.episodeIndex}")
            onCastClick()
        }
    }

    /**
     * 响应投屏按钮点击：已连接时停止投屏并回落本机播放，未连接时开始发现设备并展开选择面板。
     *
     * 若投屏通道不可用则执行兜底拦截，防止外部路径触发无效操作。
     */
    fun onCastClick() {
        pendingAutoCastSheet = false
        refreshCastability()
        com.dengying.player.player.PlaybackProbe.note(
            "cast-click",
            "enabled=${state.castEnabled} connected=${state.castConnected} " +
                "avail=${castController.isAvailable()} urlLen=${resolvedUrl.length} " +
                "headers=${resolvedHeaders.isNotEmpty()} fromChain=${params.source.isNotEmpty()} " +
                "block=${state.castBlockReason}",
        )
        if (state.castConnected) {
            stopCast()
            return
        }
        if (castSessionPending || state.castHandshaking) {
            castController.abortPendingSession()
            castSessionPending = false
            castStopDiscoveryDeferred = false
            state = state.copy(castHandshaking = false, castConnected = false, castPaused = false)
        }
        if (!state.castEnabled || !castController.isAvailable()) {
            state = state.copy(
                castMsg = CastUtil.castFailureText(
                    CastUtil.classifyCastFailure(CastUtil.Stage.Precheck, hasAddress = resolvedUrl.isNotEmpty()),
                ),
            )
            return
        }
        state = state.copy(
            showCastSheet = true,
            castMsg = "",
            castDevices = emptyList(),
            castDiscoveryTimedOut = false,
        )
        startCastDiscoveryTimeout()
        castController.startDiscovery(
            onDevices = { devices ->
                if (!cleared) {
                    if (devices.isNotEmpty()) cancelCastDiscoveryTimeout()
                    state = state.copy(castDevices = devices)
                }
            },
            onState = { event -> if (!cleared) onCastEvent(event) },
        )
    }

    /** 启动本轮设备发现的超时计时协程，并在重新搜索、选定设备或关闭面板时取消。 */
    private fun startCastDiscoveryTimeout() {
        castDiscoverJob?.cancel()
        castDiscoverJob = viewModelScope.launch {
            delay(CAST_DISCOVERY_TIMEOUT_MS)
            if (cleared) return@launch
            if (state.showCastSheet && state.castDevices.isEmpty() && !state.castConnected) {
                state = state.copy(castDiscoveryTimedOut = true)
                PlaybackProbe.note("cast-discovery-timeout", "ms=$CAST_DISCOVERY_TIMEOUT_MS")
            }
        }
    }

    private fun cancelCastDiscoveryTimeout() {
        castDiscoverJob?.cancel()
        castDiscoverJob = null
        if (state.castDiscoveryTimedOut) state = state.copy(castDiscoveryTimedOut = false)
    }

    /** 处理用户在投屏面板中选定目标设备的操作。 */
    fun onCastDeviceSelected(deviceId: String) {
        if (!state.castEnabled) return
        cancelCastDiscoveryTimeout()
        if (castSessionPending || state.castHandshaking) {
            castController.abortPendingSession()
            castSessionPending = false
            castStopDiscoveryDeferred = false
            state = state.copy(castHandshaking = false, castConnected = false, castPaused = false)
        }
        val ok = castController.selectDevice(deviceId)
        if (!ok) {
            onCastFailure(CastUtil.Stage.Link, hasAddress = resolvedUrl.isNotEmpty())
            return
        }
        castSessionPending = true
        state = state.copy(castMsg = "正在连接投屏设备…")
    }

    /**
     * 关闭设备选择面板但不中断已建立的投屏会话。
     *
     * 无握手请求在途时立即停止设备发现；若处于 [castSessionPending] 握手期间，则延迟至连接结果返回后再停止发现，避免过早移除通道监听导致事件丢失。
     */
    fun dismissCastSheet() {
        cancelCastDiscoveryTimeout()
        if (castSessionPending || state.castHandshaking) {
            castStopDiscoveryDeferred = true
        } else {
            castController.stopDiscovery()
        }
        state = state.copy(showCastSheet = false, castDevices = emptyList())
    }

    /**
     * 会话已有结果后再停发现（配合 [dismissCastSheet] 的推迟逻辑）。
     *
     * 没有待办时是空操作，因此可以在每条收尾分支上无条件调用。
     */
    private fun stopDiscoveryAfterSession() {
        castSessionPending = false
        if (!castStopDiscoveryDeferred) return
        castStopDiscoveryDeferred = false
        castController.stopDiscovery()
    }

    /** 停止投屏：结束远端会话，随后由 [CastEvent.Disconnected] 回落本机。 */
    private fun stopCast() {
        state = state.copy(castMsg = "正在断开投屏…")
        castController.endSession()
    }

    /** 来自 [CastController] 的事件统一入口。 */
    private fun onCastEvent(event: CastEvent) {
        when (event) {
            is CastEvent.Connected -> {
                val media = CastMedia(
                    url = resolvedUrl,
                    title = params.title.ifEmpty { state.title },
                    subtitle = currentEpName.ifEmpty { state.title },
                    startPositionMs = state.curTime,
                    contentType = "",
                )
                val accepted = castController.load(media)
                if (!accepted) {
                    onCastFailure(CastUtil.Stage.Link, hasAddress = resolvedUrl.isNotEmpty())
                } else {
                    runCatching { engineHost.pauseEnginesExcept(null) }
                    runCatching { (engine ?: engineHost.peek())?.pause() }
                    state = state.copy(castMsg = "正在投屏…", castHandshaking = true, isPlaying = false)
                }
            }
            is CastEvent.HandoffStarted -> {
                beginCastClock(event.remoteStartMs)
                state = state.copy(
                    castConnected = true,
                    castHandshaking = false,
                    showCastSheet = false,
                    castPaused = false,
                    isPlaying = true,
                    castMsg = "已投屏到电视",
                )
                if (startCastTicker) progressLoop.start()
                castSessionPending = false
                castStopDiscoveryDeferred = false
            }
            is CastEvent.Failed -> onCastFailure(event.stage, event.hasAddress)
            is CastEvent.Disconnected -> onCastDisconnected(event.cause)
        }
    }

    /** 按地址校验、连接链路、远端拉流的优先级分流处理投屏失败。 */
    private fun onCastFailure(stage: CastUtil.Stage, hasAddress: Boolean) {
        cancelCastDiscoveryTimeout()
        if (state.castConnected || state.castHandshaking || castSessionPending) {
            runCatching { castController.abortPendingSession() }
        }
        stopDiscoveryAfterSession()
        val kind = CastUtil.classifyCastFailure(stage, hasAddress)
        castBaseAtMs = -1L
        castBasePosMs = 0L
        castPausedAtMs = -1L
        state = state.copy(
            castMsg = CastUtil.castFailureText(kind),
            showCastSheet = false,
            castConnected = false,
            castHandshaking = false,
            castPaused = false,
        )
    }

    /**
     * 处理投屏断开并回落至本机播放，从投屏当前进度继续播放。
     *
     * 用户主动断开时静默恢复，链路异常断开时额外给出提示；直接复用已挂载的本机引擎 seek 并恢复播放，不重建引擎或清除 `startedUrl`。
     */
    private fun onCastDisconnected(cause: DisconnectCause) {
        cancelCastDiscoveryTimeout()
        val resumeAt = if (castBaseAtMs >= 0L) castPositionMs() else state.curTime
        castBasePosMs = 0L
        castBaseAtMs = -1L
        castPausedAtMs = -1L
        val activeEngine = engine ?: engineHost.peek()
        runCatching {
            engineHost.pauseEnginesExcept(activeEngine)
            activeEngine?.seekTo(resumeAt)
            activeEngine?.play()
        }
        state = state.copy(
            castConnected = false,
            castHandshaking = false,
            castPaused = false,
            curTime = resumeAt,
            showCastSheet = false,
            castDevices = emptyList(),
            castMsg = if (cause == DisconnectCause.LinkLost) "投屏已断开，已回到本机播放" else "已回到本机播放",
        )
        PlaybackProbe.note("cast-disconnect", "cause=$cause resumeAt=$resumeAt")
        castSessionPending = false
        castStopDiscoveryDeferred = false
        castController.stopDiscovery()
    }

    /** 停止常驻进度刷新循环，仅供测试环境释放协程等待使用。 */
    internal fun stopProgressLoopForTest() {
        progressLoop.stop()
    }

    /**
     * 仅供 `:ui:jvmTest`：在不起解析链（依赖真实网络）的情况下刷新投屏可投性。
     * 测试先用 [primeEngineForTest] 注入地址，再调本方法驱动入口状态。
     */
    internal fun refreshCastabilityForTest() {
        refreshCastability()
    }

    /** 仅供 `:ui:jvmTest`：注入变体清单，模拟后台抓取完成（抓取本身依赖网络）。 */
    internal fun primeVariantsForTest(variants: List<com.dengying.player.domain.playback.HlsVariants.Variant>) {
        variantsEpIndex = state.curEpIndex
        showQualityEntry = HlsVariants.shouldShowPicker(variants)
        state = state.copy(
            variants = variants,
            selectedVariant = variants.firstOrNull()?.url ?: "",
        )
    }

    /** 仅供 `:ui:jvmTest`：走一次真实的 startEngine 路径（解析链依赖网络，测试不可用）。 */
    internal fun primeEngineForTest(url: String, headersJson: String = "") {
        resolvedUrl = url
        resolvedHeaders = headersJson
        urlReady = true
        startEngine()
    }

    /** 仅供 `:ui:jvmTest`：模拟 ViewModel 被清理（`onCleared` 是 protected）。 */
    internal fun clearForTest() {
        onCleared()
    }

    /** 标记 ViewModel 是否已销毁；置为 `true` 后所有引擎与起播路径均须停止执行。 */
    private var cleared = false

    override fun onCleared() {
        super.onCleared()
        cleared = true
        qualitySwitchJob?.cancel()
        noticeJob?.cancel()
        castDiscoverJob?.cancel()
        castDiscoverJob = null
        if (state.castConnected || state.castHandshaking || castSessionPending) castController.endSession()
        castSessionPending = false
        castStopDiscoveryDeferred = false
        castController.stopDiscovery()
        castController.detach()
        progressLoop.stop()
        val pos = state.curTime
        val snap = state
        if (params.vodId != 0L && params.source.isNotEmpty() &&
            HistoryWritePolicy.shouldWrite(pos, lastSavedPositionMs)
        ) {
            val item = HistoryItem(
                vod_id = params.vodId,
                vod_name = params.vodName.ifEmpty { snap.title },
                vod_pic = params.vodPic,
                source = params.source,
                vod_uri = params.vodUri,
                episodeIndex = snap.curEpIndex,
                episodeName = currentEpName,
                position = pos,
                duration = snap.totalTime,
                updateTime = Clock.nowMs(),
            )
            kotlinx.coroutines.CoroutineScope(ioDispatcher).launch {
                val ok = store.saveHistoryBlocking(item)
                PlaybackProbe.note(
                    "history-save",
                    "vod=${params.vodId} source=${params.source} ep=${snap.curEpIndex} pos=$pos result=${if (ok) "ok" else "fail"} via=onCleared",
                )
            }
        }
        engineHost.setHandoffInProgress(false)
        engineHost.surfaceInactive()
        bindEngine(null)
    }

    // 置于全部成员属性声明之后：确保 Dispatchers.Main.immediate 下 init 内启动的协程访问不到未初始化字段。
    init {
        state = state.copy(
            title = params.title,
            curEpIndex = params.episodeIndex,
        )
        val castIntent = CastOpenIntent.take()
        if (castIntent != null &&
            castIntent.vodId == params.vodId &&
            castIntent.source == params.source &&
            castIntent.episodeIndex == params.episodeIndex
        ) {
            pendingAutoCastSheet = true
        }
        if (startOnInit) {
            attachEngine()
            engineHost.surfaceActive()
            viewModelScope.launch {
                state = state.copy(autoNext = store.getAutoNext())

                val s = com.dengying.player.playback.PlaybackSession.currentState()
                val sameSessionUrl = s.url.isNotEmpty() &&
                    (s.url == params.url || com.dengying.player.platform.percentDecode(s.url) == params.url)
                val adoptableStatus =
                    s.status != com.dengying.player.playback.PlaybackSession.Status.Resolving &&
                        s.status != com.dengying.player.playback.PlaybackSession.Status.Error
                if (s.hasSession && sameSessionUrl && adoptableStatus) {
                    PlaybackProbe.note(
                        "player-adopt-session",
                        "pos=${s.curTime} status=${s.status}",
                    )
                    val sessionEngine = com.dengying.player.playback.PlaybackSession.engineOrNull()
                    if (sessionEngine != null && sessionEngine !== engine) {
                        bindEngine(sessionEngine)
                    }
                    engineHost.pauseEnginesExcept(engine)
                    val eng = engine
                    val engineMatches = eng != null && eng.currentUrl == s.url
                    val adoptedTotalTime =
                        s.totalTime.takeIf { it > 0L }
                            ?: eng?.takeIf { engineMatches }?.duration?.takeIf { it > 0L }
                            ?: 0L
                    val adoptedCurTime =
                        eng?.takeIf { engineMatches }?.currentPosition?.takeIf { it > 0L }
                            ?: s.curTime
                    val adoptedPlaying =
                        if (engineMatches) eng.isPlaying
                        else s.status == com.dengying.player.playback.PlaybackSession.Status.Playing
                    val adoptedPrepared =
                        adoptedTotalTime > 0L ||
                            adoptedPlaying ||
                            s.status == com.dengying.player.playback.PlaybackSession.Status.Playing ||
                            s.status == com.dengying.player.playback.PlaybackSession.Status.Paused
                    urlReady = true
                    startedUrl = s.url
                    startedHeaders = s.headers
                    resolvedUrl = s.url
                    resolvedHeaders = s.headers
                    state = state.copy(
                        title = s.title,
                        curEpIndex = s.episodeIndex,
                        curTime = adoptedCurTime,
                        totalTime = adoptedTotalTime,
                        prepared = adoptedPrepared,
                        status = "",
                        errMsg = "",
                        buffering = s.buffering,
                        isPreview = s.isPreview,
                        isPlaying = adoptedPlaying,
                    )
                    if (adoptedPlaying) progressLoop.start()
                    refreshCastability()
                    return@launch
                }

                resolveUrl()
            }
        }
    }
}

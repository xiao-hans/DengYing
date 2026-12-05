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
 * 详情页 → 播放页的「进页面自动投屏」一次性意图。
 *
 * 【为什么不是导航参数】路由拼接与参数装配在 `Routes.kt` / `NavGraph.kt`，
 * 本任务的改动范围只到两个 ViewModel 与播放页 Screen，不能动导航层；
 * 多塞一个 query 参数也会被 NavGraph 的 `navArgument` 白名单忽略。
 *
 * 【为什么不用既有单例】`PlaybackSession` 在 shared 模块（禁止修改）、
 * `DiscoverHandoff` / `AppStartupSignals` 在 pages 包（不在本次可改文件里）。
 * 往任何一个现有单例上加字段都会越界，故按 `DiscoverHandoff` 的
 * record / take 形状，把一次性意图放在**消费方**（本文件）旁边。
 *
 * 【串号保护】带 vodId / source / episodeIndex：任何一项对不上就作废。
 * 用户点了详情页投屏、随后又从别处进入播放页时，不能凭空弹出一个投屏面板。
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

/**
 * 设备发现多久没有结果就给出终态提示。
 *
 * 6–8 秒：足够 GMS 路由发现与 DLNA 组播各出一轮；再久用户只会以为界面卡死。
 */
private const val CAST_DISCOVERY_TIMEOUT_MS = 7_000L

/**
 * 播放页（FR-401..406、FR-409、FR-410、FR-412、FR-413、FR-415、FR-416、FR-419、FR-424）
 *
 * ## 相对鸿蒙版的结构变化（有意为之，不是遗漏）
 *
 * | 原工程机制 | 本移植 | 原因 |
 * |---|---|---|
 * | surfaceId 与 url 的三条绑定时序 | **不复刻** | Media3 的 PlayerView/PlayerSurface 内部持有 surface，不存在"先 surface 后 url"的约束。复刻一个不存在的约束只会制造假依赖 |
 * | `media.createMediaSourceWithUrl` 传头 | 数据源工厂注入 | 同一语义，位置更底层（HLS 与 progressive 都生效） |
 * | `PlaybackSpeed` 枚举映射 | `PlaybackParameters(float)` | Media3 接受任意速率，五档直接可用 |
 * | `XComponent` 无条件渲染 | `AndroidView(PlayerView)` 常驻 | 等价保证：视图树里始终有渲染目标 |
 *
 * ## 保留的核心契约（全部来自原工程，逐条对应）
 *
 * 1. **SEC-005 两道闸**：路由地址与适配器换出的地址都要过 [UrlGuard]
 * 2. **探测后起播 / 失败自动换线**：同源其它线路 → 跨源同名候选，逐个"解析+探测"，分片可达即用
 * 3. **续播**：按 `(内容标识, 剧集序号)` 精确恢复；**小于 3 秒视为从头**
 * 4. **进度落盘**：每 5 个时间回调写一次；离开页面再写一次
 * 5. **失败分类**：清单不可达 / 分片不可达（含主机名）/ 解码失效，三类提示不同（FR-406）
 * 6. **自动连播**：开关持久化；末集不越界
 * 7. **清晰度**：`shouldShowPicker` 决定是否显示入口；换档保留进度
 * 8. **失败重试**：解析阶段失败重走全链路，播放器阶段失败只重建引擎
 */
class PlayerViewModel(
    private val params: PlayerParams,
    private val repo: SourceRepository,
    private val store: Store,
    private val engineHost: PlayerEngineHost,
    /**
     * 是否 debug 构建（KMP P4-4b）。
     *
     * 只用于「分享页原始 HTML 落盘」这一个排查手段（见调用点注释）。
     * 迁移前直接读 `com.dengying.player.BuildConfig.DEBUG`，升舱后
     * `:ui` 没有自己的 BuildConfig，改由 [com.dengying.player.ui.UiDeps.isDebug]
     * 经平台壳注入。
     */
    private val isDebug: Boolean,
    /**
     * 投屏通道（FR-418..423）。
     *
     * 由 `:app` 的 `UiDeps` 注入基于 GMS Cast 框架的实现；缺省 [NoopCastController]
     * 只给 JVM 单测与没有投屏通道的平台壳用，不伪造投屏能力。
     * 用接口而非 expect/actual：`PlayerViewModel` 在 commonMain 不能认识 GMS 类型，
     * 而这是装配关系，不是平台服务。
     */
    private val castController: CastController = NoopCastController,
    /**
     * 清晰度换档前的可达性探测。
     *
     * 生产固定走 [HlsUtil.probeReachability]；抽成参数只为让 `:ui:jvmTest`
     * 注入确定结果，避免单测真的出网。默认值即生产行为。
     */
    private val probeReachability: suspend (String) -> HlsUtil.ReachResult =
        HlsUtil::probeReachability,
    /**
     * 是否在 `init` 里自动挂引擎并走解析链。生产恒为 `true`。
     *
     * 单测传 `false`：解析链依赖 [SourceRepository] 的真实网络路径，无法在
     * 纯 JVM 测试里构造；测试自己调 [attachEngine] 再驱动监听器。
     */
    private val startOnInit: Boolean = true,
    /**
     * 投屏态是否拉起常驻进度循环。生产恒为 `true`。
     *
     * 单测传 `false`：测试把 `Dispatchers.Main` 换成 `UnconfinedTestDispatcher`（虚拟时钟），
     * 而进度循环是 `while (true) { tick(); delay(1s) }` —— 虚拟时间会立刻推进，
     * `delay` 不真的等待，循环变成 100% CPU 的空转，`emit(HandoffStarted)` 不返回、
     * 整个测试任务挂死。投屏态的时间推进只依赖墙钟（[castPositionMs]），
     * 测试不需要这个循环也能验证状态机。
     */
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
        /**
         * 起播位置（FR-705）。
         *
         * 详情页内嵌播放态点全屏键时传入当前进度，避免全屏后从头播。
         * 0 表示"不指定"，此时由历史续播点决定（见 [restorePosition]）。
         */
        val startAtMs: Long = 0L,
        /**
         * 适配器换链产出的请求头（JSON）。
         *
         * FR-705：内嵌态切全屏时带过来。有它就意味着地址是**已换链的直出地址**，
         * 解析链整段跳过——这正是"点全屏不再触发一次解析"的关键。
         */
        val headersJson: String = "",
        /**
         * 本地离线文件：地址由下载中心产出的 `file://` URL。
         *
         * 本地文件不走 UrlGuard（只允许 http/https）、分享页解析、token 换链、
         * 码率变体抓取和自动换线；直接交给引擎。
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
        /** 会话是 tv189 试看链（end=300）时提示「详情页可看全片」（FR-610 配套） */
        val isPreview: Boolean = false,
        val controlsVisible: Boolean = true,
        val autoNext: Boolean = true,
        val dragging: Boolean = false,
        val dragValue: Long = 0,
        /** FR-708：手势滑动 seek 进行中（用于显示目标时间浮层） */
        val seeking: Boolean = false,
        /** FR-708：滑动 seek 的目标位置 */
        val seekTarget: Long = 0,
        /**
         * FR-708：本次手势的**起点**（按下瞬间的播放位置）。
         *
         * 【为什么必须进状态】浮层的差值原先拿 `curTime` 算，而 `curTime`
         * 每秒被播放进度覆盖一次——同一次按压停住不动时，`+1:20` 会自己缩到
         * `+0:50`，方向甚至可能翻。起点是本次手势的常量，进状态才可断言。
         */
        val seekStartMs: Long = 0,
        val castEnabled: Boolean = false,
        val castBlockReason: String = "",
        val castMsg: String = "",
        val castLink: CastUtil.CastabilityKind = CastUtil.CastabilityKind.NotCastable,
        /** 已发现的可投设备（FR-420）。空列表 + [showCastSheet] = 正在搜索。 */
        val castDevices: List<CastDevice> = emptyList(),
        /**
         * 一轮设备发现已经超时且仍没有任何结果。
         *
         * 【为什么必须有终态】设备列表为空是常态（电视没开、不在同一网络），
         * 只靠「正在搜索设备…」这个文案，界面永远看不出"搜不到"和"还在搜"的区别，
         * 用户会一直盯着一个不会自己结束的提示。超时后必须给出可行动的下一步
         * （见 [PlayerScreen] 的面板文案），而不是继续假装在搜。
         */
        val castDiscoveryTimedOut: Boolean = false,
        /** 设备选择面板是否展开。 */
        val showCastSheet: Boolean = false,
        /** 是否已建立投屏会话；true 时顶栏按钮变「停止投屏」。 */
        val castConnected: Boolean = false,
        /**
         * 是否处于握手窗口（远端会话已建立、`HandoffStarted` 还没到）。
         *
         * 这段窗口里电视可能已经接管画面，但本机还不知道起播位置。播放与拖动都必须
         * 禁用：否则本机一播就和电视双端出声，拖动还会把续播基准污染成「没看过的位置」。
         */
        val castHandshaking: Boolean = false,
        /**
         * 投屏端是否被用户暂停。
         *
         * 投屏期间本机引擎是暂停的，[isPlaying] 只能表达「本机在不在播」。
         * 控制栏需要知道「远端还在播吗」，否则投屏时按钮永远显示「播放」。
         */
        val castPaused: Boolean = false,
        /**
         * 一次性轻提示（如「该清晰度暂时不可用，已回退原档位」）。
         *
         * 与 [errMsg] 的区别：errMsg 是常驻错误浮层（带重试/返回），
         * 这里只表示一次可自愈的告知，几秒后自动清空，不遮挡控制层。
         */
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
     * 播放器窄接口。UI 层只用它，不认识 ExoPlayer。
     *
     * 【必须是可观察状态，不能是普通字段】真机实测踩坑：
     * `AndroidView` 的 `factory` 先执行、`update` 只在重组时执行，而引擎是在
     * `DisposableEffect` 里创建的——**factory 早于引擎创建**，首次 `update`
     * 拿到的必然是 `null`，`PlayerView.player = null` 就是黑屏。
     * 若引擎是普通字段，赋值不会触发重组，`update` 不再执行，黑屏就永久停留。
     *
     * 故用 `mutableStateOf`：引擎一就绪就触发重组，`update` 重跑并把 player 绑上去。
     */
    var engine: PlayerEngine? by mutableStateOf(null)
        private set

    /**
     * 内部改引擎。
     *
     * 保留 `private set` 的对外语义（外部只能读），同时把写入集中到一处：
     * 换集/换档会重建引擎，散落各处的赋值容易漏掉状态通知，
     * 而"漏掉通知 = 黑屏"正是真机踩过的坑。
     */
    private fun bindEngine(e: PlayerEngine?) {
        // 已清理的 VM 不得再挂引擎：否则页面销毁后仍会被重新 addListener（B-7 回归）。
        // 解绑（e == null）必须放行——onCleared 正是靠它注销监听器。
        if (cleared && e != null) return
        val prev = engine
        if (prev === e) return
        if (prev != null) {
            // 【监听器必须按同一实例注销】引擎是进程级单例；不注销的话旧 VM 会被
            // 永久持有，且离开页面后仍收到 onReady/onPlaying/onCompleted（B-7）。
            prev.removeListener(engineListener)
            progressLoop.stop()
        }
        engine = e
        if (e != null) e.addListener(engineListener)
    }

    /**
     * 引擎状态回调。
     *
     * **必须是字段、只创建一次**：`bindEngine` 切换/注销时按同一实例调
     * [PlayerEngine.removeListener]。若每次 `attachEngine` 都新建匿名对象，
     * 旧监听器就永远留在引擎的列表里——这正是 B-7 的泄漏形态。
     */
    private val engineListener = object : PlayerListener {
        override fun onReady(durationMs: Long) {
            Log.w("DY/Player", "engine ready duration=$durationMs")
            PlaybackProbe.note("engine-ready", "duration=$durationMs")
            // 【清错误态】播放器就绪说明地址是好的——任何残留的失败提示都必须清掉，
            // 否则会出现"进度条 + 播放失败"同屏。这是最后一道保证：
            // 无论前面哪条路径漏了清理，就绪事件都会把状态收敛回正常。
            state = state.copy(
                prepared = true,
                totalTime = durationMs,
                status = "",
                errMsg = "",
                buffering = false,
                // 试看标记此时会话已写好（play() 先于引擎就绪），两个路径都覆盖
                isPreview = com.dengying.player.playback.PlaybackSession.currentState().isPreview,
            )
            // prepared 后按续播点恢复位置（FR-405：小于 3 秒视为从头）
            restorePosition()
            pendingSeekTargetMs = 0L
            state = state.copy(controlsVisible = true)
            scheduleHide()
        }

        override fun onPlaying() {
            Log.w("DY/Player", "engine playing")
            state = state.copy(isPlaying = true, status = "", buffering = false)
            lastSaveTick = 0
            // 【单循环】onPlaying 会随暂停恢复/seek/缓冲恢复重复触发；
            // start() 内部有"已在运行就返回"的守卫，不会累积 while(true)（B-6）。
            progressLoop.start()
        }

        override fun onPaused() {
            progressLoop.stop()
            state = state.copy(isPlaying = false)
            // FR-408：暂停补写一次——5 秒周期可能还没轮到，用户已经离页
            saveHistoryOnPause()
        }

        override fun onBuffering(active: Boolean) {
            state = state.copy(buffering = active)
        }

        override fun onCompleted() {
            progressLoop.stop()
            state = state.copy(isPlaying = false)
            if (params.live) {
                // HLS 直播窗口结束不等于点播剧集完结；不写历史、不切集。
                PlaybackProbe.note("live-window-ended")
                return
            }
            // 显式限定接收者：监听器自身也有 onCompleted，隐式解析会递归调用自己。
            viewModelScope.launch { this@PlayerViewModel.onCompleted() }
        }

        override fun onError(kind: PlaybackErrorKind, code: Int, message: String) {
            Log.w("DY/Player", "engine error kind=$kind code=$code msg=$message")
            PlaybackProbe.note("engine-error", "code=$code msg=${message.take(100)}")
            // 出错后进度循环没有意义；错误恢复（换线/重试）会重新走 onPlaying 启动。
            progressLoop.stop()

            // 【错误分类，而不是一律当致命】真机实测踩坑：初版把任何 error 都
            // 当成"线路不可播"并触发换线，结果 `code=3003`（Source error，
            // 即 `ERROR_CODE_IO_UNSPECIFIED`）反复出现时陷入死循环——
            // 同一地址被反复 startEngine，界面同时显示进度条与"播放失败"。
            //
            // Media3 对 IO 类错误**自己会重试**（默认 3 次退避重试），
            // 应用层不该抢它的活。只有以下两类才是应用该介入的：
            //  - 解码/格式不支持 → 换线路确实可能解决
            //  - 源永久失效（如 404/403 语义）→ 换线路
            //
            // 【P4 变更】原来这里是一张 `when (code)` 的 Media3 错误码表，现在
            // 分类已上移到引擎实现（`Media3Engine.errorKindOf`，见 `PlayerEngine.kt`
            // 的 `PlaybackErrorKind`）。本 VM 只认枚举，不再认识任何 Media3 常量——
            // 否则 iOS 侧没有对应常量可判。判定结果与旧表逐条等价：
            // `Network` 是唯一非致命分支，其余（`SourceGone`/`Decode`/`Unknown`）都换线。
            val fatal = kind != PlaybackErrorKind.Network

            if (!fatal) {
                // 可恢复：不显示失败，只提示正在重试；播放器会自己退避重试
                state = state.copy(status = "网络抖动，正在重试…")
                PlaybackProbe.note("error-recoverable", "code=$code")
                return
            }

            state = state.copy(
                status = "",
                // FR-406 第三类：解码或地址失效。错误码进日志，原文不显示给用户
                errMsg = "播放失败（解码错误或地址失效）",
            )
            // FR-411：只对致命错误换线，且**只做一轮**
            switchLineOnPlaybackError()
        }

        override fun onVideoSize(width: Int, height: Int) {
            Log.w("DY/Player", "videoSize ${width}x$height")
            state = state.copy(
                videoW = width,
                videoH = height,
                // 0x0 说明还没有视频轨：这就是"有声音没画面"的判定依据
                hasVideoTrack = width > 0 && height > 0,
            )
        }
    }

    /**
     * 进度推进循环（FR-410：每 5 个时间回调落盘一次）。见 [PlaybackProgressLoop]。
     */
    // ---------------- 投屏进度基准 ----------------

    /** 投屏起点的媒体位置（毫秒）。 */
    private var castBasePosMs = 0L

    /**
     * 投屏起点时刻（毫秒，单调时钟）；负数表示当前没有投屏进度基准。
     *
     * 用 [TimeSource.Monotonic] 而不是 `System.currentTimeMillis`：墙钟会被 NTP 校时、
     * 用户手动改时间拨动，投屏跑二十分钟就可能把续播点算偏；单调时钟不会倒退。
     */
    private var castBaseAtMs = -1L

    /** 远端被暂停的时刻（毫秒，单调时钟）；负数表示远端在播。 */
    private var castPausedAtMs = -1L

    /** 单调时钟原点（VM 级）。 */
    private val castClockOrigin = TimeSource.Monotonic.markNow()

    private fun castNowMs(): Long = castClockOrigin.elapsedNow().inWholeMilliseconds

    /**
     * 由「起点 + 单调时钟」推出投屏端的当前位置。
     *
     * 为什么不轮询接收端的 `GetPositionInfo`：DLNA 的每一次 SOAP 都是一次 HTTP 往返，
     * 一秒一次会明显加重电视的 HTTP 服务负担，而时钟漂移在几十分钟量级只有秒级误差，
     * 对「断开后续播」这个用途完全够用；轮询那边已经有 `GetTransportInfo` 负责存活判定。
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
     * 把 `curTime` 与引擎/远端的位置对齐到 [target]（拖进度条与手势 seek 共用）。
     *
     * 投屏态下进度基准要整体平移，否则下一次 [castPositionMs] 会拿旧起点把
     * 刚拖过去的位置又算回来。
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
        // 【投屏态走另一套基准】投屏时本机引擎是暂停的，`eng.isPlaying` 恒 false，
        // 照旧走下面的分支会直接 return —— 进度条从此冻结，断开时又拿这个冻结值
        // 当续播点，电视上看 20 分钟回到起点。投屏态的进度只能按墙钟推。
        if (state.castConnected) {
            tickCastProgress()
            return
        }
        val eng = engine ?: run {
            progressLoop.stop()
            return
        }
        if (!eng.isPlaying) return
        // 【拖动中不覆盖】进度条此刻显示的是 `dragValue`，
        // 而整块状态是整体替换的；顺手改写 `curTime` 会让松手后的
        // 差值基准漂移，浮层的差值与方向都会跟着变（P-02 的抖动来源之一）。
        if (state.dragging) return
        val pos = eng.currentPosition
        if (!SeekPreview.shouldAdoptEnginePosition(pos, pendingSeekTargetMs)) {
            // seek 尚未落地：保持目标位置，避免"先跳回旧位置再跳到新位置"
            return
        }
        state = state.copy(curTime = pos)
        if (pendingSeekTargetMs > 0L) pendingSeekTargetMs = 0L
        // 3 秒门槛前不写（误触/片头不算看过）；过门槛后先立刻写一次，再每 5 tick 一次
        if (!HistoryWritePolicy.shouldWrite(pos)) return
        lastSaveTick++
        if (lastSavedPositionMs < 0L || lastSaveTick % 5 == 0) persistHistory()
    }

    private var resolvedUrl = params.url
    private var resolvedHeaders = ""
    /**
     * 变体清单所属的集序号（-1 = 从未加载）。
     *
     * 换集只清空列表、不清这个标记：旧集的档位必须能被 [applyQuality] 认出来并拒绝，
     * 否则点击旧档位会把上一集的媒体地址交给新集会话。
     */
    private var variantsEpIndex: Int = -1
    private var engineReady = false
    private var urlReady = false
    private var starting = false
    private var lastSaveTick = 0
    /** 上次成功落盘的位置；`-1` = 当前集还没写过。换集/播完/seek 后重置 */
    private var lastSavedPositionMs = -1L
    private var hideTimerJob: kotlinx.coroutines.Job? = null

    /**
     * 一轮设备发现的超时计时（见 [startCastDiscoveryTimeout]）。
     *
     * 独立成一个可取消 Job：重新搜索 / 选中设备 / 关面板 / 断开都要能把它打断，
     * 不能靠一次性的 `delay`。
     */
    private var castDiscoverJob: kotlinx.coroutines.Job? = null

    /**
     * 详情页投屏键带来的「落地即开面板」意图，等待可投性就绪后再消费。
     *
     * 不能在 init 里直接调 [onCastClick]：那一刻地址还没解析，`castEnabled` 必然为 false，
     * 点击会走到「不可投」分支、只留下一句失败文案。所以先记下，等 [refreshCastability]
     * 第一次算出入口可用时再真正展开面板（见该函数末尾）。
     */
    private var pendingAutoCastSheet = false

    /**
     * 是否有一次会话正在途中（已选中设备 → `Connected` → `HandoffStarted`，或正在断开）。
     *
     * 【为什么必须单独记】[UiState.castHandshaking] 只覆盖「`Connected` 已到、
     * `HandoffStarted` 未到」这一小段；从 `selectDevice()` 返回、到通道回调 `Connected`
     * 之间同样有会话在途，那一小段里 `castHandshaking` 仍是 false。
     * 关面板的收尾要靠这个标志判断「能不能顺手停发现」（见 [dismissCastSheet]）。
     */
    private var castSessionPending = false

    /**
     * 关面板时因「会话在途」而被推迟的 `stopDiscovery()`。
     *
     * 见 [dismissCastSheet] 与 [stopDiscoveryAfterSession]：会话结果一到就补停，
     * 保证推迟不会变成永久漏停（否则下一次开面板会撞上通道侧的「已在发现」早退）。
     */
    private var castStopDiscoveryDeferred = false

    /** 缓存的变体清单判据（`shouldShowPicker` 每次重组都算一遍没必要） */
    var showQualityEntry: Boolean = false
        private set

    init {
        state = state.copy(
            title = params.title,
            curEpIndex = params.episodeIndex,
        )
        // 【一次性意图：详情页点投屏 → 本页自动展开面板】
        // `take()` 取完即清空，来回切页不会重复触发；三个字段全要对得上：
        // 用户在详情页点了 A 剧的投屏、随后从别处进了 B 剧的播放页时，绝不能弹面板。
        val castIntent = CastOpenIntent.take()
        if (castIntent != null &&
            castIntent.vodId == params.vodId &&
            castIntent.source == params.source &&
            castIntent.episodeIndex == params.episodeIndex
        ) {
            pendingAutoCastSheet = true
        }
        if (startOnInit) {
            // 【引擎必须在进入组合之前就建好】真机黑屏的第三个根因：
            // `key(eng)` 的 AndroidView 在**组合阶段**就读 `vm.engine`，而引擎原本是在
            // `DisposableEffect`（组合之后）里创建的 —— 首帧读到的必然是 null，
            // 且此后 `engine` 未变化就不会再重建视图。
            //
            // 用 Application 上下文：Media3 不需要 Activity/Window 上下文，
            // 用 Application 还能避免 ViewModel 持有 Activity 造成的泄漏。
            attachEngine()
            // 【登记活跃播放表面】与 `PlayerScreen` 的 `onDispose` 配对（那里 -1）。
            // 归零时 `PlaybackEngineHolder` 内部暂停播放——这是"离开后没有声音"的保证。
            engineHost.surfaceActive()
            viewModelScope.launch {
                // FR-410：连播开关先读盘再起播，避免首集播完时开关尚未就绪
                state = state.copy(autoNext = store.getAutoNext())

                // 【FR-711 单会话】若会话已在播（内嵌点剧集 → 点全屏的路径），
                // **什么都不做**：会话继续、引擎继续，本页只是全屏视图宿主。
                // 初版这里无条件 `resolveUrl()`——即使会话已在播也重跑一遍，
                // 是"点全屏又触发一次加载"的最后一个来源。
                val s = com.dengying.player.playback.PlaybackSession.currentState()
                if (s.hasSession && s.url == params.url) {
                    PlaybackProbe.note(
                        "player-adopt-session",
                        "pos=${s.curTime} status=${s.status}",
                    )
                    urlReady = true
                    startedUrl = s.url
                    startedHeaders = s.headers
                    resolvedUrl = s.url
                    resolvedHeaders = s.headers
                    state = state.copy(
                        title = s.title,
                        curEpIndex = s.episodeIndex,
                        curTime = s.curTime,
                        totalTime = s.totalTime,
                        prepared = true,
                        buffering = s.buffering,
                        isPreview = s.isPreview,
                        isPlaying = s.status == com.dengying.player.playback.PlaybackSession.Status.Playing,
                    )
                    // 【adopt 也必须重算可投性】这条分支直接 return，原本从不刷新 castEnabled，
                    // 它一直是初值 false。详情页内嵌态点投屏（sameItem 分支）走的正是这里：
                    // 播放页接管会话后待消费的「自动展开面板」意图永远等不到 castEnabled 成立，
                    // 用户点了投屏却什么都没发生。地址在接管时已就绪，这里重算成本为零。
                    refreshCastability()
                    return@launch
                }

                // 会话空闲（历史记录直达播放的路径）→ 由本页发起起播
                resolveUrl()
            }
        }
    }

    // ---------------- SEC-005 ----------------

    /** 已知主机集合从源清单现算（清单是编译期常量且规模小，缓存反而要处理失效） */
    private fun guardUrl(url: String): UrlGuard.Result =
        UrlGuard.checkPlayUrl(url, UrlGuard.hostsOf(CmsSources.apiHosts()))

    // ---------------- 解析链 ----------------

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
            // 换集：当前地址来自 epUrls（源站令牌/分享页），路由带来的 headersJson
            // 属于上一集，不能再当作「已解析」的依据
            val switching = currentUrl != params.url
            // 【FR-705 已解析地址直接起播】内嵌态切全屏时带来 `headersJson`，
            // 或地址本身已不是分享页 → **整段解析链跳过**。
            //
            // 真机探针抓到过不跳过的后果：
            //   [detail-playEpisode] urlLen=35   ← 又拿原始分享页地址
            //   [resolve-enter] len=35
            //   [after-resolveSharePage] resolved=false   ← 又解析一次，又失败
            // 用户感知为"点全屏好像又触发了一次缓存"，且等待期间无画面。
            //
            // 【token 型载荷不是 URL】FR-506 历史直达：playEpisode 传入的 ep.url
            // 对 token 源（桔子等）是 Base64 换链令牌（数百字节，docs/04 §16.16.3），
            // 既不是分享页也不是媒体地址——必须先走 resolveSourcePlay 换链。
            // 此前 `!isSharePage` 就判「已解析」，令牌被当真实地址直接送 guardUrl
            // （RejectScheme），真机表现=「播放地址协议不支持，只允许 http/https」。
            // headersJson 非空才是真「已解析」（内嵌切全屏带回了换链产物）。
            val src = CmsSources.byKey(params.source)
            // 【playGap 前置（§15.2.4）】播放链缺口在任何网络层/引擎动作之前告知。
            // 必须放在 alreadyResolved 早退**之前**：ap2233 的 ep.url 是站点播放页
            // （http 形态），会命中早退——检查放在后面就被绕过，引擎吃下播放页
            // 报 2001，用户只看到通用「播放失败」而不是可行动的缺口说明
            // （docs/04 §16.16.4 真机踩到）。
            // 注意判据含 `!capsOf(src).token`：token 型源的换链本身可能成功，
            // 提前拦会掐掉本可播的线路（两个BT 就是这种形态）。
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
                // 换集后路由请求头属于上一集，不能沿用到新地址
                resolvedHeaders = if (switching) "" else params.headersJson
                startedUrl = ""
                startedHeaders = ""
                urlReady = true
                state = state.copy(status = "正在准备…")
                refreshCastability()
                startEngine()
                // 早退路径同样要抓变体：分享页直达 / 真实 m3u8 直链都走这里，
                // 恰恰是最常见的多码率场景。漏了这行会让清晰度入口在该路径上永不出现
                // （2026-10-31 真机验收踩到）
                startBackgroundVariantsIfWanted(raw, fromSource = false)
                return@launch
            }

            com.dengying.player.player.PlaybackProbe.note(
                "resolve-enter",
                "len=${raw.length} source=${params.source} vodId=${params.vodId} switching=$switching",
            )
            // SEC-005 第一道闸：路由参数里的**真实 URL**先校验，未过的**不进入网络层**。
            // token 载荷（Base64 令牌）在此处必然 RejectScheme，不适用本闸——
            // 换链产出的真实地址在下方 g2 处校验（与 inline 会话链口径一致）。
            if (!tokenNeedsSwap) {
                val gate = guardUrl(raw)
                if (!gate.allowed) {
                    com.dengying.player.player.PlaybackProbe.note("SEC005-reject", "verdict=${gate.verdict}")
                    state = state.copy(errMsg = gate.notice, status = "")
                    return@launch
                }
            }
            resolvedUrl = raw
            // 【新一轮解析 = 要重新起播】重置幂等判据。
            // 初版漏了这一步：`resolveUrl` 会把 `resolvedUrl` 重置成原始地址，
            // 而 `startedUrl` 保留上次的值，两者不再相等 → 幂等判据放行 →
            // **重复 setMedia 同一地址**，表现为"进度条和播放失败一起来"。
            startedUrl = ""
            startedHeaders = ""
            state = state.copy(status = "正在解析播放地址…")

            // AH 多协议源：token 型地址先经源适配器换出真实媒体地址，并带回播放所需请求头
            // （`src` 已在方法头部的 tokenNeedsSwap 判定处取出）
            // 【15.2 播放链缺口前置】playGap 已在方法头部提前拦截（含 alreadyResolved
            // 路径），此处不再重复——见上方「playGap 前置」注释。
            if (src != null && capsOf(src).token) {
                try {
                    val r = repo.resolveSourcePlay(src, params.vodId, raw, params.lineFrom)
                    PlaybackProbe.note(
                        "token-swap",
                        "src=${src.key} inLen=${raw.length} outLen=${r.url.length} " +
                            "headers=${r.headers.isNotEmpty()} preview=${r.previewOnly}",
                    )
                    if (r.url.isNotEmpty()) {
                        // SEC-005 第二道闸：适配器换出的地址同样要过校验
                        val g2 = guardUrl(r.url)
                        if (!g2.allowed) {
                            state = state.copy(errMsg = g2.notice, status = "")
                            return@launch
                        }
                        resolvedUrl = r.url
                        resolvedHeaders = r.headers
                    } else {
                        // 换链为空：若是已知播放链缺口，显式说明而不是静默失败
                        if (!src.playGap.isNullOrEmpty()) {
                            state = state.copy(errMsg = PLAYBACK_UNAVAILABLE_TEXT, status = "")
                            return@launch
                        }
                    }
                } catch (e: Exception) {
                    Log.w("DY/Player", "source resolve ${src.key} failed")
                }
                // 换链跑完 resolvedUrl 仍是令牌（非 http 地址）= 该集在源站解析失败。
                // 真机实录（2026-11-12）：tv189 个别集 authPlayVod 返回空 videos，令牌被
                // 原样交给引擎 → code=2001 Source error 无限「网络抖动，正在重试…」。
                // 这里不把令牌交给引擎：先自动换线，换不到再给可行动的提示。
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
                // 源适配器已换出地址时跳过分享页解析：换链结果是站点播放器直出的媒体流
                // （形态可能无扩展名，再当分享页抓会把流抓成乱码）
                val fromSource = resolvedHeaders.isNotEmpty()

                // 【判据只有"地址怎么来的"，与源的 token 能力位无关】
                //
                // 真机实测踩坑（探针日志）：初版按 `caps.token == false` 做"直链源短路"，
                // 认为 CMS 家族返回的一定是媒体地址。**这是错的**——CMS 源的
                // `vod_play_url` 里也可能是**分享页**地址，此时必须走解析链。
                // 短路后把分享页 HTML 直接交给播放器，必然报
                // `code=3003 Source error`，然后再换线成功——表现为"每部片第一次都失败"。
                //
                // 正确判据：只有**适配器换链产出**的地址（`fromSource`）才跳过解析；
                // 其余一律按形态判断是否需要解析（分享页 → 解析；已是媒体地址 → 原样）。
                val isSharePage = HlsUtil.isSharePage(resolvedUrl)

                if (!fromSource && isSharePage) {
                    PlaybackProbe.note("before-resolveSharePage", "urlLen=${resolvedUrl.length}")
                    val outcome = HlsUtil.resolvePlayUrlOrFail(resolvedUrl)
                    PlaybackProbe.note(
                        "after-resolveSharePage",
                        "resolved=${outcome.resolved} len=${outcome.url.length}",
                    )
                    if (!outcome.resolved) {
                        // 分享页提取不到媒体地址 → **直接换线**，不把这个 HTML 地址
                        // 交给播放器（那必然报 code=3003，白等一次失败再换线）。
                        // 真机实测：这一步能省掉 2-3 秒的无效等待。
                        //
                        // 同时记录页面结构特征，用于区分两类原因：
                        //  - 有 m3u8/iframe/player 线索但正则没提到 → 正则覆盖不够，可修
                        //  - 全都没有 → 页面靠 JS 渲染，静态抓取解不了，需换方案
                        val facts = HlsUtil.inspectSharePage(resolvedUrl)
                        PlaybackProbe.note(
                            "sharePage-unresolved",
                            "htmlLen=${facts.htmlLen} m3u8=${facts.hasM3u8} mp4=${facts.hasMp4} " +
                                "iframe=${facts.hasIframe} playerKw=${facts.hasPlayerKeyword} " +
                                "script=${facts.hasScript}",
                        )
                        // 把原始 HTML 落到 files/sharepage.html，供开发期看清地址书写形态。
                        // **只在 debug 构建做**——这是排查用的临时手段，
                        // 且页面内容可能含站点自有信息，不该进 release。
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

                // FR-412：变体清单与该地址怎么来的无关。
                // 只在地址**可能是主列表**（m3u8 形态）时才抓——非 m3u8 抓回来也是空，
                // 白等一次超时。
                //
                // 【不再阻塞起播】这次抓取是一次完整网络往返，而它只服务于「清晰度入口」，
                // 与"能不能播"无关。原先放在 startEngine() 之前，等于每次起播都白等一个
                // RTT（token 型源 fromSource 恒真，每次都走这条路）。改为起播后再抓：
                // 用户在等首帧时抓取与解码同时进行，入口就绪时自然出现。
                if (fromSource) {
                    // 换链地址交给播放器，由解码器判定——用 m3u8 探测链判它会误判为死线路
                    urlReady = true
                    state = state.copy(status = "正在准备…")
                    refreshCastability()
                    startEngine()
                    startBackgroundVariantsIfWanted(resolvedUrl, fromSource = true)
                    return@launch
                }

                // 【FR-703 去阻塞探测】真机探针实测：这里的可达性探测耗时 **3042ms**，
                // 而它的结果**当前已不作为起播准入条件**（下面 `probe-suspect-but-try-play`
                // 分支就是证据）。既然不阻塞决策，就不该阻塞用户。
                //
                // 改为：**立即起播**，探测放后台跑；结果只用于"播放器报错后是否值得换线"。
                //
                // 代价：弱网下"探测本可提前发现死线路"的能力丧失，用户多等一次播放器报错
                // （约 1-2s）。权衡：好源占多数（实测 tier1 三源均可播），多数用户省 3s。
                PlaybackProbe.note("probe-deferred-start", "urlLen=${resolvedUrl.length}")
                state = state.copy(status = "正在准备…")
                urlReady = true
                refreshCastability()
                startEngine()
                startBackgroundProbe()
                startBackgroundVariantsIfWanted(resolvedUrl, fromSource = false)
                return@launch
            } catch (e: Exception) {
                // 解析失败则用原始地址兜底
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
     * 后台可达性探测（FR-703）。
     *
     * 结果**不阻塞起播**，只写探针并缓存在 [lastProbe] 里，
     * 供 [switchLineOnPlaybackError] 判断"是线路问题还是播放器问题"。
     *
     * 失败（异常）静默忽略——它只是诊断信息，不是功能路径。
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
     * 后台抓取变体清单（FR-412）。
     *
     * 【为什么放到起播之后】这次抓取是一次完整的网络往返，但它的产物只决定
     * 「清晰度入口显不显示」。放在 `startEngine()` 之前等于让用户为一个与
     * 能否播放无关的请求白等一个 RTT——token 型源（`fromSource` 恒真）每次都走
     * 这条路径。移到起播之后，抓取与解码并行，入口就绪时自然出现。
     *
     * 抓回来时用户可能已经换了集：地址不再匹配就丢弃，避免把上一集的档位
     * 盖到当前集上。
     */
    private fun startBackgroundVariants(url: String) {
        viewModelScope.launch {
            // 抓取开始时的集序号：解析往返期间用户可能换集，结果只能归当前集。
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
                // 地址已变（换集/换线/换档）→ 本次结果作废
                // 地址或集变了 → 本次结果作废，避免把上一集的档位盖到当前集
                if (HlsVariants.isStale(url, resolvedUrl) || epIndex != state.curEpIndex) {
                    PlaybackProbe.note("bg-variants-stale", "urlChanged=${HlsVariants.isStale(url, resolvedUrl)}")
                    return@launch
                }
                // 先写判据再写状态：`showQualityEntry` 是普通字段，靠随后的
                // `state` 更新触发重组才能被读到
                variantsEpIndex = epIndex
                showQualityEntry = HlsVariants.shouldShowPicker(variants)
                state = state.copy(
                    variants = variants,
                    selectedVariant = variants.firstOrNull()?.url ?: "",
                )
            } catch (e: Exception) {
                // 清晰度入口是锦上添花，抓不到就当不支持多码率，不影响播放
                PlaybackProbe.note("bg-variants-failed", e::class.simpleName ?: "Exception")
            }
        }
    }

    /**
     * 播放器报错时的自动换线（FR-411）。
     *
     * ## 为什么只做一轮（真机实测的教训）
     *
     * 初版在换线成功后会 `switchTried = false` 允许再换，配合"任何 error 都换线"
     * 就构成了死循环：同一地址反复报 `code=3003` → 反复换线 → 换到的新地址也报错
     * → 无限循环。探针日志里能看到 `[engine-error] code=3003` 与
     * `[startEngine]` 交替出现 6 次以上。
     *
     * 现在的策略：**本次播放会话只自动换一轮**。换过之后仍失败就停在那里报错，
     * 由用户决定换线路或换片——这比"无限自动换线"对用户更有意义：
     * 后者表现为界面一直闪、进度条来回跳，且永远看不到明确结论。
     *
     * 用户手动换集/换档/重试时会重置本标志，给他们一条明确的恢复路径。
     */
    private fun switchLineOnPlaybackError() {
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
                    errMsg = "该线路不可播，候选线路均不可用",
                )
            }
            // 注意：**成功也不重置 switchTried** —— 见上面的死循环说明
        }
    }

    /**
     * 本次播放会话是否已自动换过线。
     *
     * 只在用户显式动作（换集/换档/重试）时重置，给出一条明确的恢复路径。
     */
    private var switchTried = false

    /**
     * 自动换线：同源其他线路 → 跨源同名资源。
     *
     * 每个候选都要过「解析 + 探测」全链路，谁健康用谁。
     * @return 成功返回 true（`resolvedUrl` 已更新为可用地址）
     */
    private suspend fun autoSwitchLine(): Boolean {
        val candidates = ArrayList<String>()

        // 1) 同源其他线路：token 型源的候选同样是 token，必须经 resolveSourcePlay 换出真实地址，
        //    否则拿到的是站点页面地址（29-41 字符），必死
        val cur = CmsSources.byKey(params.source)
        val sameSrcToken = cur != null && capsOf(cur).token
        for (u in params.altUrls) {
            if (u.isEmpty() || u == currentUrl) continue
            if (sameSrcToken && cur != null) {
                val r = repo.resolveSourcePlay(cur, params.vodId, u, params.lineFrom)
                if (r.url.isNotEmpty()) candidates += r.url
            } else {
                candidates += u
            }
        }

        // 2) 跨源同名资源（需要 vodName；搜索 → 详情 → 首集地址）
        val vodName = params.vodName
        if (vodName.isNotEmpty() && params.source.isNotEmpty()) {
            state = state.copy(status = "正在寻找备用线路…")
            // 候选列表含发起源自己，兜底换线要剔掉，否则会试回同一个源
            val alts = repo.findAltSources(repo.allSources(), params.source, vodName)
                .filter { it.sourceKey != params.source }
            for (alt in alts) {
                val src = CmsSources.byKey(alt.sourceKey) ?: continue
                val u = repo.fetchAltPlayUrl(src, alt.vodId, state.curEpIndex)
                if (u.isNotEmpty()) candidates += u
            }
        }

        // 逐个候选：解析 + 探测。
        //
        // 【判定放宽的理由与主线路一致】探测不可达不等于不可播——真机实测过
        // `seg=false` 但播放器能出画面的情形。故这里改为"**清单可达即用**"：
        // 候选的清单能拉到就交给播放器，由解码器给出最终判定；
        // 若播放器报错，`switchLineOnPlaybackError` 会继续试下一个候选。
        //
        // 这样做的代价是可能选中一条实际不可播的候选（多试一次），
        // 收益是不会误杀可播的候选——后者的代价是"明明能播却一直黑屏"，更大。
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
                    // 【必须清 errMsg】换线成功后如果不清空失败提示，
                    // 界面会**同时**显示进度条（播放器已就绪）与「播放失败」（旧错误态）——
                    // 真机反馈"进度条和播放失败一起来"的直接原因之一。
                    // 同理清掉换线前留下的失败态，让新线路从干净状态开始。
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
                // 候选解析失败，继续下一个
            }
        }
        return false
    }

    // ---------------- 引擎起停 ----------------

    fun attachEngine() {
        if (cleared) return
        if (engine != null) return
        // 【用全局唯一引擎】官方推荐做法，见 PlaybackEngineHolder 的说明。
        // 初版在这里新建引擎，与详情页内嵌位各持一个，导致解码器抢占。
        // 监听器的注册/注销统一由 bindEngine 负责（同一实例、成对出现）。
        bindEngine(engineHost.engine())
    }

    /**
     * 起播（幂等）。
     *
     * ## 偶现"播放失败"的根因（真机反馈定位）
     *
     * 初版把 `starting` 当"正在起播"的锁，置 true 后**只在换集/换档/重试路径复位**。
     * 于是正常首次起播成功后 `starting` 永远停在 true，之后任何
     * `startEngine` 调用都被首行的 `if (starting) return` 挡掉——
     * 包括**换线成功后的重新起播**，表现为"偶现播放失败"（只在需要二次起播时暴露）。
     *
     * 另外两个隐患：
     *  - `engine?.setMedia(...)` 用安全调用，若引擎为 null 会**静默跳过**，
     *    而 `starting` 已置 true、无人复位 → 死锁
     *  - `starting = true` 之后的语句若抛异常，标志不回滚
     *
     * 修法：`starting` 只覆盖**实际的起播动作**（短临界区），并用 try/finally 保证复位；
     * 另加 `startedUrl` 记录"当前已交给播放器的地址"，用它做真正的幂等判据。
     */
    private fun startEngine() {
        // 已清理的 VM 不得重新挂引擎/起播（换档探测中离开页面的路径会走到这里）。
        if (cleared) return
        if (!urlReady) return
        // 引擎在 init 里已建；若因换集被释放而尚未重建，先重建再起播
        if (engine == null) {
            attachEngine()
        }
        val eng = engine ?: run {
            // 引擎建不出来：留痕并返回，**不置 starting**，避免死锁
            PlaybackProbe.note("startEngine-no-engine")
            return
        }

        // 幂等：同一地址已交给播放器就不再重复 setMedia（会打断正在进行的播放）。
        //
        // 【但 play() 必须调】真机踩坑：切全屏时
        // `PlaybackEngineHolder.surfaceInactive()` 计数瞬间归零 → 引擎被 pause；
        // 随后全屏页走到这里，幂等命中直接 return——**连 play 也跳过了**，
        // 全屏页就一直停在暂停帧。用户反馈"直接播放启动失败了"的根因。
        //
        // 幂等的目的是防重复 `setMedia`（那会重建解码管线），
        // 不是防"恢复播放"。play() 是幂等操作，重复调无副作用。
        if (startedUrl == resolvedUrl) {
            // 换档回退场景：同一地址不重设，但仍要把保留的进度 seek 回去
            // （引擎在换档时被 pause 过，不能假设位置还在）。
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

        // 【快照】本次起播针对的地址。换档/换集会在 probe 期间改写 resolvedUrl；
        // 若预热缓存后才读字段，旧起播会把新地址的 setMedia 覆盖掉。
        val targetUrl = resolvedUrl
        val targetHeaders = resolvedHeaders
        val resume = resumePositionOrZero()
        starting = true
        // 起播代际：旧起播的 finally 不得把新起播刚置上的 starting 复位。
        val startId = ++startSeq
        viewModelScope.launch {
            try {
                state = state.copy(status = "正在初始化播放器…")
                PlaybackProbe.note(
                    "startEngine",
                    "urlLen=${targetUrl.length} headers=${targetHeaders.isNotEmpty()} resume=$resume",
                )
                // 【分两步，不能整个丢进 IO 线程】真机探针抓到过
                // `IllegalStateException: Player is accessed on the wrong thread`：
                //  - `SimpleCache` 构造是同步阻塞的 → 必须 IO（否则首次起播卡几百毫秒）
                //  - ExoPlayer 的 API（setMediaSource/prepare/play）**必须在主线程** → 不能 IO
                // 故：先 IO 预热缓存，再回主线程调 ExoPlayer。
                // 预热后 `MediaCache.wrap` 命中单例立即返回，主线程不再被阻塞。
                com.dengying.player.data.cache.MediaCache.warmUp()
                // 预热期间地址被换档/换集改写 → 本次起播已过期，交给新起播处理。
                if (cleared || resolvedUrl != targetUrl) {
                    PlaybackProbe.note("startEngine-aborted-url-changed", "len=${targetUrl.length}")
                    return@launch
                }
                eng.setMedia(targetUrl, targetHeaders, resume)
                eng.setSpeed(state.speed)
                eng.play()
                startedUrl = targetUrl
                startedHeaders = targetHeaders
                // 【会话登记（FR-711 不变量）】本页自主起播不经过 PlaybackSession.play，
                // 会话单例此前一直 Idle/urlEmpty——返回详情页时 resumeInlineIfPlaying 与
                // 详情页全屏键的 hasSession 检查全部静默失效（docs/05 §9.8）。
                // 引擎监听/进度循环全局生效，这里只补身份字段；失败路径不登记（无 playback 可见）。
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
                // VM 清理导致的取消不是播放失败，不能落错误态，必须原样抛出。
                throw e
            } catch (e: Exception) {
                PlaybackProbe.note("startEngine-exception", "${e::class.simpleName ?: "Exception"}: ${e.message?.take(120)}")
                if (!cleared) state = state.copy(status = "", errMsg = "播放器初始化失败，请重试")
            } finally {
                // 无论成败都复位——这是"偶现"不再复发的关键。
                // 只复位"自己这一代"：期间若有新起播接管，starting 归新起播所有。
                if (startSeq == startId) starting = false
                // 起播期间地址又被换档/换集改写（预热窗口内换了目标）：
                // 用**最新已解析**的地址补一次起播，否则会停在旧媒体上永久黑屏。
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

    // ---------------- 当前集三元组（FR-415：换集后不得沿用路由初值） ----------------

    /**
     * 当前集的「解析入口地址」。
     *
     * 初值是路由地址（本页首集）；换集后必须换成 `epUrls[target]`——[resolveUrl]
     * 此前恒定从 `params.url` 解析，换集表现为「标题变了、画面还是上一集」
     * （2026-11-12 真机：连点两次下一集，探针里 resolve/startEngine 的地址始终 845 字符不变）。
     * tv189 这类 token 源的 `ep.url` 是 `C<contentId>` 换链令牌（9 字符），
     * 换集后走 [resolveUrl] 的 token 分支由源适配器换出真实媒体地址。
     */
    private var currentUrl: String = params.url

    /** 当前集名：会话登记 / 历史落盘 / 标题都用它，换集后不再等于 `params.episodeName` */
    private var currentEpName: String = params.episodeName

    /** 当前集的显式起播位置：首集=路由 startAtMs，换集后=0（新集从头播） */
    private var epStartAtMs: Long = params.startAtMs

    /** 换集后置 true：本次起播由用户显式换集触发，不读历史续播点（历史按影片存，不分集） */
    private var resumeSuppressed: Boolean = false

    /** FR-405：按（影片 + 线路 + 集数）精确恢复，避免跳到别的集 */
    /**
     * `setMedia` 时要用的起播位置。
     *
     * 【FR-705】优先用路由显式传入的 [PlayerParams.startAtMs]（内嵌态切全屏的场景）——
     * 这个值来自"用户刚刚看到的位置"，比历史记录更准、也更符合预期。
     *
     * **换档保留的进度**（[pendingResumeMs]）优先级最高：换清晰度不是为了从头看。
     * 未指定时返回 0，真实续播点由 [restorePosition] 在 `onReady` 后异步 seek。
     * 分两步的理由：历史续播点要读盘（IO），不该阻塞 `setMedia`；
     * 而 `startAtMs` 是现成的值，直接交给 `setMedia` 可以让首帧就落在正确位置。
     */
    private fun resumePositionOrZero(): Long {
        val pending = consumePendingResume()
        return if (pending > 0L) pending else epStartAtMs
    }

    private fun restorePosition() {
        // 【先落探针再判早退】真机“手动 seek 后画面又被拉回去”就是从这里发生的。
        // 早期只记“实际 seek 了”的分支，所以看不出到底是“守卫没生效”
        // 还是“根本走不到这里”。把早退原因写进去。
        val load = if (resumeSuppressed) {
            // 换集：历史续播点按 vodId+source 存、不分集，套用到新集就是把上一集的位置拉过来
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
        // 显式指定了起播位置时不再用历史值覆盖——那会让用户“跳回上次看到的地方”，
        // 而不是“接着刚才的位置播”
        if (!load.shouldLoad) return
        resumeRestoreRequested = true
        viewModelScope.launch {
            val pos = store.getEpisodePosition(params.vodId, params.source, state.curEpIndex)
            // 小于 3 秒视为从头播放——避免用户从片头位置收到一次无意义的 seek
            val apply = ResumeRestore.apply(pos, manualSeekOccurred)
            if (apply.shouldSeek) {
                PlaybackProbe.note("resume-restore", "ep=${state.curEpIndex} pos=${apply.targetMs}")
                engine?.seekTo(apply.targetMs)
            }
        }
    }

    /** FR-507：续播点未落盘必须可见（否则用户以为"接着看"生效，实际回到片头） */
    private suspend fun persistHistory() {
        if (params.vodId == 0L || params.source.isEmpty()) return
        val pos = state.curTime
        // 3 秒门槛内不写；同一位置重复回调也不重复写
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
        // 写没写是历史问题的唯一可观测证据；读取探针（resume-restore）不能当写入证据
        PlaybackProbe.note(
            "history-save",
            "vod=${params.vodId} source=${params.source} ep=${state.curEpIndex} pos=$pos result=${if (ok) "ok" else "fail"}",
        )
    }

    /** 暂停时补写一次（FR-408）：3 秒门槛内或位置未变则不写 */
    private fun saveHistoryOnPause() {
        if (!HistoryWritePolicy.shouldWrite(state.curTime, lastSavedPositionMs)) return
        viewModelScope.launch { persistHistory() }
    }

    // ---------------- 控制 ----------------

    fun togglePlay() {
        // 握手期（电视已接管、HandoffStarted 还没回）双端切换都没有确定语义：
        // 本机一播会和电视一起出声。这段窗口先锁住。
        if (state.castHandshaking) {
            state = state.copy(castMsg = "投屏握手中，请稍候")
            return
        }
        // 投屏态：控件的目标是被投屏的那一端，不是本机引擎。
        // 照旧打本机引擎会造成「电视在播、手机也出声」，而且本机进度会反过来
        // 覆盖投屏的续播基准。
        if (state.castConnected) {
            toggleCastPlay()
            return
        }
        val e = engine ?: return
        if (state.isPlaying) e.pause() else e.play()
    }

    /**
     * 投屏态下的播放 / 暂停：转发给远端，并平移单调时钟基准。
     *
     * 暂停时把「当前推算位置」冻结下来（[castPausedAtMs]），恢复时以冻结位置为
     * 新起点，否则暂停多久都会算进进度。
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

    /** FR-409：拖动结束只 seek 一次，之后回到真实值 */
    fun onDragEnd() {
        // 握手期拖动会让「拖动后位置」变成续播基准，而电视那头可能还在旧位置起播。
        if (state.castHandshaking) {
            state = state.copy(dragging = false)
            return
        }
        manualSeekOccurred = true
        if (state.castConnected) seekCastTo(state.dragValue) else engine?.seekTo(state.dragValue)
        state = state.copy(dragging = false, curTime = state.dragValue)
    }

    // ---------------- 滑动 seek（FR-708） ----------------

    /**
     * 手势滑动 seek 的起始值。
     *
     * 与进度条拖动**共用** `dragging`/`dragValue` 状态——
     * 两套独立的拖动态会互相覆盖（用户可能先拖进度条、再滑画面），
     * 共用一套就不存在"谁覆盖谁"的问题。
     */
    private var seekStartMs = 0L

    /**
     * 已提交但尚未由引擎确认的 seek 目标；0 表示没有待生效的 seek。
     *
     * 用途见 `SeekPreview.shouldAdoptEnginePosition`：提交后播放器要重新缓冲，
     * 这段时间 `currentPosition` 仍停在旧位置。若照抄，进度条会先跳回旧位置再跳到
     * 新位置——用户看到的就是"进度条来回跳"。
     */
    private var pendingSeekTargetMs = 0L

    /** 滑动 seek 开始：记下起点，进入拖动态 */
    fun onSeekStart() {
        if (state.castHandshaking) return
        manualSeekOccurred = true
        seekStartMs = state.curTime
        // 手势进行中不让自动隐藏计时器把控制层关掉（否则松手时找不到按钮）
        cancelHide()
        state = state.copy(
            dragging = true,
            seeking = true,
            seekStartMs = seekStartMs,
            dragValue = state.curTime,
            seekTarget = state.curTime,
            // 【P-02 的关键一半】滑动 seek 时**临时唤出控制层**。
            // 用户说的"直接滑屏幕没有进度条动画"，指的正是底部那条进度条：
            // 控制层 4 秒后自动隐藏，此时滑动只有播放位置在跳，屏幕上没有任何
            // 随时间推进的东西。主流播放器（B 站 / 爱奇艺 / YouTube）都会在手势
            // 开始时把控制层唤出来，让进度条跟着手指走。
            controlsVisible = true,
        )
        PlaybackProbe.note("seek-start", "from=${state.curTime} controls=shown")
    }

    /**
     * 滑动中更新预览位置。
     *
     * 【为什么滑动中不直接 seek】连续 seek 会让播放器频繁重建解码管线，
     * 表现为画面抖动甚至卡死。只更新预览值，松手才真正 seek（FR-708 验收条件③）。
     *
     * @param deltaX 累计横向位移（像素）
     * @param viewWidth 画面宽度（像素）
     */
    fun onSeekDrag(deltaX: Float, viewWidth: Float) {
        if (params.live) return
        if (viewWidth <= 0f || state.totalTime <= 0) return
        // 口径与单位换算在 `domain/SeekPreview`：滑过一个屏幕宽度 = 走完整片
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
        // 握手期不接受 seek：远端还没有确定的起播点，这时候拖动只会把续播基准弄脏。
        if (state.castHandshaking) {
            onSeekCancel()
            return
        }
        val target = state.dragValue
        if (state.castConnected) {
            // 投屏态只动远端：本机引擎是暂停的，seek 它既看不见也没有意义，
            // 更会让 pendingSeekTargetMs 的判定把下一 tick 挡掉。
            seekCastTo(target)
        } else {
            engine?.seekTo(target)
            pendingSeekTargetMs = target
        }
        PlaybackProbe.note("seek-commit", "target=$target delta=${target - seekStartMs} cast=${state.castConnected}")
        // 【为什么要 pendingSeekTargetMs】松手后播放器要重新缓冲，这期间
        // `currentPosition` 仍停在旧位置。旧实现松手即把 `curTime` 设为目标，
        // 下一秒又被引擎的旧位置覆盖回去——进度条先跳过去、再跳回来，
        // 用户看到的就是"进度条乱跳"。见 [SeekPreview.shouldAdoptEnginePosition]。
        //
        // 预览浮层在松手这一刻收起（160ms 淡出），随后的等待由既有缓冲环 + 状态文案
        // 承担——两层反馈不重叠，也不会让浮层在缓冲期间挡着画面。
        state = state.copy(
            dragging = false,
            seeking = false,
            curTime = target,
            seekTarget = target,
        )
        // 手势唤出的控制层重新开始 4 秒计时（不在这里取消的话会一直挂在画面上）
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

    /** FR-416：会话级倍速（不跨集持久） */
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

    /** FR-412：当前档位标签 */
    fun qualityLabel(): String {
        val v = state.variants.firstOrNull { it.url == state.selectedVariant }
            ?: state.variants.firstOrNull()
        return v?.let { HlsVariants.variantLabel(it) } ?: ""
    }

    /**
     * FR-412：切换清晰度档位。
     *
     * 换档**重建引擎**并保留进度——用户换清晰度不是为了从头看。
     * 新档位先探测；不可达则保留原档并给出可见提示，不静默回退。
     */
    fun applyQuality(url: String) {
        if (url.isEmpty() || url == state.selectedVariant) return
        // 【阻断修复】档位归属校验：变体清单属于某个集，换集后旧集的档位必须拒绝。
        // 否则会把上一集的媒体地址 setMedia 给新集（会话里就出现"新集序号 + 旧集地址"）。
        if (variantsEpIndex != -1 && variantsEpIndex != state.curEpIndex) {
            PlaybackProbe.note(
                "quality-reject-stale-episode",
                "variantEp=$variantsEpIndex curEp=${state.curEpIndex}",
            )
            return
        }
        // 清单存在时只接受清单内的地址：防止 UI 持旧列表在换集后再次提交。
        if (state.variants.isNotEmpty() && state.variants.none { it.url == url }) {
            PlaybackProbe.note("quality-reject-unknown-variant", "len=${url.length}")
            return
        }
        // 【单 Job + 代际】连点换档时，旧探测必须作废：
        // 否则最后完成的 probe 会成为赢家（而不是最后点击的档位），
        // 且旧探测失败还会用 previousVariant 覆盖用户的新选择。
        qualitySwitchJob?.cancel()
        val seq = ++qualitySwitchSeq
        switchTried = false
        val keep = state.curTime
        val keepTotal = state.totalTime
        // 【阻断修复】回退目标只允许是**已真正起播**的地址（startedUrl/startedHeaders 成对）。
        // 换集与换档交叠时 resolvedUrl 可能刚被写成原始 epUrl/token（尚未解析），
        // 绝不能原样回退给引擎：token 源会 2001 死循环，非 token 源会把分享页 HTML
        // 塞进播放器（resolveUrl 的协议校验也被绕过）。
        val previousUrl = startedUrl
        val previousHeaders = startedHeaders
        val previousVariant = state.selectedVariant
        state = state.copy(
            showQualitySheet = false,
            selectedVariant = url,
            status = "正在切换清晰度…",
            // 换档会重走起播路径；旧错误浮层必须先清，否则「重试」按钮仍可点，
            // 两条起播路径会互相覆盖。
            errMsg = "",
        )

        qualitySwitchJob = viewModelScope.launch {
            // 显式保证主线程：ExoPlayer 的 API 全部要求主线程（真机踩过 wrong-thread 异常）
            //
            // 手工 surface 计数成对放在同一 try/finally：取消/异常路径不会只减不加，
            // 多个 surface 共存时也不会让计数提前归零。已 cleared 时不再补回——
            // onCleared 已经做过一次 surfaceInactive。
            engineHost.surfaceInactive()
            try {
                bindEngine(null)
                urlReady = false
                state = state.copy(prepared = false, buffering = false)

                val reachable = try {
                    val probe = probeReachability(url)
                    probe.m3u8Ok && (probe.segOk || probe.segHost.isEmpty())
                } catch (e: CancellationException) {
                    // 【阻断修复】探测是最长 10s 的 suspend 网络调用。runCatching 会把
                    // 取消一并吞掉，导致 onCleared 之后仍继续 surfaceActive/startEngine，
                    // 单例引擎重新持有已清理的 VM（B-7 回归）。取消必须原样抛出。
                    throw e
                } catch (e: Exception) {
                    PlaybackProbe.note("quality-probe-failed", e::class.simpleName ?: "Exception")
                    false
                }
                // 探测返回后可能已被取消、或已被更新一轮换档接管：本次结果直接作废。
                ensureActive()
                if (cleared || seq != qualitySwitchSeq) {
                    PlaybackProbe.note("quality-switch-stale", "seq=$seq latest=$qualitySwitchSeq")
                    return@launch
                }

                if (reachable) {
                    resolvedUrl = url
                    state = state.copy(curTime = keep, totalTime = 0, prepared = false, status = "")
                    urlReady = true
                    // 由 startEngine 消费并交给 setMedia，换档后从原进度继续。
                    pendingResumeMs = keep
                } else if (previousUrl.isEmpty()) {
                    // 没有真正起播过的地址可回退：交给解析链按**当前集**重新解析。
                    // 不能拿 resolvedUrl 兜底——换集窗口里它可能还是原始 epUrl/token。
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
                    // 【必须回退并重新起播】旧实现探测失败后直接 return：engine 停在 null、
                    // urlReady=false，界面永久黑屏且无恢复路径（审计 B-2）。这里把原地址
                    // 交还引擎，按保留进度继续播，并给出可见提示。
                    //
                    // 【非阻断修复】同址回退走 startEngine 的 seek/play 分支，不会再触发
                    // onReady，所以必须在这里把错误态收敛干净：清 errMsg、恢复 prepared
                    // 与时长，只留一条几秒后自动消失的轻提示，不能常驻错误浮层。
                    resolvedUrl = previousUrl
                    // 地址与请求头必须成对恢复；只还地址会让 token 型源丢头后 403。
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
                // 真正重新绑定引擎并起播新地址（成功）或原地址（回退）。
                // 换档后 resolvedUrl 与 startedUrl 不同，幂等判据不会误吞 setMedia。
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

    // ---------------- 换集（FR-410 / FR-415） ----------------

    fun hasEp(offset: Int): Boolean {
        if (params.epUrls.isEmpty()) return false
        val t = state.curEpIndex + offset
        return t >= 0 && t < params.epUrls.size
    }

    /**
     * FR-410：本集播放完成。
     *
     * 顺序有约束：
     *  1. 先落盘「看完」（position = duration），必须在切集之前——否则会用新集序号写错条目
     *  2. 再判定连播：开关关闭 / 末集 / 集清单缺失 → 停在本集结束态
     */
    private suspend fun onCompleted() {
        state = state.copy(curTime = if (state.totalTime > 0) state.totalTime else state.curTime)
        persistHistory()
        if (!state.autoNext) return
        if (!hasEp(1)) return
        switchEpisode(1)
    }

    /** FR-415：切到相邻集——落盘旧集位置、释放旧引擎、再启动新会话 */
    fun switchEpisode(offset: Int) {
        if (!hasEp(offset)) return
        // 用户显式换集：重置换线标志，给他一条明确的恢复路径
        switchTried = false
        val target = state.curEpIndex + offset
        // 目标集地址缺失：不动引擎，只给可行动提示（空地址交给解析链会被当成本片兜底）
        if (params.epUrls.getOrNull(target).isNullOrEmpty()) {
            state = state.copy(errMsg = "该集地址缺失，请换条线路试试", status = "")
            return
        }
        viewModelScope.launch {
            // 【换集胜过进行中的换档】换集要换的是"集"，交叠时换档结果必须作废，
            // 否则旧档探测返回后会用上一集的地址起播，把新集顶掉。
            qualitySwitchJob?.cancel()
            qualitySwitchSeq++
            persistHistory()
            // 显式保证主线程：ExoPlayer 的 API 全部要求主线程（真机踩过 wrong-thread 异常）
            engineHost.surfaceInactive()
            bindEngine(null)
            starting = false
            urlReady = false

            val epUrl = params.epUrls[target]
            val epName = params.epNames.getOrElse(target) { "" }
            // 【当前集三元组】resolveUrl 从 currentUrl 解析；不更新它就会重播上一集
            // （2026-11-12 真机：换集后探针里地址恒为 845 字符、ep 序号不变）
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
                // 【阻断修复】旧集的档位清单/选中项必须立刻作废并关面板，
                // 否则解析期间用户还能点到上一集的清晰度。
                variants = emptyList(),
                selectedVariant = "",
                showQualitySheet = false,
            )
            showQualityEntry = false
            // 新集是新条目：旧集的 "5 tick / 已落盘位置" 不能带过来
            lastSaveTick = 0
            lastSavedPositionMs = -1L
            // variantsEpIndex 故意保留：它标记"旧清单属于哪一集"，
            // applyQuality 靠它拒绝换集后残留的旧档位点击。
            resolvedUrl = epUrl
            resolvedHeaders = ""
            // bindEngine(null) 后这地址已不在引擎里；换集后它也不再属于当前集。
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

    // ---------------- 全屏（FR-413） ----------------


    // ---------------- 控制层显隐 ----------------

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
            // 【拖动/滑动进行中不许隐藏】手势唤出的控制层若在手指还按着的时候
            // 被计时器关掉，进度条会在滑动途中消失——正是本次要修的那个现象。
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

    // ---------------- 重试（FR-407） ----------------

    /** 重试：区分失败阶段——解析/探测失败重走全链路；播放器错误只重建引擎 */
    fun retry() {
        // 重试是全链路重新起播：进行中的换档探测必须作废（代际 +1），
        // 否则旧探测返回后会覆盖重试结果。
        qualitySwitchJob?.cancel()
        qualitySwitchSeq++
        switchTried = false
        state = state.copy(errMsg = "", status = "正在重试…", prepared = false)
        viewModelScope.launch {
            // 显式保证主线程：ExoPlayer 的 API 全部要求主线程（真机踩过 wrong-thread 异常）
            engineHost.surfaceInactive()
            bindEngine(null)
            // 重试必须重新 setMedia：新引擎没有媒体，而 startEngine 的幂等判据
            // （startedUrl == resolvedUrl）会直接 return，把重试变成黑屏。
            // 旧实现依赖"引擎从不释放"这一前提；这里显式清空，地址与请求头成对清。
            startedUrl = ""
            startedHeaders = ""
            // 不直接 starting=false：startEngine 用代际管理该标志，
            // 手工复位会让在飞的起播提前解锁并二次 setMedia。
            if (urlReady) startEngine() else resolveUrl()
        }
    }

    // ---------------- 投屏通道（FR-418..423） ----------------

    /**
     * 重算源可投性。判定为纯函数，见 [CastUtil]。
     *
     * `castEnabled` 表达「这个源能不能投 + 通道在不在」，但不掺连接中状态——
     * 一旦掺入，投播组件会因为自身把状态置为 Connecting 而把自己从界面上抹掉。
     * 通道不可用（无 GMS / 无设备）时同样禁用入口并给出理由，不能留一个点了没反应的按钮。
     */
    private fun refreshCastability() {
        // 判定输入只有两项——解析后的地址、是否依赖自定义请求头。
        // 换链来源作为第三项只影响「可投/可试」的区分，不参与禁用判定。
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
        // 【延迟消费详情页的投屏意图】地址解析完成、入口确实可用时，才替用户按一次投屏。
        // 只消费一次：置位后立刻清掉，之后的可投性刷新（换集、换线）不会再弹面板。
        if (pendingAutoCastSheet && state.castEnabled) {
            pendingAutoCastSheet = false
            PlaybackProbe.note("cast-auto-open", "ep=${params.episodeIndex}")
            onCastClick()
        }
    }

    /**
     * 顶栏「投屏」点击（FR-418 / FR-420 / FR-422）。
     *
     * 已连接 → 停止投屏并回落本机；未连接 → 开始发现设备并展开选择面板。
     * `castController.isAvailable()` 为 false 时入口已被禁用，这里再兜一次底，
     * 避免从其它路径（如恢复状态）触发点击后静默无反应。
     */
    fun onCastClick() {
        // 【任何一次手动点击都算用户接管】用掉或丢弃这条待消费的自动投屏意图：
        // 否则它可能在他自己搜过、关过面板之后的某次换线里突然把面板弹出来。
        pendingAutoCastSheet = false
        // 点击时重算一次可投性：castEnabled 只在解析链路的关键节点刷新，
        // 走 adopt（详情页升级投屏 / 从会话接管）进来时可能仍是初始值 false，
        // 于是「按钮不置灰、点了也没反应」。重算成本是两次纯判据，放在点击里最稳。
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
        // 握手期再点投屏 = 用户想换目标（或重搜）。先把在途 handOff 取消、给旧设备补 Stop，
        // 否则会留下「电视在播、界面没有停止入口」的孤儿会话。
        // 【判据要连「已选中但 Connected 未到」一起算】那一小段 castHandshaking 还是 false，
        // 只判它会漏掉会话，等 Connected 迟到回来就把新会话的状态搅乱。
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
            // 【每轮发现都是新的等待】上一轮超时的终态必须清掉，
            // 否则「重新搜索」一按下去就显示「未找到设备」，用户以为没在搜。
            castDiscoveryTimedOut = false,
        )
        startCastDiscoveryTimeout()
        castController.startDiscovery(
            onDevices = { devices ->
                if (!cleared) {
                    // 收到非空列表 = 搜到了，终态与计时器都不再需要
                    if (devices.isNotEmpty()) cancelCastDiscoveryTimeout()
                    state = state.copy(castDevices = devices)
                }
            },
            onState = { event -> if (!cleared) onCastEvent(event) },
        )
    }

    /**
     * 起一轮发现超时计时。
     *
     * 【为什么要一个 Job 而不是在 onCastClick 里 delay】重新搜索、选设备、
     * 关面板都会打断这一轮；用可取消的 Job 才能在打断时把计时一起清掉，
     * 否则上一轮的延时会迟到地把新一轮（甚至已关闭的面板）标成超时。
     */
    private fun startCastDiscoveryTimeout() {
        castDiscoverJob?.cancel()
        castDiscoverJob = viewModelScope.launch {
            delay(CAST_DISCOVERY_TIMEOUT_MS)
            if (cleared) return@launch
            // 只在「仍在搜索且一台都没搜到」时置终态：
            // 已经拿到设备、面板已关或已连上都不该再冒出一句「未找到投屏设备」。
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

    /** 用户在面板里选中一台设备（FR-420）。 */
    fun onCastDeviceSelected(deviceId: String) {
        if (!state.castEnabled) return
        // 已经点中设备了，这一轮「搜不到」的终态与计时都作废：
        // 否则连接过程中再冒出「未找到投屏设备」会打断用户对结果的判断。
        cancelCastDiscoveryTimeout()
        // 换设备：先把上一台（含握手中的那台）收干净，避免第一台电视一直在播。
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
        // 【从这里开始就算会话在途】selectDevice 返回 true 只代表「通道已接受这次选择」，
        // Connected/HandoffStarted 还在路上；这段窗口里关面板不能停发现（见 [dismissCastSheet]）。
        castSessionPending = true
        state = state.copy(castMsg = "正在连接投屏设备…")
    }

    /**
     * 关掉设备选择面板。不结束已建立的会话。
     *
     * 【为什么要顺手 stopDiscovery】面板关掉 = 这一轮发现没有意义了。若发现继续跑，
     * 下一次 [onCastClick] 会把 `castDevices` 清空并重新 `startDiscovery`，
     * 而通道侧（GMS 的 `discovering` 仍为 true）会走「已在发现」的早退分支，
     * 不再重复回调设备列表 —— 界面就永远停在「正在搜索设备…」，纯 Chromecast 设备出不来。
     * 停掉之后下一次点击才是干净的一轮新发现。
     *
     * 【会话在途时必须推迟停发现】这条是看完通道实现才补的，不能想当然：
     * `GmsCastController` 的 `SessionManagerListener` 就是在 `startDiscovery()` 里注册、
     * 在 `stopDiscovery()` 里移除的，而 `Connected` / `Disconnected` 只从这个监听器出站。
     * 于是「刚点中设备、`Connected` 还没回来」时调 `stopDiscovery()`，等于把这一轮握手的
     * 唯一上报通道摘掉：界面永久停在「正在连接投屏设备…」，电视那头却已经收下媒体、
     * 挂着一条谁都不认识的会话（正是通道层刚要修的那类孤儿会话）。
     * 所以 [castSessionPending] 期间只记一个待办，等会话有了结果再补停。
     * 反过来，没有会话在途时停发现是安全的：那时剥离监听器不会丢任何事件。
     */
    fun dismissCastSheet() {
        cancelCastDiscoveryTimeout()
        if (castSessionPending || state.castHandshaking) {
            // 【不是漏停】会话结果（Connected/Failed/Disconnected）到达时由
            // [stopDiscoveryAfterSession] 补上，见那些分支。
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
                // 会话建立后立刻下发媒体（FR-421）。本机先暂停，避免两端同时出声。
                val media = CastMedia(
                    url = resolvedUrl,
                    title = params.title.ifEmpty { state.title },
                    subtitle = currentEpName.ifEmpty { state.title },
                    startPositionMs = state.curTime,
                    contentType = "", // 由 GmsCastController 按扩展名推断
                )
                val accepted = castController.load(media)
                if (!accepted) {
                    onCastFailure(CastUtil.Stage.Link, hasAddress = resolvedUrl.isNotEmpty())
                } else {
                    runCatching { engineHost.peek()?.pause() }
                    // 【握手窗口】Connected 到这里，远端还没确认起播（HandoffStarted 未到）。
                    // 这段窗口里本机不能播、不能拖，否则双端出声 / 续播基准被拖脏。
                    state = state.copy(castMsg = "正在投屏…", castHandshaking = true, isPlaying = false)
                }
            }
            is CastEvent.HandoffStarted -> {
                // 建立投屏进度基准：以「远端实际起播位置」为准（-1 未知才用本机位置）。
                // 远端 Seek 被拒时会带 0，避免断开后续到没看过的位置。
                beginCastClock(event.remoteStartMs)
                state = state.copy(
                    castConnected = true,
                    castHandshaking = false,
                    showCastSheet = false,
                    castPaused = false,
                    isPlaying = true,
                    castMsg = "已投屏到电视",
                )
                // 本机引擎在 Connected 阶段就被暂停，进度循环随之停掉；
                // 投屏态要靠这个循环推进时钟进度，所以这里必须重新拉起来。
                // 单测关掉（见 [startCastTicker]）：虚拟时钟下它会变成空转死循环。
                if (startCastTicker) progressLoop.start()
                // 【握手成功这里绝不能停发现】通道把 `SessionManagerListener` 挂在发现上
                // （GMS：`startDiscovery()` 注册、`stopDiscovery()` 移除），断开上报同样走它。
                // 会话已建立时停发现 = 后续「电视被关掉 / 被投到别处」再也不会上报，
                // 界面就一直停在「已投屏到电视」。被推迟的停发现只能等会话真正结束再补。
                castSessionPending = false
                castStopDiscoveryDeferred = false
            }
            is CastEvent.Failed -> onCastFailure(event.stage, event.hasAddress)
            is CastEvent.Disconnected -> onCastDisconnected(event.cause)
        }
    }

    /** 失败分流（FR-423）：地址问题优先，其次链路，最后远端拉流。 */
    private fun onCastFailure(stage: CastUtil.Stage, hasAddress: Boolean) {
        // 失败即本轮结束：发现计时与「搜不到」终态都不能留到下一次开面板。
        cancelCastDiscoveryTimeout()
        // 【失败也要收尾】Pipe 阶段失败时远端可能已经收下媒体（DLNA 已 SetAVTransportURI、
        // GMS 会话已建立但 load 失败），而下面会把 castConnected/castHandshaking 都置 false，
        // 退出页面就不再走 endSession，远端会一直挂着这条会话 / 停在暂停态。
        // 这里先静默取消一次（补 Stop、不发事件），状态由本方法自己清。
        if (state.castConnected || state.castHandshaking || castSessionPending) {
            runCatching { castController.abortPendingSession() }
        }
        // 失败也是会话的结束：关面板时被推迟的 stopDiscovery 在这里补上。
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
     * 断开后回落本机播放（FR-422）。
     *
     * 用户主动断开：静默恢复本机并从当前进度续播；链路断开：额外给一条可行动提示。
     * 这里不重建引擎、不清 `startedUrl`——本机引擎本来就还挂着同一地址，
     * 只需 seek 到投屏时刻并 `play()`，不能走 `retry()` 把 #3 的幂等判据冲掉。
     */
    private fun onCastDisconnected(cause: DisconnectCause) {
        // 断开是这一轮的终点：发现计时与「搜不到」终态一并收掉，
        // 否则下一次点开面板时还可能残留上一轮的提示。
        cancelCastDiscoveryTimeout()
        // 【续播点必须取投屏端的推算位置】`state.curTime` 在投屏态是由时钟推进的，
        // 但事件与 tick 之间有先后：直接用它可能还停在上一秒；用换算值才是断点本身。
        val resumeAt = if (castBaseAtMs >= 0L) castPositionMs() else state.curTime
        castBasePosMs = 0L
        castBaseAtMs = -1L
        castPausedAtMs = -1L
        val engine = engineHost.peek()
        runCatching {
            engine?.seekTo(resumeAt)
            engine?.play()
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
        // 会话到此结束：两个标志一并清掉，再停发现。
        // （这里直接停而不是走 [stopDiscoveryAfterSession]：断开本身就要停发现。）
        castSessionPending = false
        castStopDiscoveryDeferred = false
        castController.stopDiscovery()
    }

    // ---------------- 生命周期 ----------------

    /**
     * 仅供 `:ui:jvmTest`：停掉常驻进度循环。
     *
     * 测试没有 Activity 生命周期，`onCleared` 是 protected 且 `viewModelScope`
     * 不会自己结束；若不显式停循环，虚拟时钟上永远有下一次 `delay` 等待，
     * `runTest` 收尾会一直推进时间（表现为测试无限挂起）。
     */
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
    internal fun primeEngineForTest(url: String) {
        resolvedUrl = url
        urlReady = true
        startEngine()
    }

    /** 仅供 `:ui:jvmTest`：模拟 ViewModel 被清理（`onCleared` 是 protected）。 */
    internal fun clearForTest() {
        onCleared()
    }

    /** onCleared 置位后，任何引擎/起播路径都必须停手（见 B-7 回归）。 */
    private var cleared = false

    override fun onCleared() {
        super.onCleared()
        // 【最先置位】探测/起播协程即使被取消也可能跑到边界检查之外，
        // cleared 是最后一道闸：已清理的 VM 不得再改单例引擎或 surface 计数。
        cleared = true
        qualitySwitchJob?.cancel()
        noticeJob?.cancel()
        // 发现超时计时也是长短于页面的协程：先取消，避免它在清理后回写已销毁的 VM 状态。
        castDiscoverJob?.cancel()
        castDiscoverJob = null
        // 投屏会话与 MediaRouter 监听都长于页面：不注销会持续回调已销毁的 VM（B-7 同型泄漏）。
        // 页面离开时主动结束会话，接收端不会停在投屏界面耗电。
        // 握手期（Connected 已到、HandoffStarted 未到）同样要 endSession：否则远端已经
        // 接管、界面却认为「没投屏」，退出时跳过结束 → 电视继续播、没有停止入口。
        // 【castSessionPending 也要算】刚 selectDevice、Connected 未到的窗口里
        // castHandshaking 还是 false，漏掉它就会把这次选择丢在通道里：
        // 页面走后远端仍会完成握手并起播，而已经没有任何人能给它发 Stop。
        if (state.castConnected || state.castHandshaking || castSessionPending) castController.endSession()
        castSessionPending = false
        castStopDiscoveryDeferred = false
        // 【不能 release()】castController 是进程级单例（DengYingApp 里 by lazy）：release 会
        // shutdownNow 掉发现/下发线程池，而页面重建后不会再创建它 —— 再点投屏就在已关闭的
        // 池子上 submit，抛 RejectedExecutionException。这里只解绑回调并停止发现。
        castController.stopDiscovery()
        castController.detach()
        // 【先停进度循环与监听】否则循环会在 viewModelScope 取消前再写一次状态，
        // 且旧 VM 可能继续响应单例引擎的回调（B-6 / B-7）。
        progressLoop.stop()
        // FR-408：离开页面立即落盘位置并释放引擎。
        // 只作兜底：正常路径已由 3 秒首写、5 tick 周期和 onPaused 补写覆盖；
        // 仍遵守 3 秒门槛，不让误触留下一行 0:00 记录。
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
            // 用独立协程避免阻塞主线程；释放引擎必须立即做。
            // 不用 Thread（Kotlin/Native 上没有 java.lang.Thread），改用 ioDispatcher 上的
            // 一次性 CoroutineScope：语义与「起一个后台线程写盘」等价，且跨平台。
            kotlinx.coroutines.CoroutineScope(ioDispatcher).launch {
                val ok = store.saveHistoryBlocking(item)
                PlaybackProbe.note(
                    "history-save",
                    "vod=${params.vodId} source=${params.source} ep=${snap.curEpIndex} pos=$pos result=${if (ok) "ok" else "fail"} via=onCleared",
                )
            }
        }
        // `onCleared` 由 ViewModel 框架在**主线程**调用，故直接释放即可，
        // 不需要 withContext（这里也不是协程上下文）。
        engineHost.surfaceInactive()
        bindEngine(null)
    }
}

package com.dengying.player.playback

import com.dengying.player.data.net.HlsUtil
import com.dengying.player.platform.ioDispatcher
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 应用级播放会话单例，统一管理播放发起、引擎绑定、状态机流转与跨页面窗口切换。
 *
 * 状态机流转：`Idle -> Resolving -> Buffering -> Playing <-> Paused`，解析或播放失败进入 `Error`。
 * 线程约束：所有对外方法均须在主线程调用，内部网络与 IO 操作会自动切换至 IO 线程。
 */
object PlaybackSession {
    private const val TAG = "DY/Session"

    /** tv189 免登录试看链时长（`end=300`，见 [resolvePlayChain]） */
    private const val TRIAL_LENGTH_MS = 300_000L

    /** 试看升级的提前量：剩这么多时再去换全片，留够跨源搜索与缓冲 */
    private const val TRIAL_TAIL_MS = 40_000L

    /** 试看升级的观察步长（进度 1s 一跳，细于它没有意义） */
    private const val TRIAL_POLL_MS = 1_000L

    /** 试看尾等上限：用户长时间暂停时不把协程无限挂着 */
    private const val TRIAL_MAX_WAIT_MS = 6L * 60 * 60 * 1000

    /** 判定剧集已播至结尾的容差时间（毫秒），用于在接近片尾时将再次播放视为从头重播。 */
    private const val END_TOLERANCE_MS = 1_000L

    enum class Status { Idle, Resolving, Buffering, Playing, Paused, Error }

    data class State(
        val status: Status = Status.Idle,
        val url: String = "",
        val headers: String = "",
        val title: String = "",
        /** 片名（换源搜索用；不含集名） */
        val vodName: String = "",
        val vodId: Long = 0L,
        val source: String = "",
        val vodUri: String = "",
        val episodeIndex: Int = 0,
        val episodeName: String = "",
        val curTime: Long = 0,
        val totalTime: Long = 0,
        val buffering: Boolean = false,
        val errMsg: String = "",
        /** 是否为试看片段（免登录试看链且跨源未找到全片时为 true），用于 UI 展示试看角标。 */
        val isPreview: Boolean = false,
        /** 直播会话：不可暂停/seek，播完/出错不换源。 */
        val live: Boolean = false,
        /** 当前会话是否实际接管了宿主预览引擎（仅真正绑定预览引擎时为 true）。 */
        val adoptedPreview: Boolean = false,
        /** 跨源换线/全片升级使用的年份桶；0 = 未知。 */
        val year: Int = 0,
    ) {
        /** 是否存在可恢复的会话（详情页内嵌位据此决定恢复还是空态） */
        val hasSession: Boolean get() = url.isNotEmpty() && status != Status.Idle
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 仅测试注入：替换解析链，生产恒为 null。 */
    internal var resolvePlayChainForTest: (suspend (
        repo: com.dengying.player.data.source.SourceRepository,
        raw: String,
        source: String,
        vodId: Long,
        vodName: String,
        episodeIndex: Int,
    ) -> PlayChainResult?)? = null

    /** 仅测试注入：替换试看热升级全片检索，生产恒为 null。 */
    internal var findFullSourceForTest: (suspend (
        repo: com.dengying.player.data.source.SourceRepository,
        source: String,
        vodName: String,
        episodeIndex: Int,
        year: Int,
    ) -> Pair<String, String>?)? = null

    private var playSeq: Long = 0L
    private var playJob: kotlinx.coroutines.Job? = null
    private var previewUpgradeJob: kotlinx.coroutines.Job? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var engine: PlayerEngine? = null

    /** 会话级进度循环的句柄（测试可取消，见 [cancelProgressTickerForTest]） */
    private var progressTicker: kotlinx.coroutines.Job? = null

    init {
        progressTicker =
            scope.launch {
                while (true) {
                    kotlinx.coroutines.delay(1000)
                    val e = engine ?: continue
                    val s = _state.value
                    if (!s.hasSession) continue
                    if (s.status != Status.Playing) continue
                    _state.value = s.copy(curTime = e.currentPosition)
                }
            }
    }

    /** 仅供测试调用：停止会话级进度轮询协程，防止虚拟时钟测试中因无限循环导致无法空闲退出。 */
    fun cancelProgressTickerForTest() {
        progressTicker?.cancel()
        progressTicker = null
    }

    /** 会话挂在引擎上的监听实例（换引擎时要把它搬过去，见 [bindListener]） */
    private var engineListener: PlayerListener? = null

    /** 当前挂着的引擎（同一实例不重复 add） */
    private var listenerEngine: PlayerEngine? = null

    /** 幂等：同一地址已 setMedia 过则跳过（防重复打断），但 play 照常恢复 */
    private var lastSetUrl: String = ""

    /**
     * 最近一次观察到播放失败的媒体地址，用于在重试时绕过 [holdingMedia] 判定并强制重新装载；在 [PlayerListener.onReady] 或新的 `setMedia` 时清除。
     */
    private var failedUrl: String = ""

    /**
     * 用户当前播放意图（true 表示期望播放，false 表示期望暂停）。
     *
     * 仅由 [play]、[resume] 与 [pause] 更新；后台解析、换源或试看升级收尾均须通过 [applyIntent] 生效，避免在用户暂停后自动恢复播放。
     */
    private var playIntent = true

    /** 按用户意图起播或保持暂停：后台链路收尾必须走这里，不能直连 `play()` */
    private fun applyIntent(e: PlayerEngine) {
        if (playIntent) {
            host?.pauseEnginesExcept(e)
            e.play()
        } else {
            e.pause()
        }
    }

    fun currentState(): State = _state.value

    /**
     * 发起或切换媒体播放。
     *
     * @param rawUrl 剧集原始地址或分享页地址，必要时在会话内部完成解析
     * @param preResolved 已预解析的直链地址，非空时跳过解析链直接起播
     * @param preHeaders 与 [preResolved] 配套的请求头
     */
    fun play(
        repo: com.dengying.player.data.source.SourceRepository,
        rawUrl: String,
        title: String,
        vodName: String,
        vodId: Long,
        source: String,
        vodUri: String,
        episodeIndex: Int,
        episodeName: String,
        preResolved: String? = null,
        preHeaders: String = "",
        startAtMs: Long = 0L,
        altUrls: List<String> = emptyList(),
        localFile: Boolean = false,
        live: Boolean = false,
        year: Int = 0,
        /** 发现页首集入口专用：预览引擎装着别的流时，也优先把本会话绑到预览引擎上（不接管、不跳过 setMedia）。 */
        preferPreviewEngine: Boolean = false,
    ) {
        val isLocal = localFile || rawUrl.startsWith("file://", ignoreCase = true)
        val directMedia = live || isLocal
        val safeStartAtMs = startAtMs.coerceAtLeast(0L)
        playIntent = true
        val reqSeq = ++playSeq
        playJob?.cancel()
        playJob = null
        previewUpgradeJob?.cancel()
        previewUpgradeJob = null
        val previousStatus = _state.value.status
        val previousBuffering = _state.value.buffering
        PlaybackProbe.note(
            "session-play",
            "rawLen=${rawUrl.length} pre=${preResolved?.length ?: 0} vodId=$vodId ep=$episodeIndex start=$safeStartAtMs live=$live",
        )
        if (!directMedia) {
            val gapSrc =
                com.dengying.player.core.CmsSources
                    .byKey(source)
            if (gapSrc != null && !gapSrc.playGap.isNullOrEmpty()) {
                PlaybackProbe.note("playGap-hit", "source=${gapSrc.key} entry=session")
                _state.value =
                    _state.value.copy(
                        status = Status.Error,
                        errMsg = "该源暂不可播：${gapSrc.playGap}",
                        buffering = false,
                        adoptedPreview = false,
                    )
                return
            }
        }
        val prev = _state.value
        val switchingEpisode =
            !prev.hasSession ||
                prev.live != live ||
                prev.vodId != vodId || prev.source != source || prev.episodeIndex != episodeIndex
        val upfrontUrl = if (directMedia) rawUrl else preResolved ?: ""
        val handoffPreview =
            if (live) {
                null
            } else {
                host
                    ?.previewEngineIfAny()
                    ?.takeIf { it.adoptableMedia(upfrontUrl) }
            }
        val holding = if (live) null else (handoffPreview ?: engineHolding(upfrontUrl))
        _state.value =
            if (holding != null) {
                prev.copy(
                    live = live,
                    status = if (playIntent) Status.Playing else Status.Paused,
                    url = rawUrl,
                    headers = "",
                    title = title,
                    vodName = vodName,
                    vodId = vodId,
                    source = source,
                    vodUri = vodUri,
                    episodeIndex = episodeIndex,
                    episodeName = episodeName,
                    errMsg = "",
                    buffering = false,
                    curTime = holding.currentPosition,
                    totalTime = holding.duration.takeIf { it > 0 } ?: prev.totalTime,
                    adoptedPreview = false,
                    year = year,
                )
            } else {
                prev.copy(
                    live = live,
                    status = Status.Resolving,
                    url = rawUrl,
                    headers = "",
                    title = title,
                    vodName = vodName,
                    vodId = vodId,
                    source = source,
                    vodUri = vodUri,
                    episodeIndex = episodeIndex,
                    episodeName = episodeName,
                    errMsg = "",
                    buffering = false,
                    curTime = if (switchingEpisode) safeStartAtMs else prev.curTime,
                    totalTime = if (switchingEpisode) 0L else prev.totalTime,
                    adoptedPreview = false,
                    year = year,
                )
            }

        if (holding == null && (switchingEpisode || live || prev.status == Status.Error)) {
            engine?.stop()
            lastSetUrl = ""
            host?.previewEngineIfAny()?.takeIf { it !== engine }?.pause()
        }

        playJob = scope.launch {
            try {
                var url = if (directMedia) rawUrl else preResolved ?: ""
                var headers = if (directMedia) preHeaders else ""
                var previewOnly = false

                /** 本次是否接管了发现页的预览引擎（见下方交接段） */
                var adoptedPreview: PlayerEngine? = null
                if (!directMedia && url.isEmpty()) {
                    val resolved = resolveChain(repo, rawUrl, source, vodId, altUrls, year)
                    if (reqSeq != playSeq) return@launch
                    if (resolved == null) {
                        _state.value =
                            _state.value.copy(
                                status = Status.Error,
                                errMsg = "该线路地址解析失败，候选线路均不可用",
                                buffering = false,
                                adoptedPreview = false,
                            )
                        return@launch
                    }
                    url = resolved.url
                    headers = resolved.headers
                    previewOnly = resolved.previewOnly
                } else if (!directMedia && url.contains("end=300")) {
                    previewOnly = true
                }

                if (!directMedia) {
                    com.dengying.player.data.cache.MediaCache.warmUp()
                }
                if (reqSeq != playSeq) return@launch

                val adopted = if (live) null else host?.previewEngineIfAny()?.takeIf { it.adoptableMedia(url) }
                val preferred =
                    if (adopted == null && preferPreviewEngine && !live && url.isNotEmpty()) {
                        // 只认「独立于主引擎的预览实例」；单引擎平台 previewEngine() === peek()，此处返回 null，
                        // 保持 iOS/鸿蒙 现有行为（走 ensureEngine()，不做伪交接）。
                        host?.previewEngine()?.takeIf { it !== host?.peek() }
                    } else {
                        null
                    }
                val bound = adopted ?: preferred
                if (bound != null) {
                    if (engine !== bound) {
                        host?.pauseEnginesExcept(bound)
                        engine?.takeIf { it !== bound }?.pause()
                        engine = bound
                        bindListener(bound)
                        PlaybackProbe.note(
                            if (adopted != null) "session-adopt-preview" else "session-prefer-preview",
                            "len=${url.length} eng=${bound.hashCode()} playing=${bound.isPlaying}",
                        )
                    }
                    if (adopted != null) {
                        // 预览引擎确实已装着这条流：接管，跳过 setMedia
                        lastSetUrl = url
                        adoptedPreview = adopted
                        _state.value = _state.value.copy(adoptedPreview = true, year = year)
                    } else {
                        // 显式换绑：预览引擎装的是别的流，必须清掉 lastSetUrl 逼出 setMedia，
                        // 且 adoptedPreview 保持 null，避免触发 waitTrialTail 等接管专用逻辑
                        lastSetUrl = ""
                        adoptedPreview = null
                        _state.value = _state.value.copy(adoptedPreview = false, year = year)
                    }
                }
                val eng = ensureEngine()
                val sameMedia =
                    !live &&
                        url.isNotEmpty() &&
                        (adoptedPreview != null || lastSetUrl == url || eng.holdingMedia(url)) &&
                        !eng.reachedEnd()
                val adoptedStatus =
                    adoptedPreview?.let {
                        if (playIntent) Status.Playing else Status.Paused
                    }
                val preserveSettledState =
                    (adoptedStatus != null) || (
                        sameMedia &&
                            previousStatus in setOf(Status.Playing, Status.Paused) &&
                            !previousBuffering
                    )
                if (!preserveSettledState) {
                    _state.value =
                        _state.value.copy(
                            status = Status.Buffering,
                            buffering = true,
                            adoptedPreview = adoptedPreview != null,
                            year = year,
                        )
                }
                if (adoptedPreview == null) {
                    host?.previewEngineIfAny()?.let { previewEng ->
                        if (previewEng !== eng) {
                            previewEng.pause()
                            PlaybackProbe.note(
                                "session-pause-preview",
                                "previewEng=${previewEng.hashCode()} mainEng=${eng.hashCode()}",
                            )
                        }
                    }
                }
                if (!sameMedia) {
                    PlaybackProbe.note("session-setMedia", "len=${url.length} start=$safeStartAtMs live=$live eng=${eng.hashCode()}")
                    _state.value =
                        _state.value.copy(
                            url = url,
                            headers = headers,
                            status = Status.Buffering,
                            buffering = true,
                            isPreview = previewOnly,
                            adoptedPreview = adoptedPreview != null,
                            year = year,
                        )
                    lastSetUrl = url
                    failedUrl = ""
                    if (PlaybackHeaderPolicy.headersUnsupported(headers, eng)) {
                        PlaybackProbe.note("session-headers-unsupported", "len=${headers.length}")
                    }
                    eng.setMedia(url, headers, safeStartAtMs, live)
                } else {
                    PlaybackProbe.note(
                        "session-skip-setMedia",
                        "same url eng=${eng.hashCode()} pos=${eng.currentPosition} start=$safeStartAtMs",
                    )
                    val drift = kotlin.math.abs(eng.currentPosition - safeStartAtMs)
                    val playingNow = eng.isPlaying
                    if (safeStartAtMs > 0L && drift > 1500L && (adoptedPreview != null || !playingNow)) {
                        eng.seekTo(safeStartAtMs)
                    }
                    _state.value =
                        _state.value.copy(
                            url = url,
                            headers = headers,
                            status =
                                adoptedStatus
                                    ?: when {
                                        !playIntent -> Status.Paused
                                        preserveSettledState -> previousStatus
                                        else -> Status.Buffering
                                    },
                            buffering = playIntent && !preserveSettledState,
                            isPreview = previewOnly,
                            adoptedPreview = adoptedPreview != null,
                            year = year,
                        )
                }
                _state.value =
                    _state.value.copy(
                        adoptedPreview = adoptedPreview != null,
                        year = year,
                    )
                if (adoptedPreview == null) {
                    applyIntent(eng)
                } else {
                    PlaybackProbe.note(
                        "session-adopt-keep",
                        "playing=${adoptedPreview.isPlaying}",
                    )
                    applyIntent(adoptedPreview)
                }

                if (previewOnly) {
                    val previewUrl = url
                    val upgradeSeq = reqSeq
                    val waitTrialTail = adoptedPreview != null
                    val adoptedNow = adoptedPreview != null
                    previewUpgradeJob = scope.launch {
                        if (waitTrialTail && !awaitTrialTail(previewUrl)) return@launch
                        val alt =
                            runCatching {
                                kotlinx.coroutines.withTimeoutOrNull(20_000) {
                                    findFullSourceForTest?.invoke(repo, source, vodName, episodeIndex, year)
                                        ?: findFullSource(
                                            repo = repo,
                                            source = source,
                                            vodName = vodName,
                                            episodeIndex = episodeIndex,
                                            ioDispatcher = ioDispatcher,
                                            altLimit = 4,
                                            year = year,
                                        )
                                }
                            }.getOrNull() ?: return@launch
                        if (upgradeSeq != playSeq || _state.value.url != previewUrl || !_state.value.hasSession) return@launch
                        val pos = engine?.currentPosition ?: 0L
                        PlaybackProbe.note(
                            "session-preview-upgrade",
                            "pos=$pos len=${alt.first.length}",
                        )
                        val e2 = engine ?: return@launch
                        if (playIntent) host?.pauseEnginesExcept(e2)
                        e2.setMedia(alt.first, alt.second, pos, live = false)
                        lastSetUrl = alt.first
                        _state.value =
                            _state.value.copy(
                                url = alt.first,
                                headers = alt.second,
                                isPreview = false,
                                status = if (playIntent) Status.Buffering else Status.Paused,
                                buffering = playIntent,
                                adoptedPreview = adoptedNow,
                                year = year,
                            )
                        applyIntent(e2)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (reqSeq != playSeq) return@launch
                PlaybackProbe.note("session-play-fail", "${e::class.simpleName}: ${e.message?.take(100)}")
                _state.value =
                    _state.value.copy(
                        status = Status.Error,
                        errMsg = "播放启动失败：${e::class.simpleName}",
                        buffering = false,
                        adoptedPreview = false,
                    )
            }
        }
    }

    /**
     * 将不经由 [play] 直接在引擎发起的播放同步登记到会话状态，确保切回详情页或进入全屏时会话持有状态一致。
     *
     * 若当前状态为 `Idle` 则切换为 `Buffering`，不操作引擎实例也不修改 [lastSetUrl]。
     */
    fun registerPlayback(
        url: String,
        headers: String,
        title: String,
        vodName: String,
        vodId: Long,
        source: String,
        vodUri: String,
        episodeIndex: Int,
        episodeName: String,
    ) {
        PlaybackProbe.note(
            "session-register",
            "len=${url.length} vodId=$vodId ep=$episodeIndex",
        )
        ensureEngine()
        val cur = _state.value
        val sameEpisode =
            cur.hasSession &&
                cur.vodId == vodId && cur.source == source && cur.episodeIndex == episodeIndex
        val switchingEpisode = !sameEpisode
        _state.value =
            cur.copy(
                url = url,
                headers = headers,
                title = title,
                vodName = vodName,
                vodId = vodId,
                source = source,
                vodUri = vodUri,
                episodeIndex = episodeIndex,
                episodeName = episodeName,
                status = if (cur.status == Status.Idle) Status.Buffering else cur.status,
                errMsg = "",
                curTime = if (switchingEpisode) 0L else cur.curTime,
                totalTime = if (switchingEpisode) 0L else cur.totalTime,
                adoptedPreview = cur.adoptedPreview && sameEpisode,
                year = if (sameEpisode) cur.year else 0,
            )
    }

    /** 执行会话侧统一播放地址解析链：依次尝试 token 换链、分享页解析，失败时触发跨源换线。 */
    private suspend fun resolveChain(
        repo: com.dengying.player.data.source.SourceRepository,
        raw: String,
        source: String,
        vodId: Long,
        altUrls: List<String>,
        year: Int,
    ): PlayChainResult? =
        resolvePlayChainForTest?.invoke(repo, raw, source, vodId, _state.value.vodName, _state.value.episodeIndex)
            ?: resolvePlayChain(
                repo = repo,
                raw = raw,
                source = source,
                vodId = vodId,
                vodName = _state.value.vodName,
                episodeIndex = _state.value.episodeIndex,
                ioDispatcher = ioDispatcher,
                year = year,
            )

    fun pause() {
        PlaybackProbe.note("session-pause", "eng=${engine?.hashCode()}")
        playIntent = false
        engine?.pause()
        val cur = _state.value
        if (cur.status == Status.Playing || cur.status == Status.Buffering) {
            _state.value = cur.copy(status = Status.Paused)
        }
    }

    fun resume() {
        PlaybackProbe.note("session-resume", "eng=${engine?.hashCode()}")
        playIntent = true
        val e = engine ?: return
        host?.pauseEnginesExcept(e)
        e.play()
    }

    fun togglePlay() {
        val e = engine ?: return
        if (e.isPlaying || e.playWhenReady) pause() else resume()
    }

    fun seekTo(positionMs: Long) {
        PlaybackProbe.note("session-seek", "target=$positionMs")
        engine?.seekTo(positionMs)
        _state.value = _state.value.copy(curTime = positionMs)
    }

    fun setSpeed(speed: Float) {
        engine?.setSpeed(speed)
    }

    fun currentPosition(): Long = engine?.currentPosition ?: 0L

    fun duration(): Long = engine?.duration ?: 0L

    fun isPlaying(): Boolean = engine?.isPlaying == true

    /** 返回会话当前实际绑定的 [PlayerEngine] 实例（可能是从宿主接管的预览引擎），未绑定时返回 null。 */
    fun engineOrNull(): PlayerEngine? = engine

    /**
     * 暂停播放、重置会话状态并取消在途的解析与试看升级协程，但不释放底层引擎实例。
     *
     * 通常在详情页销毁且不存在全屏页面时调用，防止在途协程异步覆盖后续页面的状态。
     */
    fun stop() {
        PlaybackProbe.note("session-stop", "pos=${currentPosition()}")
        playSeq++
        playJob?.cancel()
        playJob = null
        previewUpgradeJob?.cancel()
        previewUpgradeJob = null
        engine?.pause()
        host?.pauseEnginesExcept(null)
        lastSetUrl = ""
        _state.value = State()
    }

    /**
     * 结束当前会话但保留已被发现页预览引擎承接的播放，不暂停该引擎。
     *
     * 用于详情页返回发现页且会话就绑定在预览引擎上的无缝交接：清掉会话状态、取消在途协程并解绑监听，
     * 让发现页按反向交接载荷直接续播同一台引擎。
     */
    fun detachKeepingEnginePlaying() {
        PlaybackProbe.note("session-detach-keep", "pos=${currentPosition()} eng=${engine?.hashCode()}")
        playSeq++
        playJob?.cancel()
        playJob = null
        previewUpgradeJob?.cancel()
        previewUpgradeJob = null
        val old = engine
        val l = engineListener
        if (old != null && l != null && listenerEngine === old) {
            runCatching { old.removeListener(l) }
        }
        listenerEngine = null
        engine = null
        lastSetUrl = ""
        failedUrl = ""
        playIntent = true
        _state.value = State()
    }

    /**
     * 详情页等待预解析而尚未调用 [play] 时的换集清理：
     * 立即停掉旧媒体并取消在途解析/升级协程。
     */
    fun cancelForSwitch() {
        PlaybackProbe.note("session-cancel-switch", "pos=${currentPosition()}")
        playSeq++
        playJob?.cancel()
        playJob = null
        previewUpgradeJob?.cancel()
        previewUpgradeJob = null
        engine?.stop()
        host?.pauseEnginesExcept(null)
        lastSetUrl = ""
        _state.value = State()
    }

    /** 由平台壳在应用启动时注入的 [PlayerEngineHost] 实例；未注入即触发播放时会直接报错。 */
    private var host: PlayerEngineHost? = null

    /** 由平台壳在 Application 启动时调用一次（见 DengYingApp.onCreate）。 */
    fun init(host: PlayerEngineHost) {
        if (this.host !== host) {
            playSeq++
            playJob?.cancel()
            playJob = null
            previewUpgradeJob?.cancel()
            previewUpgradeJob = null
            engine = null
            listenerEngine = null
            lastSetUrl = ""
            failedUrl = ""
            _state.value = State()
        }
        this.host = host
    }

    /** 判断宿主持有的预览引擎是否正在播放 [url]；命中时可直接接管该引擎并跳过解析与 `setMedia`。 */
    private fun previewHolding(url: String): PlayerEngine? {
        if (url.isEmpty()) return null
        val preview = host?.previewEngineIfAny() ?: return null
        return preview.takeIf { it.adoptableMedia(url) }
    }

    /** 判断引擎当前是否可被会话直接接管（不要求已就绪；单实例宿主仅在交接窗口内放宽）。 */
    private fun PlayerEngine.adoptableMedia(url: String): Boolean {
        if (url.isEmpty()) return false
        val isSeparatePreview = this !== host?.peek()
        return if (isSeparatePreview) {
            currentUrl == url && failedUrl != url && !reachedEnd()
        } else {
            (
                host?.isHandoffInProgress() == true &&
                    currentUrl == url && failedUrl != url && !reachedEnd()
                ) || holdingMedia(url)
        }
    }

    /** 判断当前会话引擎是否已装载且未播完 [url]；命中时保持连续播放而不重置为 `Resolving` 或清除总时长。 */
    private fun engineHolding(url: String): PlayerEngine? =
        engine?.takeIf {
            url.isNotEmpty() && !it.reachedEnd() && (lastSetUrl == url || it.holdingMedia(url))
        }

    /** 判断引擎当前是否正持有 [url]、未处于失败状态且尚未播完，用于复用既有媒体而无需重新 `setMedia`。 */
    private fun PlayerEngine.holdingMedia(url: String): Boolean =
        currentUrl == url &&
            failedUrl != url &&
            !reachedEnd() &&
            (duration > 0 || isPlaying)

    /** 已播到结尾（容差 [END_TOLERANCE_MS]）。时长未知（0）时不算结束。 */
    private fun PlayerEngine.reachedEnd(): Boolean {
        val d = duration
        return d > 0 && currentPosition >= d - END_TOLERANCE_MS
    }

    /**
     * 等待试看流播放至接近尾声（剩余不超过 [TRIAL_TAIL_MS]），以便无感切换全片并避免画面闪烁。
     *
     * @return 若等待期间地址变更、引擎失效或超时则返回 false，调用方应放弃本次升级
     */
    private suspend fun awaitTrialTail(url: String): Boolean {
        var waited = 0L
        while (true) {
            if (_state.value.url != url) return false
            val e = engine ?: return false
            val total = e.duration.takeIf { it > 0 } ?: TRIAL_LENGTH_MS
            if (total - e.currentPosition <= TRIAL_TAIL_MS) return true
            if (waited >= TRIAL_MAX_WAIT_MS) return false
            kotlinx.coroutines.delay(TRIAL_POLL_MS)
            waited += TRIAL_POLL_MS
        }
    }

    private fun ensureEngine(): PlayerEngine {
        engine?.let { return it }
        val h =
            host
                ?: error("PlaybackSession.init(host) 未被调用：平台壳必须在播放前注入引擎宿主")
        val e = h.engine()
        engine = e
        bindListener(e)
        return e
    }

    private fun bindListener(e: PlayerEngine) {
        val existing = engineListener
        if (existing != null) {
            val from = listenerEngine
            if (from === e) return
            if (from != null) from.removeListener(existing)
            e.addListener(existing)
            listenerEngine = e
            return
        }
        val l =
            object : PlayerListener {
                private fun ignoreStaleCallback(): Boolean {
                    val st = _state.value.status
                    return st == Status.Idle || st == Status.Resolving
                }

                override fun onReady(durationMs: Long) {
                    if (ignoreStaleCallback()) return
                    PlaybackProbe.note("session-ready", "dur=$durationMs")
                    failedUrl = ""
                    val eng = engine
                    val shouldPlay = playIntent && (eng == null || eng.isPlaying || eng.playWhenReady)
                    _state.value =
                        _state.value.copy(
                            status = if (shouldPlay) Status.Playing else Status.Paused,
                            totalTime = if (durationMs > 0) durationMs else _state.value.totalTime,
                            buffering = false,
                            errMsg = "",
                        )
                }

                override fun onPlaying() {
                    if (ignoreStaleCallback()) return
                    _state.value = _state.value.copy(status = Status.Playing, buffering = false)
                }

                override fun onPaused() {
                    val cur = _state.value
                    if (cur.status == Status.Playing || (cur.status == Status.Buffering && !playIntent)) {
                        _state.value = cur.copy(status = Status.Paused)
                    }
                }

                override fun onBuffering(active: Boolean) {
                    if (ignoreStaleCallback()) return
                    _state.value = _state.value.copy(buffering = active)
                }

                override fun onCompleted() {
                    if (ignoreStaleCallback()) return
                    PlaybackProbe.note("session-completed")
                    _state.value = _state.value.copy(status = Status.Paused)
                }

                override fun onError(
                    kind: com.dengying.player.player.PlaybackErrorKind,
                    code: Int,
                    message: String,
                ) {
                    if (ignoreStaleCallback()) return
                    PlaybackProbe.note("session-error", "kind=$kind code=$code")
                    failedUrl = _state.value.url
                    val headerUnsupported = PlaybackHeaderPolicy.headersUnsupported(_state.value.headers, engine)
                    _state.value =
                        _state.value.copy(
                            status = Status.Error,
                            errMsg =
                                if (headerUnsupported) {
                                    PlaybackHeaderPolicy.UNSUPPORTED_ERROR
                                } else {
                                    "播放失败（解码错误或地址失效）"
                                },
                            buffering = false,
                            adoptedPreview = false,
                        )
                }

                override fun onVideoSize(
                    width: Int,
                    height: Int,
                ) {}
            }
        engineListener = l
        listenerEngine = e
        e.addListener(l)
    }
}

/**
 * 全局统一播放地址解析链：按 token 换链、试看跨源找全片、分享页解析、失败跨源换线的顺序解析直链。
 *
 * 若获取到试看授权链（`previewOnly = true`），优先跨源检索同名全片；无全片时才回落为试看链。
 *
 * @param vodName 影片名称，用于跨源检索同名资源；为空时跳过跨源换线
 * @param episodeIndex 跨源换线时匹配候选源的集数索引
 */

/** 播放地址解析链的返回结果；当 [previewOnly] 为 true 时表示回落为试看片段，UI 可据此展示试看角标。 */
class PlayChainResult(
    val url: String,
    val headers: String,
    val previewOnly: Boolean,
)

/**
 * 跨平台播放请求头支持策略与降级文案（RISK-04）。
 *
 * 统一识别非空有效自定义请求头，并在不支持自定义请求头的引擎（鸿蒙 API 17-20 / iOS 公开 API）上给出明确换源提示。
 */
object PlaybackHeaderPolicy {
    const val UNSUPPORTED_NOTICE = "当前平台暂不支持自定义请求头，若无法播放请换源"
    const val UNSUPPORTED_ERROR = "当前平台暂不支持带自定义请求头的线路，请换源重试"

    fun hasCustomHeaders(headersJson: String): Boolean {
        val trimmed = headersJson.trim()
        if (trimmed.isEmpty() || trimmed == "{}") return false
        val obj = com.dengying.player.data.json.JsonX.parseObject(trimmed) ?: return false
        return com.dengying.player.data.json.JsonX.keys(obj).isNotEmpty()
    }

    fun headersUnsupported(headersJson: String, engine: PlayerEngine?): Boolean =
        engine != null && !engine.supportsCustomHeaders && hasCustomHeaders(headersJson)
}

/**
 * 并发探测跨源同名候选资源以获取全片直链，返回最先成功的有效结果。
 *
 * 供 [resolvePlayChain] 预解析及 [PlaybackSession] 试看起播后的后台热升级复用。
 */
suspend fun findFullSource(
    repo: com.dengying.player.data.source.SourceRepository,
    source: String,
    vodName: String,
    episodeIndex: Int,
    ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    altLimit: Int = Int.MAX_VALUE,
    year: Int = 0,
): Pair<String, String>? {
    PlaybackProbe.note("session-switch-source")
    if (vodName.isEmpty()) return null
    val alts =
        repo
            .findAltSources(repo.allSources(), source, vodName, year = year)
            .filter { it.sourceKey != source }
            .take(altLimit)
    return kotlinx.coroutines.supervisorScope {
        val deferred =
            alts.map { alt ->
                async(ioDispatcher) {
                    runCatching {
                        val altSrc =
                            com.dengying.player.core.CmsSources
                                .byKey(alt.sourceKey)
                                ?: return@runCatching null
                        val u = repo.fetchAltPlayUrl(altSrc, alt.vodId, episodeIndex)
                        if (u.isEmpty()) return@runCatching null
                        val oc = HlsUtil.resolvePlayUrlOrFail(u)
                        if (!oc.resolved) null else oc.url to ""
                    }.getOrNull()
                }
            }
        val pending = deferred.toMutableList()
        while (pending.isNotEmpty()) {
            val finished =
                kotlinx.coroutines.selects.select<Int> {
                    pending.forEachIndexed { i, d -> d.onAwait { i } }
                }
            val r = pending.removeAt(finished).await()
            if (r != null) {
                deferred.forEach { if (it.isActive) it.cancel() }
                return@supervisorScope r
            }
        }
        null
    }
}

suspend fun resolvePlayChain(
    repo: com.dengying.player.data.source.SourceRepository,
    raw: String,
    source: String,
    vodId: Long,
    vodName: String,
    episodeIndex: Int,
    ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    /**
     * 换源兜底最多试几个候选。详情页保持全量（默认）；发现页传小值——
     * 它是**批量预解析**场景，跨源搜索一条就要 1-3s，全量候选会把
     * 出网闸堵死，中心项的起播延迟被拉到 10s 级。
     */
    altLimit: Int = Int.MAX_VALUE,
    /**
     * 遇到试看链时是否阻塞等待跨源全片搜索完成。
     *
     * 为 `false`（默认）时立即返回试看链并由 [PlaybackSession.play] 后台热升级；为 `true` 时在超时预算内等待全片直链。
     */
    waitForFullSource: Boolean = false,
    year: Int = 0,
): PlayChainResult? {
    val src =
        com.dengying.player.core.CmsSources
            .byKey(source)
    var url = raw
    var headers = ""
    var previewUrl = ""

    if (src != null && src.caps.token) {
        val r = repo.resolveSourcePlay(src, vodId, raw, "")
        if (r.url.isNotEmpty()) {
            if (r.previewOnly) {
                previewUrl = r.url
            } else {
                url = r.url
                headers = r.headers
            }
        }
    }

    suspend fun tryAltSources(): Pair<String, String>? =
        findFullSource(repo, source, vodName, episodeIndex, ioDispatcher, altLimit, year)

    if (previewUrl.isNotEmpty()) {
        if (waitForFullSource) {
            val alt =
                runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(12_000) { tryAltSources() }
                }.getOrNull()
            if (alt != null) return PlayChainResult(alt.first, alt.second, previewOnly = false)
            PlaybackProbe.note("session-preview-fallback")
            return PlayChainResult(previewUrl, "", previewOnly = true)
        }
        PlaybackProbe.note("session-preview-faststart")
        return PlayChainResult(previewUrl, "", previewOnly = true)
    }

    if (headers.isEmpty()) {
        val outcome = HlsUtil.resolvePlayUrlOrFail(url)
        if (outcome.resolved) {
            return PlayChainResult(outcome.url, "", previewOnly = false)
        }
    } else {
        return PlayChainResult(url, headers, previewOnly = false)
    }

    val alt =
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(12_000) { tryAltSources() }
        }.getOrNull()
    return alt?.let { PlayChainResult(it.first, it.second, previewOnly = false) }
}

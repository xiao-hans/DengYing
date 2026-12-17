package com.dengying.player.ui.player

import com.dengying.player.player.PlaybackErrorKind
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlin.concurrent.Volatile
import kotlin.math.abs
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.currentItem
import platform.AVFoundation.duration
import platform.AVFoundation.presentationSize
import platform.AVFoundation.currentTime
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.removeTimeObserver
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.setRate
import platform.AVFoundation.timeControlStatus
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.darwin.NSEC_PER_SEC

/**
 * 基于 [AVPlayer] 的 iOS 端 [PlayerEngine] 实现，在主线程单线程运行并通过 250ms 周期观察者同步状态与进度。
 *
 * `viewHandle()` 返回用于渲染的 [AVPlayerLayer]；受平台公开 API 限制，`setMedia` 暂不注入自定义 HTTP 请求头。
 */
@OptIn(ExperimentalForeignApi::class)
class AvPlayerEngine : PlayerEngine {

    private val player = AVPlayer()

    /** 画面承载层：由 `VideoSurface` 取走挂到 `UIView` 上 */
    private val layer: AVPlayerLayer = AVPlayerLayer.playerLayerWithPlayer(player)

    private val listeners = mutableListOf<PlayerListener>()

    private var timeObserver: Any? = null

    private var endObserver: Any? = null

    /** 一次 `setMedia` 的生命周期内，`onReady` 只发一次 */
    private var readyFired = false

    private var lastBuffering: Boolean? = null

    private var lastPlaying: Boolean? = null

    private var lastDurationMs: Long = 0L

    private var lastVideoW: Int = 0

    private var lastVideoH: Int = 0

    /** Surface 挂上/摘下由 host 通知，用于区分「主动暂停」与「意外停住」 */
    private var surfaceAttached = false

    /** 目标倍速：暂停或未就绪时保存，恢复播放及新媒体就绪后统一应用，避免暂停态调用 `setRate` 意外起播。 */
    private var targetSpeed: Float = 1f

    /** 是否处于期望播放态，供就绪/起播回调同步 [targetSpeed]。 */
    private var wantPlay: Boolean = false

    init {
        layer.videoGravity = AVLayerVideoGravityResizeAspect
        installTimeObserver()
        endObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVPlayerItemDidPlayToEndTimeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { note: NSNotification? ->
            val current = player.currentItem
            val finished = note?.`object`
            if (current == null || finished != current) return@addObserverForName
            PlaybackProbe.note("engine-completed", "")
            listeners.toList().forEach { it.onCompleted() }
        }
    }

    override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
        val nsUrl = NSURL.URLWithString(url)
        if (nsUrl == null) {
            PlaybackProbe.note("engine-bad-url", "len=${url.length}")
            listeners.toList().forEach {
                it.onError(PlaybackErrorKind.SourceGone, -1, "URL 不可解析")
            }
            return
        }
        if (headersJson.isNotEmpty()) {
            PlaybackProbe.note("engine-headers-dropped", "len=${headersJson.length}")
        }
        readyFired = false
        wantPlay = false
        lastBuffering = null
        lastPlaying = null
        lastDurationMs = 0L
        lastVideoW = 0
        lastVideoH = 0
        currentUrl = url

        player.replaceCurrentItemWithPlayerItem(AVPlayerItem(uRL = nsUrl))
        if (startPositionMs > 0) {
            player.seekToTime(secondsToTime(startPositionMs / 1000.0))
        }
        PlaybackProbe.note("engine-set-media", "startMs=$startPositionMs")
    }

    override fun play() {
        wantPlay = true
        if (targetSpeed != 1f) {
            player.setRate(targetSpeed)
        } else {
            player.play()
        }
        PlaybackProbe.note("engine-play", "speed=$targetSpeed")
    }

    override fun pause() {
        wantPlay = false
        player.pause()
        PlaybackProbe.note("engine-pause", "")
    }

    override fun stop() {
        wantPlay = false
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        currentUrl = null
        lastDurationMs = 0L
        readyFired = false
        lastBuffering = null
        lastPlaying = null
        PlaybackProbe.note("engine-stop", "")
    }

    override fun seekTo(positionMs: Long) {
        player.seekToTime(secondsToTime(positionMs / 1000.0))
    }

    override fun setSpeed(speed: Float) {
        val clamped = if (speed > 0f && !speed.isNaN()) speed else 1f
        targetSpeed = clamped
        if (player.rate != 0f) {
            player.setRate(clamped)
        }
    }

    override fun release() {
        wantPlay = false
        player.pause()
        currentUrl = null
        timeObserver?.let { player.removeTimeObserver(it) }
        timeObserver = null
        endObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        endObserver = null
        player.replaceCurrentItemWithPlayerItem(null)
        listeners.clear()
        PlaybackProbe.note("engine-release", "")
    }

    override val currentPosition: Long
        get() = (CMTimeGetSeconds(player.currentTime()) * 1000).toLong().coerceAtLeast(0L)

    override val duration: Long
        get() = lastDurationMs

    override val isPlaying: Boolean
        get() = player.rate != 0f

    override val playWhenReady: Boolean
        get() = wantPlay

    override var currentUrl: String? = null
        private set

    override val supportsCustomHeaders: Boolean get() = false

    override fun addListener(listener: PlayerListener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    override fun removeListener(listener: PlayerListener) {
        listeners.remove(listener)
    }

    override fun viewHandle(): Any? = layer

    private fun secondsToTime(seconds: Double) =
        CMTimeMakeWithSeconds(seconds, NSEC_PER_SEC.toInt())

    private fun installTimeObserver() {
        timeObserver = player.addPeriodicTimeObserverForInterval(
            interval = secondsToTime(0.25),
            queue = null,
        ) { _ -> onTick() }
    }

    /** 每 250ms：刷新时长，并派发 ready / error / buffering / playing 状态迁移 */
    private fun onTick() {
        val item = player.currentItem ?: return

        when (item.status) {
            AVPlayerItemStatusFailed -> {
                val err = item.error
                val code = (err?.code ?: 0L).toLong()
                val kind = classify(code, err?.domain)
                PlaybackProbe.note("engine-error", "kind=$kind code=$code")
                listeners.toList().forEach {
                    it.onError(kind, code.toInt(), err?.localizedDescription ?: "未知错误")
                }
                return
            }

            AVPlayerItemStatusReadyToPlay -> {
                val ms = (CMTimeGetSeconds(item.duration) * 1000).toLong()
                if (ms > 0 && ms != lastDurationMs) lastDurationMs = ms
                if (!readyFired && lastDurationMs > 0) {
                    readyFired = true
 PlaybackProbe.note("engine-ready", "durationMs=$lastDurationMs")
                    listeners.toList().forEach { it.onReady(lastDurationMs) }
                }
                val size = item.presentationSize
                val w = size.useContents { width }.toInt()
                val h = size.useContents { height }.toInt()
                if (readyFired && w > 0 && h > 0 && (w != lastVideoW || h != lastVideoH)) {
                    lastVideoW = w
                    lastVideoH = h
                    listeners.toList().forEach { it.onVideoSize(w, h) }
                }
            }

            else -> Unit
        }

        val buffering =
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
        if (buffering != lastBuffering) {
            lastBuffering = buffering
            listeners.toList().forEach { it.onBuffering(buffering) }
        }

        val playing = player.timeControlStatus == AVPlayerTimeControlStatusPlaying
        if (playing && wantPlay && abs(player.rate - targetSpeed) > 0.01f) {
            player.setRate(targetSpeed)
        }
        if (playing != lastPlaying) {
            lastPlaying = playing
            if (playing) {
                listeners.toList().forEach { it.onPlaying() }
            } else if (surfaceAttached) {
                listeners.toList().forEach { it.onPaused() }
            }
        }
    }

    /**
     * 将 AVFoundation / `NSURLErrorDomain` 错误码映射为统一的 [PlaybackErrorKind]，其中网络与 ATS 错误（`-1022`）归类为 [PlaybackErrorKind.Network]。
     */
    private fun classify(code: Long, domain: String?): PlaybackErrorKind = when {
        domain == null -> PlaybackErrorKind.Unknown
        domain.contains("NSURLErrorDomain") -> when (code) {
            -1001L, -1003L, -1004L, -1005L, -1009L, -1022L -> PlaybackErrorKind.Network
            -1100L, -1101L -> PlaybackErrorKind.SourceGone
            else -> PlaybackErrorKind.Unknown
        }
        domain.contains("AVFoundationErrorDomain") -> when (code) {
            -11800L, -11828L -> PlaybackErrorKind.Decode
            -1102L, -11850L -> PlaybackErrorKind.SourceGone
            else -> PlaybackErrorKind.Unknown
        }
        else -> PlaybackErrorKind.Unknown
    }

    /** 由 [IosPlayerEngineHost] 在画面挂上时调用 */
    internal fun onSurfaceAttached() {
        surfaceAttached = true
    }

    /** 由 [IosPlayerEngineHost] 在画面摘下时调用 */
    internal fun onSurfaceDetached() {
        surfaceAttached = false
    }
}

/**
 * iOS 端 [PlayerEngineHost] 单例实现，维护全局唯一的 [AvPlayerEngine] 实例。
 *
 * `surfaceCount` 归零时仅暂停播放而不释放缓冲与进度；`peek()` 仅在已初始化时返回实例。
 */
object IosPlayerEngineHost : PlayerEngineHost {

    private var instance: AvPlayerEngine? = null

    private var surfaces = 0

    /** 页面交接窗口标志，为 `true` 时允许绑定表面计数短暂归零而不触发引擎暂停。 */
    @Volatile
    private var handoffInProgress = false

    override fun engine(): PlayerEngine {
        instance?.let { return it }
        val created = AvPlayerEngine()
        instance = created
        PlaybackProbe.note("host-engine-created", "")
        return created
    }

    override fun peek(): PlayerEngine? = instance

    /** 返回供发现页预览复用的主引擎实例，通过复用同一 [AvPlayerEngine] 与当前地址匹配实现无缝交接。 */
    override fun previewEngine(): PlayerEngine = engine()

    /** 已经装过媒体的主引擎可以当作预览引擎交回会话；没装过就返回 null。 */
    override fun previewEngineIfAny(): PlayerEngine? =
        instance?.takeIf { it.currentUrl != null }

    override fun isHandoffInProgress(): Boolean = handoffInProgress

    override fun setHandoffInProgress(inProgress: Boolean) {
        if (handoffInProgress == inProgress) return
        handoffInProgress = inProgress
        PlaybackProbe.note("host-handoff", "inProgress=$inProgress")
    }

    override fun pauseEnginesExcept(keep: PlayerEngine?) {
        instance?.takeIf { it !== keep && (it.isPlaying || it.playWhenReady) }?.pause()
    }

    override fun surfaceActive() {
        surfaces += 1
        instance?.onSurfaceAttached()
        PlaybackProbe.note("host-surface-active", "count=$surfaces")
    }

    override fun surfaceInactive() {
        if (surfaces > 0) surfaces -= 1
        val engine = instance
        if (surfaces == 0 && engine != null) {
            engine.onSurfaceDetached()
            if (handoffInProgress) {
                PlaybackProbe.note("host-no-surface-handoff", "")
            } else {
                engine.pause()
                PlaybackProbe.note("host-no-surface-paused", "")
            }
        }
    }

    override fun forceRelease() {
        surfaces = 0
        instance?.release()
        instance = null
        PlaybackProbe.note("host-force-release", "")
    }

    override fun surfaceCount(): Int = surfaces
}

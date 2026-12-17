package com.dengying.player.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import com.dengying.player.data.cache.MediaCache
import com.dengying.player.data.cache.MediaCacheDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.dengying.player.data.json.JsonX
import com.dengying.player.player.PlaybackErrorKind
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerListener

/**
 * Media3 ExoPlayer 的唯一封装点，负责实例创建、数据源装配、播放控制与释放，并向上暴露窄接口 [PlayerEngine]。
 *
 * 请求头在数据源工厂层统一注入；通过播放参数支持任意浮点倍速，换集或切换清晰度采用释放后重建策略。
 */
@UnstableApi
object PlayerFactory {

    /** 发现页预览档：起播 2.5s；min/重缓冲保持 15s，满足 min ≥ 两者且避开饿死循环 */
    private const val PREVIEW_MIN_BUFFER_MS = 15_000
    private const val PREVIEW_BUFFER_FOR_PLAYBACK_MS = 2_500
    private const val PREVIEW_BUFFER_AFTER_REBUFFER_MS = 15_000

    /** 直播起播/重缓冲门槛：直播实时窗口远小于 30s，沿用点播 15s/30s 会让首帧极慢。 */
    internal const val LIVE_BUFFER_FOR_PLAYBACK_MS = 1_500
    internal const val LIVE_BUFFER_AFTER_REBUFFER_MS = 3_000

    /** 交给 Media3 的音频焦点开关：开启后系统音频焦点变化可直接暂停其它音频，并与壳层互斥逻辑叠加。 */
    internal const val HANDLE_AUDIO_FOCUS = true

    /** 构造媒体类音频属性：用途为媒体、内容类型为影视，供 [create] 启用音频焦点管理。 */
    internal fun buildAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

    /** 创建并配置 ExoPlayer 实例：启用音频焦点自动管理（`handleAudioFocus = true`），不设置唤醒锁且不挂载 MediaSession。 */
    fun create(
        context: Context,
        preview: Boolean = false,
        isLive: () -> Boolean = { false },
    ): ExoPlayer {
        val minBufferMs = if (preview) PREVIEW_MIN_BUFFER_MS else 30_000
        val maxBufferMs = 60_000
        val bufferForPlaybackMs = if (preview) PREVIEW_BUFFER_FOR_PLAYBACK_MS else 15_000
        val bufferForPlaybackAfterRebufferMs = if (preview) PREVIEW_BUFFER_AFTER_REBUFFER_MS else 30_000
        return ExoPlayer.Builder(context)
            .setAudioAttributes(buildAudioAttributes(), HANDLE_AUDIO_FOCUS)
            .setLoadControl(
                LiveAwareLoadControl(
                    isLive = isLive,
                    minBufferMs = minBufferMs,
                    maxBufferMs = maxBufferMs,
                    bufferForPlaybackMs = bufferForPlaybackMs,
                    bufferForPlaybackAfterRebufferMs = bufferForPlaybackAfterRebufferMs,
                )
            )
            .build()
            .apply { playWhenReady = false }
    }

    /**
     * 根据播放地址与请求头构建 MediaSource：地址含 `.m3u8` 时使用 `HlsMediaSource`，否则使用 `ProgressiveMediaSource`。
     *
     * 数据源外层经 [MediaCacheDataSource] 包装，缓存不可用时自动降级为无缓存直连。
     */
    fun mediaSource(
        context: Context,
        url: String,
        headersJson: String,
        headers: Map<String, String> = emptyMap(),
        live: Boolean = false,
    ): MediaSource {
        val networkFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(
                headers["User-Agent"]
                    ?: "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36"
            )
            .setAllowCrossProtocolRedirects(true)

        val props = HashMap<String, String>()
        props.putAll(parseHeaders(headersJson))
        props.putAll(headers)
        if (props.isNotEmpty()) {
            networkFactory.setDefaultRequestProperties(props)
        }

        val baseFactory = DefaultDataSource.Factory(context, networkFactory)

        val isLocal = url.startsWith("file://", ignoreCase = true)
        val factory = if (isLocal || live) baseFactory else MediaCacheDataSource.wrap(baseFactory)
        val item = MediaItem.fromUri(url)
        return if (url.substringBefore('?').lowercase().endsWith(".m3u8")) {
            HlsMediaSource.Factory(factory).createMediaSource(item)
        } else {
            ProgressiveMediaSource.Factory(factory).createMediaSource(item)
        }
    }

    /** 解析请求头 JSON 字符串为键值对映射；内容为空或解析失败时返回空映射，不阻断播放。 */
    fun parseHeaders(json: String): Map<String, String> {
        if (json.isEmpty()) return emptyMap()
        val obj = JsonX.parseObject(json) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (k in JsonX.keys(obj)) out[k] = JsonX.str(obj, k, "")
        return out
    }
}

/** [PlayerEngine] 的 Media3 实现（Android = Media3 ExoPlayer） */
@UnstableApi
class Media3Engine(
    private val context: Context,
    private val preview: Boolean = false,
    private val onWillPlay: ((Media3Engine) -> Unit)? = null,
) : PlayerEngine {

    /** ExoPlayer 实例构造策略：在引擎初始化时即刻创建而非延迟到 `setMedia`，确保 `viewHandle()` 始终非空以便视图一次完成绑定。 */
    @Volatile
    private var currentLive = false

    private val player: ExoPlayer = PlayerFactory.create(context, preview) { currentLive }.also { p ->
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        PlaybackProbe.note("STATE_READY")
                        val d = p.duration
                        val dur = if (d == androidx.media3.common.C.TIME_UNSET || d < 0) 0L else d
                        listeners.forEach { it.onReady(dur) }
                        reportBuffering(false)
                    }
                    Player.STATE_BUFFERING -> {
                        PlaybackProbe.note("STATE_BUFFERING")
                        reportBuffering(true)
                    }
                    Player.STATE_ENDED -> {
                        PlaybackProbe.note("STATE_ENDED")
                        reportBuffering(false)
                        listeners.forEach { it.onCompleted() }
                    }
                    Player.STATE_IDLE -> reportBuffering(false)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    listeners.forEach { it.onPlaying() }
                } else {
                    listeners.forEach { it.onPaused() }
                }
            }

            override fun onIsLoadingChanged(isLoading: Boolean) {
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                PlaybackProbe.note("VIDEO_SIZE", "${videoSize.width}x${videoSize.height}")
                listeners.forEach { it.onVideoSize(videoSize.width, videoSize.height) }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                PlaybackProbe.note("PLAYER_ERROR", "code=${error.errorCode}")
                listeners.forEach {
                    it.onError(errorKindOf(error.errorCode), error.errorCode, error.message ?: "")
                }
            }
        })
    }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<PlayerListener>()

    /** 上一次上报的缓冲状态（去重基准），由 [reportBuffering] 统一写入并与播放器 `playbackState` 保持一致。 */
    private var lastBuffering = false

    /**
     * 按状态变化去重上报缓冲状态：仅在值变更时触发回调，与 `playbackState` 严格对应（`STATE_BUFFERING` 为 `true`，其余状态为 `false`）。
     */
    private fun reportBuffering(active: Boolean) {
        if (lastBuffering == active) return
        lastBuffering = active
        listeners.forEach { it.onBuffering(active) }
    }

    override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
        setMedia(url, headersJson, startPositionMs, live = false)
    }

    override fun setMedia(url: String, headersJson: String, startPositionMs: Long, live: Boolean) {
        PlaybackProbe.note("setMedia", "len=${url.length} headers=${headersJson.isNotEmpty()} start=$startPositionMs live=$live")
        currentLive = live
        currentUrl = url
        player.setMediaSource(PlayerFactory.mediaSource(context, url, headersJson, live = live))
        if (!live && startPositionMs > 0) player.seekTo(startPositionMs)
        if (player.playWhenReady) onWillPlay?.invoke(this)
        player.prepare()
    }

    override fun play() {
        PlaybackProbe.note("engine-play-call", "preview=$preview eng=${hashCode()}")
        onWillPlay?.invoke(this)
        player.playWhenReady = true
        player.play()
    }

    override fun pause() {
        PlaybackProbe.note("engine-pause-call")
        player.pause()
    }

    override fun stop() {
        PlaybackProbe.note("engine-stop-call")
        currentLive = false
        currentUrl = null
        player.stop()
        player.clearMediaItems()
        reportBuffering(false)
    }

    override fun seekTo(positionMs: Long) {
        PlaybackProbe.note("engine-seek", "target=$positionMs")
        player.seekTo(positionMs)
    }

    override fun setSpeed(speed: Float) {
        player.setPlaybackParameters(androidx.media3.common.PlaybackParameters(speed))
    }

    override fun release() {
        listeners.clear()
        currentUrl = null
        try {
            player.release()
        } catch (e: Exception) {
        }
    }

    override val currentPosition: Long
        get() = player.currentPosition

    override val duration: Long
        get() {
            val d = player.duration
            return if (d == androidx.media3.common.C.TIME_UNSET || d < 0) 0L else d
        }

    override val isPlaying: Boolean
        get() = player.isPlaying

    /** 当前播放意图；处于缓冲阶段时 [isPlaying] 为 `false`，但该属性仍为 `true`。 */
    override val playWhenReady: Boolean
        get() = player.playWhenReady

    override var currentUrl: String? = null
        private set

    override fun addListener(listener: PlayerListener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: PlayerListener) {
        listeners.remove(listener)
    }

    override fun viewHandle(): Any? = player

    /** 将 Media3 播放错误码映射为跨平台错误分类（见 [PlaybackErrorKind]）。 */
    private fun errorKindOf(code: Int): PlaybackErrorKind = when (code) {
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        -> PlaybackErrorKind.Network

        androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        -> PlaybackErrorKind.SourceGone

        else -> PlaybackErrorKind.Decode
    }
}

/**
 * 判定直播流在低延迟策略下是否满足起播缓冲条件（纯函数）。
 *
 * 将直播起播与重缓冲阈值分别设为 1.5s 与 3.0s（低于点播的 15s / 30s），同时受 `targetLiveOffsetUs / 2` 上限约束。
 */
internal fun shouldStartLivePlayback(
    bufferedDurationUs: Long,
    playbackSpeed: Float,
    rebuffering: Boolean,
    targetLiveOffsetUs: Long,
): Boolean {
    val playoutUs =
        if (playbackSpeed == 1f || playbackSpeed <= 0f) {
            bufferedDurationUs
        } else {
            (bufferedDurationUs.toDouble() / playbackSpeed).toLong()
        }
    var thresholdUs =
        (if (rebuffering) PlayerFactory.LIVE_BUFFER_AFTER_REBUFFER_MS else PlayerFactory.LIVE_BUFFER_FOR_PLAYBACK_MS) * 1_000L
    if (targetLiveOffsetUs != C.TIME_UNSET) {
        thresholdUs = minOf(targetLiveOffsetUs / 2L, thresholdUs)
    }
    return thresholdUs <= 0L || playoutUs >= thresholdUs
}

@UnstableApi
private class LiveAwareLoadControl(
    private val isLive: () -> Boolean,
    minBufferMs: Int,
    maxBufferMs: Int,
    bufferForPlaybackMs: Int,
    bufferForPlaybackAfterRebufferMs: Int,
) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    minBufferMs,
    maxBufferMs,
    bufferForPlaybackMs,
    bufferForPlaybackAfterRebufferMs,
    DEFAULT_TARGET_BUFFER_BYTES,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    DEFAULT_BACK_BUFFER_DURATION_MS,
    DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
) {
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (isLive() || parameters.targetLiveOffsetUs != C.TIME_UNSET) {
            return shouldStartLivePlayback(
                bufferedDurationUs = parameters.bufferedDurationUs,
                playbackSpeed = parameters.playbackSpeed,
                rebuffering = parameters.rebuffering,
                targetLiveOffsetUs = parameters.targetLiveOffsetUs,
            )
        }
        return super.shouldStartPlayback(parameters)
    }
}

package com.dengying.player.playback

import com.dengying.player.data.source.SourceRepository
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 校验暂停态下触发 `onReady`（如 seek/缓冲就绪）及缓冲期暂停时，会话状态保持 `Paused` 不被误刷回 `Playing`。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSessionPauseStateTest {

    private val main = StandardTestDispatcher()
    private val repo by lazy { SourceRepository() }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @AfterTest
    fun tearDown() {
        PlaybackSession.resolvePlayChainForTest = null
        PlaybackSession.stop()
        PlaybackSession.cancelProgressTickerForTest()
        Dispatchers.resetMain()
    }

    @Test
    fun onReadyWhilePausedKeepsPausedStatus() = runTest(main) {
        val engine = PauseAwareEngine()
        PlaybackSession.init(Host(engine))
        PlaybackSession.cancelProgressTickerForTest()

        playVod("https://cdn.example.com/ep1.m3u8")
        advanceUntilIdle()
        engine.emitReady(durationMs = 600_000L)
        engine.emitPlaying()
        assertEquals(PlaybackSession.Status.Playing, PlaybackSession.state.value.status)

        PlaybackSession.pause()
        assertEquals(PlaybackSession.Status.Paused, PlaybackSession.state.value.status)
        assertFalse(engine.playWhenReady)

        // 模拟暂停态拖动进度条：Media3 会依次触发 STATE_BUFFERING -> STATE_READY，不发 onIsPlayingChanged
        PlaybackSession.seekTo(180_000L)
        engine.emitBuffering(true)
        engine.emitReady(durationMs = 600_000L)
        engine.emitBuffering(false)

        val st = PlaybackSession.state.value
        assertEquals(PlaybackSession.Status.Paused, st.status, "暂停态 seek 后 onReady 不得把状态改回 Playing")
        assertEquals(180_000L, st.curTime)
        assertFalse(st.buffering)

        // 再次点击切换应正常恢复播放
        PlaybackSession.togglePlay()
        assertTrue(engine.playWhenReady)
        assertEquals(PlaybackSession.Status.Playing, PlaybackSession.state.value.status)
    }

    @Test
    fun pauseDuringBufferingStaysPausedWhenReadyArrives() = runTest(main) {
        val engine = PauseAwareEngine()
        PlaybackSession.init(Host(engine))
        PlaybackSession.cancelProgressTickerForTest()

        playVod("https://cdn.example.com/ep2.m3u8")
        advanceUntilIdle()
        assertEquals(PlaybackSession.Status.Buffering, PlaybackSession.state.value.status)
        assertTrue(engine.playWhenReady)
        assertFalse(engine.isPlaying)

        // 缓冲期用户点暂停：此时 ExoPlayer 原本 isPlaying=false，pause() 不会回调 onIsPlayingChanged(false)
        PlaybackSession.togglePlay()
        assertFalse(engine.playWhenReady)
        assertEquals(PlaybackSession.Status.Paused, PlaybackSession.state.value.status)

        engine.emitReady(durationMs = 420_000L)
        assertEquals(PlaybackSession.Status.Paused, PlaybackSession.state.value.status, "缓冲期暂停后就绪必须维持 Paused")
        assertFalse(PlaybackSession.state.value.buffering)
    }

    private fun playVod(url: String) {
        PlaybackSession.play(
            repo = repo,
            rawUrl = url,
            title = "测试剧",
            vodName = "测试剧",
            vodId = 100L,
            source = "jyzy",
            vodUri = "vod://100",
            episodeIndex = 0,
            episodeName = "第1集",
            preResolved = url,
        )
    }

    private class Host(private val engine: PlayerEngine) : PlayerEngineHost {
        override fun engine(): PlayerEngine = engine
        override fun peek(): PlayerEngine = engine
        override fun surfaceActive() = Unit
        override fun surfaceInactive() = Unit
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = 1
    }

    /** 模拟 Media3Engine：`play()` 只立 playWhenReady，仅在就绪且状态变化时回调 `onPlaying`/`onPaused`。 */
    private class PauseAwareEngine : PlayerEngine {
        private val listeners = mutableListOf<PlayerListener>()
        private var ready = false
        override var currentUrl: String? = null
            private set
        override var currentPosition: Long = 0L
        override var duration: Long = 0L
        override var isPlaying: Boolean = false
            private set
        override var playWhenReady: Boolean = false
            private set

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            currentUrl = url
            currentPosition = startPositionMs
            duration = 0L
            ready = false
            isPlaying = false
        }

        override fun play() {
            playWhenReady = true
            if (ready && !isPlaying) {
                isPlaying = true
                listeners.toList().forEach { it.onPlaying() }
            }
        }

        override fun pause() {
            val wasPlaying = isPlaying
            playWhenReady = false
            isPlaying = false
            if (wasPlaying) {
                listeners.toList().forEach { it.onPaused() }
            }
        }

        override fun seekTo(positionMs: Long) {
            currentPosition = positionMs
        }

        override fun setSpeed(speed: Float) = Unit
        override fun release() {
            listeners.clear()
        }

        override fun addListener(listener: PlayerListener) {
            listeners += listener
        }

        override fun removeListener(listener: PlayerListener) {
            listeners -= listener
        }

        override fun viewHandle(): Any? = null

        fun emitReady(durationMs: Long) {
            ready = true
            duration = durationMs
            listeners.toList().forEach { it.onReady(durationMs) }
        }

        fun emitPlaying() {
            isPlaying = true
            listeners.toList().forEach { it.onPlaying() }
        }

        fun emitBuffering(active: Boolean) {
            listeners.toList().forEach { it.onBuffering(active) }
        }
    }
}

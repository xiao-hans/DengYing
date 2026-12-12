package com.dengying.player.playback

import com.dengying.player.data.source.SourceRepository
import com.dengying.player.player.PlaybackErrorKind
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

/** 验证 RISK-04：跨平台播放自定义请求头能力判定与不支持平台（鸿蒙/iOS）的明确降级错误文案。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackHeaderPolicyTest {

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
    fun hasCustomHeadersDetectsOnlyNonEmptyJsonObjects() {
        assertFalse(PlaybackHeaderPolicy.hasCustomHeaders(""))
        assertFalse(PlaybackHeaderPolicy.hasCustomHeaders("   "))
        assertFalse(PlaybackHeaderPolicy.hasCustomHeaders("{}"))
        assertFalse(PlaybackHeaderPolicy.hasCustomHeaders(" { } "))
        assertFalse(PlaybackHeaderPolicy.hasCustomHeaders("not-json"))
        assertTrue(PlaybackHeaderPolicy.hasCustomHeaders("""{"Referer":"https://example.com"}"""))
    }

    @Test
    fun unsupportedHeaderEngineSurfacesExplicitErrorMessageOnFailure() = runTest(main) {
        val engine = HeaderCapabilityEngine(supportsHeaders = false)
        PlaybackSession.init(SingleHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        PlaybackSession.resolvePlayChainForTest = { _, _, _, _, _, _ ->
            PlayChainResult(
                url = "https://cdn.example.com/protected.m3u8",
                headers = """{"Referer":"https://origin.example.com"}""",
                previewOnly = false,
            )
        }

        PlaybackSession.play(
            repo = repo,
            rawUrl = "raw-protected",
            title = "测试",
            vodName = "测试",
            vodId = 10L,
            source = "test",
            vodUri = "test://10",
            episodeIndex = 0,
            episodeName = "第 1 集",
        )
        advanceUntilIdle()
        engine.emitError(PlaybackErrorKind.SourceGone, 403, "403 Forbidden")

        val state = PlaybackSession.state.value
        assertEquals(PlaybackSession.Status.Error, state.status)
        assertEquals(PlaybackHeaderPolicy.UNSUPPORTED_ERROR, state.errMsg)
    }

    @Test
    fun supportedHeaderEngineKeepsStandardErrorMessageOnFailure() = runTest(main) {
        val engine = HeaderCapabilityEngine(supportsHeaders = true)
        PlaybackSession.init(SingleHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        PlaybackSession.resolvePlayChainForTest = { _, _, _, _, _, _ ->
            PlayChainResult(
                url = "https://cdn.example.com/protected.m3u8",
                headers = """{"Referer":"https://origin.example.com"}""",
                previewOnly = false,
            )
        }

        PlaybackSession.play(
            repo = repo,
            rawUrl = "raw-protected",
            title = "测试",
            vodName = "测试",
            vodId = 11L,
            source = "test",
            vodUri = "test://11",
            episodeIndex = 0,
            episodeName = "第 1 集",
        )
        advanceUntilIdle()
        engine.emitError(PlaybackErrorKind.SourceGone, 403, "403 Forbidden")

        val state = PlaybackSession.state.value
        assertEquals(PlaybackSession.Status.Error, state.status)
        assertEquals("播放失败（解码错误或地址失效）", state.errMsg)
    }

    private class SingleHost(private val only: PlayerEngine) : PlayerEngineHost {
        override fun engine(): PlayerEngine = only
        override fun peek(): PlayerEngine = only
        override fun surfaceActive() {}
        override fun surfaceInactive() {}
        override fun forceRelease() {}
        override fun surfaceCount(): Int = 1
    }

    private class HeaderCapabilityEngine(private val supportsHeaders: Boolean) : PlayerEngine {
        private val listeners = mutableListOf<PlayerListener>()
        override val supportsCustomHeaders: Boolean get() = supportsHeaders
        override var currentUrl: String? = null
            private set
        override val currentPosition: Long get() = 0L
        override val duration: Long get() = 0L
        override val isPlaying: Boolean get() = false

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            currentUrl = url
        }

        override fun play() {}
        override fun pause() {}
        override fun seekTo(positionMs: Long) {}
        override fun setSpeed(speed: Float) {}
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

        fun emitError(kind: PlaybackErrorKind, code: Int, message: String) {
            listeners.toList().forEach { it.onError(kind, code, message) }
        }
    }
}

package com.dengying.player.playback

import com.dengying.player.data.source.SourceRepository
import com.dengying.player.player.PlaybackErrorKind
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 校验从发现页进入详情页、返回后再次进入同一视频时的播放会话交接行为。
 *
 * 确保二次进入时正确复用或交接会话状态，避免无效重置进度或对同一流重复发起 `setMedia`。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSessionHandoffTest {

    private val main = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @AfterTest
    fun tearDown() {
        PlaybackSession.findFullSourceForTest = null
        PlaybackSession.resolvePlayChainForTest = null
        PlaybackSession.stop()
        PlaybackSession.cancelProgressTickerForTest()
        Dispatchers.resetMain()
    }

    @Test
    fun stopThenReenterKeepsPlayingWithoutReload() = runTest(main) {
        val engine = FakeEngine()
        PlaybackSession.init(FakeHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        val url = "https://cdn.example.com/ep1.m3u8"
        engine.url = url
        engine.position = 12_000L
        engine.total = 600_000L
        engine.playing = true

        playLocal(url, startAtMs = 12_000L)

        assertEquals(
            PlaybackSession.Status.Playing,
            PlaybackSession.state.value.status,
            "交接命中时不得先广播 Resolving",
        )
        assertEquals(0, engine.setMediaCount, "预览引擎正在播，不得 setMedia")
        assertEquals(600_000L, PlaybackSession.state.value.totalTime, "交接必须沿用引擎时长")

        advanceUntilIdle()
        assertEquals(0, engine.setMediaCount, "接管不得重建媒体")

        PlaybackSession.stop()
        assertEquals(PlaybackSession.Status.Idle, PlaybackSession.state.value.status)

        playLocal(url, startAtMs = 12_000L)

        assertEquals(
            PlaybackSession.Status.Playing,
            PlaybackSession.state.value.status,
            "再进详情不得回到 Resolving",
        )
        assertEquals(0, engine.setMediaCount, "同一条流不得重新 setMedia")
        assertEquals(600_000L, PlaybackSession.state.value.totalTime, "totalTime 不得被清 0")

        advanceUntilIdle()
        assertEquals(0, engine.setMediaCount, "接管协程跑完后也不得 setMedia")

        engine.position = engine.total
        engine.playing = false
        playLocal(url, startAtMs = 0L)
        assertEquals(
            PlaybackSession.Status.Resolving,
            PlaybackSession.state.value.status,
            "播完再点同一集必须重新解析/装载",
        )
        advanceUntilIdle()
        assertEquals(1, engine.setMediaCount, "播完重播必须 setMedia 一次")

        engine.fail()
        assertEquals(PlaybackSession.Status.Error, PlaybackSession.state.value.status)
        PlaybackSession.stop()
        playLocal(url, startAtMs = 0L)
        assertEquals(
            PlaybackSession.Status.Resolving,
            PlaybackSession.state.value.status,
            "错误地址不得命中交接，必须重新解析/装载",
        )
        advanceUntilIdle()
        assertEquals(2, engine.setMediaCount, "错误后重进必须重试 setMedia")

        engine.total = 0L
        engine.position = 0L
        engine.playing = false
        PlaybackSession.stop()
        playLocal(url, startAtMs = 0L)
        assertEquals(
            PlaybackSession.Status.Resolving,
            PlaybackSession.state.value.status,
            "未就绪的引擎不得命中交接",
        )
        advanceUntilIdle()
        assertEquals(3, engine.setMediaCount, "未就绪后重进必须 setMedia")
    }

    @Test
    fun singleEngineBufferingPreviewAdoptsOnHandoff() = runTest(main) {
        val engine = FakeEngine().apply {
            url = "https://cdn.example.com/buffering.m3u8"
            total = 0L
            position = 0L
            playing = false
            wantsPlay = true
        }
        PlaybackSession.init(SingleEngineHost(engine, handoff = true))
        PlaybackSession.cancelProgressTickerForTest()

        PlaybackSession.play(
            repo = repo,
            rawUrl = "test://handoff",
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            preResolved = engine.url!!,
            startAtMs = 0L,
        )
        advanceUntilIdle()

        assertEquals(engine, PlaybackSession.engineOrNull())
        assertEquals(0, engine.setMediaCount)
        assertTrue(PlaybackSession.state.value.adoptedPreview)
        assertTrue(engine.playing)
    }

    @Test
    fun legacyUnreadySessionStillResolvesWhenNoHandoff() = runTest(main) {
        val engine = FakeEngine().apply {
            url = "https://cdn.example.com/buffering.m3u8"
            total = 0L
            position = 0L
            playing = false
            wantsPlay = true
        }
        PlaybackSession.init(SingleEngineHost(engine, handoff = false))
        PlaybackSession.cancelProgressTickerForTest()

        playLocal(engine.url!!, startAtMs = 0L)
        advanceUntilIdle()

        assertEquals(engine, PlaybackSession.engineOrNull())
        assertEquals(1, engine.setMediaCount)
        assertFalse(PlaybackSession.state.value.adoptedPreview)
    }

    @Test
    fun dualEngineResumePausesOtherActiveEngine() = runTest(main) {
        val mainEngine = FakeEngine().apply {
            url = "https://cdn.example.com/ep1.m3u8"
            position = 12_000L
            total = 600_000L
            playing = true
        }
        val preview = FakeEngine()
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        playLocal(mainEngine.url!!, startAtMs = 12_000L)
        advanceUntilIdle()
        PlaybackSession.pause()
        assertFalse(mainEngine.playing)

        preview.url = "https://cdn.example.com/other.m3u8"
        preview.total = 300_000L
        preview.playing = true

        PlaybackSession.resume()

        assertTrue(mainEngine.playing)
        assertFalse(preview.playing)
        assertFalse(preview.playWhenReady)
    }

    @Test
    fun dualEnginePreviewUpgradePausesOtherEngineWhenPlaying() = runTest(main) {
        val mainEngine = FakeEngine()
        val preview = FakeEngine()
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        val upgrade = CompletableDeferred<Pair<String, String>?>()
        PlaybackSession.findFullSourceForTest = { _, _, _, _, _ -> upgrade.await() }
        val previewUrl = "https://cdn.example.com/preview.m3u8"
        playPreviewOnly(previewUrl)
        runCurrent()

        assertEquals(previewUrl, mainEngine.url)
        assertTrue(mainEngine.playing)

        preview.url = "https://cdn.example.com/other.m3u8"
        preview.total = 300_000L
        preview.playing = true

        val fullUrl = "https://cdn.example.com/full.m3u8"
        upgrade.complete(fullUrl to "")
        runCurrent()

        assertEquals(fullUrl, mainEngine.url)
        assertTrue(mainEngine.playing)
        assertFalse(preview.playing)
        assertFalse(preview.playWhenReady)
        val st = PlaybackSession.state.value
        assertEquals(fullUrl, st.url)
        assertFalse(st.isPreview)
        assertEquals(PlaybackSession.Status.Buffering, st.status)
    }

    @Test
    fun dualEnginePreviewUpgradeRespectsUserPauseIntent() = runTest(main) {
        val mainEngine = FakeEngine()
        val preview = FakeEngine()
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        val upgrade = CompletableDeferred<Pair<String, String>?>()
        PlaybackSession.findFullSourceForTest = { _, _, _, _, _ -> upgrade.await() }
        val previewUrl = "https://cdn.example.com/preview.m3u8"
        playPreviewOnly(previewUrl)
        runCurrent()
        assertEquals(previewUrl, mainEngine.url)

        PlaybackSession.pause()
        assertFalse(mainEngine.playing)

        val fullUrl = "https://cdn.example.com/full.m3u8"
        upgrade.complete(fullUrl to "")
        runCurrent()

        assertEquals(fullUrl, mainEngine.url)
        assertFalse(mainEngine.playing)
        assertFalse(mainEngine.playWhenReady)
        val st = PlaybackSession.state.value
        assertEquals(PlaybackSession.Status.Paused, st.status)
        assertFalse(st.buffering)
        assertEquals(fullUrl, st.url)
    }

    @Test
    fun preferPreviewBindsPreviewWhenItHoldsOtherMedia() = runTest(main) {
        val mainEngine = FakeEngine()
        val preview = FakeEngine().apply {
            url = "https://cdn.example.com/A.m3u8"
            total = 300_000L
        }
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        val target = "https://cdn.example.com/B.m3u8"
        PlaybackSession.play(
            repo = repo,
            rawUrl = target,
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            preResolved = target,
            localFile = true,
            preferPreviewEngine = true,
        )
        advanceUntilIdle()

        assertTrue(PlaybackSession.engineOrNull() === preview)
        assertEquals(1, preview.setMediaCount)
        assertEquals(target, preview.url)
        assertEquals(0, mainEngine.setMediaCount)
        assertFalse(PlaybackSession.state.value.adoptedPreview)
        assertTrue(preview.playing)
    }

    @Test
    fun preferPreviewIgnoredWithoutFlag() = runTest(main) {
        val mainEngine = FakeEngine()
        val preview = FakeEngine().apply {
            url = "https://cdn.example.com/A.m3u8"
            total = 300_000L
        }
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        val target = "https://cdn.example.com/B.m3u8"
        PlaybackSession.play(
            repo = repo,
            rawUrl = target,
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            preResolved = target,
            localFile = true,
        )
        advanceUntilIdle()

        assertTrue(PlaybackSession.engineOrNull() === mainEngine)
        assertEquals(1, mainEngine.setMediaCount)
        assertEquals(0, preview.setMediaCount)
    }

    @Test
    fun preferPreviewNoOpOnSingleEngineHost() = runTest(main) {
        val engine = FakeEngine().apply {
            url = "https://cdn.example.com/A.m3u8"
        }
        PlaybackSession.init(SingleEngineHost(engine, handoff = false))
        PlaybackSession.cancelProgressTickerForTest()

        val target = "https://cdn.example.com/B.m3u8"
        PlaybackSession.play(
            repo = repo,
            rawUrl = target,
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            preResolved = target,
            localFile = true,
            preferPreviewEngine = true,
        )
        advanceUntilIdle()

        assertTrue(PlaybackSession.engineOrNull() === engine)
        assertEquals(1, engine.setMediaCount)
        assertFalse(PlaybackSession.state.value.adoptedPreview)
    }

    @Test
    fun preferPreviewYieldsToAdoptablePreview() = runTest(main) {
        val mainEngine = FakeEngine()
        val target = "https://cdn.example.com/B.m3u8"
        val preview = FakeEngine().apply {
            url = target
            total = 300_000L
        }
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        PlaybackSession.play(
            repo = repo,
            rawUrl = target,
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            preResolved = target,
            localFile = true,
            preferPreviewEngine = true,
        )
        advanceUntilIdle()

        assertTrue(PlaybackSession.state.value.adoptedPreview)
        assertEquals(0, preview.setMediaCount)
    }

    @Test
    fun preferPreviewNeverPlaysStaleMedia() = runTest(main) {
        val mainEngine = FakeEngine()
        val preview = FakeEngine().apply {
            url = "https://cdn.example.com/A.m3u8"
            total = 300_000L
            playing = true
        }
        PlaybackSession.init(DualEngineHost(mainEngine, preview))
        PlaybackSession.cancelProgressTickerForTest()

        val target = "https://cdn.example.com/B.m3u8"
        PlaybackSession.play(
            repo = repo,
            rawUrl = target,
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            preResolved = target,
            localFile = true,
            preferPreviewEngine = true,
        )
        advanceUntilIdle()

        assertEquals(1, preview.setMediaCount)
        assertEquals(target, preview.url)
    }

    private fun playPreviewOnly(url: String) {
        PlaybackSession.resolvePlayChainForTest = { _, _, _, _, _, _ ->
            PlayChainResult(url, "", previewOnly = true)
        }
        PlaybackSession.play(
            repo = repo,
            rawUrl = "raw-preview",
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
        )
    }

    private fun playLocal(url: String, startAtMs: Long) {
        PlaybackSession.play(
            repo = repo,
            rawUrl = url,
            title = "测试",
            vodName = "测试",
            vodId = 1L,
            source = "test",
            vodUri = "test://1",
            episodeIndex = 0,
            episodeName = "第 1 集",
            startAtMs = startAtMs,
            localFile = true,
        )
    }

    private val repo by lazy { SourceRepository() }
}

private class FakeHost(private val only: FakeEngine) : PlayerEngineHost {
    override fun engine(): PlayerEngine = only
    override fun previewEngineIfAny(): PlayerEngine = only
    override fun peek(): PlayerEngine = only
    override fun surfaceActive() = Unit
    override fun surfaceInactive() = Unit
    override fun forceRelease() = Unit
    override fun surfaceCount(): Int = 1
}

private class SingleEngineHost(
    private val only: PlayerEngine,
    private val handoff: Boolean,
) : PlayerEngineHost {
    override fun engine(): PlayerEngine = only
    override fun previewEngineIfAny(): PlayerEngine = only
    override fun peek(): PlayerEngine = only
    override fun surfaceActive() = Unit
    override fun surfaceInactive() = Unit
    override fun forceRelease() = Unit
    override fun surfaceCount(): Int = 1
    override fun isHandoffInProgress(): Boolean = handoff
}

private class DualEngineHost(
    private val main: PlayerEngine,
    private val preview: PlayerEngine,
) : PlayerEngineHost {
    override fun engine(): PlayerEngine = main
    override fun peek(): PlayerEngine = main
    override fun previewEngine(): PlayerEngine = preview
    override fun previewEngineIfAny(): PlayerEngine? = preview.takeIf { it.currentUrl != null }
    override fun surfaceActive() = Unit
    override fun surfaceInactive() = Unit
    override fun forceRelease() = Unit
    override fun surfaceCount(): Int = 1

    override fun pauseEnginesExcept(keep: PlayerEngine?) {
        listOf(main, preview).forEach { eng ->
            if (eng !== keep && (eng.isPlaying || eng.playWhenReady)) eng.pause()
        }
    }
}

private class FakeEngine : PlayerEngine {
    var url: String? = null
    var position: Long = 0L
    var total: Long = 0L
    var playing: Boolean = false
    var setMediaCount: Int = 0
    var wantsPlay: Boolean = false

    private val listeners = mutableListOf<PlayerListener>()

    override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
        setMediaCount++
        this.url = url
        position = startPositionMs
    }

    override fun play() {
        playing = true
    }

    override fun pause() {
        playing = false
        wantsPlay = false
    }

    override fun seekTo(positionMs: Long) {
        position = positionMs
    }

    override fun setSpeed(speed: Float) = Unit

    override fun release() {
        url = null
    }

    override val currentPosition: Long get() = position
    override val duration: Long get() = total
    override val isPlaying: Boolean get() = playing
    override val playWhenReady: Boolean get() = wantsPlay || playing
    override val currentUrl: String? get() = url

    override fun addListener(listener: PlayerListener) {
        listeners += listener
    }

    override fun removeListener(listener: PlayerListener) {
        listeners -= listener
    }

    /** 模拟 Media3 的播放失败：currentUrl 保留、状态报错。 */
    fun fail() {
        playing = false
        listeners.toList().forEach { it.onError(PlaybackErrorKind.Unknown, -1, "boom") }
    }

    override fun viewHandle(): Any? = null
}

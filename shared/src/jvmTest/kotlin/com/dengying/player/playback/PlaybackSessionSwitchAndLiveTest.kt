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
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 换集停止旧流、快速切集取消在途解析、旧点播失败不污染直播播放的回归测试。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSessionSwitchAndLiveTest {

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
    fun switchingEpisodeStopsOldEngineImmediatelyAndIgnoresStaleCallbacks() = runTest(main) {
        val engine = RecordingEngine()
        PlaybackSession.init(SingleHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        val ep1Url = "https://cdn.example.com/ep1.m3u8"
        val ep2Url = "https://cdn.example.com/ep2.m3u8"
        val ep2Deferred = CompletableDeferred<PlayChainResult?>()

        PlaybackSession.resolvePlayChainForTest = { _, raw, _, _, _, _ ->
            if (raw == "raw-ep1") PlayChainResult(ep1Url, "", previewOnly = false)
            else ep2Deferred.await()
        }

        // 先正常播第 1 集
        playVod(rawUrl = "raw-ep1", epIndex = 0, startAtMs = 0L)
        advanceUntilIdle()
        engine.emitReady(durationMs = 600_000L)
        engine.emitPlaying()
        assertEquals(PlaybackSession.Status.Playing, PlaybackSession.state.value.status)
        assertTrue(engine.isPlaying)

        // 点击第 2 集（传入常见 -1L 的无交接位置），解析尚未完成
        playVod(rawUrl = "raw-ep2", epIndex = 1, startAtMs = -1L)

        // 旧集必须立刻停掉，状态回到 Resolving，进度/时长归零且不为负
        assertEquals(1, engine.stopCount, "换集瞬间必须立即调用 engine.stop()")
        assertFalse(engine.isPlaying, "换集解析期旧引擎不得继续播放")
        assertEquals(PlaybackSession.Status.Resolving, PlaybackSession.state.value.status)
        assertEquals(0L, PlaybackSession.state.value.totalTime)
        assertEquals(0L, PlaybackSession.state.value.curTime)

        // 解析期间旧流迟到的回调不得把 Resolving 顶回 Playing/Error
        engine.emitPlaying()
        engine.emitReady(600_000L)
        engine.emitBuffering(true)
        engine.emitError()
        assertEquals(PlaybackSession.Status.Resolving, PlaybackSession.state.value.status)
        assertEquals("", PlaybackSession.state.value.errMsg)

        // 第 2 集解析完成
        ep2Deferred.complete(PlayChainResult(ep2Url, "", previewOnly = false))
        advanceUntilIdle()

        assertEquals(2, engine.setMediaCalls.size)
        assertEquals(ep2Url, engine.setMediaCalls.last().url)
        assertFalse(engine.setMediaCalls.last().live)
        assertEquals(0L, engine.setMediaCalls.last().startMs)
    }

    @Test
    fun rapidEpisodeSwitchCancelsPreviousResolveAndBlocksStaleError() = runTest(main) {
        val engine = RecordingEngine()
        PlaybackSession.init(SingleHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        val d1 = CompletableDeferred<PlayChainResult?>()
        val d2 = CompletableDeferred<PlayChainResult?>()
        PlaybackSession.resolvePlayChainForTest = { _, raw, _, _, _, _ ->
            when (raw) {
                "raw-1" -> d1.await()
                "raw-2" -> d2.await()
                else -> null
            }
        }

        playVod("raw-1", epIndex = 0)
        playVod("raw-2", epIndex = 1)

        // 即使第 2 集先完成并开播，第 1 集延迟失败也不得覆盖第 2 集
        d2.complete(PlayChainResult("https://cdn.example.com/2.m3u8", "", previewOnly = false))
        advanceUntilIdle()
        engine.emitReady(300_000L)
        engine.emitPlaying()

        d1.complete(null)
        advanceUntilIdle()

        val st = PlaybackSession.state.value
        assertEquals(PlaybackSession.Status.Playing, st.status)
        assertEquals(1, st.episodeIndex)
        assertEquals("", st.errMsg)
        assertEquals(1, engine.setMediaCalls.size)
    }

    @Test
    fun staleVodResolveFailureNeverOverwritesLivePlayback() = runTest(main) {
        val engine = RecordingEngine()
        PlaybackSession.init(SingleHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        val slowVodDeferred = CompletableDeferred<PlayChainResult?>()
        PlaybackSession.resolvePlayChainForTest = { _, _, _, _, _, _ ->
            slowVodDeferred.await()
        }

        // 先发起一个慢点播解析，随后退出详情并进入直播频道
        playVod("raw-slow-vod", epIndex = 0)
        PlaybackSession.stop()

        val liveUrl = "http://107.150.60.122/live/cctv1hd.m3u8"
        PlaybackSession.play(
            repo = repo,
            rawUrl = liveUrl,
            title = "CCTV-1 综合",
            vodName = "CCTV-1 综合",
            vodId = 0L,
            source = "live_hulu_cctv1",
            vodUri = "",
            episodeIndex = 0,
            episodeName = "",
            preHeaders = "",
            live = true,
        )
        advanceUntilIdle()

        engine.emitReady(durationMs = 0L)
        engine.emitPlaying()
        assertEquals(PlaybackSession.Status.Playing, PlaybackSession.state.value.status)
        assertTrue(PlaybackSession.state.value.live)

        // 旧点播解析此刻才失败返回（此前会写入"该线路地址解析失败，候选线路均不可用"）
        slowVodDeferred.complete(null)
        advanceUntilIdle()

        val st = PlaybackSession.state.value
        assertEquals(PlaybackSession.Status.Playing, st.status, "旧点播协程失败不得覆盖直播 Playing")
        assertTrue(st.live)
        assertEquals("", st.errMsg, "直播不得被旧点播的解析失败文案污染")
        assertEquals(1, engine.setMediaCalls.size)
        assertTrue(engine.setMediaCalls.single().live)
    }

    @Test
    fun reenteringLiveChannelAfterStopCallsSetMediaFresh() = runTest(main) {
        val engine = RecordingEngine()
        PlaybackSession.init(SingleHost(engine))
        PlaybackSession.cancelProgressTickerForTest()

        val liveUrl = "http://107.150.60.122/live/cctv1hd.m3u8"
        fun playLive() {
            PlaybackSession.play(
                repo = repo,
                rawUrl = liveUrl,
                title = "CCTV-1 综合",
                vodName = "CCTV-1 综合",
                vodId = 0L,
                source = "live_hulu_cctv1",
                vodUri = "",
                episodeIndex = 0,
                episodeName = "",
                live = true,
            )
        }

        playLive()
        advanceUntilIdle()
        engine.emitReady(0L)
        engine.emitPlaying()

        PlaybackSession.stop()
        playLive()
        advanceUntilIdle()

        assertEquals(2, engine.setMediaCalls.size, "重进直播必须重新装载最新直播流，不得复用旧暂停窗口")
        assertTrue(engine.setMediaCalls.all { it.live })
    }

    private fun playVod(rawUrl: String, epIndex: Int, startAtMs: Long = 0L) {
        PlaybackSession.play(
            repo = repo,
            rawUrl = rawUrl,
            title = "测试剧",
            vodName = "测试剧",
            vodId = 42L,
            source = "jyzy",
            vodUri = "vod://42",
            episodeIndex = epIndex,
            episodeName = "第${epIndex + 1}集",
            startAtMs = startAtMs,
        )
    }

    private data class SetMediaCall(val url: String, val startMs: Long, val live: Boolean)

    private class SingleHost(private val engine: PlayerEngine) : PlayerEngineHost {
        override fun engine(): PlayerEngine = engine
        override fun peek(): PlayerEngine = engine
        override fun surfaceActive() = Unit
        override fun surfaceInactive() = Unit
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = 1
    }

    private class RecordingEngine : PlayerEngine {
        var url: String? = null
        var position: Long = 0L
        var total: Long = 0L
        var playing: Boolean = false
        var stopCount: Int = 0
        val setMediaCalls = mutableListOf<SetMediaCall>()
        private val listeners = mutableListOf<PlayerListener>()

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            setMedia(url, headersJson, startPositionMs, live = false)
        }

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long, live: Boolean) {
            setMediaCalls += SetMediaCall(url, startPositionMs, live)
            this.url = url
            position = startPositionMs
            total = 0L
        }

        override fun play() {
            playing = true
        }

        override fun pause() {
            playing = false
        }

        override fun stop() {
            stopCount++
            playing = false
            url = null
            total = 0L
            position = 0L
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
        override val currentUrl: String? get() = url

        override fun addListener(listener: PlayerListener) {
            listeners += listener
        }

        override fun removeListener(listener: PlayerListener) {
            listeners -= listener
        }

        override fun viewHandle(): Any? = null

        fun emitReady(durationMs: Long) {
            total = durationMs
            listeners.toList().forEach { it.onReady(durationMs) }
        }

        fun emitPlaying() {
            playing = true
            listeners.toList().forEach { it.onPlaying() }
        }

        fun emitBuffering(active: Boolean) {
            listeners.toList().forEach { it.onBuffering(active) }
        }

        fun emitError() {
            playing = false
            listeners.toList().forEach { it.onError(PlaybackErrorKind.Decode, -1, "err") }
        }
    }
}

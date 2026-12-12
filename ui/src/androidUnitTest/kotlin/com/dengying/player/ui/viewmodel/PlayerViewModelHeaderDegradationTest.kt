package com.dengying.player.ui.viewmodel

import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.PlaybackHeaderPolicy
import com.dengying.player.playback.PlaybackSession
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.PlaybackErrorKind
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证 RISK-04：`PlayerViewModel` 在不支持自定义请求头的引擎上主动展示降级提示，并在失败后保留清晰换源报错。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelHeaderDegradationTest {

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(TestCoroutineScheduler()))
        PlaybackSession.init(object : PlayerEngineHost {
            override fun engine(): PlayerEngine = com.dengying.player.player.NullPlayerEngine
            override fun peek(): PlayerEngine? = null
            override fun surfaceActive() {}
            override fun surfaceInactive() {}
            override fun forceRelease() {}
            override fun surfaceCount(): Int = 0
        })
        PlaybackSession.cancelProgressTickerForTest()
    }

    @AfterTest
    fun tearDown() {
        PlaybackSession.cancelProgressTickerForTest()
        Dispatchers.resetMain()
    }

    @Test
    fun unsupportedHeaderEngineEmitsNoticeOnStartAndExplicitErrorOnFatalFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val engine = FakeCapabilityEngine(supportsHeaders = false)
        val vm = newVm(engine)
        vm.attachEngine()

        try {
            vm.primeEngineForTest(
                url = "https://cdn.example.com/protected.m3u8",
                headersJson = """{"Referer":"https://origin.example.com"}""",
            )
            runCurrent()
            assertEquals(PlaybackHeaderPolicy.UNSUPPORTED_NOTICE, vm.state.noticeMsg)

            engine.emitError(PlaybackErrorKind.SourceGone, 403, "403 Forbidden")
            advanceUntilIdle()
            assertEquals(PlaybackHeaderPolicy.UNSUPPORTED_ERROR, vm.state.errMsg)
        } finally {
            vm.clearForTest()
        }
    }

    @Test
    fun supportedHeaderEngineDoesNotEmitUnsupportedNotice() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val engine = FakeCapabilityEngine(supportsHeaders = true)
        val vm = newVm(engine)
        vm.attachEngine()

        try {
            vm.primeEngineForTest(
                url = "https://cdn.example.com/protected.m3u8",
                headersJson = """{"Referer":"https://origin.example.com"}""",
            )
            runCurrent()
            assertEquals("", vm.state.noticeMsg)

            engine.emitError(PlaybackErrorKind.SourceGone, 403, "403 Forbidden")
            advanceUntilIdle()
            assertEquals("该线路不可播，候选线路均不可用", vm.state.errMsg)
        } finally {
            vm.clearForTest()
        }
    }

    private fun newVm(engine: PlayerEngine): PlayerViewModel = PlayerViewModel(
        params = PlayerViewModel.PlayerParams(
            url = "https://cdn.example.com/protected.m3u8",
            title = "测试片",
            vodId = 1L,
            source = "",
            vodName = "",
            vodPic = "",
            vodUri = "",
            lineFrom = "",
            episodeIndex = 0,
            episodeName = "第 1 集",
            altUrls = emptyList(),
            epUrls = listOf("https://cdn.example.com/protected.m3u8"),
            epNames = listOf("第 1 集"),
        ),
        repo = SourceRepository(),
        store = Store(MemoryKv()),
        engineHost = object : PlayerEngineHost {
            override fun engine(): PlayerEngine = engine
            override fun peek(): PlayerEngine = engine
            override fun surfaceActive() {}
            override fun surfaceInactive() {}
            override fun forceRelease() {}
            override fun surfaceCount(): Int = 1
        },
        isDebug = false,
        probeReachability = {
            HlsUtil.ReachResult(
                m3u8Ok = false,
                m3u8Status = 0,
                segOk = false,
                segStatus = 0,
                segHost = "",
            )
        },
        startOnInit = false,
        startCastTicker = false,
    )

    private class FakeCapabilityEngine(private val supportsHeaders: Boolean) : PlayerEngine {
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

    private class MemoryKv : KeyValueStore {
        private val map = HashMap<String, String>()
        override fun getString(key: String, defValue: String): String = map[key] ?: defValue
        override fun putString(key: String, value: String, sync: Boolean): Boolean {
            map[key] = value
            return true
        }
        override fun remove(key: String, sync: Boolean): Boolean {
            map.remove(key)
            return true
        }
        override fun allKeys(): Set<String> = map.keys.toSet()
    }
}

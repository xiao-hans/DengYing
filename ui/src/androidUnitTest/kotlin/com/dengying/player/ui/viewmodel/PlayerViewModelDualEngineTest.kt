package com.dengying.player.ui.viewmodel

import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.PlaybackSession
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.CastDevice
import com.dengying.player.playback.cast.CastEvent
import com.dengying.player.playback.cast.CastMedia
import com.dengying.player.playback.cast.DisconnectCause
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `PlayerViewModel` 双引擎（主引擎 + 发现页预览引擎）互斥播放单元测试。
 *
 * 校验恢复播放、开始投屏、投屏断开设流三条路径都会先暂停仍在出声的预览引擎，避免双引擎同时播放。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelDualEngineTest {

    private companion object {
        const val URL = "https://cdn.example.com/master.m3u8"
    }

    private val createdVms = mutableListOf<PlayerViewModel>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        createdVms.forEach { it.stopProgressLoopForTest() }
        createdVms.clear()
        CastOpenIntent.clear()
        PlaybackSession.stop()
        PlaybackSession.cancelProgressTickerForTest()
        Dispatchers.resetMain()
    }

    @Test
    fun togglePlayResumePausesOtherEngine() {
        val cast = FakeCastController(available = false)
        val s = setup(cast)
        assertFalse(s.vm.state.isPlaying, "初始应处于暂停态以进入恢复播放分支")

        s.preview.play()
        assertTrue(s.preview.isPlaying)
        s.events.clear()

        s.vm.togglePlay()

        assertFalse(s.preview.isPlaying, "恢复主引擎播放前必须暂停预览引擎")
        assertFalse(s.preview.playWhenReady)
        assertTrue(s.main.playWhenReady || s.main.isPlaying, "主引擎应恢复播放")
        val previewPauseIdx = s.events.indexOf("preview-pause")
        val mainPlayIdx = s.events.indexOf("main-play")
        assertTrue(previewPauseIdx >= 0, "预览引擎必须收到 pause；events=${s.events}")
        assertTrue(mainPlayIdx > previewPauseIdx, "必须先暂停预览引擎再播放主引擎；events=${s.events}")
    }

    @Test
    fun castConnectedSilencesPreviewEngineToo() {
        val cast = FakeCastController(available = true)
        val s = setup(cast)
        s.vm.refreshCastabilityForTest()
        s.vm.onCastClick()
        s.preview.play()
        assertTrue(s.preview.isPlaying)

        cast.emit(CastEvent.Connected())

        assertTrue(s.preview.pauseCalls > 0, "开始投屏必须暂停遗留的预览引擎")
        assertFalse(s.preview.isPlaying)
        assertFalse(s.preview.playWhenReady)
        assertTrue(s.main.pauseCalls > 0, "开始投屏必须暂停主引擎")
        assertFalse(s.main.isPlaying)
        assertFalse(s.main.playWhenReady)
    }

    @Test
    fun castDisconnectedPausesPreviewBeforeResumingMain() {
        val cast = FakeCastController(available = true)
        val s = setup(cast)
        s.vm.refreshCastabilityForTest()
        s.vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())
        assertTrue(s.vm.state.castConnected)

        s.preview.play()
        assertTrue(s.preview.isPlaying)
        s.events.clear()

        cast.emit(CastEvent.Disconnected(DisconnectCause.LinkLost))

        assertFalse(s.preview.isPlaying, "投屏断开回落主引擎前必须暂停预览引擎")
        assertFalse(s.preview.playWhenReady)
        assertTrue(s.main.isPlaying, "投屏断开后主引擎应 seek 并恢复播放")
        val previewPauseIdx = s.events.indexOf("preview-pause")
        val mainSeekIdx = s.events.indexOf("main-seek")
        val mainPlayIdx = s.events.indexOf("main-play")
        assertTrue(previewPauseIdx >= 0, "预览引擎必须收到 pause；events=${s.events}")
        assertTrue(mainSeekIdx > previewPauseIdx, "必须先暂停预览引擎再 seek 主引擎；events=${s.events}")
        assertTrue(mainPlayIdx > mainSeekIdx, "主引擎应 seek 后播放；events=${s.events}")
    }

    private fun setup(cast: FakeCastController): Setup {
        val events = mutableListOf<String>()
        val main = DualRecordingEngine("main", events)
        val preview = DualRecordingEngine("preview", events)
        val host = DualHost(main, preview)
        val vm = PlayerViewModel(
            params = PlayerViewModel.PlayerParams(
                url = URL,
                title = "测试影片",
                vodId = 0L,
                source = "",
                vodName = "",
                vodPic = "",
                vodUri = "",
                lineFrom = "",
                episodeIndex = 0,
                episodeName = "",
                altUrls = emptyList(),
                epUrls = emptyList(),
                epNames = emptyList(),
            ),
            repo = SourceRepository(),
            store = Store(FakeKeyValueStore()),
            engineHost = host,
            isDebug = false,
            castController = cast,
            probeReachability = { HlsUtil.ReachResult(true, 200, true, 200, "cdn.example") },
            startOnInit = false,
            startCastTicker = false,
        )
        createdVms += vm
        vm.primeEngineForTest(URL)
        return Setup(vm, main, preview, events)
    }

    private data class Setup(
        val vm: PlayerViewModel,
        val main: DualRecordingEngine,
        val preview: DualRecordingEngine,
        val events: MutableList<String>,
    )

    /** 记录 play/pause/seek 顺序与播放态的假引擎。 */
    private class DualRecordingEngine(
        private val name: String,
        private val events: MutableList<String>,
    ) : PlayerEngine {
        val seekCalls = mutableListOf<Long>()
        var playCalls = 0
            private set
        var pauseCalls = 0
            private set
        override var currentUrl: String? = URL
        override var currentPosition: Long = 0L
        override var duration: Long = 0L
        override var isPlaying: Boolean = false
            private set
        override var playWhenReady: Boolean = false
            private set

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            currentUrl = url
            currentPosition = startPositionMs
        }

        override fun play() {
            playCalls++
            playWhenReady = true
            isPlaying = true
            events += "$name-play"
        }

        override fun pause() {
            pauseCalls++
            playWhenReady = false
            isPlaying = false
            events += "$name-pause"
        }

        override fun seekTo(positionMs: Long) {
            seekCalls += positionMs
            events += "$name-seek"
        }

        override fun setSpeed(speed: Float) = Unit
        override fun release() {}
        override fun addListener(listener: PlayerListener) {}
        override fun removeListener(listener: PlayerListener) {}
        override fun viewHandle(): Any? = null
    }

    /** 同时暴露主引擎与独立预览引擎的宿主，复用默认 [PlayerEngineHost.pauseEnginesExcept] 实现。 */
    private class DualHost(
        private val main: PlayerEngine,
        private val preview: PlayerEngine,
    ) : PlayerEngineHost {
        override fun engine(): PlayerEngine = main
        override fun peek(): PlayerEngine = main
        override fun previewEngine(): PlayerEngine = preview
        override fun previewEngineIfAny(): PlayerEngine = preview
        override fun surfaceActive() {}
        override fun surfaceInactive() {}
        override fun forceRelease() {}
        override fun surfaceCount(): Int = 0
    }

    /** 可主动发事件的假投屏通道。 */
    private class FakeCastController(private val available: Boolean) : CastController {
        var pauseCalls = 0
            private set
        var resumeCalls = 0
            private set
        private var onDevices: ((List<CastDevice>) -> Unit)? = null
        private var onState: ((CastEvent) -> Unit)? = null

        override fun isAvailable(): Boolean = available
        override fun startDiscovery(onDevices: (List<CastDevice>) -> Unit, onState: (CastEvent) -> Unit) {
            this.onDevices = onDevices
            this.onState = onState
        }
        override fun stopDiscovery() {}
        override fun selectDevice(deviceId: String, sessionToken: String): Boolean = true
        override fun abortPendingSession() {}
        override fun detach() {}
        override fun load(media: CastMedia): Boolean = true
        override fun endSession() {}
        override fun pause(): Boolean {
            pauseCalls++
            return true
        }
        override fun resume(): Boolean {
            resumeCalls++
            return true
        }
        override fun seekTo(positionMs: Long): Boolean = true
        override fun release() {}

        fun emitDevices(devices: List<CastDevice>) = onDevices?.invoke(devices)
        fun emit(event: CastEvent) = onState?.invoke(event)
    }

    private class FakeKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String, defValue: String): String = map[key] ?: defValue
        override fun allKeys(): Set<String> = map.keys.toSet()
        override fun putString(key: String, value: String, sync: Boolean): Boolean {
            map[key] = value
            return true
        }
        override fun remove(key: String, sync: Boolean): Boolean {
            map.remove(key)
            return true
        }
    }
}

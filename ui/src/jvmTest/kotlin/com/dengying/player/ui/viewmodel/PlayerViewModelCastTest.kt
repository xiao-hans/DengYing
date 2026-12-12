package com.dengying.player.ui.viewmodel

import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.domain.playback.CastUtil
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.CastDevice
import com.dengying.player.playback.cast.CastEvent
import com.dengying.player.playback.cast.CastMedia
import com.dengying.player.playback.cast.DisconnectCause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `PlayerViewModel` 投屏状态机单元测试，通过模拟 [CastController] 验证入口控制、设备选择、媒体下发、异常回落与监听注销。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelCastTest {

    private companion object {
        const val URL = "https://cdn.example.com/master.m3u8"
        const val DEVICE_ID = "cast-route-1"
    }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `通道不可用时入口禁用且点击不发起发现`() {
        val cast = FakeCastController(available = false)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()

        assertFalse(vm.state.castEnabled)
        assertTrue(vm.state.castBlockReason.isNotEmpty())
        vm.onCastClick()
        assertEquals(0, cast.discoveryStarts)
        assertFalse(vm.state.showCastSheet)
    }

    @Test
    fun `可投时点击展开面板并开始发现设备`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()

        assertTrue(vm.state.castEnabled)
        assertEquals("", vm.state.castBlockReason)
        vm.onCastClick()
        assertEquals(1, cast.discoveryStarts)
        assertTrue(vm.state.showCastSheet)
        assertTrue(vm.state.castDevices.isEmpty())
    }

    @Test
    fun `发现回调把设备写进状态，选中设备转给控制器`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()

        cast.emitDevices(listOf(CastDevice(DEVICE_ID, "客厅电视")))
        assertEquals(1, vm.state.castDevices.size)
        assertEquals("客厅电视", vm.state.castDevices[0].name)

        vm.onCastDeviceSelected(DEVICE_ID)
        assertEquals(DEVICE_ID, cast.selectedDeviceId)
        assertTrue(vm.state.castMsg.contains("正在连接"))
    }

    @Test
    fun `选路失败分流为设备不可达`() {
        val cast = FakeCastController(available = true).apply { selectReturns = false }
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emitDevices(listOf(CastDevice(DEVICE_ID, "客厅电视")))

        vm.onCastDeviceSelected(DEVICE_ID)
        assertEquals(
            CastUtil.castFailureText(CastUtil.FailureKind.DeviceUnreachable),
            vm.state.castMsg,
        )
        assertFalse(vm.state.showCastSheet)
        assertEquals(0, cast.loads)
    }

    @Test
    fun `会话建立后下发媒体，交接成功进入已投屏态`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()

        cast.emit(CastEvent.Connected())
        assertEquals(1, cast.loads)
        assertEquals(URL, cast.lastMedia?.url)
        assertEquals("测试影片", cast.lastMedia?.title)
        assertTrue(engine.pauseCalls > 0, "投屏开始后本机引擎必须暂停，避免两端同时出声")

        cast.emit(CastEvent.HandoffStarted())
        assertTrue(vm.state.castConnected)
        assertFalse(vm.state.showCastSheet)
        assertEquals("已投屏到电视", vm.state.castMsg)
    }

    @Test
    fun `无活动会话时下发被拒并分流设备不可达`() {
        val cast = FakeCastController(available = true).apply { loadReturns = false }
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()

        cast.emit(CastEvent.Connected())
        assertEquals(
            CastUtil.castFailureText(CastUtil.FailureKind.DeviceUnreachable),
            vm.state.castMsg,
        )
        assertFalse(vm.state.castConnected)
    }

    @Test
    fun `远端拉流失败给出可行动文案`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()

        cast.emit(CastEvent.Failed(CastUtil.Stage.Remote, hasAddress = true))
        assertEquals(
            CastUtil.castFailureText(CastUtil.FailureKind.RemotePullFail),
            vm.state.castMsg,
        )
    }

    @Test
    fun `地址失效优先于链路阶段`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()

        cast.emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = false))
        assertEquals(
            CastUtil.castFailureText(CastUtil.FailureKind.AddressGone),
            vm.state.castMsg,
        )
    }

    @Test
    fun `链路断开后回落本机播放并提示`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        cast.emit(CastEvent.Disconnected(DisconnectCause.LinkLost))
        assertFalse(vm.state.castConnected)
        assertEquals("投屏已断开，已回到本机播放", vm.state.castMsg)
        assertTrue(engine.seekCalls.isNotEmpty(), "断开后必须 seek 回投屏时的进度")
        assertTrue(engine.playCalls > 0, "断开后必须恢复本机 play()")
        assertEquals(1, cast.discoveryStops)
    }

    @Test
    fun `用户主动断开静默回落本机`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        vm.onCastClick()
        assertEquals(1, cast.endSessionCalls)
        cast.emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
        assertEquals("已回到本机播放", vm.state.castMsg)
        assertTrue(engine.playCalls > 0)
    }

    @Test
    fun `断开时续播点取投屏墙钟推出的位置`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        Thread.sleep(150)
        cast.emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))

        val resumed = engine.seekCalls.last()
        assertTrue(resumed >= 100, "续播点没有随墙钟推进，会退回投屏起点：$resumed")
        assertEquals(vm.state.curTime, resumed, "断开后状态与续播位置必须一致")
        assertFalse(vm.state.castConnected)
    }

    @Test
    fun `投屏态播放暂停转发给远端而不是本机引擎`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        val playBefore = engine.playCalls

        vm.togglePlay()
        assertEquals(1, cast.pauseCalls, "投屏态点暂停要转发到远端")
        assertEquals(
            playBefore,
            engine.playCalls,
            "绝不能同时把本机引擎拉起来（会两端同时出声）",
        )
        assertTrue(vm.state.castPaused)

        vm.togglePlay()
        assertEquals(1, cast.resumeCalls, "再次点击要恢复远端")
        assertFalse(vm.state.castPaused)
    }

    @Test
    fun `投屏态拖动进度条只 seek 远端`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        val seekBefore = engine.seekCalls.size
        vm.onDragStart()
        vm.onDrag(30_000L)
        vm.onDragEnd()

        assertEquals(listOf(30_000L), cast.seeks)
        assertEquals(
            seekBefore,
            engine.seekCalls.size,
            "投屏态不该再动本机引擎的播放位置",
        )
        assertEquals(30_000L, vm.state.curTime)
    }

    @Test
    fun `通道不支持远端遥控时给出提示且不改播放态`() {
        val cast = FakeCastController(available = true).apply { remoteControlWorks = false }
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        vm.togglePlay()
        assertFalse(vm.state.castPaused, "转发失败不能假装暂停成功")
        assertTrue(vm.state.castMsg.contains("不支持遥控"))
    }

    @Test
    fun `页面清理时结束会话但绝不 release 进程级控制器`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted())

        vm.clearForTest()
        assertEquals(1, cast.endSessionCalls)
        assertEquals(0, cast.releases, "页面销毁不得拆掉进程级控制器")
        assertEquals(1, cast.detaches, "只解绑回调")
        assertTrue(cast.discoveryStops > 0, "离开页面必须停止发现")
    }

    @Test
    fun `握手期退出页面也要结束会话，否则电视成了没有停止入口的孤儿`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        assertTrue(vm.state.castHandshaking)
        assertFalse(vm.state.castConnected)

        vm.clearForTest()
        assertEquals(1, cast.endSessionCalls, "握手期退出同样必须 endSession")
    }

    @Test
    fun `握手期禁用本机播放与拖动，避免双端出声和续播基准被污染`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())

        val playBefore = engine.playCalls
        vm.togglePlay()
        assertEquals(playBefore, engine.playCalls, "握手期不能拉起本机引擎")
        assertTrue(vm.state.castMsg.contains("握手"))

        vm.onDragStart()
        vm.onDrag(30_000L)
        vm.onDragEnd()
        assertTrue(cast.seeks.isEmpty(), "握手期不接受拖动 seek")
        assertEquals(0L, vm.state.curTime, "拖动不能污染续播基准")
    }

    @Test
    fun `握手期再点投屏会先取消在途会话并重新搜索`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        val startsBefore = cast.discoveryStarts

        vm.onCastClick()
        assertEquals(1, cast.abortCalls, "必须取消在途 handOff，并对旧设备补 Stop")
        assertFalse(vm.state.castHandshaking)
        assertTrue(cast.discoveryStarts > startsBefore, "随后重新开始发现")
    }

    @Test
    fun `握手期换设备同样先取消旧会话`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emitDevices(listOf(CastDevice(DEVICE_ID, "客厅电视")))
        vm.onCastDeviceSelected(DEVICE_ID)
        cast.emit(CastEvent.Connected())

        vm.onCastDeviceSelected("另一台电视")
        assertEquals(1, cast.abortCalls, "换设备前必须 Stop 第一台")
        assertEquals("另一台电视", cast.selectedDeviceId)
    }

    @Test
    fun `远端未实际 Seek 时按 0 建基准，断开续播不跳到没看过的位置`() {
        val cast = FakeCastController(available = true)
        val engine = RecordingEngine()
        val vm = newVm(cast, engine)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        cast.emit(CastEvent.HandoffStarted(remoteStartMs = 0L))

        Thread.sleep(120)
        cast.emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
        val resumed = engine.seekCalls.last()
        assertTrue(resumed < 3_000L, "基准必须是远端真实起播位置，不能沿用本机标题位置：$resumed")
    }

    @Test
    fun `握手期失败也要取消在途会话，远端不留悬挂媒体`() {
        val cast = FakeCastController(available = true)
        val vm = newVm(cast)
        vm.refreshCastabilityForTest()
        vm.onCastClick()
        cast.emit(CastEvent.Connected())
        assertTrue(vm.state.castHandshaking)

        cast.emit(CastEvent.Failed(CastUtil.Stage.Remote, hasAddress = true))
        assertEquals(1, cast.abortCalls, "失败分支必须补一次 Stop，否则远端会话悬挂")
        assertFalse(vm.state.castHandshaking)
        assertFalse(vm.state.castConnected)
    }

    private fun newVm(cast: FakeCastController, engine: RecordingEngine = RecordingEngine()): PlayerViewModel {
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
            engineHost = FakeEngineHost(engine),
            isDebug = false,
            castController = cast,
            probeReachability = { HlsUtil.ReachResult(true, 200, true, 200, "cdn.example") },
            startOnInit = false,
            startCastTicker = false,
        )
        vm.primeEngineForTest(URL)
        return vm
    }

    /** 记录调用并可主动发事件的假投屏通道。 */
    private class FakeCastController(private val available: Boolean) : CastController {
        var discoveryStarts = 0
            private set
        var discoveryStops = 0
            private set
        var selectedDeviceId: String? = null
            private set
        var loads = 0
            private set
        var lastMedia: CastMedia? = null
            private set
        var endSessionCalls = 0
            private set
        var releases = 0
            private set
        var detaches = 0
            private set
        var abortCalls = 0
            private set
        var lastSessionToken: String? = null
            private set
        var pauseCalls = 0
            private set
        var resumeCalls = 0
            private set
        val seeks = mutableListOf<Long>()
        var selectReturns = true
        var loadReturns = true
        var remoteControlWorks = true

        private var onDevices: ((List<CastDevice>) -> Unit)? = null
        private var onState: ((CastEvent) -> Unit)? = null

        override fun isAvailable(): Boolean = available
        override fun startDiscovery(onDevices: (List<CastDevice>) -> Unit, onState: (CastEvent) -> Unit) {
            discoveryStarts++
            this.onDevices = onDevices
            this.onState = onState
        }
        override fun stopDiscovery() { discoveryStops++ }
        override fun selectDevice(deviceId: String, sessionToken: String): Boolean {
            selectedDeviceId = deviceId
            lastSessionToken = sessionToken
            return selectReturns
        }
        override fun abortPendingSession() { abortCalls++ }
        override fun detach() { detaches++ }
        override fun load(media: CastMedia): Boolean {
            loads++
            lastMedia = media
            return loadReturns
        }
        override fun endSession() { endSessionCalls++ }
        override fun pause(): Boolean {
            pauseCalls++
            return remoteControlWorks
        }
        override fun resume(): Boolean {
            resumeCalls++
            return remoteControlWorks
        }
        override fun seekTo(positionMs: Long): Boolean {
            seeks += positionMs
            return remoteControlWorks
        }
        override fun release() { releases++ }

        fun emitDevices(devices: List<CastDevice>) = onDevices?.invoke(devices)
        fun emit(event: CastEvent) = onState?.invoke(event)
    }

    /** 只记录 pause/seek/play 的假引擎，其余用空实现。 */
    private class RecordingEngine : PlayerEngine {
        val seekCalls = mutableListOf<Long>()
        var playCalls = 0
            private set
        var pauseCalls = 0
            private set
        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {}
        override fun play() { playCalls++ }
        override fun pause() { pauseCalls++ }
        override fun seekTo(positionMs: Long) { seekCalls += positionMs }
        override fun setSpeed(speed: Float) {}
        override fun release() {}
        override val currentPosition: Long get() = 0L
        override val duration: Long get() = 0L
        override val isPlaying: Boolean get() = true
        override val currentUrl: String? get() = URL
        override fun addListener(listener: PlayerListener) {}
        override fun removeListener(listener: PlayerListener) {}
        override fun viewHandle(): Any? = null
    }

    private class FakeEngineHost(private val engine: PlayerEngine) : PlayerEngineHost {
        override fun engine(): PlayerEngine = engine
        override fun peek(): PlayerEngine = engine
        override fun surfaceActive() {}
        override fun surfaceInactive() {}
        override fun forceRelease() {}
        override fun surfaceCount(): Int = 0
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

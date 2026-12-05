package com.dengying.player.playback.cast

import com.dengying.player.domain.playback.CastUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多路投屏通道合并器的事件路由契约。
 *
 * 这几条都是线上踩过的坑：`endSession()` 提前清空 activeKey 会让通道随后
 * 回调的 `Disconnected` 落空，上层永远停在「正在断开投屏…」；而在没选中设备时
 * 放行任意通道的 `Connected`，又会让界面被残留会话误报成「已在投屏」。
 */
class CompositeCastControllerTest {

    private class FakeChannel(private val available: Boolean = true) : CastController {
        private var onDevices: ((List<CastDevice>) -> Unit)? = null
        private var onState: ((CastEvent) -> Unit)? = null

        var endSessionCalls = 0
            private set
        var pauseCalls = 0
            private set
        var resumeCalls = 0
            private set
        val seeks = mutableListOf<Long>()

        /** 选设备时同步回一次 Connected，复刻真实通道「主线程立刻 emit」的行为。 */
        var emitConnectedOnSelect = true

        /** 结束会话时同步回一次 Disconnected，复刻 DlnaCastController 的主线程 emit。 */
        var emitDisconnectedOnEnd = true

        var selectedRawId: String? = null
            private set

        /** 通道收到的会话令牌（最近一次），用于验证令牌确实下发了。 */
        var lastToken: String? = null
            private set

        var abortCalls = 0
            private set

        override fun isAvailable(): Boolean = available

        override fun startDiscovery(
            onDevices: (List<CastDevice>) -> Unit,
            onState: (CastEvent) -> Unit,
        ) {
            this.onDevices = onDevices
            this.onState = onState
        }

        override fun stopDiscovery() {}

        override fun selectDevice(deviceId: String, sessionToken: String): Boolean {
            selectedRawId = deviceId
            lastToken = sessionToken
            if (emitConnectedOnSelect) emit(CastEvent.Connected(sessionToken))
            return true
        }

        override fun abortPendingSession() {
            abortCalls++
            selectedRawId = null
        }

        override fun load(media: CastMedia): Boolean = true

        override fun pause(): Boolean {
            pauseCalls++
            return true
        }

        override fun resume(): Boolean {
            resumeCalls++
            return true
        }

        override fun seekTo(positionMs: Long): Boolean {
            seeks += positionMs
            return true
        }

        override fun endSession() {
            endSessionCalls++
            if (emitDisconnectedOnEnd) emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
        }

        override fun release() {}

        fun publish(vararg ids: String) {
            onDevices?.invoke(ids.map { CastDevice(id = it, name = it) })
        }

        fun emit(event: CastEvent) {
            onState?.invoke(event)
        }
    }

    @Test
    fun `断开中的通道回调的 Disconnected 必须转发且只转一次`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel()
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = {}, onState = { events += it })
        dlna.publish("dev-a")
        assertTrue("合成 id 应能被选中", composite.selectDevice("dlna:dev-a"))
        assertEquals("选中时要拆回通道自己的 id", "dev-a", dlna.selectedRawId)

        composite.endSession()
        assertEquals(1, dlna.endSessionCalls)
        assertEquals(
            "endSession 之后通道同步回调的 Disconnected 不能被 activeKey 的提前清空吃掉",
            1,
            events.count { it is CastEvent.Disconnected },
        )

        // 第二轮（迟到的）断开事件不能再触发一次回落，否则会重复 seek/play。
        dlna.emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
        assertEquals(1, events.count { it is CastEvent.Disconnected })
    }

    @Test
    fun `未选中设备时其它通道的事件一律不转发`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel()
        val gms = FakeChannel()
        val composite = CompositeCastController(mapOf("dlna" to dlna, "gms" to gms))
        composite.startDiscovery(onDevices = {}, onState = { events += it })

        // 没选设备：GMS 侧残留会话的 Connected 不能把界面误导成「已在投屏」。
        gms.emit(CastEvent.Connected())
        assertTrue(events.isEmpty())
        assertFalse(composite.load(CastMedia(url = "https://x/y.m3u8", title = "t")))
    }

    @Test
    fun `选中后同步回调的 Connected 正常转发，另一路仍被挡`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel()
        val gms = FakeChannel()
        val composite = CompositeCastController(mapOf("dlna" to dlna, "gms" to gms))
        composite.startDiscovery(onDevices = {}, onState = { events += it })
        dlna.publish("dev-a")

        composite.selectDevice("dlna:dev-a")
        assertEquals("同步 Connected 必须在 selectDevice 返回前就转发出去", 1, events.size)
        assertTrue(events.first() is CastEvent.Connected)

        gms.emit(CastEvent.Connected())
        assertEquals("非活动通道的事件仍要被挡", 1, events.size)
    }

    @Test
    fun `重新搜索前必须取消在途会话，避免留下无法停止的电视播放`() {
        val dlna = FakeChannel()
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = {}, onState = {})
        dlna.publish("dev-a")
        composite.selectDevice("dlna:dev-a")

        // 握手期点「重新搜索」：先 abort（通道负责取消 handOff 并对旧设备 Stop），再清列表。
        composite.startDiscovery(onDevices = {}, onState = {})
        assertEquals(1, dlna.abortCalls)
    }

    @Test
    fun `换设备前先 Stop 旧设备，且旧令牌的迟到事件被丢弃`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel().apply { emitConnectedOnSelect = false }
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = { events.clear() }, onState = { events += it })
        dlna.publish("dev-a", "dev-b")

        composite.selectDevice("dlna:dev-a")
        val firstToken = dlna.lastToken
        composite.selectDevice("dlna:dev-b")

        assertEquals("换设备前必须给第一台补 Stop", 1, dlna.abortCalls)
        assertEquals("dev-b", dlna.selectedRawId)
        assertTrue("每次选择都要换新令牌", firstToken != dlna.lastToken)

        // 第一台迟到的 HandoffStarted 不能把界面拉进「已投屏」。
        dlna.emit(CastEvent.HandoffStarted(sessionId = firstToken.orEmpty()))
        assertTrue("旧会话事件必须被令牌挡掉", events.isEmpty())

        // 当前会话的事件正常转发。
        dlna.emit(CastEvent.HandoffStarted(sessionId = dlna.lastToken.orEmpty()))
        assertEquals(1, events.size)
    }

    @Test
    fun `通道静默结束会话时看门狗补一次断开，界面不会永远停在正在断开`() {
        val events = mutableListOf<CastEvent>()
        val gms = FakeChannel().apply { emitDisconnectedOnEnd = false }
        val composite = CompositeCastController(mapOf("gms" to gms))
        composite.startDiscovery(onDevices = {}, onState = { events += it })
        gms.publish("dev-a")
        composite.selectDevice("gms:dev-a")

        composite.endSession()
        assertEquals(0, events.count { it is CastEvent.Disconnected })
        Thread.sleep(4_500)
        assertEquals(1, events.count { it is CastEvent.Disconnected })
    }

    @Test
    fun `远端控制只打到活动通道`() {
        val dlna = FakeChannel()
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = {}, onState = {})
        dlna.publish("dev-a")
        composite.selectDevice("dlna:dev-a")

        assertTrue(composite.pause())
        assertTrue(composite.resume())
        assertTrue(composite.seekTo(90_000L))
        assertEquals(1, dlna.pauseCalls)
        assertEquals(1, dlna.resumeCalls)
        assertEquals(listOf(90_000L), dlna.seeks)

        // 会话结束后不再落到任何通道
        composite.endSession()
        assertFalse(composite.pause())
        assertEquals(1, dlna.pauseCalls)
    }

    @Test
    fun `活动会话已选中时，空令牌的 Connected HandoffStarted Failed 必须被丢弃`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel().apply { emitConnectedOnSelect = false }
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = {}, onState = { events += it })
        dlna.publish("dev-a")
        assertTrue(composite.selectDevice("dlna:dev-a"))
        assertTrue("通道必须拿到非空令牌", dlna.lastToken?.isNotEmpty() == true)

        // 三条空令牌事件都出自「同一个活动通道」，只按通道名匹配会全部放行，
        // 界面就会被一个谁都不认识的会话误导成「已在投屏」。
        dlna.emit(CastEvent.Connected(sessionId = ""))
        dlna.emit(CastEvent.HandoffStarted(sessionId = ""))
        dlna.emit(CastEvent.Failed(CastUtil.Stage.Handoff, hasAddress = true, sessionId = ""))
        assertTrue("空令牌的非断开事件一律不能转发", events.isEmpty())
    }

    @Test
    fun `空令牌的 Disconnected 仍然放行，否则界面停在正在断开`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel().apply { emitConnectedOnSelect = false }
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = {}, onState = { events += it })
        dlna.publish("dev-a")
        composite.selectDevice("dlna:dev-a")

        // 断开是状态机出口：令牌缺失时也必须让界面回到本机。
        dlna.emit(CastEvent.Disconnected(DisconnectCause.LinkLost, sessionId = ""))
        assertEquals(
            "空令牌的 Disconnected 必须转发，否则 castConnected 不复位",
            1,
            events.count { it is CastEvent.Disconnected },
        )
        assertFalse("断开后不能还有活动会话", composite.pause())
        assertEquals(0, dlna.pauseCalls)
    }

    @Test
    fun `带正确令牌的事件正常转发`() {
        val events = mutableListOf<CastEvent>()
        val dlna = FakeChannel().apply { emitConnectedOnSelect = false }
        val composite = CompositeCastController(mapOf("dlna" to dlna))
        composite.startDiscovery(onDevices = {}, onState = { events += it })
        dlna.publish("dev-a")
        composite.selectDevice("dlna:dev-a")
        val token = dlna.lastToken.orEmpty()

        dlna.emit(CastEvent.Connected(sessionId = token))
        dlna.emit(CastEvent.HandoffStarted(sessionId = token))
        dlna.emit(CastEvent.Failed(CastUtil.Stage.Handoff, hasAddress = true, sessionId = token))
        assertEquals("三条当前会话事件都要转发", 3, events.size)
        assertTrue(events[0] is CastEvent.Connected)
        assertTrue(events[1] is CastEvent.HandoffStarted)
        assertTrue(events[2] is CastEvent.Failed)
    }
}

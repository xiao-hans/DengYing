package com.dengying.player.playback.cast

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

        override fun isAvailable(): Boolean = available

        override fun startDiscovery(
            onDevices: (List<CastDevice>) -> Unit,
            onState: (CastEvent) -> Unit,
        ) {
            this.onDevices = onDevices
            this.onState = onState
        }

        override fun stopDiscovery() {}

        override fun selectDevice(deviceId: String): Boolean {
            selectedRawId = deviceId
            if (emitConnectedOnSelect) emit(CastEvent.Connected)
            return true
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
        gms.emit(CastEvent.Connected)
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

        gms.emit(CastEvent.Connected)
        assertEquals("非活动通道的事件仍要被挡", 1, events.size)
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
}

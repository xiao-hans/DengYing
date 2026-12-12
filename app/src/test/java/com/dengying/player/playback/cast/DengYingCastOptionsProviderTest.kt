package com.dengying.player.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DengYingCastOptionsProvider] 的选项配置与接收器口径测试。
 *
 * 由于单元测试环境下 GMS `CastOptions` 为默认桩实现，测试直接断言纯数据 [DengYingCastOptionsProvider.Descriptor]，并校验选项与 Manifest 注册信息的一致性。
 */
class DengYingCastOptionsProviderTest {

    @Test
    fun `Manifest 登记的类名指向真实存在的类`() {
        val expected = "com.dengying.player.playback.cast.DengYingCastOptionsProvider"
        assertEquals(expected, DengYingCastOptionsProvider.CLASS_NAME)
        val clazz = Class.forName(DengYingCastOptionsProvider.CLASS_NAME)
        assertNotNull(clazz)
        val provider = clazz.getDeclaredConstructor().newInstance()
        assertTrue(provider is com.google.android.gms.cast.framework.OptionsProvider)
    }

    @Test
    fun `无参构造可用`() {
        val provider = DengYingCastOptionsProvider()
        assertNotNull(provider)
    }

    @Test
    fun `默认媒体接收器 ID 与 Cast SDK 公开常量一致`() {
        assertEquals("CC1AD845", DengYingCastOptionsProvider.RECEIVER_APPLICATION_ID)
        assertEquals(
            DengYingCastOptionsProvider.RECEIVER_APPLICATION_ID,
            DengYingCastOptionsProvider.descriptor.receiverApplicationId,
        )
    }

    @Test
    fun `断开会话时停止接收器应用`() {
        assertTrue(DengYingCastOptionsProvider.descriptor.stopReceiverOnEnd)
    }

    @Test
    fun `不自动恢复上次会话且不启用通知栏媒体会话`() {
        val d = DengYingCastOptionsProvider.descriptor
        assertFalse(d.resumeSavedSession)
        assertFalse(d.mediaSessionEnabled)
    }
}

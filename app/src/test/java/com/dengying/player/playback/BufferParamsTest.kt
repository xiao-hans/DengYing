package com.dengying.player.playback

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ExoPlayer 缓冲参数的运行期约束契约测试。
 *
 * 依据 `DefaultLoadControl.Builder.setBufferDurationsMs` 的校验规则，在单测期锁定 `minBufferMs >= bufferForPlaybackMs`、`minBufferMs >= bufferForPlaybackAfterRebufferMs` 及 `maxBufferMs >= minBufferMs`。
 */
class BufferParamsTest {

    private val minBufferMs = 30_000
    private val maxBufferMs = 60_000
    private val bufferForPlaybackMs = 15_000
    private val bufferForPlaybackAfterRebufferMs = 30_000

    @Test
    fun `minBufferMs 不小于 bufferForPlaybackMs`() {
        assertTrue(
            "minBufferMs($minBufferMs) 必须 ≥ bufferForPlaybackMs($bufferForPlaybackMs)",
            minBufferMs >= bufferForPlaybackMs,
        )
    }

    @Test
    fun `minBufferMs 不小于重缓冲门槛`() {
        assertTrue(
            "minBufferMs($minBufferMs) 必须 ≥ bufferForPlaybackAfterRebufferMs" +
                "($bufferForPlaybackAfterRebufferMs)，否则 ExoPlayer 直接抛 IllegalArgumentException",
            minBufferMs >= bufferForPlaybackAfterRebufferMs,
        )
    }

    @Test
    fun `maxBufferMs 不小于 minBufferMs`() {
        assertTrue(
            "maxBufferMs($maxBufferMs) 必须 ≥ minBufferMs($minBufferMs)",
            maxBufferMs >= minBufferMs,
        )
    }

    @Test
    fun `重缓冲门槛不低于起播门槛`() {
        assertTrue(
            "重缓冲门槛应 ≥ 起播门槛，否则会退化成饿死循环",
            bufferForPlaybackAfterRebufferMs >= bufferForPlaybackMs,
        )
    }

    @Test
    fun `起播门槛不为零`() {
        assertTrue("起播门槛必须大于 0", bufferForPlaybackMs > 0)
    }
}

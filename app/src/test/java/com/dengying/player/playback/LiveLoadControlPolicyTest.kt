package com.dengying.player.playback

import androidx.media3.common.C
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直播低延迟起播门槛测试：直播不再套用点播 15s/30s 的重缓冲门槛。
 */
class LiveLoadControlPolicyTest {

    @Test
    fun 直播起播在一点五秒即放行而不等十五秒() {
        assertFalse(
            shouldStartLivePlayback(
                bufferedDurationUs = 1_400_000L,
                playbackSpeed = 1f,
                rebuffering = false,
                targetLiveOffsetUs = C.TIME_UNSET,
            )
        )
        assertTrue(
            shouldStartLivePlayback(
                bufferedDurationUs = 1_500_000L,
                playbackSpeed = 1f,
                rebuffering = false,
                targetLiveOffsetUs = C.TIME_UNSET,
            )
        )
    }

    @Test
    fun 直播重缓冲三秒即恢复而不等三十秒() {
        assertFalse(
            shouldStartLivePlayback(
                bufferedDurationUs = 2_900_000L,
                playbackSpeed = 1f,
                rebuffering = true,
                targetLiveOffsetUs = C.TIME_UNSET,
            )
        )
        assertTrue(
            shouldStartLivePlayback(
                bufferedDurationUs = 3_000_000L,
                playbackSpeed = 1f,
                rebuffering = true,
                targetLiveOffsetUs = C.TIME_UNSET,
            )
        )
    }

    @Test
    fun 直播存在目标延迟时遵守一半偏移上限() {
        // targetLiveOffsetUs = 2s -> 一半为 1s，低于 1.5s 默认门槛
        assertTrue(
            shouldStartLivePlayback(
                bufferedDurationUs = 1_000_000L,
                playbackSpeed = 1f,
                rebuffering = false,
                targetLiveOffsetUs = 2_000_000L,
            )
        )
    }

    @Test
    fun 倍速播放按等效可播时长比较门槛() {
        // 2x 速度下 2s 媒体数据只够播 1s，未到 1.5s 门槛
        assertFalse(
            shouldStartLivePlayback(
                bufferedDurationUs = 2_000_000L,
                playbackSpeed = 2f,
                rebuffering = false,
                targetLiveOffsetUs = C.TIME_UNSET,
            )
        )
        assertTrue(
            shouldStartLivePlayback(
                bufferedDurationUs = 3_000_000L,
                playbackSpeed = 2f,
                rebuffering = false,
                targetLiveOffsetUs = C.TIME_UNSET,
            )
        )
    }
}

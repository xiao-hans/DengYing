package com.dengying.player.playback

import com.dengying.player.ui.platform.shouldRevealVideoSurface
import com.dengying.player.ui.platform.videoSurfaceIsBelowCompose
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页根背景透明让位给下层视频层的判定契约测试。
 *
 * 因 HarmonyOS 视频渲染位于 Compose 下方的 XComponent 而需要根容器让位，而 Android 透明化会透出 Activity 背景色，故锁定该行为必须同时受平台层序开关约束。
 */
class VideoSurfaceRevealTest {

    private fun reveal(
        belowCompose: Boolean,
        bound: Boolean = true,
        prepared: Boolean = true,
        buffering: Boolean = false,
        hasError: Boolean = false,
    ) = shouldRevealVideoSurface(belowCompose, bound, prepared, buffering, hasError)

    @Test
    fun ohosRevealsOnlyWhenSurfaceIsBoundAndPictureIsReady() {
        assertTrue(reveal(belowCompose = true))
        assertFalse("未绑 surface 时不能透明，否则露出窗口底色", reveal(belowCompose = true, bound = false))
        assertFalse("未 prepared 时还没有画面", reveal(belowCompose = true, prepared = false))
    }

    @Test
    fun bufferingAndErrorKeepTheOpaqueBlackBackdrop() {
        assertFalse(reveal(belowCompose = true, buffering = true))
        assertFalse(reveal(belowCompose = true, hasError = true))
    }

    @Test
    fun inTreeVideoPlatformsNeverReveal() {
        assertFalse(reveal(belowCompose = false))
        assertFalse(reveal(belowCompose = false, buffering = true))
        assertFalse(reveal(belowCompose = false, hasError = true))
    }

    @Test
    fun androidUnitTestTargetUsesTheInTreeLayering() {
        assertFalse("Android 宿主不应启用下层视频打洞", videoSurfaceIsBelowCompose)
    }
}

package com.dengying.player.ui.components

import com.dengying.player.ui.platform.VideoZoomMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FullscreenUiPolicyTest {

    @Test
    fun `multi episode shows name and episode`() {
        assertEquals("庆余年 第3集", fullscreenTitleText(" 庆余年 ", " 第3集 ", 40, false))
    }

    @Test
    fun `single episode and blank episode omit episode`() {
        assertEquals("庆余年", fullscreenTitleText("庆余年", "第1集", 1, false))
        assertEquals("庆余年", fullscreenTitleText("庆余年", "", 40, false))
    }

    @Test
    fun `live shows channel name only`() {
        assertEquals("湖南卫视", fullscreenTitleText("湖南卫视", "直播", 1, true))
    }

    @Test
    fun `zoom label stays in sync`() {
        assertEquals("保留比例", zoomLabel(VideoZoomMode.FIT))
        assertEquals("裁剪铺满", zoomLabel(VideoZoomMode.COVER))
        assertEquals("拉伸铺满", zoomLabel(VideoZoomMode.FILL))
    }

    @Test
    fun `dropdowns are mutually exclusive`() {
        assertEquals(true to false, toggleZoomSheet(false, false))
        assertEquals(false to false, toggleZoomSheet(true, false))
        assertEquals(false to true, toggleSpeedSheet(false, true))
        assertEquals(false to false, toggleSpeedSheet(true, true))
        val (zoom, speed) = toggleZoomSheet(false, true)
        assertTrue(zoom)
        assertFalse(speed)
    }

    @Test
    fun `hide timer waits for idle playback without dropdown`() {
        assertTrue(shouldAutoHideControls(true, false, false, false, false, false))
        assertFalse(shouldAutoHideControls(true, false, false, false, false, true))
        assertFalse(shouldAutoHideControls(true, true, false, false, false, false))
        assertFalse(shouldAutoHideControls(false, false, false, false, false, false))
    }

    @Test
    fun `tap with a sheet open also hides the controls`() {
        val zoom = resolveSurfaceTap(zoomOpen = true, speedOpen = false)
        assertFalse(zoom.zoomOpen)
        assertFalse(zoom.speedOpen)
        assertEquals(ControlsAction.Hide, zoom.controls)

        val speed = resolveSurfaceTap(zoomOpen = false, speedOpen = true)
        assertFalse(speed.zoomOpen)
        assertFalse(speed.speedOpen)
        assertEquals(ControlsAction.Hide, speed.controls)
    }

    @Test
    fun `tap with both sheets open closes both and hides controls`() {
        val both = resolveSurfaceTap(zoomOpen = true, speedOpen = true)
        assertFalse(both.zoomOpen)
        assertFalse(both.speedOpen)
        assertEquals(ControlsAction.Hide, both.controls)
    }

    @Test
    fun `tap without sheet keeps toggling controls`() {
        val none = resolveSurfaceTap(zoomOpen = false, speedOpen = false)
        assertFalse(none.zoomOpen)
        assertFalse(none.speedOpen)
        assertEquals(ControlsAction.Toggle, none.controls)
    }

    @Test
    fun `live badge only for live`() {
        assertTrue(liveBadgeVisible(true))
        assertFalse(liveBadgeVisible(false))
    }

    @Test
    fun `poster fallback is stable and never pure gray`() {
        assertEquals('庆', posterFallbackChar(" 庆余年 "))
        assertNull(posterFallbackChar("  "))
        val first = posterFallbackColors("庆余年")
        assertEquals(first, posterFallbackColors("庆余年"))
        assertTrue(first.first != 0xFF808080L)
        assertEquals(0xFFL, (first.first ushr 24) and 0xFFL)
        assertEquals(0xFFL, (first.second ushr 24) and 0xFFL)
        assertTrue(first.first != first.second)
    }

    @Test
    fun `video surface unmounts while resolving or hidden`() {
        assertTrue(shouldMountVideoSurface(hidden = false, hasEngine = true, resolving = false))
        assertFalse(shouldMountVideoSurface(hidden = false, hasEngine = true, resolving = true))
        assertFalse(shouldMountVideoSurface(hidden = true, hasEngine = true, resolving = false))
        assertFalse(shouldMountVideoSurface(hidden = false, hasEngine = false, resolving = false))
    }

    @Test
    fun `loading overlay hides once live stream is playing despite unknown duration`() {
        assertFalse(
            shouldShowLoadingOverlay(
                buffering = false,
                totalTime = 0L,
                isPlaying = true,
                live = true,
                status = "",
            )
        )
        assertTrue(
            shouldShowLoadingOverlay(
                buffering = false,
                totalTime = 0L,
                isPlaying = false,
                live = true,
                status = "",
            )
        )
        assertTrue(
            shouldShowLoadingOverlay(
                buffering = true,
                totalTime = 0L,
                isPlaying = true,
                live = true,
                status = "",
            )
        )

        assertTrue(
            shouldShowLoadingOverlay(
                buffering = false,
                totalTime = 0L,
                isPlaying = false,
                live = false,
                status = "正在解析播放地址…",
            )
        )
        assertFalse(
            shouldShowLoadingOverlay(
                buffering = false,
                totalTime = 120_000L,
                isPlaying = false,
                live = false,
                status = "",
            )
        )
    }

    @Test
    fun `double tap splits video surface into rewind, play-pause, and forward zones`() {
        assertEquals(DoubleTapZone.Rewind, resolveDoubleTapZone(tapX = 100f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.Rewind, resolveDoubleTapZone(tapX = 299f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.TogglePlay, resolveDoubleTapZone(tapX = 300f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.TogglePlay, resolveDoubleTapZone(tapX = 500f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.TogglePlay, resolveDoubleTapZone(tapX = 700f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.Forward, resolveDoubleTapZone(tapX = 701f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.Forward, resolveDoubleTapZone(tapX = 980f, viewWidth = 1000f))
        assertEquals(DoubleTapZone.TogglePlay, resolveDoubleTapZone(tapX = 100f, viewWidth = 0f))
    }

    @Test
    fun `double tap seek clamps safely within duration bounds`() {
        assertEquals(30_000L, computeDoubleTapSeekTarget(baseMs = 20_000L, deltaMs = 10_000L, totalMs = 120_000L))
        assertEquals(120_000L, computeDoubleTapSeekTarget(baseMs = 115_000L, deltaMs = 10_000L, totalMs = 120_000L))
        assertEquals(0L, computeDoubleTapSeekTarget(baseMs = 4_000L, deltaMs = -10_000L, totalMs = 120_000L))
    }

    @Test
    fun `swipe dismiss respects distance threshold, flick velocity, and reverse cancel`() {
        assertTrue(shouldDismissSwipe(dragOffsetPx = 110f, velocityPxPerSec = 0f, containerSizePx = 300f))
        assertTrue(shouldDismissSwipe(dragOffsetPx = 36f, velocityPxPerSec = 820f, containerSizePx = 300f))
        assertFalse(shouldDismissSwipe(dragOffsetPx = 70f, velocityPxPerSec = 100f, containerSizePx = 300f))
        assertFalse(shouldDismissSwipe(dragOffsetPx = 160f, velocityPxPerSec = -480f, containerSizePx = 300f))
    }

    @Test
    fun `nav sheet role keeps foreground sheet and background depth invariant across push and pop`() {
        assertEquals(NavSheetRole.ForegroundSheet, resolveNavSheetRole(isCurrentEntry = true, isPop = false))
        assertEquals(NavSheetRole.BackgroundDepth, resolveNavSheetRole(isCurrentEntry = false, isPop = false))
        assertEquals(NavSheetRole.ForegroundSheet, resolveNavSheetRole(isCurrentEntry = false, isPop = true))
        assertEquals(NavSheetRole.BackgroundDepth, resolveNavSheetRole(isCurrentEntry = true, isPop = true))
    }
}

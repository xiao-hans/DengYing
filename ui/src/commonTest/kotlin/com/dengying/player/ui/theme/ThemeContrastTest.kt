package com.dengying.player.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 全套 6 组主题色 × 深浅双主题对比度（WCAG AA ≥ 4.5:1）与深色玻璃回归测试。
 */
class ThemeContrastTest {

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun allLightAccentsMeetWcagAa() {
        for (accent in ThemeAccent.entries) {
            val p = lightPaletteFor(accent)
            assertFalse(p.isDark, "${accent.key} light must have isDark=false")
            assertTrue(contrastRatio(p.textPrimary, p.appBg) >= 4.5, "${accent.key} light textPrimary/appBg")
            assertTrue(contrastRatio(p.textPrimary, p.cardBg) >= 4.5, "${accent.key} light textPrimary/cardBg")
            assertTrue(contrastRatio(p.textSecondary, p.appBg) >= 4.5, "${accent.key} light textSecondary/appBg")
            assertTrue(contrastRatio(p.textSecondary, p.cardBg) >= 4.5, "${accent.key} light textSecondary/cardBg")
            assertTrue(contrastRatio(p.brand, p.appBg) >= 4.5, "${accent.key} light brand/appBg")
            assertTrue(contrastRatio(p.onBrand, p.brand) >= 4.5, "${accent.key} light onBrand/brand")
            assertTrue(contrastRatio(p.danger, p.appBg) >= 4.5, "${accent.key} light danger/appBg")
        }
    }

    @Test
    fun allDarkAccentsAndCinemaAccentsMeetWcagAa() {
        for (accent in ThemeAccent.entries) {
            val p = darkPaletteFor(accent)
            assertTrue(p.isDark, "${accent.key} dark must have isDark=true")
            assertTrue(contrastRatio(p.textPrimary, p.appBg) >= 4.5, "${accent.key} dark textPrimary/appBg")
            assertTrue(contrastRatio(p.textPrimary, p.cardBg) >= 4.5, "${accent.key} dark textPrimary/cardBg")
            assertTrue(contrastRatio(p.textPrimary, p.searchBg) >= 4.5, "${accent.key} dark textPrimary/searchBg")
            assertTrue(contrastRatio(p.textSecondary, p.appBg) >= 4.5, "${accent.key} dark textSecondary/appBg")
            assertTrue(contrastRatio(p.textSecondary, p.cardBg) >= 4.5, "${accent.key} dark textSecondary/cardBg")
            assertTrue(contrastRatio(p.brand, p.cardBg) >= 4.5, "${accent.key} dark brand/cardBg")
            assertTrue(contrastRatio(p.onBrand, p.brand) >= 4.5, "${accent.key} dark onBrand/brand")
            assertTrue(contrastRatio(p.cinemaAccent, p.cardBg) >= 4.5, "${accent.key} cinemaAccent/cardBg")
            assertTrue(contrastRatio(p.onCinemaAccent, p.cinemaAccent) >= 4.5, "${accent.key} onCinemaAccent/cinemaAccent")
            assertTrue(contrastRatio(p.danger, p.cardBg) >= 4.5, "${accent.key} dark danger/cardBg")
        }
    }

    @Test
    fun darkGlassThickAndStrongSurfacesStayDark() {
        for (accent in ThemeAccent.entries) {
            val darkGlass = darkGlassFor(accent)
            val lightGlass = lightGlassFor(accent)
            // 回归验证：旧版 DarkGlass.fillStrong = 0xC7FFFFFF 导致深色模式选集抽屉刺眼发白。
            assertTrue(darkGlass.fillStrong.luminance() < 0.15f, "${accent.key} dark fillStrong")
            assertTrue(darkGlass.thickSurface.luminance() < 0.15f, "${accent.key} dark thickSurface")
            assertTrue(darkGlass.regularSurface.luminance() < 0.15f, "${accent.key} dark regularSurface")
            assertEquals(accent.darkBrand, darkGlass.actionFill)
            assertEquals(accent.lightBrand, lightGlass.actionFill)
            // 浅色边框不再使用旧版 43% 脏黑描边
            assertTrue(lightGlass.border.alpha < 0.20f, "${accent.key} light border")
        }
    }

    @Test
    fun themeAccentFromKeyRoundTripsAndFallsBackToBlue() {
        for (accent in ThemeAccent.entries) {
            assertEquals(accent, ThemeAccent.fromKey(accent.key))
        }
        assertEquals(ThemeAccent.BLUE, ThemeAccent.fromKey(null))
        assertEquals(ThemeAccent.BLUE, ThemeAccent.fromKey("unknown_color"))
    }
}

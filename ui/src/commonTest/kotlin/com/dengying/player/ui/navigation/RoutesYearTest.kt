package com.dengying.player.ui.navigation

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoutesYearTest {
    @Test
    fun `detail route carries year when provided`() {
        val route = Routes.detail(
            vodId = 1,
            source = "douban_home",
            name = "可能的爱",
            pic = "",
            year = 2026,
        )
        assertTrue(route.contains("&year=2026"), "route=$route")
    }

    @Test
    fun `detail route omits year by default`() {
        val route = Routes.detail(vodId = 1, source = "douban_home", name = "可能的爱", pic = "")
        assertFalse(route.contains("&year="), "route=$route")
    }
}

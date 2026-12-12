package com.dengying.player.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证底部导航栏透镜指示器与 `HorizontalPager` 之间的同步状态机行为，确保程序化切换页签后不被旧索引或吸附回调拉回。 */
class BottomDockSyncTest {
    @Test
    fun tapMineFromHome_staysOnMineAfterPagerSettles() {
        val tracker = DockLensSyncTracker(initialIndex = 0, tabsCount = 4)
        var lensTarget = 0f

        tracker.onDockSelect(3)
        lensTarget = 3f

        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 0,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = lensTarget,
            ),
        )

        for (pos in listOf(0.05f, 0.8f, 1.9f, 2.7f, 2.98f)) {
            assertEquals(
                DockLensAction.None,
                tracker.step(
                    selectedIndex = 3,
                    pagerPosition = pos,
                    isPagerScrolling = true,
                    isPagerUserDragging = false,
                    isDockDragging = false,
                    currentLensTarget = lensTarget,
                ),
            )
        }

        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 3,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = lensTarget,
            ),
        )
    }

    @Test
    fun rapidMidFlightTapSwitch_doesNotBounceToIntermediatePage() {
        val tracker = DockLensSyncTracker(initialIndex = 0, tabsCount = 4)

        tracker.onDockSelect(3)
        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 3,
                pagerPosition = 1.5f,
                isPagerScrolling = true,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 3f,
            ),
        )

        tracker.onDockSelect(1)

        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 2,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 1f,
            ),
        )

        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 1,
                pagerPosition = 1.4f,
                isPagerScrolling = true,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 1f,
            ),
        )
        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 1,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 1f,
            ),
        )
    }

    @Test
    fun userPagerDragAndFling_tracks1To1AndSettlesSilently() {
        val tracker = DockLensSyncTracker(initialIndex = 0, tabsCount = 4)

        assertEquals(
            DockLensAction.snap(0.42f),
            tracker.step(
                selectedIndex = 0,
                pagerPosition = 0.42f,
                isPagerScrolling = true,
                isPagerUserDragging = true,
                isDockDragging = false,
                currentLensTarget = 0f,
            ),
        )

        assertEquals(
            DockLensAction.snap(0.96f),
            tracker.step(
                selectedIndex = 1,
                pagerPosition = 0.96f,
                isPagerScrolling = true,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 0.42f,
            ),
        )

        assertEquals(
            DockLensAction.snap(1f),
            tracker.step(
                selectedIndex = 1,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 0.96f,
            ),
        )
    }

    @Test
    fun userPagerCancelledSwipe_returnsToOrigin() {
        val tracker = DockLensSyncTracker(initialIndex = 3, tabsCount = 4)

        assertEquals(
            DockLensAction.snap(2.65f),
            tracker.step(
                selectedIndex = 3,
                pagerPosition = 2.65f,
                isPagerScrolling = true,
                isPagerUserDragging = true,
                isDockDragging = false,
                currentLensTarget = 3f,
            ),
        )
        assertEquals(
            DockLensAction.snap(2.97f),
            tracker.step(
                selectedIndex = 3,
                pagerPosition = 2.97f,
                isPagerScrolling = true,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 2.65f,
            ),
        )
        assertEquals(
            DockLensAction.snap(3f),
            tracker.step(
                selectedIndex = 3,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 2.97f,
            ),
        )
    }

    @Test
    fun userGrabsPagerMidProgrammaticScroll_takesOverImmediately() {
        val tracker = DockLensSyncTracker(initialIndex = 0, tabsCount = 4)
        tracker.onDockSelect(3)

        assertEquals(
            DockLensAction.snap(2.3f),
            tracker.step(
                selectedIndex = 2,
                pagerPosition = 2.3f,
                isPagerScrolling = true,
                isPagerUserDragging = true,
                isDockDragging = false,
                currentLensTarget = 3f,
            ),
        )
    }

    @Test
    fun dockDirectDrag_suppressesPagerSyncAndStaysOnDroppedTab() {
        val tracker = DockLensSyncTracker(initialIndex = 0, tabsCount = 4)
        tracker.onDockDragStart()

        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 0,
                pagerPosition = 0f,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = true,
                currentLensTarget = 2.6f,
            ),
        )

        tracker.onDockSelect(3)
        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 3,
                pagerPosition = 1.2f,
                isPagerScrolling = true,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 3f,
            ),
        )
        assertEquals(
            DockLensAction.None,
            tracker.step(
                selectedIndex = 3,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 3f,
            ),
        )
    }

    @Test
    fun standaloneExternalSelectedChange_animatesSmoothly() {
        val tracker = DockLensSyncTracker(initialIndex = 0, tabsCount = 4)

        assertEquals(
            DockLensAction.animate(2f),
            tracker.step(
                selectedIndex = 2,
                pagerPosition = null,
                isPagerScrolling = false,
                isPagerUserDragging = false,
                isDockDragging = false,
                currentLensTarget = 0f,
            ),
        )
    }
}

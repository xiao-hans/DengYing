package com.dengying.player.ui.pages

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 [DiscoverPlaybackRules] 中发现页播放门控、状态切换与缓冲提示的纯规则逻辑。 */
class DiscoverPlaybackRulesTest {

    @Test
    fun 非中心卡与未就绪中心卡仍画海报() {
        assertTrue(DiscoverPlaybackRules.showPoster(isCenter = false, mediaReady = true))
        assertTrue(DiscoverPlaybackRules.showPoster(isCenter = true, mediaReady = false))
    }

    @Test
    fun 中心卡媒体就绪后不画海报_防FIT黑边透出旧图() {
        assertFalse(DiscoverPlaybackRules.showPoster(isCenter = true, mediaReady = true))
    }

    @Test
    fun 中心失败项按次数重试_用尽才报看不了() {
        assertTrue(DiscoverPlaybackRules.shouldRetry(isCenter = true, failed = true, attempts = 0))
        assertTrue(
            DiscoverPlaybackRules.shouldRetry(
                isCenter = true, failed = true, attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY - 1,
            ),
        )
        assertFalse(
            DiscoverPlaybackRules.shouldRetry(
                isCenter = true, failed = true, attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY,
            ),
        )
        assertFalse(DiscoverPlaybackRules.shouldRetry(isCenter = true, failed = false, attempts = 0))
        assertFalse(DiscoverPlaybackRules.shouldRetry(isCenter = false, failed = true, attempts = 0))

        assertFalse(DiscoverPlaybackRules.showFailure(failed = true, attempts = 0))
        assertFalse(
            DiscoverPlaybackRules.showFailure(
                failed = true, attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY - 1,
            ),
        )
        assertTrue(
            DiscoverPlaybackRules.showFailure(
                failed = true, attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY,
            ),
        )
        assertFalse(
            DiscoverPlaybackRules.showFailure(
                failed = false, attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY,
            ),
        )
    }

    @Test
    fun 快照为空但全部源未跑完时不能报看不了() {
        assertFalse(
            DiscoverPlaybackRules.finalFailure(
                emptyUrl = true,
                attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY,
                allSourcesDone = false,
            ),
        )
        assertTrue(
            DiscoverPlaybackRules.finalFailure(
                emptyUrl = true,
                attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY,
                allSourcesDone = true,
            ),
        )
        assertFalse(
            DiscoverPlaybackRules.finalFailure(
                emptyUrl = false,
                attempts = DiscoverPlaybackRules.MAX_CENTER_RETRY,
                allSourcesDone = true,
            ),
        )
        assertFalse(
            DiscoverPlaybackRules.finalFailure(emptyUrl = true, attempts = 0, allSourcesDone = true),
        )
    }

    @Test
    fun 转圈在解析中与缓冲期可见_失败态不转() {
        assertTrue(DiscoverPlaybackRules.showSpinner(resolving = true, buffering = false, failed = false))
        assertTrue(DiscoverPlaybackRules.showSpinner(resolving = false, buffering = true, failed = false))
        assertFalse(DiscoverPlaybackRules.showSpinner(resolving = true, buffering = true, failed = true))
        assertFalse(DiscoverPlaybackRules.showSpinner(resolving = false, buffering = false, failed = false))
    }

    @Test
    fun 非中心卡即使地址一致也不交接() {
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(false, "u", "u", 12_000L))
    }

    @Test
    fun 中心卡直链为空时不交接() {
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, "", "", 12_000L))
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, null, null, 0L))
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, null, "u", 0L))
    }

    @Test
    fun 双空不误判相等() {
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, "", "", 0L))
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, "  ", "  ", 0L))
    }

    @Test
    fun 引擎装着别的片的地址时禁止交接() {
        assertEquals(
            -1L,
            DiscoverPlaybackRules.cardHandoffStartAtMs(
                isCenter = true,
                cardUrl = "https://b/ep0",
                engineUrl = "https://a/ep0",
                positionMs = 12_000L,
            ),
        )
    }

    @Test
    fun 地址一致时允许交接且带位置() {
        assertEquals(0L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, "u", "u", 0L))
        assertEquals(45_000L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, "u", "u", 45_000L))
        assertEquals(-1L, DiscoverPlaybackRules.cardHandoffStartAtMs(true, "u", "u", -1L))
    }

    @Test
    fun 交接后卡片就绪需引擎持有同一地址() {
        assertTrue(DiscoverPlaybackRules.cardMediaReady(true, true, "u", "u", false))
        assertFalse(DiscoverPlaybackRules.cardMediaReady(true, true, "u", "a", false))
        assertFalse(DiscoverPlaybackRules.cardMediaReady(true, true, "u", null, false))
        assertFalse(DiscoverPlaybackRules.cardMediaReady(true, true, null, "u", false))
        assertFalse(DiscoverPlaybackRules.cardMediaReady(true, true, "u", "u", true))
        assertFalse(DiscoverPlaybackRules.cardMediaReady(false, true, "u", "u", false))
    }

    @Test
    fun 引擎地址被清空时退回海报() {
        assertFalse(DiscoverPlaybackRules.cardMediaReady(true, true, "u", null, false))
        assertTrue(DiscoverPlaybackRules.showPoster(true, false))
    }

    @Test
    fun 返回发现页只在接过本卡媒体时恢复原位播放() {
        assertTrue(
            DiscoverPlaybackRules.shouldResumeDiscoveryAfterDetail(
                adoptedFromDiscovery = true,
                previewMediaAvailable = true,
            ),
        )
        assertFalse(
            DiscoverPlaybackRules.shouldResumeDiscoveryAfterDetail(
                adoptedFromDiscovery = false,
                previewMediaAvailable = true,
            ),
        )
        assertFalse(
            DiscoverPlaybackRules.shouldResumeDiscoveryAfterDetail(
                adoptedFromDiscovery = true,
                previewMediaAvailable = false,
            ),
        )
    }

    @Test
    fun 详情路由交接位置识别() {
        assertTrue(DiscoverPlaybackRules.isDiscoveryHandoffRoute("detail?vodId=1&startAtMs=0"))
        assertTrue(
            DiscoverPlaybackRules.isDiscoveryHandoffRoute(
                "detail?vodId=1&startAtMs=12345&autoPlay=true",
            ),
        )
        assertFalse(DiscoverPlaybackRules.isDiscoveryHandoffRoute("detail?vodId=1&startAtMs=-1"))
        assertFalse(DiscoverPlaybackRules.isDiscoveryHandoffRoute("detail?vodId=1"))
        assertEquals(12345L, DiscoverPlaybackRules.routeStartAtMs("detail?startAtMs=12345&x=1"))
        assertEquals(-1L, DiscoverPlaybackRules.routeStartAtMs("detail?startAtMs=bad"))
    }

    @Test
    fun 普通详情入口不被别的片会话激活() {
        assertFalse(
            DiscoverPlaybackRules.shouldActivateInlineSession(
                sessionBelongsToPage = false,
                adoptedFromDiscovery = false,
                displayEngineActive = false,
            ),
        )
        assertTrue(
            DiscoverPlaybackRules.shouldActivateInlineSession(
                sessionBelongsToPage = true,
                adoptedFromDiscovery = false,
                displayEngineActive = false,
            ),
        )
        assertTrue(
            DiscoverPlaybackRules.shouldActivateInlineSession(
                sessionBelongsToPage = false,
                adoptedFromDiscovery = true,
                displayEngineActive = false,
            ),
        )
        assertTrue(
            DiscoverPlaybackRules.shouldActivateInlineSession(
                sessionBelongsToPage = false,
                adoptedFromDiscovery = false,
                displayEngineActive = true,
            ),
        )
    }
    @Test
    fun discoverResumeUsesSeekThresholdAndNeverAutoplaysPausedReturns() {
        assertEquals(DiscoverResumeAction.PLAY_ONLY, DiscoverPlaybackRules.decideDiscoverResume(true, true, false, 45_000L, 44_500L, true))
        assertEquals(DiscoverResumeAction.SEEK_PLAY, DiscoverPlaybackRules.decideDiscoverResume(true, true, false, 45_000L, 43_499L, true))
        assertEquals(DiscoverResumeAction.SET_MEDIA_PLAY, DiscoverPlaybackRules.decideDiscoverResume(true, false, false, 45_000L, 0L, false))
        assertEquals(DiscoverResumeAction.SET_MEDIA_PLAY, DiscoverPlaybackRules.decideDiscoverResume(false, true, false, 45_000L, 45_000L, true))
        assertEquals(DiscoverResumeAction.SEEK_PAUSED, DiscoverPlaybackRules.decideDiscoverResume(true, false, true, 45_000L, 0L, true))
        assertEquals(DiscoverResumeAction.SET_MEDIA_PAUSED, DiscoverPlaybackRules.decideDiscoverResume(false, true, true, 45_000L, 45_000L, true))
        assertEquals(
            DiscoverResumeAction.PAUSE_ONLY,
            DiscoverPlaybackRules.decideDiscoverResume(true, false, true, 45_000L, 45_000L, true),
        )
        assertTrue(
            listOf(
                DiscoverResumeAction.SET_MEDIA_PAUSED,
                DiscoverResumeAction.SEEK_PAUSED,
                DiscoverResumeAction.PAUSE_ONLY,
            ).all { it.paused },
        )
    }

    @Test
    fun previewKeepAliveRequiresTheHandoffFlag() {
        assertTrue(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(true, false))
        assertFalse(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(false, false))
    }

    @Test
    fun pendingReturnKeepsPreviewAlive() {
        assertTrue(
            DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(
                handoffInProgress = false,
                adoptedBySession = false,
                pendingReturn = true,
            ),
        )
    }

    @Test
    fun pendingReturnOffByDefault() {
        assertFalse(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(false))
        assertFalse(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(false, false))
    }

    @Test
    fun previewOwnedBySessionSurvivesDiscoverLeavingComposition() {
        assertTrue(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(false, true))
        assertTrue(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(true, false))
        assertFalse(DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(false, false))
    }

    @Test
    fun decideReturnHandoffMatrix() {
        assertEquals(
            DiscoverReturnAction.CANCELED,
            DiscoverPlaybackRules.decideReturnHandoff(false, 0, true),
        )
        assertEquals(
            DiscoverReturnAction.CANCELED,
            DiscoverPlaybackRules.decideReturnHandoff(false, 2, false),
        )
        assertEquals(
            DiscoverReturnAction.IGNORE_OTHER_EPISODE,
            DiscoverPlaybackRules.decideReturnHandoff(true, 1, true),
        )
        assertEquals(
            DiscoverReturnAction.IGNORE_OTHER_EPISODE,
            DiscoverPlaybackRules.decideReturnHandoff(true, 1, false),
        )
        assertEquals(
            DiscoverReturnAction.INHERIT_PLAY,
            DiscoverPlaybackRules.decideReturnHandoff(true, 0, true),
        )
        assertEquals(
            DiscoverReturnAction.INHERIT_PAUSED,
            DiscoverPlaybackRules.decideReturnHandoff(true, 0, false),
        )
    }

    @Test
    fun canWriteResolutionRules() {
        assertTrue(DiscoverPlaybackRules.canWriteResolution(7, 7, false, false))
        assertFalse(DiscoverPlaybackRules.canWriteResolution(7, 6, false, false))
        assertFalse(DiscoverPlaybackRules.canWriteResolution(7, 7, true, false))
        assertFalse(DiscoverPlaybackRules.canWriteResolution(7, 7, false, true))
    }

    @Test
    fun canApplyDiscoverTrialUpgradeRequiresAllTenGates() {
        fun canApply(
            active: Boolean = true,
            sameCenterIndex: Boolean = true,
            sameMediaUrl: Boolean = true,
            sameGeneration: Boolean = true,
            pendingReturn: Boolean = false,
            awaitingReturn: Boolean = false,
            handoffInProgress: Boolean = false,
            engineAdoptedBySession: Boolean = false,
            heldPaused: Boolean = false,
            suppressed: Boolean = false,
        ): Boolean =
            DiscoverPlaybackRules.canApplyDiscoverTrialUpgrade(
                active = active,
                sameCenterIndex = sameCenterIndex,
                sameMediaUrl = sameMediaUrl,
                sameGeneration = sameGeneration,
                pendingReturn = pendingReturn,
                awaitingReturn = awaitingReturn,
                handoffInProgress = handoffInProgress,
                engineAdoptedBySession = engineAdoptedBySession,
                heldPaused = heldPaused,
                suppressed = suppressed,
            )

        assertTrue(canApply(), "十个条件全部满足时应允许试看升级为全片")
        assertFalse(canApply(active = false))
        assertFalse(canApply(sameCenterIndex = false))
        assertFalse(canApply(sameMediaUrl = false))
        assertFalse(canApply(sameGeneration = false))
        assertFalse(canApply(pendingReturn = true))
        assertFalse(canApply(awaitingReturn = true))
        assertFalse(canApply(handoffInProgress = true))
        assertFalse(canApply(engineAdoptedBySession = true))
        assertFalse(canApply(heldPaused = true))
        assertFalse(canApply(suppressed = true))
    }
}

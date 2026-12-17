package com.dengying.player.ui.pages

import com.dengying.player.core.VideoItem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoverReturnControllerTest {
    private val source = "origin"
    private val vodId = 47014L

    @BeforeTest
    fun setUp() {
        DiscoverReturnHandoff.resetForTest()
    }

    @AfterTest
    fun tearDown() {
        DiscoverReturnHandoff.resetForTest()
    }

    private fun feed(): List<DiscoverEntry> =
        listOf(
            DiscoverEntry(
                vod = VideoItem(vod_id = vodId, vod_name = "测试影片", _source = source),
                round = 0,
            ),
        )

    private fun payload(
        hasMedia: Boolean = true,
        episodeIndex: Int = 0,
        wasPlaying: Boolean = true,
        keptPlaying: Boolean = true,
        resolvedUrl: String = "https://cdn.example.com/ep0.m3u8",
        headers: String = "h=1",
        positionMs: Long = 45_000L,
        newSource: String = source,
        newVodId: Long = vodId,
    ): DiscoverReturnPayload =
        DiscoverReturnHandoff.publish(
            originVodId = vodId,
            originSource = source,
            source = newSource,
            vodId = newVodId,
            resolvedUrl = resolvedUrl,
            headers = headers,
            positionMs = positionMs,
            episodeIndex = episodeIndex,
            wasPlaying = wasPlaying,
            keptPlaying = keptPlaying,
            previewOnly = false,
            hasMedia = hasMedia,
        )

    private fun apply(
        controller: DiscoverReturnController,
        resume: DiscoverResume,
        value: DiscoverReturnPayload,
        engineHoldsMedia: Boolean = false,
    ): ReturnApply? = controller.apply(value, feed(), 1L, resume, engineHoldsMedia)

    @Test
    fun orderingA_pendingThenPayloadProducesSingleInheritPlay() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        val generation = resume.generationOf(0)
        controller.begin(vodId, source, 0, 1L)
        assertTrue(controller.isAwaiting(vodId, source))
        assertTrue(DiscoverReturnHandoff.isAwaiting(vodId, source))

        val result = apply(controller, resume, payload())

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PLAY, result.action)
        assertTrue(result.keptPlaying)
        assertNull(controller.pending)
        assertNull(DiscoverReturnHandoff.payload.value)
        assertFalse(DiscoverReturnHandoff.isAwaiting(vodId, source))
        assertEquals(Triple("https://cdn.example.com/ep0.m3u8", "h=1", false), resume.resolved[0])
        assertEquals(45_000L, resume.paused[0])
        assertEquals(0, resume.startedIdx.intValue)
        assertEquals(-1, resume.heldPausedIdx.intValue)
        assertEquals(-1, resume.suppressPlayIdx.intValue)
        assertEquals(0, resume.keptPlayingIdx.intValue)
        assertEquals("h=1", resume.loadedHeaders[0])
        assertEquals(0, resume.playingIdx.intValue)
        assertTrue(resume.generationOf(0) > generation)
    }

    @Test
    fun orderingB_payloadBeforeDiscoverProducesIdenticalState() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        val value = payload()
        controller.begin(vodId, source, 0, 1L)
        val result = apply(controller, resume, value)
        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PLAY, result.action)
        assertEquals("https://cdn.example.com/ep0.m3u8", resume.resolved[0]?.first)

        DiscoverReturnHandoff.resetForTest()
        val staleResume = DiscoverResume()
        val staleController = DiscoverReturnController()
        val staleValue = payload(positionMs = 99_000L)
        assertNull(apply(staleController, staleResume, staleValue))
        assertNull(DiscoverReturnHandoff.payload.value)
        assertNull(staleResume.resolved[0])
    }

    @Test
    fun pendingBlocksOtherCardAutoPlayUntilApplied() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.playingIdx.intValue = 1

        val pending = controller.begin(vodId, source, 0, 1L)
        val otherVod = VideoItem(vod_id = 99002L, vod_name = "另一部影片", _source = "other")

        assertNotNull(pending)
        assertEquals(pending, controller.pending)
        assertTrue(controller.pending != null, "待决返回期间任意卡片居中都必须暂停自动播放")
        assertFalse(controller.isAwaiting(otherVod.vod_id, otherVod._source ?: ""))

        val result = apply(controller, resume, payload())

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PLAY, result.action)
        assertNull(controller.pending, "交接应用后必须解除自动播放阻塞")
        assertEquals(0, resume.playingIdx.intValue)
    }

    @Test
    fun pausedReturnHoldsPaused() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        controller.begin(vodId, source, 0, 1L)
        val result = apply(controller, resume, payload(wasPlaying = false, keptPlaying = false))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PAUSED, result.action)
        assertEquals(0, resume.heldPausedIdx.intValue)
        assertEquals(-1, resume.keptPlayingIdx.intValue)
        assertNull(resume.loadedHeaders[0])
    }

    @Test
    fun altSourceEp0InheritsUnderOrigin() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        controller.begin(vodId, source, 0, 1L)
        val result = apply(
            controller,
            resume,
            payload(newSource = "hhzy", newVodId = 99001L, resolvedUrl = "https://cdn.example.com/alt.m3u8"),
        )

        assertNotNull(result)
        assertEquals("https://cdn.example.com/alt.m3u8", resume.resolved[0]?.first)
        assertEquals(45_000L, resume.paused[0])
    }

    @Test
    fun episodeGt0SuppressesWithoutReset() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.resolved[0] = Triple("https://cdn.example.com/original.m3u8", "old", false)
        resume.paused[0] = 12_000L
        val generation = resume.generationOf(0)
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(episodeIndex = 2, positionMs = 99_000L))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.IGNORE_OTHER_EPISODE, result.action)
        assertEquals("https://cdn.example.com/original.m3u8", resume.resolved[0]?.first)
        assertEquals(12_000L, resume.paused[0])
        assertEquals(0, resume.suppressPlayIdx.intValue)
        assertEquals(-1, resume.heldPausedIdx.intValue)
        assertEquals(-1, resume.keptPlayingIdx.intValue)
        assertTrue(resume.generationOf(0) > generation)
    }

    @Test
    fun canceledClearsPendingWithoutReset() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.resolved[0] = Triple("https://cdn.example.com/original.m3u8", "old", false)
        val generation = resume.generationOf(0)
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(hasMedia = false))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.CANCELED, result.action)
        assertNull(controller.pending)
        assertFalse(DiscoverReturnHandoff.isAwaiting(vodId, source))
        assertEquals("https://cdn.example.com/original.m3u8", resume.resolved[0]?.first)
        assertEquals(-1, resume.heldPausedIdx.intValue)
        assertEquals(-1, resume.suppressPlayIdx.intValue)
        assertEquals(-1, resume.keptPlayingIdx.intValue)
        assertTrue(resume.generationOf(0) > generation)
    }

    @Test
    fun stalePayloadConsumedAndIgnoredKeepsNewPending() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        val otherOrigin = DiscoverReturnHandoff.publish(
            originVodId = 9L,
            originSource = "other",
            source = "other",
            vodId = 9L,
            resolvedUrl = "https://cdn.example.com/other.m3u8",
            headers = "",
            positionMs = 0L,
            episodeIndex = 0,
            wasPlaying = true,
            keptPlaying = false,
            previewOnly = false,
            hasMedia = true,
        )
        val pending = controller.begin(vodId, source, 0, 1L)

        assertNull(apply(controller, resume, otherOrigin))
        assertNull(DiscoverReturnHandoff.payload.value)
        assertEquals(pending, controller.pending)
        assertTrue(controller.isAwaiting(vodId, source))
    }

    @Test
    fun cancelPendingBumpsGeneration() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        val generation = resume.generationOf(0)
        controller.begin(vodId, source, 0, 1L)

        assertTrue(controller.cancelPending(resume))

        assertNull(controller.pending)
        assertFalse(DiscoverReturnHandoff.isAwaiting(vodId, source))
        assertTrue(resume.generationOf(0) > generation)
    }

    @Test
    fun pendingTimeoutTokenDoesNotCancelNewPending() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        val first = controller.begin(vodId, source, 0, 1L)
        val second = controller.begin(vodId, source, 0, 1L)

        assertFalse(first.token == second.token)
        assertEquals(second, controller.pending)
        assertTrue(controller.cancelPending(resume))
        assertNull(controller.pending)
    }

    @Test
    fun feedResetClearsPendingAndHoldsAndInvalidatesGenerations() {
        val controller = DiscoverReturnController()
        val uiState = DiscoverUiState()
        uiState.feedFor(1L, listOf(VideoItem(vod_id = 1L, vod_name = "seed")))
        val firstResume = uiState.resume
        val generation = firstResume.generationOf(0)
        uiState.returnController.begin(vodId, source, 0, 1L)
        firstResume.resolved[0] = Triple("https://cdn.example.com/original.m3u8", "old", false)
        firstResume.paused[0] = 12_000L
        firstResume.heldPausedIdx.intValue = 0
        firstResume.suppressPlayIdx.intValue = 0
        firstResume.keptPlayingIdx.intValue = 0
        firstResume.loadedHeaders[0] = "old"

        uiState.feedFor(2L, listOf(VideoItem(vod_id = 2L, vod_name = "seed")))

        assertNull(firstResume.resolved[0])
        assertNull(firstResume.paused[0])
        assertEquals(-1, firstResume.heldPausedIdx.intValue)
        assertEquals(-1, firstResume.suppressPlayIdx.intValue)
        assertEquals(-1, firstResume.keptPlayingIdx.intValue)
        assertNull(firstResume.loadedHeaders[0])
        assertNull(uiState.returnController.pending)
        assertFalse(DiscoverReturnHandoff.isAwaiting(vodId, source))
        assertNull(DiscoverReturnHandoff.payload.value)
        assertTrue(firstResume.generationOf(0) > generation)
    }

    @Test
    fun 切他集返回时清掉本卡起播标记() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.startedIdx.intValue = 0
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(episodeIndex = 1))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.IGNORE_OTHER_EPISODE, result.action)
        assertEquals(-1, resume.startedIdx.intValue)
    }

    @Test
    fun 切他集返回不清别的卡的起播标记() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.startedIdx.intValue = 5
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(episodeIndex = 1))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.IGNORE_OTHER_EPISODE, result.action)
        assertEquals(5, resume.startedIdx.intValue)
    }

    @Test
    fun 同集返回保留起播标记() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.startedIdx.intValue = 0
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(episodeIndex = 0, wasPlaying = true))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PLAY, result.action)
        assertEquals(0, resume.startedIdx.intValue)
    }

    @Test
    fun keptPlayingReturnClaimsStartedIdx() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(keptPlaying = true))

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PLAY, result.action)
        assertEquals(0, resume.startedIdx.intValue)
        assertEquals(0, resume.keptPlayingIdx.intValue)
        assertEquals("h=1", resume.loadedHeaders[0])
    }

    @Test
    fun keptPlayingReturnOverridesStaleStartedIdx() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        resume.startedIdx.intValue = 2
        controller.begin(vodId, source, 0, 1L)

        val result = apply(controller, resume, payload(keptPlaying = true))

        assertNotNull(result)
        assertEquals(0, resume.startedIdx.intValue)
    }

    @Test
    fun pausedReturnWithEngineMediaClaimsStartedIdx() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        controller.begin(vodId, source, 0, 1L)

        val result = apply(
            controller,
            resume,
            payload(keptPlaying = false, wasPlaying = false),
            engineHoldsMedia = true,
        )

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.INHERIT_PAUSED, result.action)
        assertEquals(0, resume.startedIdx.intValue)
        assertEquals(-1, resume.keptPlayingIdx.intValue)
        assertEquals(0, resume.heldPausedIdx.intValue)
    }

    @Test
    fun pausedReturnWithoutEngineMediaLeavesStartedIdx() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        controller.begin(vodId, source, 0, 1L)

        val result = apply(
            controller,
            resume,
            payload(keptPlaying = false, wasPlaying = false),
            engineHoldsMedia = false,
        )

        assertNotNull(result)
        assertEquals(-1, resume.startedIdx.intValue)
    }

    @Test
    fun episodeGt0NeverClaimsStartedIdx() {
        val controller = DiscoverReturnController()
        val resume = DiscoverResume()
        controller.begin(vodId, source, 0, 1L)

        val result = apply(
            controller,
            resume,
            payload(episodeIndex = 1, keptPlaying = false),
            engineHoldsMedia = true,
        )

        assertNotNull(result)
        assertEquals(DiscoverReturnAction.IGNORE_OTHER_EPISODE, result.action)
        assertEquals(0, resume.suppressPlayIdx.intValue)
        assertEquals(-1, resume.startedIdx.intValue)
    }
}

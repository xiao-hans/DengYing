package com.dengying.player.ui.pages

import com.dengying.player.core.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 验证 [DiscoverUiState.feedFor] 的跨页面状态复用与批次失效契约。
 *
 * 同一批次键复用原列表与解析缓存，批次切换时清空上一批的解析结果、断点及起播下标。
 */
class DiscoverUiStateTest {

    private fun pool(n: Int): List<VideoItem> =
        (0 until n).map { VideoItem(vod_id = it.toLong() + 1, vod_name = "片$it") }

    @Test
    fun `同一批次再次取用保持列表同一性与首批数量`() {
        val state = DiscoverUiState()
        val (source1, list1) = state.feedFor(key = 7L, pool = pool(30))
        val (source2, list2) = state.feedFor(key = 7L, pool = pool(30))

        assertSame(source1, source2)
        assertSame(list1, list2)
        assertEquals(DISCOVER_BATCH, list1.size)
        val (_, small) = state.feedFor(key = 8L, pool = pool(4))
        assertEquals(DISCOVER_BATCH, small.size)
        assertEquals(small.size, small.distinctBy { it.key }.size, "同一批里不能出现重复 key")
    }

    @Test
    fun `换批清空解析结果与断点并重建列表`() {
        val state = DiscoverUiState()
        val (_, first) = state.feedFor(key = 1L, pool = pool(30))
        state.resume.resolved[0] = Triple("https://example.invalid/a.m3u8", "", false)
        state.resume.paused[0] = 42_000L
        state.resume.startedIdx.intValue = 0
        state.resume.playingIdx.intValue = 0

        val (_, second) = state.feedFor(key = 2L, pool = pool(30))

        assertNotSame(first, second)
        assertTrue(state.resume.resolved.isEmpty(), "换批后上一批的解析结果必须作废")
        assertTrue(state.resume.paused.isEmpty(), "换批后上一批的断点必须作废")
        assertEquals(-1, state.resume.startedIdx.intValue)
        assertEquals(-1, state.resume.playingIdx.intValue)
        assertEquals(DISCOVER_BATCH, second.size)
    }

    @Test
    fun `换批后新列表来自新池`() {
        val state = DiscoverUiState()
        state.feedFor(key = 1L, pool = (1L..30L).map { VideoItem(vod_id = it, vod_name = "旧$it") })
        val (_, fresh) = state.feedFor(
            key = 2L,
            pool = (100L..130L).map { VideoItem(vod_id = it, vod_name = "新$it") },
        )
        assertTrue(fresh.all { it.vod.vod_id >= 100L }, "换批后仍混入旧池的片")
    }
}

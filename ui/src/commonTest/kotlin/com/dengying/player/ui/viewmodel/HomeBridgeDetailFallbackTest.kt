package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.domain.search.TitleKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HomeBridgeDetailFallbackTest {
    private val meta = VideoItem(
        vod_id = 100, vod_name = "目标", vod_year = "2024", vod_play_url = "", _source = "tv189",
    )

    private fun finalPick(item: VideoItem) = pickHomeBridgeHit(listOf(item), "目标", 2024)

    @Test
    fun finalPickFallsBackToDetailCapableSource() {
        assertSame(meta, finalPick(meta))
        val byUri = meta.copy(vod_id = 0, vod_uri = "slug", vod_play_url = null)
        assertSame(byUri, finalPick(byUri))
    }

    @Test
    fun earlyExactPickStillRequiresPlayUrl() {
        assertNull(pickExactPlayable(listOf(meta), "目标", 2024))
        assertNull(pickExactPlayable(listOf(meta.copy(vod_play_url = " ")), "目标", 2024))
    }

    @Test
    fun fallbackRejectsPlayGapSource() {
        assertNull(finalPick(meta.copy(_source = "ah_ap2233")))
    }

    @Test
    fun fallbackRejectsNonDetailSource() {
        assertNull(finalPick(meta.copy(_source = "ah_shanzha")))
    }

    @Test
    fun fallbackRejectsMissingSourceOrNavigableId() {
        assertNull(finalPick(meta.copy(_source = null)))
        assertNull(finalPick(meta.copy(_source = "unknown")))
        assertNull(finalPick(meta.copy(vod_id = 0)))
        assertNull(finalPick(meta.copy(vod_id = 0, vod_uri = " ")))
    }

    @Test
    fun fallbackKeepsSeasonYearTrailerBracketIsolation() {
        assertNull(pickHomeBridgeHit(listOf(meta.copy(vod_name = "目标 第一季")), "目标 第三季", 2024))
        assertNull(pickHomeBridgeHit(listOf(meta.copy(vod_year = "1984")), "目标", 2021))
        assertNull(finalPick(meta.copy(vod_name = "目标 预告")))
        assertNull(finalPick(meta.copy(vod_name = "目标（国语）")))
    }

    @Test
    fun fallbackPrefersExactRank() {
        val exact = meta.copy(vod_name = "目标 第四季")
        assertEquals(2, TitleKey.bridgeHitRank(exact.vod_name, 2024, meta.vod_name, 2024))
        assertEquals(0, TitleKey.bridgeHitRank(exact.vod_name, 2024, exact.vod_name, 2024))
        assertSame(exact, pickHomeBridgeHit(listOf(meta, exact), exact.vod_name, 2024))
    }

    @Test
    fun playableCandidateStillBeatsFallback() {
        val exact = meta.copy(vod_name = "目标 第四季")
        val playable = meta.copy(_source = "jyzy", vod_play_url = "episode")
        assertSame(playable, pickHomeBridgeHit(listOf(exact, playable), exact.vod_name, 2024))
    }

    @Test
    fun fallbackAppliesOnlyAfterSearchCompletes() = runTest {
        var completed = false
        val hit = searchHomeBridge("目标", 2024) { onPartial ->
            onPartial(listOf(meta))
            delay(100)
            completed = true
            listOf(meta)
        }
        assertTrue(completed)
        assertSame(meta, hit)
    }
}

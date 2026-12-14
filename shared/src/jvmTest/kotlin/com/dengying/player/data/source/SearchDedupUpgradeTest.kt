package com.dengying.player.data.source

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchDedupUpgradeTest {
    private val originalSearch = SourceRepository.searchForTest
    private val partials = mutableListOf<List<VideoItem>>()
    private val meta = VideoItem(vod_id = 1, vod_name = "目标片", vod_year = "2024", _source = "meta")
    private val play = meta.copy(vod_id = 2, vod_play_url = "episode", _source = "play")

    @AfterTest
    fun tearDown() {
        SourceRepository.searchForTest = originalSearch
    }

    private fun source(key: String) = CmsSource(
        key = key, name = key, api = "https://$key.test", speed = 1, direct = true,
        enabled = true, tier = 1, protocol = SourceProtocol.Cms,
        caps = SourceCaps(search = true, category = true, detail = true, token = false),
        playGap = if (key == "gap") "gap" else null,
    )

    private suspend fun aggregate(
        first: List<VideoItem>,
        second: List<VideoItem> = emptyList(),
        tiered: Boolean = true,
    ): List<VideoItem> {
        val firstKey = requireNotNull(first.first()._source)
        val sources = listOfNotNull(source(firstKey), second.firstOrNull()?._source?.let(::source))
        val published = CompletableDeferred<Unit>()
        SourceRepository.searchForTest = { source, _, quick ->
            assertEquals(tiered, quick)
            val items = if (source.key == firstKey) first else {
                published.await()
                second
            }
            FetchResult(RequestOutcome.SuccessWithData, items = items, sourceName = source.name)
        }
        val onPartial: (List<VideoItem>) -> Unit = { snapshot ->
            partials.add(snapshot)
            published.complete(Unit)
        }
        val repository = SourceRepository()
        return if (tiered) {
            repository.searchAllTiered(sources, "目标", onPartial, setOf(firstKey), expandDelayMs = 0L)
        } else {
            repository.searchAll(sources, "目标", onPartial)
        }
    }

    @Test
    fun tieredMetadataFirstThenPlayableUpgradesInPlace() = runTest {
        val before = meta.copy(vod_name = "目标甲")
        val after = meta.copy(vod_name = "目标乙")
        val result = aggregate(listOf(before, meta, after), listOf(play))
        assertEquals(play, result.single { it.vod_name == meta.vod_name })
        assertTrue(!result[1].vod_play_url.isNullOrBlank())
        assertEquals(listOf(before, play, after), result)
        assertEquals(listOf(listOf(before, meta, after), result), partials)
    }

    @Test
    fun tieredPlayableFirstThenMetadataDoesNotDowngradeOrRepublish() = runTest {
        assertEquals(listOf(play), aggregate(listOf(play), listOf(meta)))
        assertEquals(listOf(listOf(play)), partials)
    }

    @Test
    fun tieredPlayGapTokenThenPlayableUpgrades() = runTest {
        val gap = meta.copy(_source = "gap", vod_play_url = "token")
        assertEquals(play, aggregate(listOf(gap), listOf(play)).single())
    }

    @Test
    fun tieredSameQualityKeepsFirstSource() = runTest {
        assertEquals(play, aggregate(listOf(play), listOf(play.copy(_source = "other"))).single())
        assertEquals(1, partials.size)
    }

    @Test
    fun tieredUpgradeCarriesDisplayMetadataOnly() = runTest {
        val old = meta.copy(
            vod_uri = "old", vod_play_from = "old", vod_pic = "poster", vod_rating = "9.0",
            vod_content = "summary", vod_remarks = "old", vod_actor = "actor",
        )
        val winner = play.copy(vod_pic = " ", vod_content = " ", vod_remarks = "new")
        assertEquals(
            winner.copy(vod_pic = "poster", vod_rating = "9.0", vod_content = "summary", vod_actor = "actor"),
            aggregate(listOf(old), listOf(winner)).single(),
        )
    }

    @Test
    fun searchAllMetadataFirstThenPlayableUpgrades() = runTest {
        assertEquals(play, aggregate(listOf(meta), listOf(play), tiered = false).single())
        assertEquals(listOf(listOf(meta), listOf(play)), partials)
    }

    @Test
    fun searchAllKeepsMetadataOnlyWhenNoPlayableDuplicate() = runTest {
        assertEquals(meta, aggregate(listOf(meta), tiered = false).single())
    }

    @Test
    fun dedupKeyUsesYearFromSubtitle() = runTest {
        val first = meta.copy(vod_year = "2023")
        val second = play.copy(vod_year = "", vod_subtitle = "2023 / 动画")
        assertEquals(second, aggregate(listOf(first), listOf(second)).single())
    }

    @Test
    fun remakeYearsStaySeparate() = runTest {
        val titles = listOf(meta.copy(vod_year = "1984"), meta.copy(vod_year = "2021"))
        assertEquals(titles, aggregate(titles))
    }

    @Test
    fun seasonTitlesStaySeparate() = runTest {
        val titles = listOf(
            meta.copy(vod_name = "葬送的芙莉莲", vod_year = "2023"),
            meta.copy(vod_name = "葬送的芙莉莲 第二季", vod_year = "2026"),
        )
        assertEquals(titles, aggregate(titles))
    }
}

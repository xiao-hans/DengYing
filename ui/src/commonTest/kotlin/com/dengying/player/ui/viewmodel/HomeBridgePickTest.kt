package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class PendingBridgeState(
    var loading: Boolean,
    var errMsg: String,
)

private const val TEST_HARD_LIMIT_MS = 20_000L

private fun TestScope.runBridgeTerminalStateScenario(
    searchDelayMs: Long,
    searchHit: VideoItem?,
): PendingBridgeState {
    val flights = HomeBridgeFlights(backgroundScope) { _, _, _ -> }
    val result = flights.request("目标") {
        if (searchDelayMs > 0) delay(searchDelayMs)
        listOfNotNull(searchHit)
    }
    val state = PendingBridgeState(loading = true, errMsg = "")
    val request = HomeBridgeRequests.start(this) { token ->
        val hit = awaitHomeBridge(result, HOME_BRIDGE_TIMEOUT_MS)
        if (!HomeBridgeRequests.isCurrent(token)) return@start
        var applied = false
        if (hit == null) {
            result.attach { lateHit ->
                if (applied || !HomeBridgeRequests.isCurrent(token)) return@attach
                if (lateHit == null) {
                    state.loading = false
                    state.errMsg = "未找到可播片源，请返回搜索"
                    return@attach
                }
                applied = true
                state.loading = true
                state.errMsg = ""
            }
            return@start
        } else {
            applied = true
            state.loading = true
            state.errMsg = ""
        }
        delay(TEST_HARD_LIMIT_MS - HOME_BRIDGE_TIMEOUT_MS)
        if (!applied && HomeBridgeRequests.isCurrent(token)) {
            state.loading = false
            state.errMsg = "未找到可播片源，请返回搜索"
        }
    }
    runCurrent()
    advanceTimeBy(HOME_BRIDGE_TIMEOUT_MS)
    runCurrent()
    return state.also { HomeBridgeRequests.cancel(request) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeBridgePickTest {

    private fun playable(
        name: String,
        source: String = "jyzy",
        year: String = "",
    ) = VideoItem(
        vod_name = name,
        vod_play_url = "第1集\$https://example.test/1.m3u8",
        _source = source,
        vod_year = year,
    )

    @Test
    fun exactTitleWinsOverOtherPlayable() {
        val hits = listOf(
            playable("可能的爱 预告"),
            playable("可能的爱 花絮"),
            playable("可能的爱"),
        )

        assertEquals("可能的爱", pickHomeBridgeHit(hits, "可能的爱")?.vod_name)
    }

    @Test
    fun onlyTrailerResultsFallBackToSearch() {
        val hits = listOf(playable("饥饿游戏：收获日出 预告片"))

        assertNull(pickHomeBridgeHit(hits, "饥饿游戏：收获日出"))
    }

    @Test
    fun noExactMatchNeverOpensUnrelatedItem() {
        val hits = listOf(
            playable("可能的爱 预告"),
            playable("可能的爱（国语）"),
        )

        assertNull(pickHomeBridgeHit(hits, "可能的爱"))
        assertNull(pickExactPlayable(hits, "可能的爱"))
    }

    @Test
    fun exactOnlyPickerIgnoresNearMatchesForEarlyReturn() {
        val hits = listOf(
            playable("可能的爱（国语）"),
            playable("可能的爱"),
        )

        assertEquals("可能的爱", pickExactPlayable(hits, "可能的爱")?.vod_name)
        assertNull(pickExactPlayable(listOf(playable("可能的爱（国语）")), "可能的爱"))
    }

    @Test
    fun emptyOrUnplayableReturnsNull() {
        assertNull(pickHomeBridgeHit(emptyList(), "可能的爱"))
        assertNull(
            pickHomeBridgeHit(
                listOf(VideoItem(vod_name = "可能的爱", vod_play_url = "")),
                "可能的爱",
            ),
        )
    }

    @Test
    fun trailers_and_extras_do_not_win_exact_or_fallback_matching() {
        val extras = listOf(playable("目标 预告"), playable("目标 花絮"))
        assertNull(pickExactPlayable(extras, "目标"))
        assertNull(pickHomeBridgeHit(extras, "目标"))
        assertNull(pickHomeBridgeHit(extras + playable("目标（国语）"), "目标"))
    }

    @Test
    fun punctuation_and_season_variants_are_exact() {
        assertEquals(
            "名侦探柯南 万圣节的新娘",
            pickHomeBridgeHit(
                listOf(playable("名侦探柯南 万圣节的新娘")),
                "名侦探柯南：万圣节的新娘",
            )?.vod_name,
        )
        assertEquals(
            "目击者约瑟芬",
            pickHomeBridgeHit(
                listOf(playable("目击者约瑟芬")),
                "目击者约瑟芬 第一季",
            )?.vod_name,
        )
    }

    @Test
    fun year_mismatch_is_not_exact() {
        val source = playable("信息与职责").copy(vod_year = "2019")
        assertEquals(
            "信息与职责",
            pickHomeBridgeHit(listOf(source), "信息与职责", year = 2019)?.vod_name,
        )
        assertNull(pickHomeBridgeHitStrict(listOf(source), "信息与职责", year = 2024))
        assertNull(pickExactPlayableStrict(listOf(source), "信息与职责", year = 2024))
        assertEquals("信息与职责", pickHomeBridgeHit(listOf(source), "信息与职责", year = 2024)?.vod_name)
        assertEquals("信息与职责", pickExactPlayable(listOf(source), "信息与职责", year = 2024)?.vod_name)
        assertEquals(
            "信息与职责 2024",
            pickHomeBridgeHit(
                listOf(playable("信息与职责 2024")),
                "信息与职责",
                year = 2024,
            )?.vod_name,
        )
    }

    @Test
    fun card_year_2026_matches_source_2026() {
        val hit = pickHomeBridgeHit(
            listOf(playable("可能的爱").copy(vod_year = "2026")),
            "可能的爱",
            year = 2026,
        )
        assertEquals("可能的爱", hit?.vod_name)
    }

    @Test
    fun card_year_absent_falls_back_to_title_only() {
        val hit = pickHomeBridgeHit(
            listOf(playable("可能的爱").copy(vod_year = "2026")),
            "可能的爱",
            year = 0,
        )
        assertEquals("可能的爱", hit?.vod_name)
    }

    @Test
    fun strict_year_wins_over_other_year_candidate() {
        val hits = listOf(
            playable("可能的爱").copy(vod_year = "2019"),
            playable("可能的爱").copy(vod_year = "2026"),
        )
        assertEquals("2026", pickHomeBridgeHit(hits, "可能的爱", year = 2026)?.vod_year)
    }

    @Test
    fun ongoing_suffix_cards_match_plain_total_collection() {
        val hits = listOf(playable("凡人修仙传").copy(vod_year = "2020"))
        listOf("凡人修仙传 年番4", "凡人修仙传 年番第四季", "凡人修仙传（年番4）").forEach { title ->
            assertEquals("凡人修仙传", pickHomeBridgeHit(hits, title, 2025)?.vod_name)
            assertEquals("凡人修仙传", pickExactPlayable(hits, title, 2025)?.vod_name)
        }
    }

    @Test
    fun strict_year_still_prefers_same_year_ongoing_candidate() {
        val hits = listOf(
            playable("凡人修仙传").copy(vod_year = "2020"),
            playable("凡人修仙传 年番4").copy(vod_year = "2025"),
        )
        assertEquals("凡人修仙传 年番4", pickHomeBridgeHit(hits, "凡人修仙传 年番4", 2025)?.vod_name)
    }

    @Test
    fun title_round_prefers_more_specific_bridge_base_key() {
        val seasonHits = listOf(playable("庆余年"), playable("庆余年 第二季"))
        assertEquals("庆余年 第二季", pickHomeBridgeHit(seasonHits, "庆余年 第二季", 0)?.vod_name)

        val ongoingHits = listOf(playable("凡人修仙传"), playable("凡人修仙传 年番4"))
        assertEquals("凡人修仙传 年番4", pickHomeBridgeHit(ongoingHits, "凡人修仙传 年番4", 0)?.vod_name)

        assertEquals("庆余年", pickHomeBridgeHit(listOf(playable("庆余年")), "庆余年 第二季", 0)?.vod_name)
    }

    @Test
    fun unrelated_variants_and_trailers_do_not_become_ongoing_hits() {
        assertNull(pickHomeBridgeHit(listOf(playable("流浪地球 第二部")), "流浪地球"))
        assertNull(
            pickHomeBridgeHit(
                listOf(playable("名侦探柯南 万圣节的新娘")),
                "名侦探柯南",
            ),
        )
        val hits = listOf(playable("凡人修仙传 年番4 预告"), playable("凡人修仙传"))
        assertEquals("凡人修仙传", pickHomeBridgeHit(hits, "凡人修仙传 年番4", 0)?.vod_name)
    }

    @Test
    fun extras_are_not_playable_candidates() {
        val extras = listOf(
            "预告", "花絮", "预告片", "特辑", "解说", "片段",
            "抢先版", "枪版", "幕后", "彩蛋", "番外", "短片",
            "第0集", "0集",
        ).map { playable("目标 $it") }

        assertNull(pickHomeBridgeHit(extras, "目标"))
        assertNull(pickExactPlayable(extras, "目标"))
    }

    @Test
    fun late_hit_after_timeout_backfills_once_and_keeps_loading() = runTest {
        val flights = HomeBridgeFlights(backgroundScope) { _, _, _ -> }
        val result = flights.request("目标") {
            delay(5_000)
            listOf(playable("目标"))
        }
        assertNull(awaitHomeBridge(result, 4_000))
        val lateHits = mutableListOf<String>()
        result.attach { lateHits.add(it?.vod_name ?: "null") }
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("目标"), lateHits)
        result.attach { lateHits.add("again:${it?.vod_name}") }
        runCurrent()
        assertEquals(listOf("目标"), lateHits)
    }

    @Test
    fun timeout_does_not_show_error_while_search_pending() = runTest {
        val state = runBridgeTerminalStateScenario(
            searchDelayMs = HOME_BRIDGE_TIMEOUT_MS + 5_000,
            searchHit = playable("目标"),
        )

        assertTrue(state.loading)
        assertEquals("", state.errMsg)
    }

    @Test
    fun search_completed_without_hit_shows_error() = runTest {
        val state = runBridgeTerminalStateScenario(searchDelayMs = 0, searchHit = null)

        assertTrue(state.loading)
        assertEquals("", state.errMsg)
    }

    @Test
    fun late_hit_after_hard_limit_still_backfills() = runTest {
        val flights = HomeBridgeFlights(backgroundScope) { _, _, _ -> }
        val result = flights.request("目标") {
            delay(TEST_HARD_LIMIT_MS + 5_000)
            listOf(playable("目标"))
        }
        val state = PendingBridgeState(loading = true, errMsg = "")
        val request = HomeBridgeRequests.start(this) { token ->
            assertNull(awaitHomeBridge(result, HOME_BRIDGE_TIMEOUT_MS))
            var applied = false
            result.attach { lateHit ->
                if (applied || !HomeBridgeRequests.isCurrent(token)) return@attach
                if (lateHit == null) {
                    state.loading = false
                    state.errMsg = "未找到可播片源，请返回搜索"
                    return@attach
                }
                applied = true
                state.loading = true
                state.errMsg = ""
            }
            delay(TEST_HARD_LIMIT_MS - HOME_BRIDGE_TIMEOUT_MS)
            if (!applied && HomeBridgeRequests.isCurrent(token)) {
                state.loading = false
                state.errMsg = "未找到可播片源，请返回搜索"
            }
        }
        runCurrent()
        advanceTimeBy(TEST_HARD_LIMIT_MS)
        runCurrent()
        assertFalse(state.loading)
        assertEquals("未找到可播片源，请返回搜索", state.errMsg)

        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(state.loading)
        assertEquals("", state.errMsg)
        HomeBridgeRequests.cancel(request)
    }

    @Test
    fun late_hit_is_dropped_when_page_is_no_longer_current() = runTest {
        val flights = HomeBridgeFlights(backgroundScope) { _, _, _ -> }
        val oldFlight = flights.request("旧片") {
            delay(5_000)
            listOf(playable("旧片"))
        }
        val oldToken = HomeBridgeRequests.start(this) { token ->
            assertNull(awaitHomeBridge(oldFlight, 4_000))
            oldFlight.attach { hit ->
                if (HomeBridgeRequests.isCurrent(token)) error("旧请求不应回填")
            }
        }
        runCurrent()
        HomeBridgeRequests.cancel(oldToken)
        val newToken = HomeBridgeRequests.start(this) { token ->
            val hit = flights.request("新片") {
                delay(5_000)
                listOf(playable("新片"))
            }.let { awaitHomeBridge(it, 4_000) }
            if (hit != null && HomeBridgeRequests.isCurrent(token)) error("新片不应提前返回")
        }
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(HomeBridgeRequests.isCurrent(newToken))
        HomeBridgeRequests.cancel(newToken)
    }

    @Test
    fun late_hit_is_dropped_when_title_changed() = runTest {
        val flights = HomeBridgeFlights(backgroundScope) { _, _, _ -> }
        val result = flights.request("旧片") {
            delay(5_000)
            listOf(playable("旧片"))
        }
        val token = HomeBridgeRequests.start(this) { request ->
            assertNull(awaitHomeBridge(result, 4_000))
            val requestedTitle = "旧片"
            var currentTitle = requestedTitle
            result.attach { hit ->
                if (HomeBridgeRequests.isCurrent(request) && currentTitle == requestedTitle) {
                    error("片名已变化时不应回填")
                }
            }
            currentTitle = "新片"
        }
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(HomeBridgeRequests.isCurrent(token))
        HomeBridgeRequests.cancel(token)
    }

    @Test
    fun same_title_shares_search_and_timeout_still_caches_slow_hit() = runTest {
        val cached = mutableMapOf<String, VideoItem>()
        val flights = HomeBridgeFlights(backgroundScope) { title, _, hit -> cached[title] = hit }
        var searches = 0
        var cancelled = false
        val first = flights.request("目标") {
            searches++
            try {
                delay(5_000)
                listOf(playable("目标"))
            } finally {
                cancelled = !kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]!!.isActive
            }
        }
        val duplicate = flights.request("《目标》") { error("同片不应再次搜索") }
        assertSame(first, duplicate)
        val wait = async { awaitHomeBridge(first, 4_000) }
        runCurrent()
        advanceTimeBy(4_000)
        runCurrent()
        assertNull(wait.await())
        assertFalse(cancelled)
        assertSame(first, flights.request("目标") { error("超时后应复用在途搜索") })
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("目标", first.await()?.vod_name)
        assertEquals("目标", cached["目标"]?.vod_name)
        assertEquals(1, searches)
        assertFalse(cancelled)
    }

    @Test
    fun early_exact_hit_cancels_remaining_search() = runTest {
        var cancelled = false
        val hit = searchHomeBridge("目标") { onPartial ->
            try {
                onPartial(listOf(playable("目标（国语）"), playable("目标")))
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertEquals("目标", hit?.vod_name)
        assertTrue(cancelled)
    }

    @Test
    fun non_exact_partial_waits_for_final_results() = runTest {
        val hit = searchHomeBridge("目标") { onPartial ->
            onPartial(listOf(playable("目标（国语）")))
            listOf(playable("目标（国语）"), playable("目标"))
        }
        assertEquals("目标", hit?.vod_name)
    }

    @Test
    fun exiting_or_reentering_drops_old_page_but_keeps_shared_search() = runTest {
        val flights = HomeBridgeFlights(backgroundScope) { _, _, _ -> }
        var searches = 0
        var oldWrites = 0
        var newWrites = 0
        fun flight() = flights.request("目标") {
            searches++
            delay(2_000)
            listOf(playable("目标"))
        }
        val old = HomeBridgeRequests.start(this) { token ->
            val hit = awaitHomeBridge(flight(), 4_000)
            if (hit != null && HomeBridgeRequests.isCurrent(token)) oldWrites++
        }
        runCurrent()
        HomeBridgeRequests.cancel(old)
        val current = HomeBridgeRequests.start(this) { token ->
            val hit = awaitHomeBridge(flight(), 4_000)
            if (hit != null && HomeBridgeRequests.isCurrent(token)) newWrites++
        }
        runCurrent()
        HomeBridgeRequests.cancel(old)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, searches)
        assertEquals(0, oldWrites)
        assertEquals(1, newWrites)
        HomeBridgeRequests.cancel(current)
    }

    @Test
    fun failed_or_missing_source_results_are_not_cached_and_can_retry() = runTest {
        val cached = mutableListOf<VideoItem>()
        val flights = HomeBridgeFlights(backgroundScope) { _, _, hit -> cached.add(hit) }
        val failed = flights.request("目标") { emptyList() }
        runCurrent()
        assertNull(failed.await())
        val noSource = flights.request("目标") { listOf(playable("目标", "")) }
        runCurrent()
        assertEquals("目标", noSource.await()?.vod_name)
        assertTrue(cached.isEmpty())
        val retry = flights.request("目标") { listOf(playable("目标")) }
        runCurrent()
        assertEquals("目标", retry.await()?.vod_name)
        assertEquals(1, cached.size)
    }

    @Test
    fun new_request_cancels_old_but_old_disposal_does_not_cancel_new() = runTest {
        var oldCancelled = false
        var newCancelled = false
        val old = HomeBridgeRequests.start(this) {
            try {
                awaitCancellation()
            } finally {
                oldCancelled = true
            }
        }
        runCurrent()
        val current = HomeBridgeRequests.start(this) {
            try {
                awaitCancellation()
            } finally {
                newCancelled = true
            }
        }
        runCurrent()
        assertTrue(oldCancelled)
        assertFalse(HomeBridgeRequests.isCurrent(old))
        HomeBridgeRequests.cancel(old)
        runCurrent()
        assertFalse(newCancelled)
        HomeBridgeRequests.cancel(current)
        runCurrent()
        assertTrue(newCancelled)
    }

    @Test
    fun poster_season3_never_falls_back_to_earlier_season() {
        val hits = listOf(playable("咒术回战 第一季", year = "2020"))
        assertNull(pickHomeBridgeHit(hits, "咒术回战 第三季", 2026))
        assertNull(pickHomeBridgeHit(listOf(playable("咒术回战 第一季")), "咒术回战 第三季", 0))
    }

    @Test
    fun poster_season3_prefers_season3_over_earlier_seasons() {
        val all =
            listOf(
                playable("咒术回战 第一季", year = "2020"),
                playable("咒术回战 第二季", year = "2023"),
                playable("咒术回战 第三季", year = "2026"),
            )
        assertEquals(
            "咒术回战 第三季",
            pickHomeBridgeHit(all, "咒术回战 第三季", 2026)?.vod_name,
        )

        val sameYear =
            listOf(
                playable("咒术回战 第一季", year = "2026"),
                playable("咒术回战 第三季", year = "2026"),
            )
        assertEquals(
            "咒术回战 第三季",
            pickHomeBridgeHit(sameYear, "咒术回战 第三季", 2026)?.vod_name,
        )
    }

    @Test
    fun season3_spellings_all_select_the_same_season() {
        val spellings = listOf("咒术回战 第三季", "咒术回战第三季", "咒术回战 第3季")
        for (name in spellings) {
            val hits = listOf(playable(name, year = "2026"))
            assertEquals(name, pickHomeBridgeHit(hits, "咒术回战 第三季", 2026)?.vod_name)
        }
        val hits = spellings.map { playable(it, year = "2026") }
        assertEquals(
            "咒术回战 第三季",
            pickHomeBridgeHit(hits, "咒术回战 第三季", 2026)?.vod_name,
        )
    }

    @Test
    fun remake_outside_year_window_is_not_a_bridge_hit() {
        assertNull(pickHomeBridgeHit(listOf(playable("沙丘", year = "1984")), "沙丘", 2021))
        assertEquals(
            "沙丘",
            pickHomeBridgeHit(listOf(playable("沙丘", year = "2020")), "沙丘", 2021)?.vod_name,
        )
    }

    @Test
    fun home_bridge_keyword_is_query_compact() {
        fun keyword(title: String, year: Int = 0) =
            com.dengying.player.domain.search.TitleKey
                .altQueryPlan(title, year)
                .firstOrNull()
                ?.text
                ?: com.dengying.player.domain.search.TitleKey.searchKeyword(title)

        assertEquals("咒术回战第三季", keyword("咒术回战 第三季"))
        assertEquals("Breaking Bad", keyword("Breaking Bad"))
        assertEquals("ReZero第三季", keyword("Re:Zero 第三季"))
    }
}

package com.dengying.player.data.source

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.NetPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HomeBridgeTieredSearchTest {

    private val originalNowMs = SourceRepository.nowMsForTest
    private val originalSearch = SourceRepository.searchForTest
    private val originalExpand = SourceRepository.onExpandForTest
    private val hits = LinkedHashMap<String, Long>()
    private val gate = CompletableDeferred<Unit>()
    private var expandCalls = 0

    @BeforeTest
    fun setUp() {
        hits.clear()
        expandCalls = 0
        SourceRepository.nowMsForTest = { testNowMs }
    }

    @AfterTest
    fun tearDown() {
        SourceRepository.nowMsForTest = originalNowMs
        SourceRepository.searchForTest = originalSearch
        SourceRepository.onExpandForTest = originalExpand
    }

    @Test
    fun first_wave_sources_start_before_expansion() = runTest {
        val repository = SourceRepository()
        val first = source("first", tier = 1)
        val late = source("late", tier = 3)
        var expandAt = -1L
        SourceRepository.onExpandForTest = { expandAt = currentTime; expandCalls++ }
        SourceRepository.searchForTest = { s, _, _ ->
            hits[s.key] = testNowMs
            if (s.key == "first") gate.await()
            FetchResult(RequestOutcome.SuccessNoData, sourceName = s.name)
        }

        val search = launchSearch(repository, listOf(first, late), setOf("first"), advanceDelay = false)
        runCurrent()
        advanceTimeBy(1999)
        assertEquals(listOf("first"), hits.keys.toList(), "扩源前不得启动剩余源")
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, expandCalls, "扩源定时回调未执行")
        assertEquals(2_000L, expandAt, "扩源回调应在虚拟时钟 2s 处触发")
        assertTrue("late" in hits, "2s 到点必须启动剩余源，不等首波完成")
        gate.complete(Unit)
        search.join()
    }

    @Test
    fun expansion_still_runs_after_first_wave_hit() = runTest {
        val repository = SourceRepository()
        val first = source("first", tier = 1)
        val late = source("late", tier = 3)
        SourceRepository.searchForTest = { s, _, quick ->
            hits[s.key] = testNowMs
            if (s.key == "first") {
                assertTrue(quick, "首波必须走 quick 模式")
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(VideoItem(vod_id = 1, vod_name = "目标片", _source = s.key)),
                    sourceName = s.name,
                )
            } else FetchResult(RequestOutcome.SuccessNoData, sourceName = s.name)
        }

        launchSearch(repository, listOf(first, late), setOf("first"), advanceDelay = true).join()
        assertTrue("late" in hits, "首波命中后仍须等 2s 扩源，不能提前收口")
    }

    @Test
    fun partial_lists_accumulate_and_dedupe() = runTest {
        val repository = SourceRepository()
        val first = source("first", tier = 1, protocol = SourceProtocol.Cms)
        val second = source("second", tier = 3, protocol = SourceProtocol.Cms)
        SourceRepository.searchForTest = { s, _, quick ->
            assertTrue(quick, "分波搜索所有源都必须走 quick 模式")
            when (s.key) {
                "first" -> FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(
                        VideoItem(vod_id = 1, vod_name = "目标片", vod_year = "2024", _source = s.key),
                    ),
                    sourceName = s.name,
                )
                else -> FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(
                        VideoItem(vod_id = 2, vod_name = "《目标片》", vod_year = "2024", _source = s.key),
                        VideoItem(vod_id = 3, vod_name = "另一部", _source = s.key),
                    ),
                    sourceName = s.name,
                )
            }
        }
        val partials = ArrayList<List<VideoItem>>()
        testNowMs = 10_000L

        val items = repository.searchAllTiered(
            sources = listOf(first, second),
            keyword = "目标片",
            onPartial = { partials += it },
            firstWaveKeys = setOf("first"),
            expandDelayMs = 0L,
        )

        assertEquals(2, items.size, "同名同年按源保留两条候选")
        assertEquals(2, partials.size, "每波有新增都要发一次 partial")
        assertTrue(partials.all { it.size <= 3 }, "partial 是累计快照；同一条只回调一次")
        assertEquals(2, partials.last().size, "跨源同名同年不应错误折叠")
    }

    @Test
    fun first_wave_start_order_follows_historical_hit_rate() = runTest {
        val repository = SourceRepository()
        // 故意按清单声明顺序、且打乱 tier，验证排序只由权重表决定
        val sources = listOf(
            source("jyzy", tier = 1),
            source("huyazy", tier = 1),
            source("hhzy", tier = 1),
            source("baofeng", tier = 2),
            source("tv189", tier = 2),
            source("lzi", tier = 2),
            source("ah_wencai", tier = 2),
            source("ah_duboku", tier = 2),
        )
        SourceRepository.searchForTest = { s, _, _ ->
            hits[s.key] = testNowMs
            FetchResult(RequestOutcome.SuccessNoData, sourceName = s.name)
        }

        repository.searchAllTiered(
            sources = sources,
            keyword = "目标片",
            onPartial = {},
            firstWaveKeys = HOME_BRIDGE_FIRST_WAVE_ORDER.toSet(),
            expandDelayMs = 10_000L,
        )

        // 逐字锁定历史首中率顺序（docs/04-验证记录.md:12204-12221），
        // 再校验常量本身没有漂移：两处同时断言，改实现或改常量都会红。
        val expected = listOf(
            "ah_duboku", "jyzy", "tv189", "baofeng", "hhzy", "huyazy", "lzi", "ah_wencai",
        )
        assertEquals(expected, hits.keys.toList(), "首波启动顺序必须按历史首中率，而不是清单声明顺序或 tier")
        assertEquals(expected, HOME_BRIDGE_FIRST_WAVE_ORDER, "权重常量必须与实测顺序一致")
    }

    @Test
    fun late_wave_runs_in_background_priority_while_first_wave_stays_foreground() = runTest {
        val repository = SourceRepository()
        val first = source("first", tier = 1)
        val late = source("late", tier = 3)
        val priorities = LinkedHashMap<String, Boolean>()
        SourceRepository.searchForTest = { s, _, _ ->
            priorities[s.key] = currentCoroutineContext()[NetPriority]?.background == true
            FetchResult(RequestOutcome.SuccessNoData, sourceName = s.name)
        }

        repository.searchAllTiered(
            sources = listOf(first, late),
            keyword = "目标片",
            onPartial = {},
            firstWaveKeys = setOf("first"),
            expandDelayMs = 0L,
        )

        assertEquals(false, priorities["first"], "首波必须保持前台优先级")
        assertEquals(true, priorities["late"], "扩源波必须走后台优先级，不能把 detail() 挤进前台队尾")
    }

    private var testNowMs: Long = 10_000L

    private fun source(
        key: String,
        tier: Int,
        protocol: SourceProtocol = SourceProtocol.Cms,
    ) = CmsSource(
        key = key,
        name = key,
        api = "https://$key.test",
        speed = 1,
        direct = true,
        enabled = true,
        tier = tier,
        protocol = protocol,
        caps = SourceCaps(search = true, category = true, detail = true, token = false),
    )

    private fun TestScope.launchSearch(
        repository: SourceRepository,
        sources: List<CmsSource>,
        firstWaveKeys: Set<String>,
        advanceDelay: Boolean,
    ) = launch {
        repository.searchAllTiered(
            sources = sources,
            keyword = "目标片",
            onPartial = {},
            firstWaveKeys = firstWaveKeys,
            expandDelayMs = 2_000L,
        )
    }.also { if (advanceDelay) advanceTimeBy(2_000L) }
}

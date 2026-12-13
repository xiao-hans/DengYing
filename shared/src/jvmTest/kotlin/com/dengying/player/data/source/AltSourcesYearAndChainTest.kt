package com.dengying.player.data.source

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.HttpClient
import com.dengying.player.domain.search.TitleKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AltSourcesYearAndChainTest {
    private val originalSearch = SourceRepository.searchForTest
    private val originalDetail = SourceRepository.fetchDetailForTest
    private val originalNow = SourceRepository.nowMsForTest
    private val originalBudget = SourceRepository.altBudgetMsForTest
    private val originalSingleTimeout = SourceRepository.altSingleSourceTimeoutMsForTest
    private val originalDeadline = SourceRepository.altHardDeadlineMsForTest
    private val originalText = HttpClient.textForTest

    @BeforeTest
    fun setUp() {
        SourceRepository.searchForTest = null
        SourceRepository.fetchDetailForTest = null
        SourceRepository.nowMsForTest = { System.currentTimeMillis() }
        SourceRepository.altBudgetMsForTest = null
        SourceRepository.altSingleSourceTimeoutMsForTest = null
        SourceRepository.altHardDeadlineMsForTest = null
        HttpClient.textForTest = null
    }

    @AfterTest
    fun tearDown() {
        SourceRepository.searchForTest = originalSearch
        SourceRepository.fetchDetailForTest = originalDetail
        SourceRepository.nowMsForTest = originalNow
        SourceRepository.altBudgetMsForTest = originalBudget
        SourceRepository.altSingleSourceTimeoutMsForTest = originalSingleTimeout
        SourceRepository.altHardDeadlineMsForTest = originalDeadline
        HttpClient.textForTest = originalText
    }

    @Test
    fun variantChainContinuesAfterPartialHits() = runBlocking {
        val repository = SourceRepository()
        val s = source("chain")
        val calls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 200L
        SourceRepository.searchForTest = { src, keyword, _ ->
            val n = calls.incrementAndGet()
            val name = if (n == 1) "咒术回战" else "咒术回战 第三季"
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, name, 2026)),
                sourceName = src.name,
            )
        }

        repository.findAltSources(listOf(s), "cur", "咒术回战 第三季", 2026)
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 3_000, 2026) }
        assertEquals(2, calls.get(), "隐式季命中后应继续下一条查询变体")
        assertEquals("咒术回战 第三季", final?.single()?.vodName)
    }

    @Test
    fun fastSourceFallsBackWhileSlowSourceRuns() = runBlocking {
        val repository = SourceRepository()
        val fast = source("fast", speed = 1)
        val slow = source("slow", speed = 9)
        val fastCalls = AtomicInteger()
        val slowCalls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 400L
        SourceRepository.searchForTest = { src, keyword, _ ->
            if (src.key == "fast") {
                if (fastCalls.incrementAndGet() == 1) {
                    FetchResult(RequestOutcome.SuccessNoData, sourceName = src.name)
                } else {
                    FetchResult(
                        RequestOutcome.SuccessWithData,
                        items = listOf(item(src, keyword, 2026)),
                        sourceName = src.name,
                    )
                }
            } else {
                slowCalls.incrementAndGet()
                delay(120)
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(item(src, "咒术回战 第三季", 2026)),
                    sourceName = src.name,
                )
            }
        }

        repository.findAltSources(listOf(fast, slow), "cur", "咒术回战 第三季", 2026)
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 3_000, 2026) }
        assertEquals(2, fastCalls.get(), "空结果必须继续下一条查询")
        assertEquals(1, slowCalls.get())
        assertEquals(setOf("fast", "slow"), final?.map { it.sourceKey }?.toSet())
    }

    @Test
    fun timedOutSourceStopsChain() = runBlocking {
        val repository = SourceRepository()
        val s = source("slow")
        val calls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 40L
        SourceRepository.altSingleSourceTimeoutMsForTest = 80L
        SourceRepository.altHardDeadlineMsForTest = 600L
        SourceRepository.searchForTest = { src, _, _ ->
            calls.incrementAndGet()
            delay(5_000)
            FetchResult(RequestOutcome.SuccessNoData, sourceName = src.name)
        }
        val started = System.currentTimeMillis()
        repository.findAltSources(listOf(s), "cur", "咒术回战 第三季", 2026)
        val final = withTimeout(2_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 2_000, 2026) }
        assertTrue(System.currentTimeMillis() - started < 2_000)
        assertEquals(1, calls.get(), "超时源不得继续消耗查询变体")
        assertTrue(final.isNullOrEmpty())
    }

    @Test
    fun networkFailureStopsChainAndEmptyResponseContinues() = runBlocking {
        val repository = SourceRepository()
        val broken = source("broken")
        val empty = source("empty")
        val brokenCalls = AtomicInteger()
        val emptyCalls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 200L
        SourceRepository.searchForTest = { src, keyword, _ ->
            if (src.key == "broken") {
                brokenCalls.incrementAndGet()
                FetchResult(RequestOutcome.RequestFailed, sourceName = src.name, err = "http500")
            } else {
                if (emptyCalls.incrementAndGet() == 1) {
                    FetchResult(RequestOutcome.SuccessNoData, sourceName = src.name)
                } else {
                    FetchResult(
                        RequestOutcome.SuccessWithData,
                        items = listOf(item(src, keyword, 2026)),
                        sourceName = src.name,
                    )
                }
            }
        }
        repository.findAltSources(listOf(broken, empty), "cur", "咒术回战 第三季", 2026)
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 3_000, 2026) }
        assertEquals(1, brokenCalls.get(), "HTTP 失败即判死，不继续链式回退")
        assertEquals(2, emptyCalls.get(), "合法空结果应继续下一条查询")
        assertEquals(listOf("empty"), final?.map { it.sourceKey })
    }

    @Test
    fun cacheSharedAcrossSpellingsAndYears() = runBlocking {
        val repository = SourceRepository()
        val s = source("cache")
        val calls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 60L
        SourceRepository.searchForTest = { src, _, _ ->
            calls.incrementAndGet()
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, "咒术回战 第三季", 2026)),
                sourceName = src.name,
            )
        }
        repository.findAltSources(listOf(s), "cur", "咒术回战 第三季", 2026)
        withTimeout(2_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 2_000, 2026) }
        val before = calls.get()

        val reused = repository.findAltSources(listOf(s), "cur", "咒术回战 第三季")
        withTimeout(2_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 2_000) }
        assertEquals(before, calls.get(), "同一身份的无年份查询应复用唯一已知年份缓存")
        assertEquals(listOf("cache"), reused.map { it.sourceKey })
    }

    @Test
    fun cacheNotSharedAcrossRemakeYears() = runBlocking {
        val repository = SourceRepository()
        val s = source("remake")
        val calls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 60L
        SourceRepository.searchForTest = { src, _, _ ->
            calls.incrementAndGet()
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, "西游记", if (calls.get() == 1) 1986 else 2011)),
                sourceName = src.name,
            )
        }
        repository.findAltSources(listOf(s), "cur", "西游记", 1986)
        withTimeout(2_000) { repository.awaitCompleteAltSources("西游记", 2_000, 1986) }
        repository.findAltSources(listOf(s), "cur", "西游记", 2011)
        withTimeout(2_000) { repository.awaitCompleteAltSources("西游记", 2_000, 2011) }
        assertEquals(2, calls.get(), "不同重拍年份不得共用缓存")
    }

    @Test
    fun year0ReusesOnlySingleKnownYearBucket() = runBlocking {
        val repository = SourceRepository()
        val s = source("bucket")
        val calls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 60L
        SourceRepository.searchForTest = { src, _, _ ->
            calls.incrementAndGet()
            val year = if (calls.get() == 1) 1986 else 2011
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, "西游记", year)),
                sourceName = src.name,
            )
        }
        repository.findAltSources(listOf(s), "cur", "西游记", 1986)
        withTimeout(2_000) { repository.awaitCompleteAltSources("西游记", 2_000, 1986) }
        repository.findAltSources(listOf(s), "cur", "西游记")
        withTimeout(2_000) { repository.awaitCompleteAltSources("西游记", 2_000) }
        assertEquals(1, calls.get(), "唯一的已知年份桶可复用于无年份查询")

        repository.findAltSources(listOf(s), "cur", "西游记", 2011)
        withTimeout(2_000) { repository.awaitCompleteAltSources("西游记", 2_000, 2011) }
        assertEquals(2, calls.get())

        repository.findAltSources(listOf(s), "cur", "西游记")
        withTimeout(2_000) { repository.awaitCompleteAltSources("西游记", 2_000) }
        assertEquals(3, calls.get(), "多版本并存时无年份查询必须重新搜索")
    }

    @Test
    fun flightNotJoinedAcrossRemakeYears() = runBlocking {
        val repository = SourceRepository()
        val s = source("flight")
        val calls = AtomicInteger()
        SourceRepository.altBudgetMsForTest = 500L
        SourceRepository.searchForTest = { src, _, _ ->
            val n = calls.incrementAndGet()
            delay(120)
            val year = if (n == 1) 1986 else 2011
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, "西游记", year)),
                sourceName = src.name,
            )
        }
        val first = launch {
            repository.findAltSources(listOf(s), "cur", "西游记", 1986)
        }
        delay(40)
        repository.findAltSources(listOf(s), "cur", "西游记", 2011)
        withTimeout(4_000) { repository.awaitCompleteAltSources("西游记", 3_000, 2011) }
        first.join()
        assertEquals(2, calls.get(), "不同重拍年份不得加入同一航班")
    }

    @Test
    fun seedReusedForSameSeasonButNotOtherSeasonsOrYears() = runBlocking {
        val repository = SourceRepository()
        val s = source("seed")
        val calls = AtomicInteger()
        SourceRepository.searchForTest = { src, keyword, _ ->
            calls.incrementAndGet()
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, keyword, 2026)),
                sourceName = src.name,
            )
        }
        repository.searchAllTiered(
            listOf(s),
            "咒术回战 第三季",
            onPartial = {},
            firstWaveKeys = setOf("seed"),
            expandDelayMs = 0L,
        )
        val before = calls.get()
        SourceRepository.altBudgetMsForTest = 40L
        repository.findAltSources(listOf(s), "cur", "咒术回战 第三季", 2026)
        withTimeout(2_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 2_000, 2026) }
        assertEquals(before, calls.get(), "同季同拼写应直接复用桥接种子")

        repository.findAltSources(listOf(s), "cur", "咒术回战 第四季", 2026)
        withTimeout(2_000) { repository.awaitCompleteAltSources("咒术回战 第四季", 2_000, 2026) }
        assertTrue(calls.get() > before, "不同季不得复用种子")

        val afterSeason = calls.get()
        repository.findAltSources(listOf(s), "cur", "咒术回战 第三季", 2020)
        withTimeout(2_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 2_000, 2020) }
        assertTrue(calls.get() > afterSeason, "年份不兼容不得复用种子")
    }

    @Test
    fun publishReplacesRank2WithExactAndJoinerReceivesUpgrade() = runBlocking {
        val repository = SourceRepository()
        val s = source("upgrade")
        val calls = AtomicInteger()
        val joinerBatches = ArrayList<List<String>>()
        SourceRepository.altBudgetMsForTest = 500L
        SourceRepository.searchForTest = { src, _, _ ->
            val n = calls.incrementAndGet()
            delay(80)
            val name = if (n == 1) "咒术回战" else "咒术回战 第三季"
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, name, 2026)),
                sourceName = src.name,
            )
        }
        val owner = launch {
            repository.findAltSources(listOf(s), "cur", "咒术回战 第三季", 2026)
        }
        delay(30)
        repository.findAltSources(
            listOf(s),
            "other",
            "咒术回战 第三季",
            2026,
            onBatch = { list -> synchronized(joinerBatches) { joinerBatches += list.map { it.vodName } } },
        )
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 3_000, 2026) }
        owner.join()
        assertEquals("咒术回战 第三季", final?.single()?.vodName)
        assertTrue(
            synchronized(joinerBatches) { joinerBatches.any { it.contains("咒术回战 第三季") } },
            "后加入的 watcher 应收到升级后的批次",
        )
    }

    @Test
    fun sourceSwitchJoinsExistingFlight() = runBlocking {
        val repository = SourceRepository()
        val cur = source("cur", speed = 1)
        val alt = source("alt", speed = 2)
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val joinerBatches = ArrayList<List<String>>()
        SourceRepository.altBudgetMsForTest = 400L
        SourceRepository.searchForTest = { src, keyword, _ ->
            calls.getOrPut(src.key) { AtomicInteger() }.incrementAndGet()
            delay(80)
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, keyword, 2026)),
                sourceName = src.name,
            )
        }
        val owner = launch {
            repository.findAltSources(listOf(cur, alt), "cur", "咒术回战 第三季", 2026)
        }
        delay(30)
        repository.findAltSources(
            listOf(cur, alt),
            "alt",
            "咒术回战 第三季",
            2026,
            onBatch = { list -> synchronized(joinerBatches) { joinerBatches += list.map { it.sourceKey } } },
        )
        withTimeout(3_000) { repository.awaitCompleteAltSources("咒术回战 第三季", 3_000, 2026) }
        owner.join()
        assertEquals(1, calls["cur"]?.get(), "换源重入不得重复搜索")
        assertEquals(1, calls["alt"]?.get())
        assertTrue(synchronized(joinerBatches) { joinerBatches.any { it.contains("cur") } })
    }

    @Test
    fun releaseAltSearchByIdentityKeepsMatchingFlight() = runBlocking {
        val repository = SourceRepository()
        val kept = source("kept")
        val dropped = source("dropped")
        val keptFinal = CompletableDeferred<List<String>>()
        val droppedFinal = CompletableDeferred<List<String>>()
        SourceRepository.altBudgetMsForTest = 300L
        SourceRepository.searchForTest = { src, keyword, _ ->
            if (src.key == "dropped") delay(2_000)
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, keyword, 2026)),
                sourceName = src.name,
            )
        }
        val keptIdentity = TitleKey.altIdentity("咒术回战 第三季", 2026)
        val jobs = listOf(
            launch {
                repository.findAltSources(
                    listOf(kept),
                    "cur",
                    "咒术回战 第三季",
                    2026,
                    onFinal = { list -> keptFinal.complete(list.map { it.sourceKey }) },
                )
            },
            launch {
                repository.findAltSources(
                    listOf(dropped),
                    "cur",
                    "葬送的芙莉莲 第二季",
                    2026,
                    onFinal = { list -> droppedFinal.complete(list.map { it.sourceKey }) },
                )
            },
        )
        delay(30)
        repository.releaseAltSearch(setOf(assertNotNull(keptIdentity)))
        assertEquals(emptyList(), withTimeout(2_000) { droppedFinal.await() })
        assertEquals(listOf("kept"), withTimeout(2_000) { keptFinal.await() })
        jobs.forEach { it.join() }
    }

    @Test
    fun emptyIdentityNeverStartsFlight() = runBlocking {
        val repository = SourceRepository()
        val calls = AtomicInteger()
        SourceRepository.searchForTest = { src, keyword, _ ->
            calls.incrementAndGet()
            FetchResult(RequestOutcome.SuccessNoData, sourceName = src.name)
        }
        val final = repository.findAltSources(listOf(source("blank")), "cur", "!!!")
        assertEquals(emptyList(), final)
        assertEquals(0, calls.get())
    }

    @Test
    fun yearPruneOnJoinFiltersIncompatibleCandidates() = runBlocking {
        val repository = SourceRepository()
        val old = source("old", speed = 1)
        val remake = source("remake", speed = 2)
        val joinerBatches = ArrayList<List<Int>>()
        SourceRepository.altBudgetMsForTest = 400L
        SourceRepository.searchForTest = { src, _, _ ->
            val name = "西游记"
            val year = if (src.key == "old") 1986 else 2011
            if (src.key == "remake") delay(120)
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(src, name, year)),
                sourceName = src.name,
            )
        }
        val owner = launch {
            repository.findAltSources(listOf(old, remake), "cur", "西游记")
        }
        delay(40)
        repository.findAltSources(
            listOf(old, remake),
            "cur",
            "西游记",
            1986,
            onBatch = { list -> synchronized(joinerBatches) { joinerBatches += list.map { it.year } } },
        )
        withTimeout(3_000) { repository.awaitCompleteAltSources("西游记", 3_000, 1986) }
        owner.join()
        val delivered = synchronized(joinerBatches) { joinerBatches.flatten() }
        assertTrue(delivered.isNotEmpty(), "已知年份等待者应收到兼容批次")
        assertTrue(delivered.all { TitleKey.yearCompatible(1986, it) }, "投递前必须按查询年份裁剪")
    }

    @Test
    fun seedBucketsRespectPerSourceAndGlobalCaps() = runBlocking {
        val repository = SourceRepository()
        val field = SourceRepository::class.java.getDeclaredField("altSeed").apply { isAccessible = true }
        SourceRepository.searchForTest = { src, keyword, _ ->
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = (0 until 40).map { item(src, "$keyword-$it", 2026) },
                sourceName = src.name,
            )
        }
        repeat(17) { i ->
            repository.searchAllTiered(
                listOf(source("bucket$i")),
                "种子$i",
                onPartial = {},
                firstWaveKeys = setOf("bucket$i"),
                expandDelayMs = 0L,
            )
        }
        @Suppress("UNCHECKED_CAST")
        val seeds = field.get(repository) as Map<String, List<Any>>
        assertTrue(seeds.values.all { it.size <= 32 }, "单源种子桶不得超过 32")
        assertTrue(seeds.values.sumOf { it.size } <= 512, "全局种子不得超过 512")
    }

    private fun item(s: CmsSource, title: String, year: Int = 0): VideoItem =
        VideoItem(
            vod_id = (s.key + title).hashCode().toLong(),
            vod_name = title,
            vod_year = if (year > 0) year.toString() else null,
            _source = s.key,
        )

    private fun source(
        key: String,
        speed: Int = 1,
        api: String = "https://$key.test",
    ) = CmsSource(
        key = key,
        name = key,
        api = api,
        speed = speed,
        direct = true,
        enabled = true,
        tier = 1,
        protocol = SourceProtocol.Cms,
        caps = SourceCaps(search = true, category = true, detail = true, token = false),
    )
}

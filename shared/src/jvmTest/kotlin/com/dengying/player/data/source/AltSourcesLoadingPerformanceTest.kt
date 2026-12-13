package com.dengying.player.data.source

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.HttpClient
import com.dengying.player.data.source.adapters.CmsAdapter
import com.dengying.player.data.source.adapters.GuapiAdapter
import com.dengying.player.data.source.adapters.JuzhiAdapter
import com.dengying.player.domain.page.ConcurrencyGate
import com.dengying.player.domain.source.SourceHealthRules
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.security.KeyPairGenerator
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AltSourcesLoadingPerformanceTest {
    private val originalSearch = SourceRepository.searchForTest
    private val originalDetail = SourceRepository.fetchDetailForTest
    private val originalNow = SourceRepository.nowMsForTest
    private val originalBudget = SourceRepository.altBudgetMsForTest
    private val originalSingleTimeout = SourceRepository.altSingleSourceTimeoutMsForTest
    private val originalDeadline = SourceRepository.altHardDeadlineMsForTest
    private val originalText = HttpClient.textForTest
    private val originalPost = HttpClient.postForTest
    private val originalPostBinary = HttpClient.postBinaryForTest

    @BeforeTest
    fun setUp() {
        SourceRepository.searchForTest = null
        SourceRepository.fetchDetailForTest = null
        SourceRepository.nowMsForTest = { System.currentTimeMillis() }
        SourceRepository.altBudgetMsForTest = null
        SourceRepository.altSingleSourceTimeoutMsForTest = null
        SourceRepository.altHardDeadlineMsForTest = null
        HttpClient.textForTest = null
        HttpClient.postForTest = null
        HttpClient.postBinaryForTest = null
        GuapiAdapter.resetForTest()
        JuzhiAdapter.resetForTest()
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
        HttpClient.postForTest = originalPost
        HttpClient.postBinaryForTest = originalPostBinary
        GuapiAdapter.resetForTest()
        JuzhiAdapter.resetForTest()
    }

    @Test
    fun playGapAndMultiHopSourcesSortAfterDirectCms() = runBlocking {
        val repository = SourceRepository()
        val current = source("cur", speed = 1)
        val direct = source("direct", speed = 9)
        val multi = source("multi", speed = 0, mirrors = listOf("https://multi-mirror.test"))
        val gap = source("gap", speed = 0, playGap = "播放链未闭环")
        installSearch("排序影片") { s ->
            item(s, "排序影片")
        }
        SourceRepository.altBudgetMsForTest = 20L

        repository.findAltSources(
            listOf(current, gap, multi, direct),
            "cur",
            "排序影片",
        )
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("排序影片") }
        val keys = (final ?: emptyList()).map { it.sourceKey }
        assertEquals(listOf("cur", "direct", "multi", "gap"), keys)
    }

    @Test
    fun failedSourceIsDemotedByHealthOnNextSearch() = runBlocking {
        val repository = SourceRepository()
        val current = source("cur", speed = 1)
        val healthy = source("healthy", speed = 2)
        val bad = source("bad", speed = 2)
        SourceRepository.altBudgetMsForTest = 20L

        SourceRepository.searchForTest = { s, keyword, _ ->
            if (s.key == "bad") {
                FetchResult(RequestOutcome.RequestFailed, sourceName = s.name, err = "boom")
            } else {
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(item(s, keyword)),
                    sourceName = s.name,
                )
            }
        }
        repository.findAltSources(listOf(current, healthy, bad), "cur", "降权第一次")
        withTimeout(3_000) { repository.awaitCompleteAltSources("降权第一次") }

        SourceRepository.searchForTest = { s, keyword, _ ->
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(s, keyword)),
                sourceName = s.name,
            )
        }
        repository.findAltSources(listOf(current, bad, healthy), "cur", "降权第二次")
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("降权第二次") }
        val keys = (final ?: emptyList()).map { it.sourceKey }
        assertEquals("bad", keys.last(), "连续失败源必须被 noteOutcome 降权到末尾")
    }

    @Test
    fun singleSourceTimeoutIsBoundedAndOnFinalFiresExactlyOnce() = runBlocking {
        val repository = SourceRepository()
        val current = source("cur")
        val slow = source("slow")
        SourceRepository.altBudgetMsForTest = 20L
        SourceRepository.altHardDeadlineMsForTest = 150L
        SourceRepository.searchForTest = { s, keyword, _ ->
            if (s.key == "slow") {
                delay(5_000)
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(item(s, keyword)),
                    sourceName = s.name,
                )
            } else {
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(item(s, keyword)),
                    sourceName = s.name,
                )
            }
        }
        val finals = AtomicInteger()
        repository.findAltSources(
            listOf(current, slow),
            "cur",
            "超时影片",
            onFinal = { finals.incrementAndGet() },
        )
        val started = System.currentTimeMillis()
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("超时影片") }
        val elapsed = System.currentTimeMillis() - started
        assertTrue(elapsed < 2_000, "单源卡死必须受硬截止收口，实测 ${elapsed}ms")
        assertTrue(final?.none { it.sourceKey == "slow" } != false)
        assertEquals(1, finals.get(), "onFinal 只能收口一次")
    }

    @Test
    fun budgetSnapshotKeepsFlightAliveAndJoinerReceivesBatch() = runBlocking {
        val repository = SourceRepository()
        val current = source("cur")
        val alt = source("alt", speed = 2)
        SourceRepository.altBudgetMsForTest = 120L
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        SourceRepository.searchForTest = { s, keyword, _ ->
            calls.getOrPut(s.key) { AtomicInteger() }.incrementAndGet()
            if (s.key == "alt") delay(450)
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(s, keyword)),
                sourceName = s.name,
            )
        }
        val joinedBatches = mutableListOf<List<SourceRepository.AltCandidate>>()
        repository.findAltSources(listOf(current, alt), "cur", "预算复用")
        delay(180)
        repository.findAltSources(
            listOf(current, alt),
            "cur",
            "预算复用",
            onBatch = { joinedBatches += it },
        )
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("预算复用") }
        assertTrue(final?.any { it.sourceKey == "alt" } == true)
        assertEquals(1, calls["cur"]?.get(), "6s 快照到期后不得重复搜索当前源")
        assertEquals(1, calls["alt"]?.get(), "6s 快照到期后不得重复搜索在途源")
        assertTrue(
            joinedBatches.any { batch -> batch.any { it.sourceKey == "alt" } },
            "预算到期后加入的等待者必须收到后续 onBatch",
        )
    }

    @Test
    fun bridgeSeedIsReusedWithoutSearchingAgain() = runBlocking {
        val repository = SourceRepository()
        val first = source("s1")
        val second = source("s2", speed = 2)
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        SourceRepository.searchForTest = { s, keyword, _ ->
            calls.getOrPut(s.key) { AtomicInteger() }.incrementAndGet()
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(item(s, keyword)),
                sourceName = s.name,
            )
        }
        repository.searchAllTiered(
            listOf(first, second),
            "桥接种子",
            onPartial = {},
            firstWaveKeys = setOf("s1"),
            expandDelayMs = 0L,
        )
        val before = calls.mapValues { it.value.get() }
        SourceRepository.altBudgetMsForTest = 20L
        repository.findAltSources(listOf(first, second), "s1", "桥接种子")
        val final = withTimeout(3_000) { repository.awaitCompleteAltSources("桥接种子") }
        assertTrue(final?.any { it.sourceKey == "s2" } == true, "桥接命中源应作为种子直接复用")
        assertEquals(before, calls.mapValues { it.value.get() }, "种子源不得二次搜索")
    }

    @Test
    fun cmsQuickNon200DoesNotRetryVideolist() = runBlocking {
        val urls = mutableListOf<String>()
        HttpClient.textForTest = { url, _, _, _ ->
            urls += url
            HttpClient.HttpResult(500, "", 5)
        }
        val result = CmsAdapter.searchQuick(source("cms"), "测试")
        assertEquals(RequestOutcome.RequestFailed, result.outcome)
        assertEquals(1, urls.size, "详情端点非 200 时不得补发 videolist")
    }

    @Test
    fun guapi403DoesNotWalkMirrorsAndCachesLoginFailureFor60s() = runBlocking {
        val urls = mutableListOf<String>()
        HttpClient.postForTest = { url, _, _, _, _ ->
            urls += url
            HttpClient.HttpResult(403, "", 3)
        }
        var now = 1_000L
        GuapiAdapter.nowMsForTest = { now }
        val guapi =
            source("guapi", api = "https://guapi.test").copy(
                mirrors = listOf("https://mirror1.test", "https://mirror2.test"),
            )
        GuapiAdapter.login(guapi)
        assertEquals(
            2,
            urls.size,
            "signIn/signUp 各一次即止，403 不得轮询全部镜像（实际 ${urls.size} 次）",
        )
        val afterFirst = urls.size
        GuapiAdapter.login(guapi)
        assertEquals(afterFirst, urls.size, "60 秒内必须命中登录负缓存，不再发请求")

        now += 61_000L
        GuapiAdapter.login(guapi)
        assertEquals(afterFirst + 2, urls.size, "负缓存过期后允许重试")
    }

    @Test
    fun juzhiStatusZeroDoesNotForceSecondKeyRefresh() = runBlocking {
        val juzhi = source("juzhi", protocol = SourceProtocol.Juzhi)
        val keyPair =
            KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val cachedKey = JuzhiAdapter::class.java.getDeclaredField("cachedSecondKey")
        val cachedAt = JuzhiAdapter::class.java.getDeclaredField("cachedSecondAt")
        val cachedUuid = JuzhiAdapter::class.java.getDeclaredField("cachedUuid")
        listOf(cachedKey, cachedAt, cachedUuid).forEach { it.isAccessible = true }
        cachedKey.set(JuzhiAdapter, publicKey)
        cachedAt.set(JuzhiAdapter, System.currentTimeMillis())
        cachedUuid.set(JuzhiAdapter, "uuid")
        var calls = 0
        HttpClient.postBinaryForTest = { _, _, _, _, _ ->
            calls++
            HttpClient.HttpBinaryResult(0, ByteArray(0), 0)
        }
        val result = JuzhiAdapter.search(juzhi, "测试")
        assertEquals(RequestOutcome.RequestFailed, result.outcome)
        assertEquals(1, calls, "闸门丢弃(status=0,elapsed=0)不得强刷二级 key 重发")
    }

    @Test
    fun queuedSourcesDoNotConsumeSingleSourceTimeout() = runBlocking {
        val repository = SourceRepository()
        val alts = (0 until 12).map { source("q$it") }
        SourceRepository.altBudgetMsForTest = 400L
        SourceRepository.altSingleSourceTimeoutMsForTest = 200L
        SourceRepository.altHardDeadlineMsForTest = 5_000L
        SourceRepository.searchForTest = { s, keyword, _ ->
            ConcurrencyGate.outbound.run(background = true) {
                if (s.key.removePrefix("q").toInt() < 9) delay(160) else delay(60)
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(item(s, keyword)),
                    sourceName = s.name,
                )
            } ?: FetchResult(RequestOutcome.RequestFailed, sourceName = s.name, err = "cancelled")
        }

        repository.findAltSources(alts, "cur", "排队超时")
        val final = withTimeout(4_000) { repository.awaitCompleteAltSources("排队超时") }

        assertEquals(12, final?.size, "排队等待不得消耗单源超时预算")
        assertEquals(alts.map { it.key }.toSet(), final?.map { it.sourceKey }?.toSet())
    }

    @Test
    fun realHttpZeroDemotesButGateCancellationDoesNot() = runBlocking {
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(0, "", 250) }
        val real = SourceRepository()
        real.findAltSources(listOf(source("hhzy")), "cur", "真实超时")
        withTimeout(3_000) { real.awaitCompleteAltSources("真实超时") }
        val realHealth = real.allSourceHealthRows().first { it.key == "hhzy" }
        assertEquals(SourceHealthRules.Outcome.Failed, realHealth.lastOutcome)
        assertEquals(1, realHealth.samples, "真实 HTTP 0 必须记录健康失败")

        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(0, "", 0) }
        val cancelled = SourceRepository()
        cancelled.findAltSources(listOf(source("baofeng")), "cur", "闸门取消")
        withTimeout(3_000) { cancelled.awaitCompleteAltSources("闸门取消") }
        val cancelledHealth = cancelled.allSourceHealthRows().first { it.key == "baofeng" }
        assertEquals(0, cancelledHealth.samples, "闸门取消不得写入健康失败")
    }

    private fun installSearch(title: String, build: (CmsSource) -> VideoItem) {
        SourceRepository.searchForTest = { s, keyword, _ ->
            if (keyword == title) {
                FetchResult(
                    RequestOutcome.SuccessWithData,
                    items = listOf(build(s)),
                    sourceName = s.name,
                )
            } else {
                FetchResult(RequestOutcome.SuccessNoData, sourceName = s.name)
            }
        }
    }

    private fun item(s: CmsSource, title: String): VideoItem =
        VideoItem(vod_id = s.key.hashCode().toLong(), vod_name = title, _source = s.key)

    private fun source(
        key: String,
        speed: Int = 1,
        mirrors: List<String> = emptyList(),
        playGap: String? = null,
        api: String = "https://$key.test",
        protocol: SourceProtocol = SourceProtocol.Cms,
    ) = CmsSource(
        key = key,
        name = key,
        api = api,
        speed = speed,
        direct = true,
        enabled = true,
        tier = 1,
        protocol = protocol,
        caps = SourceCaps(search = true, category = true, detail = true, token = false),
        mirrors = mirrors,
        playGap = playGap,
    )
}

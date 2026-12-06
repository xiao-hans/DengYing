package com.dengying.player.data.source

import com.dengying.player.core.CmsClass
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.NetPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AltSourcesAndCategoryPriorityTest {
    private val originalSearch = SourceRepository.searchForTest
    private val originalFetchClasses = SourceRepository.fetchClassesForTest
    private val originalFetchList = SourceRepository.fetchListForTest
    private val originalWarmupDelay = SourceRepository.categoryWarmupDelayMsForTest

    @BeforeTest
    fun setUp() {
        SourceRepository.searchForTest = null
        SourceRepository.fetchClassesForTest = null
        SourceRepository.fetchListForTest = null
        SourceRepository.categoryWarmupDelayMsForTest = 8_000L
    }

    @AfterTest
    fun tearDown() {
        SourceRepository.searchForTest = originalSearch
        SourceRepository.fetchClassesForTest = originalFetchClasses
        SourceRepository.fetchListForTest = originalFetchList
        SourceRepository.categoryWarmupDelayMsForTest = originalWarmupDelay
    }

    @Test
    fun findAltSources_publishesImmediatelyOnFirstNonCurrentSource() = runBlocking {
        val repository = SourceRepository()
        val cur = source("cur", speed = 1)
        val fastAlt = source("fastAlt", speed = 2)
        val slowAlt = source("slowAlt", speed = 3)

        val curReturned = CompletableDeferred<Unit>()
        val fastGate = CompletableDeferred<Unit>()
        val slowGate = CompletableDeferred<Unit>()
        val firstBatchSeen = CompletableDeferred<List<SourceRepository.AltCandidate>>()
        val batches = mutableListOf<List<SourceRepository.AltCandidate>>()

        SourceRepository.searchForTest = { s, _, _ ->
            when (s.key) {
                "cur" -> {
                    curReturned.complete(Unit)
                    FetchResult(
                        RequestOutcome.SuccessWithData,
                        items = listOf(VideoItem(vod_id = 1L, vod_name = "测试影片", _source = "cur")),
                        sourceName = s.name,
                    )
                }
                "fastAlt" -> {
                    fastGate.await()
                    FetchResult(
                        RequestOutcome.SuccessWithData,
                        items = listOf(VideoItem(vod_id = 2L, vod_name = "测试影片", _source = "fastAlt")),
                        sourceName = s.name,
                    )
                }
                else -> {
                    slowGate.await()
                    FetchResult(
                        RequestOutcome.SuccessWithData,
                        items = listOf(VideoItem(vod_id = 3L, vod_name = "测试影片", _source = "slowAlt")),
                        sourceName = s.name,
                    )
                }
            }
        }

        val job = launch {
            repository.findAltSources(
                sources = listOf(cur, fastAlt, slowAlt),
                currentSourceKey = "cur",
                title = "测试影片",
                onBatch = { snap ->
                    batches += snap
                    if (!firstBatchSeen.isCompleted) firstBatchSeen.complete(snap)
                },
            )
        }

        // 等 cur 返回并让 altScope 完成 publish() 检查：只有当前源时不得先上屏
        withTimeout(2_000) { curReturned.await() }
        delay(50)
        assertEquals(0, batches.size, "只有当前源时不应先触发 onBatch")

        // 首个非当前源抵达即立刻回调，无需等 slowAlt 或第二个非当前源
        fastGate.complete(Unit)
        val snap = withTimeout(2_000) { firstBatchSeen.await() }
        assertTrue(snap.any { it.sourceKey == "fastAlt" }, "首个非当前源抵达后应立即上屏")
        assertTrue(snap.none { it.sourceKey == "slowAlt" }, "不应等待慢源 slowAlt")

        slowGate.complete(Unit)
        job.join()
    }

    @Test
    fun fetchByCategory_delayedFullTierWarmupUsesBackgroundPriority() = runBlocking {
        val repository = SourceRepository()
        SourceRepository.categoryWarmupDelayMsForTest = 0L

        val t1a = source("t1a", tier = 1)
        val t1b = source("t1b", tier = 1)
        val t1c = source("t1c", tier = 1)
        val t2 = source("t2", tier = 2)
        val t3 = source("t3", tier = 3)
        val t4 = source("t4", tier = 4)

        val t4WarmupIsBg = CompletableDeferred<Boolean>()
        SourceRepository.fetchClassesForTest = { s ->
            if (s.key == "t4" && !t4WarmupIsBg.isCompleted) {
                t4WarmupIsBg.complete(currentCoroutineContext()[NetPriority]?.background == true)
            }
            listOf(CmsClass(type_id = 1, type_name = "电影"))
        }
        SourceRepository.fetchListForTest = { s, _, page ->
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(VideoItem(vod_id = 10L, vod_name = "样本${s.key}", _source = s.key)),
                page = page,
                pageCount = 1,
                sourceName = s.name,
            )
        }

        repository.fetchByCategory(listOf(t1a, t1b, t1c, t2, t3, t4), "电影", 1)

        val isBg = withTimeout(3_000) { t4WarmupIsBg.await() }
        assertTrue(isBg, "延迟全量分类补齐必须跑在 NetPriority.Background，不得挤占前台槽位")
    }

    @Test
    fun fetchByCategory_trailingListFetchesAfterFirstBatchUseBackgroundPriority() = runBlocking {
        val repository = SourceRepository()
        val s1 = source("s1", tier = 1)
        val firstBatchEmitted = CompletableDeferred<Unit>()
        val priorities = LinkedHashMap<Int, Boolean>()

        SourceRepository.fetchClassesForTest = {
            listOf(CmsClass(type_id = 1, type_name = "电影")) +
                (2..9).map { id -> CmsClass(type_id = id, type_name = "子分类$id", type_pid = 1) }
        }
        SourceRepository.fetchListForTest = { s, typeId, page ->
            val tid = typeId ?: 0
            val isBg = currentCoroutineContext()[NetPriority]?.background == true
            priorities[tid] = isBg
            if (tid == 1) {
                val items = (1..8).map { i -> VideoItem(vod_id = i.toLong(), vod_name = "电影$i", _source = s.key) }
                FetchResult(RequestOutcome.SuccessWithData, items = items, page = page, pageCount = 1, sourceName = s.name)
            } else {
                firstBatchEmitted.await()
                FetchResult(RequestOutcome.SuccessNoData, page = page, pageCount = 1, sourceName = s.name)
            }
        }

        repository.fetchByCategory(
            sources = listOf(s1),
            categoryName = "电影",
            page = 1,
            onFirstBatch = { firstBatchEmitted.complete(Unit) },
        )

        assertEquals(false, priorities[1], "首批上屏前的列表请求必须维持前台优先级")
        assertEquals(true, priorities[7], "首批上屏后的尾部子分类补齐必须降级为 NetPriority.Background")
    }

    @Test
    fun resolveTypeIds_supplementaryTiersAfterFirstHitUseBackgroundPriority() = runBlocking {
        val repository = SourceRepository()
        val t1 = source("t1", tier = 1)
        val t2 = source("t2", tier = 2)
        val priorities = LinkedHashMap<String, Boolean>()

        SourceRepository.fetchClassesForTest = { s ->
            priorities[s.key] = currentCoroutineContext()[NetPriority]?.background == true
            listOf(CmsClass(type_id = 1, type_name = "电影"))
        }

        val mapped = repository.resolveTypeIds(listOf(t1, t2), "电影", warmupCount = 2)

        assertEquals(2, mapped.size)
        assertEquals(false, priorities["t1"], "首层寻找首个映射时必须维持前台优先级")
        assertEquals(true, priorities["t2"], "已有首个映射后，后续补充层级必须降级为 NetPriority.Background")
    }

    @Test
    fun findAltSources_cancelsPendingCategoryWarmup() = runBlocking {
        val repository = SourceRepository()
        SourceRepository.categoryWarmupDelayMsForTest = 150L

        val t1a = source("t1a", tier = 1)
        val t1b = source("t1b", tier = 1)
        val t1c = source("t1c", tier = 1)
        val t2 = source("t2", tier = 2)
        val t3 = source("t3", tier = 3)
        val t4 = source("t4", tier = 4)

        var t4Called = false
        SourceRepository.fetchClassesForTest = { s ->
            if (s.key == "t4") t4Called = true
            listOf(CmsClass(type_id = 1, type_name = "电影"))
        }
        SourceRepository.fetchListForTest = { s, _, page ->
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(VideoItem(vod_id = 10L, vod_name = "样本${s.key}", _source = s.key)),
                page = page,
                pageCount = 1,
                sourceName = s.name,
            )
        }
        SourceRepository.searchForTest = { s, _, _ ->
            FetchResult(RequestOutcome.SuccessNoData, sourceName = s.name)
        }

        repository.fetchByCategory(listOf(t1a, t1b, t1c, t2, t3, t4), "电影", 1)
        repository.findAltSources(listOf(t1a), currentSourceKey = "t1a", title = "测试影片")
        delay(250)

        assertTrue(!t4Called, "进入详情发起跨源搜索时必须取消待跑的全量分类表预热，避免 29 源 ac=list 占满后台队列")
    }

    private fun source(
        key: String,
        tier: Int = 1,
        speed: Int = 1,
    ) = CmsSource(
        key = key,
        name = key,
        api = "https://$key.test",
        speed = speed,
        direct = true,
        enabled = true,
        tier = tier,
        protocol = SourceProtocol.Cms,
        caps = SourceCaps(search = true, category = true, detail = true, token = false),
    )
}

package com.dengying.player.data.source

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 预算到点必须「先返回快照，慢源后台补发」，而不是等所有源或直接取消在途请求。
 *
 * 【为什么单列一个文件】HomeBridgeTieredSearchTest 只覆盖分波时序；这里的契约是
 * 返回值的不可变性（调用方拿到的列表不能被后台追加改掉）和会话取消边界
 * （同词重搜不取消、换词才取消）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeBridgeSnapshotReturnTest {

    private val originalNowMs = SourceRepository.nowMsForTest
    private val originalSearch = SourceRepository.searchForTest
    private val originalExpand = SourceRepository.onExpandForTest
    private var testNowMs = 10_000L

    @BeforeTest
    fun setUp() {
        testNowMs = 10_000L
        SourceRepository.nowMsForTest = { testNowMs }
    }

    @AfterTest
    fun tearDown() {
        SourceRepository.nowMsForTest = originalNowMs
        SourceRepository.searchForTest = originalSearch
        SourceRepository.onExpandForTest = originalExpand
    }

    @Test
    fun budget_return_contains_only_finished_sources_and_late_results_arrive_via_partial() = runTest {
        val repository = SourceRepository()
        val gate = CompletableDeferred<Unit>()
        // 预算 200ms：PageClock 起点取第一次读时钟，剩余预算取第二次读时钟。
        var clockReads = 0
        SourceRepository.nowMsForTest = {
            clockReads++
            if (clockReads == 1) 0L else 11_800L
        }
        SourceRepository.searchForTest = { s, _, _ ->
            if (s.key == "slow") gate.await()
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(
                    VideoItem(vod_id = s.key.hashCode().toLong(), vod_name = "目标片${s.key}", _source = s.key),
                ),
                sourceName = s.name,
            )
        }
        val partials = ArrayList<List<VideoItem>>()

        // 慢源在第二波（expandDelayMs=0 立刻启动），首波 a/b 已完成：
        // 只有「不取消在途请求」的实现才能在 200ms 后带着 2 条结果返回。
        val returned = repository.searchAllTiered(
            sources = listOf(source("a"), source("b"), source("slow")),
            keyword = "目标片",
            onPartial = { partials += it },
            firstWaveKeys = setOf("a", "b"),
            expandDelayMs = 0L,
        )

        assertEquals(2, returned.size, "预算到点只返回已完成源的结果，不等永不返回的慢源")
        assertEquals(setOf("a", "b"), returned.map { it._source }.toSet(), "返回快照不得包含未完成源")
        assertEquals(2, partials.last().size, "首波完成后应已回调过累计快照")

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, returned.size, "返回列表是拷贝，后台追加不得改变调用方已拿到的快照")
        assertEquals(3, partials.last().size, "超时返回后慢源跑完必须再补发一次全量 onPartial")
    }

    @Test
    fun same_keyword_research_keeps_previous_session_alive() = runTest {
        val repository = SourceRepository()
        val gate = CompletableDeferred<Unit>()
        var resumed = false
        var blockFirstRound = true
        SourceRepository.searchForTest = { s, _, _ ->
            if (blockFirstRound && s.key == "a") {
                gate.await()
                resumed = true
            }
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(VideoItem(vod_id = 1, vod_name = "目标片${s.key}", _source = s.key)),
                sourceName = s.name,
            )
        }

        val first = launch {
            repository.searchAllTiered(listOf(source("a")), "目标片", {}, setOf("a"), expandDelayMs = 0L)
        }
        runCurrent()

        blockFirstRound = false
        val second = repository.searchAllTiered(
            listOf(source("b")), "目标片", {}, setOf("b"), expandDelayMs = 0L,
        )
        assertEquals(1, second.size, "同词重搜自己必须正常返回")

        gate.complete(Unit)
        advanceUntilIdle()
        first.join()
        assertTrue(resumed, "同词重搜不得取消上一轮后台任务（HomeBridgeFlights 会传染 CancellationException）")
    }

    @Test
    fun changed_keyword_cancels_previous_session() = runTest {
        val repository = SourceRepository()
        val gate = CompletableDeferred<Unit>()
        var resumed = false
        SourceRepository.searchForTest = { s, _, _ ->
            if (s.key == "a") {
                gate.await()
                resumed = true
            }
            FetchResult(
                RequestOutcome.SuccessWithData,
                items = listOf(VideoItem(vod_id = 1, vod_name = "目标片${s.key}", _source = s.key)),
                sourceName = s.name,
            )
        }

        val first = launch {
            repository.searchAllTiered(listOf(source("a")), "目标片", {}, setOf("a"), expandDelayMs = 0L)
        }
        runCurrent()

        val second = repository.searchAllTiered(
            listOf(source("b")), "另一部片", {}, setOf("b"), expandDelayMs = 0L,
        )
        assertEquals(1, second.size, "换词后新一轮必须正常返回")

        advanceUntilIdle()
        first.join()
        assertFalse(resumed, "换词应回收上一轮后台任务")
    }

    private fun source(key: String) = CmsSource(
        key = key,
        name = key,
        api = "https://$key.test",
        speed = 1,
        direct = true,
        enabled = true,
        tier = 1,
        protocol = SourceProtocol.Cms,
        caps = SourceCaps(search = true, category = true, detail = true, token = false),
    )
}

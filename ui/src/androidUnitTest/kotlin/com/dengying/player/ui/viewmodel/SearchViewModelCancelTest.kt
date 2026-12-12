package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.NetRequestGroup
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.domain.page.ConcurrencyGate
import com.dengying.player.domain.page.PageBudget
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [SearchViewModel] 取消搜索回归测试：验证 BUG-13（取消新词后可重搜）与 BUG-14（取消搜索仅取消本会话分组，不误伤下载等排队请求）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelCancelTest {

    private class MemoryKv : KeyValueStore {
        private val map = ConcurrentHashMap<String, String>()
        override fun getString(key: String, defValue: String): String = map[key] ?: defValue
        override fun allKeys(): Set<String> = map.keys.toSet()
        override fun putString(key: String, value: String, sync: Boolean): Boolean {
            map[key] = value
            return true
        }
        override fun remove(key: String, sync: Boolean): Boolean {
            map.remove(key)
            return true
        }
    }

    @BeforeTest
    fun setUp() {
        runBlocking { ConcurrencyGate.outbound.resetForTest() }
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        runBlocking { ConcurrencyGate.outbound.resetForTest() }
    }

    private suspend fun awaitTrue(ms: Long = 5_000L, cond: () -> Boolean): Boolean =
        withTimeoutOrNull(ms) {
            while (!cond()) delay(10)
            true
        } ?: false

    @Test
    fun bug13_cancelNewKeywordAllowsRetryingSameKeyword() = runBlocking {
        val mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = Store(MemoryKv()).also { it.init() }
        val repo = SourceRepository()

        val bFirstGate = CompletableDeferred<Unit>()
        val bFirstEntered = CompletableDeferred<Unit>()
        val bCalls = AtomicInteger(0)

        val vm = SearchViewModel(repo, store) { kw, _ ->
            when (kw) {
                "alpha" -> PageBudget.Budgeted(
                    listOf(VideoItem(vod_id = 101L, vod_name = "alpha影剧", vod_year = "2025")),
                    PageBudget.Outcome.Complete,
                    5L,
                )
                "beta" -> {
                    if (bCalls.incrementAndGet() == 1) {
                        bFirstEntered.complete(Unit)
                        bFirstGate.await()
                    }
                    PageBudget.Budgeted(
                        listOf(VideoItem(vod_id = 202L, vod_name = "beta影剧", vod_year = "2025")),
                        PageBudget.Outcome.Complete,
                        5L,
                    )
                }
                else -> PageBudget.Budgeted(emptyList(), PageBudget.Outcome.Complete, 1L)
            }
        }

        // 1. 搜索 alpha 成功拿到结果
        vm.onKeywordChange("alpha")
        vm.doSearch()
        mainDispatcher.scheduler.runCurrent()
        assertTrue(
            awaitTrue(1_000L) {
                mainDispatcher.scheduler.runCurrent()
                !vm.state.searching && vm.state.results.any { it.vod_name == "alpha影剧" }
            },
            "alpha 搜索应返回结果, state=${vm.state}",
        )

        // 2. 切换搜索 beta，在 beta 返回前取消（此时画面仍保留 alpha 的旧结果）
        vm.onKeywordChange("beta")
        vm.doSearch()
        mainDispatcher.scheduler.runCurrent()
        assertTrue(awaitTrue {
            mainDispatcher.scheduler.runCurrent()
            bFirstEntered.isCompleted
        })

        vm.cancelSearch()
        mainDispatcher.scheduler.runCurrent()
        assertTrue(awaitTrue {
            mainDispatcher.scheduler.runCurrent()
            !vm.state.searching
        })
        bFirstGate.complete(Unit)

        // 3. 再次点击搜索 beta，绝不能因为残留了 alpha 的结果而被跳过
        vm.doSearch()
        mainDispatcher.scheduler.runCurrent()
        assertTrue(
            awaitTrue {
                mainDispatcher.scheduler.runCurrent()
                !vm.state.searching && vm.state.results.any { it.vod_name == "beta影剧" }
            },
            "取消 beta 后重搜 beta 必须重新请求并展示 beta 结果，results=${vm.state.results.map { it.vod_name }}, bCalls=${bCalls.get()}",
        )
        assertEquals(2, bCalls.get())
    }

    @Test
    fun bug14_cancelSearchCancelsOwnQueuedWaiterWithoutAffectingDownloadWaiter() = runBlocking {
        val mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val store = Store(MemoryKv()).also { it.init() }
        val repo = SourceRepository()

        val gate = ConcurrencyGate.outbound
        gate.resetForTest()
        val bgLimit = gate.getBackgroundLimit()
        val fgSlots = gate.getLimit() - bgLimit
        repeat(bgLimit) { assertTrue(gate.acquire(background = true)) }
        repeat(fgSlots) { assertTrue(gate.acquire(background = false)) }

        val downloadWaiter = async(start = CoroutineStart.UNDISPATCHED) {
            gate.acquire(background = true)
        }
        assertTrue(
            withTimeoutOrNull(2_000L) {
                while (gate.pendingCount() < 1) yield()
                true
            } == true,
        )

        val searchAcquireResult = CompletableDeferred<Boolean>()
        val vm = SearchViewModel(repo, store) { _, _ ->
            val group = currentCoroutineContext()[NetRequestGroup]?.group
            val got = gate.acquire(background = false, group = group)
            searchAcquireResult.complete(got)
            if (got) gate.release(background = false)
            PageBudget.Budgeted(emptyList(), PageBudget.Outcome.Complete, 1L)
        }

        vm.onKeywordChange("gamma")
        vm.doSearch()
        mainDispatcher.scheduler.runCurrent()
        assertTrue(
            awaitTrue {
                mainDispatcher.scheduler.runCurrent()
                runBlocking { gate.pendingCount() == 2 }
            },
            "搜索请求与后台下载请求都应在闸门排队",
        )

        vm.cancelSearch()
        mainDispatcher.scheduler.runCurrent()
        assertTrue(awaitTrue {
            mainDispatcher.scheduler.runCurrent()
            !vm.state.searching && searchAcquireResult.isCompleted
        })

        assertEquals(false, searchAcquireResult.await(), "搜索自身的排队等待者应被取消")
        assertFalse(downloadWaiter.isCompleted, "取消搜索绝不能误取消排队的后台下载等待者")
        gate.release(background = true)
        assertEquals(true, withTimeoutOrNull(1_000L) { downloadWaiter.await() }, "后台下载等待者应正常拿到空位")

        gate.resetForTest()
    }
}

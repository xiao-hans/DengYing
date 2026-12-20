package com.dengying.player.ui.components

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.dengying.player.core.VideoItem
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.domain.page.PageBudget
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.ui.theme.MotionStyle
import com.dengying.player.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class KineticPrimitivesTest {
    @Test
    fun cascadeMovesAcrossColumnsAndCapsDelay() {
        assertEquals(listOf(0L, 26L, 52L, 34L, 60L, 86L), (0..5).map { cascadeDelay(it, 3) })
        assertEquals(160L, cascadeDelay(5, 1))
    }

    @Test
    fun dockStretchIsSymmetricBoundedAndOptional() {
        assertEquals(0f, dockStretch(0f, true))
        assertEquals(dockStretch(1f, true), dockStretch(-1f, true))
        assertEquals(0.26f, dockStretch(8f, true))
        assertEquals(0f, dockStretch(8f, false))
    }

    @Test
    fun digitRollDirectionReflectsDeltaSign() {
        assertEquals(1, computeDigitRollDirection(previous = 2, current = 5))
        assertEquals(-1, computeDigitRollDirection(previous = 9, current = 3))
        assertEquals(0, computeDigitRollDirection(previous = 7, current = 7))
    }

    @Test
    fun motionStyleFromKeyRoundTripsAndFallsBackToVivid() {
        for (style in MotionStyle.entries) {
            assertEquals(style, MotionStyle.fromKey(style.key))
        }
        assertEquals(MotionStyle.VIVID, MotionStyle.fromKey(null))
        assertEquals(MotionStyle.VIVID, MotionStyle.fromKey("unknown_style"))
    }

    @Test
    fun shouldAnimatePagerPageOnlyForActiveTargetOrScrolling() {
        assertEquals(false, shouldAnimatePagerPage(page = 3, currentPage = 0, targetPage = 1, isScrollInProgress = true))
        assertEquals(true, shouldAnimatePagerPage(page = 3, currentPage = 0, targetPage = 3, isScrollInProgress = true))
        assertEquals(true, shouldAnimatePagerPage(page = 0, currentPage = 0, targetPage = 0, isScrollInProgress = false))
        assertEquals(true, shouldAnimatePagerPage(page = 2, currentPage = 0, targetPage = 2, isScrollInProgress = false))
        assertEquals(true, shouldAnimatePagerPage(page = 1, currentPage = 0, targetPage = 0, isScrollInProgress = true))
        assertEquals(false, shouldAnimatePagerPage(page = 1, currentPage = 0, targetPage = 0, isScrollInProgress = false))
        assertEquals(false, shouldAnimatePagerPage(page = 3, currentPage = 1, targetPage = 1, isScrollInProgress = false))
    }

    @Test
    fun searchViewModelTracksTotalAndHitSourceCountsAcrossPartialAndFinal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmStore = ViewModelStore()
        Dispatchers.setMain(dispatcher)
        var activeVm: SearchViewModel? = null
        try {
            val kv = InMemoryKv()
            val store = Store(kv)
            store.init()
            val repo = SourceRepository()
            var partialHitCountAtCallback = -1
            lateinit var vm: SearchViewModel
            vm = SearchViewModel(
                repo = repo,
                store = store,
                searchExecutor = { _, onPartial ->
                    onPartial(
                        listOf(
                            VideoItem(vod_id = 1L, vod_name = "三体", _source = "src_a"),
                            VideoItem(vod_id = 2L, vod_name = "三体", _source = "src_a"),
                        ),
                    )
                    partialHitCountAtCallback = vm.state.hitSourceCount
                    PageBudget.Budgeted(
                        items = listOf(
                            VideoItem(vod_id = 1L, vod_name = "三体", _source = "src_a"),
                            VideoItem(vod_id = 2L, vod_name = "三体", _source = "src_b"),
                            VideoItem(vod_id = 3L, vod_name = "三体", _source = "src_c"),
                        ),
                        outcome = PageBudget.Outcome.Complete,
                        elapsedMs = 42L,
                    )
                },
            )
            activeVm = vm
            vmStore.put("search", vm)
            val expectedTotal = vm.searchSourceCount()
            vm.onKeywordChange("三体")
            vm.doSearch()
            advanceUntilIdle()
            withContext(Dispatchers.Default) {
                kv.historyWritten.await()
            }
            advanceUntilIdle()

            assertEquals(1, partialHitCountAtCallback)
            assertEquals(expectedTotal, vm.state.totalSources)
            assertEquals(3, vm.state.hitSourceCount)
            assertEquals(3, vm.state.results.size)
        } finally {
            val vmJob = activeVm?.viewModelScope?.coroutineContext?.get(Job)
            vmStore.clear()
            vmJob?.cancel()
            withContext(Dispatchers.Default) {
                vmJob?.join()
            }
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    private class InMemoryKv : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        val historyWritten = CompletableDeferred<Unit>()
        override fun getString(key: String, defValue: String): String = map[key] ?: defValue
        override fun allKeys(): Set<String> = map.keys.toSet()
        override fun putString(key: String, value: String, sync: Boolean): Boolean {
            map[key] = value
            if (key == "search_history") historyWritten.complete(Unit)
            return true
        }

        override fun remove(key: String, sync: Boolean): Boolean {
            map.remove(key)
            return true
        }
    }
}

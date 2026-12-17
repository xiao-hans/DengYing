package com.dengying.player.ui.viewmodel

import com.dengying.player.core.CmsSource
import com.dengying.player.core.CmsSources
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.NullPlayerEngine
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.ui.UiDeps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import androidx.lifecycle.viewModelScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * 详情页候选源加载的端到端回归：
 * - 详情网络未返回前就必须开始搜候选；
 * - `altLoading` 必须持续到 `onFinal`，不能被 6s 快照提前收口；
 * - 乱序/缩水的批次不能覆盖已上屏的更大集合；
 * - 预拉详情跨批去重，非 playGap 源延后到 final，playGap 源允许早拉可播候选。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelAltSourcesTest {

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

    private class FakeEngineHost : PlayerEngineHost {
        override fun engine(): PlayerEngine = NullPlayerEngine
        override fun peek(): PlayerEngine? = NullPlayerEngine
        override fun surfaceActive() = Unit
        override fun surfaceInactive() = Unit
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = 0
    }

    private lateinit var repo: SourceRepository
    private lateinit var store: Store
    private lateinit var pageCache: PageCache
    private lateinit var detailCache: LruCache<String, VideoItem>
    private lateinit var altCache: LruCache<String, List<AltItem>>
    private lateinit var deps: UiDeps
    private var currentVm: DetailViewModel? = null

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default.limitedParallelism(1))
        val kv = MemoryKv()
        store = Store(kv).also { runBlocking { it.init() } }
        repo = SourceRepository()
        pageCache = PageCache(kv)
        detailCache = LruCache(32)
        altCache = LruCache(16)
        deps = object : UiDeps {
            override val sources: SourceRepository = repo
            override val store: Store = this@DetailViewModelAltSourcesTest.store
            override val pageCache: PageCache = this@DetailViewModelAltSourcesTest.pageCache
            override val engineHost: PlayerEngineHost = FakeEngineHost()
            override val castController = NoopCastController
            override val isDebug = true
            override val altSourceCache: LruCache<String, List<AltItem>> = altCache
            override val detailCache: LruCache<String, VideoItem> = this@DetailViewModelAltSourcesTest.detailCache
        }
        setCompanionHook("altBudgetMsForTest", 80L)
        setCompanionHook("altHardDeadlineMsForTest", 1_500L)
    }

    @AfterTest
    fun tearDown() {
        runBlocking {
            setCompanionHook("searchForTest", null)
            setCompanionHook("fetchDetailForTest", null)
            setCompanionHook("altBudgetMsForTest", null)
            setCompanionHook("altHardDeadlineMsForTest", null)
            val scope = currentVm?.viewModelScope
            scope?.cancel()
            scope?.coroutineContext?.get(kotlinx.coroutines.Job)?.join()
            repo.releaseAltSearch(null)
            delay(100)
        }
        currentVm = null
        Dispatchers.resetMain()
    }

    @Test
    fun coldDetailStartsAltSearchBeforeFetchDetailReturns() = runBlocking {
        val detailGate = CompletableDeferred<VideoItem>()
        val searchCalls = AtomicInteger()
        installSearch { s, _, _ ->
            searchCalls.incrementAndGet()
            if (s.key == "hhzy") success(s) else noData(s)
        }
        installDetail { s, _, _ ->
            if (s.key == "jyzy") detailGate.await() else detail(s, 10)
        }

        val vm = newVm(source = "jyzy", vodId = 47014L)
        disableAutoPick(vm)

        waitUntil(2_000) { searchCalls.get() > 0 }
        assertFalse(detailGate.isCompleted, "详情尚未返回时，候选搜索必须已经启动")

        detailGate.complete(detail(CmsSources.byKey("jyzy")!!, 100))
        waitUntil(3_000) { vm.state.altComplete }
        assertTrue(vm.state.altSources.any { it.sourceKey == "hhzy" })
    }

    @Test
    fun altLoadingStaysUntilFinalAndSnapshotDoesNotCloseIt() = runBlocking {
        installSearch { s, _, _ ->
            when (s.key) {
                "hhzy" -> {
                    delay(350)
                    success(s)
                }
                "baofeng" -> {
                    delay(500)
                    noData(s)
                }
                else -> noData(s)
            }
        }
        installDetail { s, _, _ -> detail(s, if (s.key == "jyzy") 100 else 10) }

        val vm = newVm(source = "jyzy", vodId = 47014L)
        disableAutoPick(vm)
        waitUntil(2_000) { vm.state.altLoading }

        delay(150)
        assertTrue(vm.state.altLoading, "6s/预算快照后 altLoading 不得提前结束")
        assertFalse(vm.state.altComplete, "快照不是终态")

        waitUntil(4_000) { vm.state.altComplete }
        assertFalse(vm.state.altLoading)
        assertTrue(vm.state.altSources.any { it.sourceKey == "hhzy" })
    }

    @Test
    fun nonPlayGapSourceDefersPrefetchToFinalAndKeepsEarlierBatch() = runBlocking {
        val hhzyFetches = AtomicInteger()
        installSearch { s, _, _ ->
            when (s.key) {
                "hhzy" -> {
                    delay(30)
                    success(s)
                }
                "baofeng" -> {
                    delay(400)
                    success(s)
                }
                else -> noData(s)
            }
        }
        installDetail { s, _, _ ->
            if (s.key == "hhzy") hhzyFetches.incrementAndGet()
            detail(s, if (s.key == "jyzy") 100 else 10)
        }

        val vm = newVm(source = "jyzy", vodId = 47014L)
        disableAutoPick(vm)
        waitUntil(2_000) { vm.state.altSources.any { it.sourceKey == "hhzy" } }
        delay(100)

        assertEquals(0, hhzyFetches.get(), "当前源可播时，候选详情必须延后到 final")

        waitUntil(4_000) { vm.state.altComplete }
        waitUntil(2_000) { hhzyFetches.get() == 1 }
        delay(250)
        assertEquals(1, hhzyFetches.get(), "跨批预拉必须去重")
        assertTrue(vm.state.altSources.any { it.sourceKey == "hhzy" }, "后到的乱序批次不得覆盖早批")
        assertTrue(vm.state.altSources.any { it.sourceKey == "baofeng" })
    }

    @Test
    fun playGapSourcePrefetchesPlayableCandidatesEarlyAndOnlyOnce() = runBlocking {
        val hhzyFetches = AtomicInteger()
        installSearch { s, _, _ ->
            when (s.key) {
                "hhzy" -> {
                    delay(30)
                    success(s)
                }
                "baofeng" -> {
                    delay(400)
                    noData(s)
                }
                else -> noData(s)
            }
        }
        installDetail { s, _, _ ->
            if (s.key == "hhzy") hhzyFetches.incrementAndGet()
            detail(s, if (s.key == "ah_ap2233") 100 else 10)
        }

        val vm = newVm(source = "ah_ap2233", vodId = 47015L)
        disableAutoPick(vm)

        waitUntil(1_000) { hhzyFetches.get() == 1 }
        assertFalse(vm.state.altComplete, "playGap 当前源应在 final 之前早拉可播候选")

        waitUntil(4_000) { vm.state.altComplete }
        delay(250)
        assertEquals(1, hhzyFetches.get(), "早拉过的候选在 final 后不得重复预拉")
    }

    @Test
    fun emptyInitialNameStartsAltSearchAfterDetailReturnsTitle() = runBlocking {
        val detailGate = CompletableDeferred<VideoItem>()
        val searchCalls = AtomicInteger()
        installSearch { s, _, _ ->
            searchCalls.incrementAndGet()
            if (s.key == "hhzy") success(s) else noData(s)
        }
        installDetail { _, _, _ -> detailGate.await() }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "")
        disableAutoPick(vm)
        delay(150)
        assertEquals(0, searchCalls.get(), "空片名入口不得提前烧掉 altsLaunched")

        detailGate.complete(detail(CmsSources.byKey("jyzy")!!, 100))
        waitUntil(3_000) { vm.state.altComplete }
        assertTrue(vm.state.altSources.any { it.sourceKey == "hhzy" })
    }

    @Test
    fun spellingOnlySourceSwitchKeepsAcceptingInFlightBatches() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        installSearch { s, _, _ ->
            when (s.key) {
                "lzi" -> namedSuccess(s, "咒术回战第三季", "2026")
                "hhzy" -> {
                    slow.await()
                    namedSuccess(s, "咒术回战 第三季", "2026")
                }
                else -> noData(s)
            }
        }
        installDetail { s, _, _ -> detail(s, 10, "咒术回战 第三季", "2026") }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "咒术回战 第三季")
        disableAutoPick(vm)
        waitUntil(2_000) { vm.state.altSources.any { it.sourceKey == "lzi" } }
        val target = vm.state.altSources.first { it.sourceKey == "lzi" }
        vm.switchToSource(target)
        assertEquals("lzi", vm.state.sourceKey)

        slow.complete(Unit)
        waitUntil(3_000) { vm.state.altSources.any { it.sourceKey == "hhzy" } }
        assertTrue(vm.state.altSources.any { it.sourceKey == "hhzy" })
    }

    @Test
    fun sameIdentitySwitchDoesNotRestartSearchOrResetUi() = runBlocking {
        val searches = AtomicInteger()
        installSearch { s, _, _ ->
            searches.incrementAndGet()
            if (s.key == "lzi") namedSuccess(s, "咒术回战第三季", "2026") else noData(s)
        }
        installDetail { s, _, _ -> detail(s, 10, "咒术回战 第三季", "2026") }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "咒术回战 第三季", bridgeYear = 2026)
        disableAutoPick(vm)
        waitUntil(3_000) { vm.state.altComplete }
        val callsBefore = searches.get()
        val target = vm.state.altSources.first { it.sourceKey == "lzi" }
        val prefetch = field(vm, "altPrefetchSeen") as MutableSet<*>
        @Suppress("UNCHECKED_CAST")
        (prefetch as MutableSet<String>).add("sentinel")

        vm.switchToSource(target)
        assertFalse(vm.state.altLoading, "同身份切源不得闪加载态")
        assertTrue(vm.state.altSources.isNotEmpty(), "同身份切源不得清空候选")

        delay(250)
        assertEquals(callsBefore, searches.get(), "同身份切源不得重新搜索")
        assertTrue(prefetch.contains("sentinel"), "同身份切源不得清空预拉去重集合")
    }

    @Test
    fun identityChangeClearsCandidatesAndStartsNewSearch() = runBlocking {
        val queries = CopyOnWriteArrayList<String>()
        installSearch { s, q, _ ->
            queries += q
            when {
                q.contains("第二季") || q.contains("第2季") ->
                    namedSuccess(s, "咒术回战 第二季", "2023")
                s.key == "lzi" -> namedSuccess(s, "咒术回战 第三季", "2026")
                else -> noData(s)
            }
        }
        installDetail { s, _, _ ->
            if (s.key == "lzi") {
                detail(s, 10, "咒术回战 第二季", "2023")
            } else {
                detail(s, 10, "咒术回战 第三季", "2026")
            }
        }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "咒术回战 第三季")
        disableAutoPick(vm)
        waitUntil(3_000) { vm.state.altSources.any { it.vodName.contains("第三季") } }

        vm.switchToSource(
            AltItem(
                sourceKey = "lzi",
                sourceName = CmsSources.byKey("lzi")?.name ?: "lzi",
                vodId = 88001L,
                vodName = "咒术回战 第二季",
                year = 2023,
            ),
        )
        waitUntil(3_000) { vm.state.altComplete && vm.state.altSources.any { it.vodName.contains("第二季") } }
        assertFalse(vm.state.altSources.any { it.vodName.contains("第三季") })
    }

    @Test
    fun knownYearDropsIncompatibleAltCandidates() = runBlocking {
        installSearch { s, _, _ ->
            when (s.key) {
                "hhzy" -> namedSuccess(s, "沙丘", "1984")
                "lzi" -> namedSuccess(s, "沙丘", "2026")
                else -> noData(s)
            }
        }
        installDetail { s, _, _ -> detail(s, 10, "沙丘", "2026") }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "沙丘", bridgeYear = 2026)
        disableAutoPick(vm)
        waitUntil(3_000) { vm.state.altComplete }
        assertFalse(vm.state.altSources.any { it.year == 1984 })
        assertTrue(vm.state.altSources.any { it.year == 2026 })
    }

    @Test
    fun unknownYearKeepsMixedYearAltCandidates() = runBlocking {
        installSearch { s, _, _ ->
            when (s.key) {
                "hhzy" -> namedSuccess(s, "沙丘", "1984")
                "lzi" -> namedSuccess(s, "沙丘", "2026")
                else -> noData(s)
            }
        }
        installDetail { s, _, _ -> detail(s, 10, "沙丘", "1984") }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "沙丘")
        disableAutoPick(vm)
        waitUntil(3_000) { vm.state.altComplete }
        assertTrue(vm.state.altSources.any { it.year == 1984 })
        assertFalse(vm.state.altSources.any { it.year == 2026 }, "详情年份到达后应保留详情年份候选")
    }

    @Test
    fun detailYearPrunesEarlierYearlessCandidates() = runBlocking {
        val detailGate = CompletableDeferred<Unit>()
        installSearch { s, _, _ ->
            when (s.key) {
                "hhzy" -> namedSuccess(s, "仙逆", "1984")
                "lzi" -> namedSuccess(s, "仙逆", "2026")
                else -> noData(s)
            }
        }
        installDetail { s, _, _ ->
            detailGate.await()
            detail(s, 10, "仙逆", "2026")
        }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "仙逆")
        disableAutoPick(vm)
        waitUntil(2_000) { vm.state.altSources.any { it.year == 1984 } }
        detailGate.complete(Unit)
        waitUntil(3_000) { vm.state.altSources.none { it.year == 1984 } }
        waitUntil(3_000) { vm.state.altComplete && vm.state.altSources.any { it.year == 2026 } }
    }

    @Test
    fun detailTitleWithNewIdentityStartsSecondFlightAndKeepsFirst() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val detailGate = CompletableDeferred<Unit>()
        val queries = CopyOnWriteArrayList<String>()
        installSearch { s, q, _ ->
            queries += q
            when {
                q.contains("第三季") || q.contains("第3季") ->
                    if (s.key == "hhzy") namedSuccess(s, "咒术回战 第三季", "2026") else noData(s)
                s.key == "lzi" -> {
                    slow.await()
                    namedSuccess(s, "咒术回战", "2020")
                }
                else -> noData(s)
            }
        }
        installDetail { s, _, _ ->
            detailGate.await()
            detail(s, 10, "咒术回战 第三季", "2026")
        }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "咒术回战")
        disableAutoPick(vm)
        waitUntil(2_000) { queries.any { it == "咒术回战" } }
        val flightMap = field(repo, "altFlights") as Map<*, *>
        assertTrue(
            flightMap.keys.any { (it as String).startsWith("咒术回战\u00011\u0001") },
            "入口身份应已建立航班",
        )
        detailGate.complete(Unit)
        waitUntil(2_000) { queries.any { it.contains("第三季") || it.contains("第3季") } }
        assertTrue(
            flightMap.keys.any { (it as String).startsWith("咒术回战\u00011\u0001") } &&
                flightMap.keys.any { (it as String).startsWith("咒术回战\u00013\u0001") },
            "详情新身份应在入口航班仍运行时建立第二条航班",
        )
        slow.complete(Unit)
        waitUntil(3_000) { vm.state.altSources.any { it.sourceKey == "hhzy" } }
        assertTrue(
            vm.state.altSources.none { it.year == 2020 || it.vodName == "咒术回战" },
            "入口航班的晚到结果不得污染第三季候选",
        )
        Unit
    }

    @Test
    fun inlineFallbackUsesSameIdentityAndYearAsDetail() = runBlocking {
        installSearch { s, _, _ ->
            if (s.key == "hhzy") namedSuccess(s, "咒术回战 第三季", "2026") else noData(s)
        }
        installDetail { s, _, _ -> detail(s, 10, "咒术回战 第三季", "2026") }

        val vm = newVm(source = "jyzy", vodId = 47014L, name = "咒术回战 第三季", bridgeYear = 2026)
        disableAutoPick(vm)
        waitUntil(3_000) { vm.state.altComplete }
        repo.releaseAltSearch(null)
        @Suppress("UNCHECKED_CAST")
        (field(repo, "altSearchCache") as MutableMap<String, Any>).clear()
        @Suppress("UNCHECKED_CAST")
        (field(repo, "altSeed") as MutableMap<String, Any>).clear()
        @Suppress("UNCHECKED_CAST")
        (field(repo, "altSeedAccess") as MutableMap<Any, Any>).clear()
        val callsBefore = AtomicInteger()
        installSearch { s, _, _ ->
            callsBefore.incrementAndGet()
            if (s.key == "hhzy") namedSuccess(s, "咒术回战 第三季", "2026") else noData(s)
        }

        invokeResolveInline(vm)
        waitUntil(3_000) { callsBefore.get() > 0 }
        val cache = field(repo, "altSearchCache") as Map<*, *>
        val identity = com.dengying.player.domain.search.TitleKey.altIdentity("咒术回战 第三季", 2026)!!
        assertTrue(cache.keys.any { it == "$identity\u0001y2026" }, "内嵌兜底必须按详情身份与年份复用航班")
    }

    private fun newVm(
        source: String,
        vodId: Long,
        name: String = "仙逆",
        bridgeYear: Int = 0,
    ): DetailViewModel =
        DetailViewModel(
            vodId = vodId,
            source = source,
            name = name,
            pic = "",
            vodUri = "",
            resumeEpisode = -1,
            autoPlayRequested = false,
            bridgeYear = bridgeYear,
            repo = repo,
            store = store,
            engineHost = deps.engineHost,
            deps = deps,
        ).also { currentVm = it }

    private fun disableAutoPick(vm: DetailViewModel) {
        val field = DetailViewModel::class.java.getDeclaredField("sourcePickedByUser")
        field.isAccessible = true
        field.setBoolean(vm, true)
    }

    private fun installSearch(
        block: suspend (CmsSource, String, Boolean) -> FetchResult,
    ) {
        setCompanionHook("searchForTest", block)
    }

    private fun installDetail(
        block: suspend (CmsSource, Long, String) -> VideoItem?,
    ) {
        setCompanionHook("fetchDetailForTest", block)
    }

    private fun detail(
        s: CmsSource,
        episodes: Int,
        name: String = "仙逆",
        year: String? = null,
    ): VideoItem = VideoItem(
        vod_id = if (s.key == "hhzy") 99001L else 47014L,
        vod_name = name,
        vod_play_from = "线路1",
        vod_play_url = (1..episodes).joinToString("#") {
            "第${it}集\$https://${s.key}.test/$it.m3u8"
        },
        vod_year = year,
        _source = s.key,
    )

    private fun success(s: CmsSource): FetchResult = FetchResult(
        outcome = RequestOutcome.SuccessWithData,
        items = listOf(detail(s, 10)),
        sourceName = s.name,
    )

    private fun noData(s: CmsSource): FetchResult = FetchResult(
        outcome = RequestOutcome.SuccessNoData,
        sourceName = s.name,
    )

    private fun namedSuccess(
        s: CmsSource,
        name: String,
        year: String,
    ): FetchResult = FetchResult(
        outcome = RequestOutcome.SuccessWithData,
        items = listOf(detail(s, 10, name, year)),
        sourceName = s.name,
    )

    private fun field(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(target)

    @Suppress("UNCHECKED_CAST")
    private suspend fun invokeResolveInline(vm: DetailViewModel): Pair<String, String>? {
        val method =
            DetailViewModel::class.java.declaredMethods.first {
                it.name.startsWith("resolveInlineByAltSource")
            }
        method.isAccessible = true
        return kotlin.coroutines.suspendCoroutine { cont ->
            method.invoke(vm, cont)
        }
    }

    private suspend fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) fail("等待超时（${timeoutMs}ms）")
            delay(10)
        }
    }

    private fun setCompanionHook(name: String, value: Any?) {
        val companion = SourceRepository.Companion
        val setterName = "set" + name.replaceFirstChar { it.uppercaseChar() }
        val setter = companion.javaClass.methods.firstOrNull {
            it.name.startsWith(setterName)
        }
            ?: error(
                "找不到测试钩子 setter: $name / ${companion.javaClass.name} / " +
                    companion.javaClass.methods.joinToString { it.name },
            )
        setter.invoke(companion, value)
    }

}

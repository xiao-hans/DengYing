package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.NullPlayerEngine
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import androidx.lifecycle.viewModelScope
import com.dengying.player.ui.UiDeps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 回归测试（vivo V2419A 真机复现 P0 崩溃）：
 * 当 `DetailCache` 与 `SourceRepository.altSearchCache` 均热缓存命中且主线程为立即派发（`Main.immediate`）时，
 * `DetailViewModel` 的 `init` 块会同步进入 `prefetchOne -> maybeAutoPickBestSource -> upgradePickLocked`，
 * 若 `pickPhase` / `autoPickTried` 等属性声明在 `init` 之后，将直接触发 `NullPointerException`。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelInitOrderTest {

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

    private val createdVms = mutableListOf<DetailViewModel>()
    private val createdRepos = mutableListOf<com.dengying.player.data.source.SourceRepository>()

    @AfterTest
    fun tearDown() {
        runBlocking {
            createdVms.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
            createdRepos.forEach { it.releaseAltSearch(null) }
        }
        createdVms.clear()
        createdRepos.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun warmDetailAndAltCachesDoNotCrashDuringImmediateInit() = runBlocking {
        val uncaught = mutableListOf<Throwable>()
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            Dispatchers.setMain(UnconfinedTestDispatcher())
            val kv = MemoryKv()
            val store = Store(kv).also { it.init() }
            val repo = SourceRepository()
            val pageCache = PageCache(kv)
            val detailCache = LruCache<String, VideoItem>(16)
            val altCache = LruCache<String, List<AltItem>>(16)

            val currentItem = VideoItem(
                vod_id = 47014L,
                vod_name = "仙逆",
                vod_play_from = "线路1",
                vod_play_url = "第1集\$https://jyzy.test/ep1.m3u8",
                _source = "jyzy",
            )
            val altItem = VideoItem(
                vod_id = 99001L,
                vod_name = "仙逆",
                vod_play_from = "线路1",
                vod_play_url = (1..20).joinToString("#") { "第${it}集\$https://hhzy.test/ep$it.m3u8" },
                _source = "hhzy",
            )
            detailCache.put(UiDeps.detailCacheKey("jyzy", 47014L), currentItem)
            detailCache.put(UiDeps.detailCacheKey("hhzy", 99001L), altItem)

            // 模拟二次打开同一影片时 SourceRepository.altSearchCache 已热命中
            val cacheField = SourceRepository::class.java.getDeclaredField("altSearchCache")
            cacheField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val altSearchCache = cacheField.get(repo) as MutableMap<String, List<SourceRepository.AltCandidate>>
            altSearchCache["仙逆"] = listOf(
                SourceRepository.AltCandidate(sourceKey = "jyzy", vodId = 47014L, vodName = "仙逆"),
                SourceRepository.AltCandidate(sourceKey = "hhzy", vodId = 99001L, vodName = "仙逆"),
            )

            val deps = object : UiDeps {
                override val sources = repo
                override val store = store
                override val pageCache = pageCache
                override val engineHost = FakeEngineHost()
                override val castController = NoopCastController
                override val isDebug = true
                override val altSourceCache = altCache
                override val detailCache = detailCache
            }

            val vm = DetailViewModel(
                vodId = 47014L,
                source = "jyzy",
                name = "仙逆",
                pic = "",
                vodUri = "",
                resumeEpisode = -1,
                autoPlayRequested = false,
                repo = repo,
                store = store,
                engineHost = deps.engineHost,
                deps = deps,
            )
            createdRepos += repo
            createdVms += vm

            assertEquals("仙逆", vm.state.item?.vod_name)
            assertTrue(
                uncaught.isEmpty(),
                "DetailViewModel init 期间不得抛出未捕获异常: ${uncaught.joinToString { it.stackTraceToString() }}",
            )
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(prevHandler)
        }
    }
}

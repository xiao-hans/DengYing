package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.data.download.DownloadStorage
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.NullPlayerEngine
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import androidx.lifecycle.viewModelScope
import com.dengying.player.ui.UiDeps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [DetailViewModel] 下载任务身份冻结回归测试：解析期间快速换源不得把原下载归属到新源（RISK-06）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelDownloadContextTest {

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

    private lateinit var kv: MemoryKv
    private val createdVms = mutableListOf<DetailViewModel>()
    private val createdRepos = mutableListOf<com.dengying.player.data.source.SourceRepository>()
    private var testMainDispatcher: TestDispatcher? = null

    @BeforeTest
    fun setUp() {
        DownloadStorage.init(System.getProperty("java.io.tmpdir") + "/dengy-detail-dload-test")
        DownloadStorage.deleteAll()
        kv = MemoryKv()
        DownloadCenter.clearAll()
        DownloadCenter.init(kv)
    }

    @AfterTest
    fun tearDown() {
        val scheduler = testMainDispatcher?.scheduler
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking {
            createdVms.forEach { vm ->
                val job = vm.viewModelScope.coroutineContext.job
                job.cancel()
                withTimeoutOrNull(5_000L) {
                    while (!job.isCompleted) {
                        scheduler?.runCurrent()
                        delay(10)
                    }
                }
            }
            createdRepos.forEach { it.releaseAltSearch(null) }
        }
        testMainDispatcher = null
        createdVms.clear()
        createdRepos.clear()
        DownloadCenter.clearAll()
        DownloadStorage.deleteAll()
        Dispatchers.resetMain()
    }

    @Test
    fun switchingSourceDuringResolveKeepsOriginalSourceAndVodId() = runBlocking {
        val mainDispatcher = StandardTestDispatcher()
        testMainDispatcher = mainDispatcher
        Dispatchers.setMain(mainDispatcher)

        val store = Store(kv).also { it.init() }
        val repo = SourceRepository()
        val pageCache = PageCache(kv)
        val detailCache = LruCache<String, VideoItem>(16)
        val altCache = LruCache<String, List<AltItem>>(16)

        val itemA = VideoItem(
            vod_id = 1001L,
            vod_name = "测试剧集",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$https://source-a.test/ep1.mp4",
            _source = "baofeng",
        )
        val itemB = VideoItem(
            vod_id = 2002L,
            vod_name = "测试剧集",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$https://source-b.test/ep1.mp4",
            _source = "lzi",
        )
        detailCache.put(UiDeps.detailCacheKey("baofeng", 1001L), itemA)
        detailCache.put(UiDeps.detailCacheKey("lzi", 2002L), itemB)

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

        val resolveStarted = CompletableDeferred<Pair<String, Long>>()
        val releaseResolve = CompletableDeferred<Unit>()
        val vm = DetailViewModel(
            vodId = 1001L,
            source = "baofeng",
            name = "测试剧集",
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
        vm.resolveDownloadForTest = { src, vod, _ ->
            resolveStarted.complete(src to vod)
            releaseResolve.await()
            "https://source-a.test/resolved-ep1.mp4" to ""
        }

        mainDispatcher.scheduler.runCurrent()
        assertTrue(
            withTimeoutOrNull(3_000L) {
                while (vm.state.lines.isEmpty()) {
                    mainDispatcher.scheduler.runCurrent()
                    delay(10)
                }
                true
            } == true,
            "详情应从缓存加载出剧集列表",
        )

        // 1. 在源 baofeng / vodId=1001 上点击下载第 1 集
        vm.downloadEpisode(0)
        mainDispatcher.scheduler.runCurrent()
        val resolvedTarget = withTimeoutOrNull(2_000L) { resolveStarted.await() }
        assertEquals("baofeng" to 1001L, resolvedTarget)

        // 2. 解析尚未返回时立即切换到另一源 lzi / vodId=2002
        vm.switchToSource(AltItem("lzi", "量子资源", 2002L, "测试剧集"))
        mainDispatcher.scheduler.runCurrent()
        assertEquals("lzi", vm.state.sourceKey)

        // 3. 放行原解析，入队任务必须归属最初的 baofeng / 1001，而不是 lzi / 2002
        releaseResolve.complete(Unit)
        assertTrue(
            withTimeoutOrNull(3_000L) {
                while (DownloadCenter.snapshot().isEmpty()) {
                    mainDispatcher.scheduler.runCurrent()
                    delay(10)
                }
                true
            } == true,
            "解析完成后应成功入队下载任务",
        )
        val enqueued = DownloadCenter.snapshot().first()
        assertEquals("baofeng", enqueued.source, "下载任务来源必须锁定为发起时的源")
        assertEquals(1001L, enqueued.vodId, "下载任务 vodId 必须锁定为发起时的影片 ID")
        assertEquals(0, enqueued.episodeIndex)
    }
}

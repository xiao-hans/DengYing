package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.PlaybackSession
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.ui.pages.DiscoverReturnController
import com.dengying.player.ui.pages.DiscoverReturnHandoff
import com.dengying.player.ui.pages.DiscoverUrlCache
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.player.PlayerListener
import com.dengying.player.ui.UiDeps
import androidx.lifecycle.viewModelScope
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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** 校验详情页内嵌与全屏共用状态机在暂停、暂停态拖动进度条及再次点击恢复时的 `isPlaying` 一致性。 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelPauseStateTest {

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

    private class Media3LikeEngine(
        private val events: MutableList<String>? = null,
        private val tag: String = "",
    ) : PlayerEngine {
        private val listeners = mutableListOf<PlayerListener>()
        private var ready = false
        var setMediaCount = 0
            private set
        override var currentUrl: String? = null
            private set
        override var currentPosition: Long = 0L
        override var duration: Long = 2_400_000L
        override var isPlaying: Boolean = false
            private set
        override var playWhenReady: Boolean = false
            private set

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            setMediaCount++
            currentUrl = url
            currentPosition = startPositionMs
            ready = false
            isPlaying = false
        }

        override fun play() {
            events?.add("$tag-play")
            playWhenReady = true
            if (ready && !isPlaying) {
                isPlaying = true
                listeners.toList().forEach { it.onPlaying() }
            }
        }

        override fun pause() {
            events?.add("$tag-pause")
            val wasPlaying = isPlaying
            playWhenReady = false
            isPlaying = false
            if (wasPlaying) {
                listeners.toList().forEach { it.onPaused() }
            }
        }

        override fun seekTo(positionMs: Long) {
            currentPosition = positionMs
        }

        override fun setSpeed(speed: Float) = Unit
        override fun release() {
            listeners.clear()
        }

        override fun addListener(listener: PlayerListener) {
            listeners += listener
        }

        override fun removeListener(listener: PlayerListener) {
            listeners -= listener
        }

        override fun viewHandle(): Any? = null

        fun emitReady(durationMs: Long) {
            ready = true
            duration = durationMs
            listeners.toList().forEach { it.onReady(durationMs) }
            if (playWhenReady && !isPlaying) {
                isPlaying = true
                listeners.toList().forEach { it.onPlaying() }
            }
        }

        fun emitBuffering(active: Boolean) {
            listeners.toList().forEach { it.onBuffering(active) }
        }
    }

    private class Host(private val eng: Media3LikeEngine) : PlayerEngineHost {
        override fun engine(): PlayerEngine = eng
        override fun peek(): PlayerEngine = eng
        private var surfaces = 0
        var activeCalls = 0
            private set
        var inactiveCalls = 0
            private set
        override fun surfaceActive() {
            surfaces++
            activeCalls++
        }
        override fun surfaceInactive() {
            if (surfaces > 0) surfaces--
            inactiveCalls++
            if (surfaces == 0) eng.pause()
        }
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = surfaces
    }

    private class DualHost(
        private val main: Media3LikeEngine,
        private val preview: Media3LikeEngine,
    ) : PlayerEngineHost {
        override fun engine(): PlayerEngine = main
        override fun peek(): PlayerEngine = main
        override fun previewEngine(): PlayerEngine = preview
        override fun previewEngineIfAny(): PlayerEngine = preview
        override fun surfaceActive() {}
        override fun surfaceInactive() {}
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = 0
    }

    private val createdVms = mutableListOf<DetailViewModel>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        runBlocking {
            createdVms.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
            createdVms.clear()
        }
        PlaybackSession.stop()
        PlaybackSession.cancelProgressTickerForTest()
        Dispatchers.resetMain()
    }

    private fun createDetailVm(): Pair<DetailViewModel, Media3LikeEngine> {
        val kv = MemoryKv()
        val store = Store(kv).also { kotlinx.coroutines.runBlocking { it.init() } }
        val repo = SourceRepository()
        val pageCache = PageCache(kv)
        val detailCache = LruCache<String, VideoItem>(16)
        val altCache = LruCache<String, List<AltItem>>(16)
        val item = VideoItem(
            vod_id = 47014L,
            vod_name = "第二个信号",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$https://jyzy.test/ep1.m3u8",
            _source = "jyzy",
        )
        detailCache.put(UiDeps.detailCacheKey("jyzy", 47014L), item)

        val engine = Media3LikeEngine()
        val host = Host(engine)
        PlaybackSession.init(host)
        PlaybackSession.cancelProgressTickerForTest()

        val deps = object : UiDeps {
            override val sources = repo
            override val store = store
            override val pageCache = pageCache
            override val engineHost = host
            override val castController = NoopCastController
            override val isDebug = false
            override val altSourceCache = altCache
            override val detailCache = detailCache
        }

        val vm = DetailViewModel(
            vodId = 47014L,
            source = "jyzy",
            name = "第二个信号",
            pic = "",
            vodUri = "",
            resumeEpisode = -1,
            autoPlayRequested = true,
            repo = repo,
            store = store,
            engineHost = host,
            deps = deps,
        )
        createdVms += vm
        PlaybackSession.play(
            repo = repo,
            rawUrl = "https://jyzy.test/ep1.m3u8",
            title = "第二个信号",
            vodName = "第二个信号",
            vodId = 47014L,
            source = "jyzy",
            vodUri = "",
            episodeIndex = 0,
            episodeName = "第1集",
            preResolved = "https://jyzy.test/ep1.m3u8",
        )
        vm.attachInlineSurface()
        return vm to engine
    }

    @Test
    fun playInlineRegistersSurfaceActiveBeforeDiscoverDispose() {
        val calls = mutableListOf<String>()
        val kv = MemoryKv()
        val store = Store(kv).also { kotlinx.coroutines.runBlocking { it.init() } }
        val repo = SourceRepository()
        val pageCache = PageCache(kv)
        val detailCache = LruCache<String, VideoItem>(16)
        val altCache = LruCache<String, List<AltItem>>(16)
        val item = VideoItem(
            vod_id = 47015L,
            vod_name = "未预加载测试片",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$https://jyzy.test/ep1.m3u8",
            _source = "jyzy",
        )
        detailCache.put(UiDeps.detailCacheKey("jyzy", 47015L), item)
        com.dengying.player.ui.pages.DiscoverUrlCache.put(
            com.dengying.player.ui.pages.DiscoverUrlCache.key("jyzy", 47015L, 0),
            "https://jyzy.test/ep1.m3u8",
            "",
            false,
        )
        val engine = Media3LikeEngine()
        val host = Host(engine)
        host.surfaceActive()
        PlaybackSession.init(host)
        PlaybackSession.cancelProgressTickerForTest()
        val deps = object : UiDeps {
            override val sources = repo
            override val store = store
            override val pageCache = pageCache
            override val engineHost = host
            override val castController = NoopCastController
            override val isDebug = false
            override val altSourceCache = altCache
            override val detailCache = detailCache
        }
        calls += "before-construct"
        val vm = DetailViewModel(
            vodId = 47015L,
            source = "jyzy",
            name = "未预加载测试片",
            pic = "",
            vodUri = "",
            resumeEpisode = -1,
            autoPlayRequested = false,
            repo = repo,
            store = store,
            engineHost = host,
            deps = deps,
        )
        createdVms += vm
        calls += "after-construct stateEps=${vm.currentEps().size} surfaceCalls=${host.activeCalls}"

        vm.playInline(0)
        calls += "after-play surfaceCalls=${host.activeCalls}"

        assertTrue(host.activeCalls >= 1, "playInline 起播前必须立即登记详情页 surface; calls=$calls")
        assertTrue(host.surfaceCount() >= 1)

        host.surfaceInactive()

        assertTrue(host.surfaceCount() >= 1, "DiscoverPane.onDispose 抵消 Discover 的 surface 后，详情页登记必须保留")
        assertTrue(engine.playWhenReady, "Discover 注销后详情页主引擎必须保持起播请求")
        engine.emitReady(2_400_000L)
        assertTrue(engine.isPlaying, "Discover 注销不得冻结详情页新起播的 main 引擎")
    }

    @Test
    fun pauseThenSeekKeepsPlayIconAndCanResumeInInlineAndFullscreen() {
        val (vm, engine) = createDetailVm()
        engine.emitReady(2_780_416L)
        assertTrue(vm.inlineState.isPlaying, "起播就绪后应为播放态")

        // 详情页小窗点击暂停
        vm.toggleInlinePlay()
        assertFalse(vm.inlineState.isPlaying, "点击暂停后底部按钮应切为播放图标")
        assertFalse(engine.playWhenReady)

        // 暂停态拖动进度条，触发缓冲与再次就绪
        vm.seekInline(978_988L)
        engine.emitBuffering(true)
        engine.emitReady(2_780_416L)
        engine.emitBuffering(false)

        assertFalse(vm.inlineState.isPlaying, "暂停态 seek 触发 onReady 后不得变回暂停图标")
        assertEquals(978_988L, vm.inlineState.curTime, "暂停态 seek 后进度不得回弹")

        // 切到详情页全屏形态，暂停态与恢复均应正常
        vm.enterScreenFullscreen()
        assertFalse(vm.inlineState.isPlaying, "进入详情页全屏后仍应保持暂停态")

        vm.toggleInlinePlay()
        assertTrue(vm.inlineState.isPlaying, "暂停态再次点击应恢复播放，不得死锁")
        assertTrue(engine.isPlaying)
    }

    @Test
    fun pauseWhileBufferingUpdatesUiImmediatelyAndStaysPausedOnReady() {
        val (vm, engine) = createDetailVm()
        assertFalse(engine.isPlaying)
        assertTrue(engine.playWhenReady)

        // 缓冲期直接点暂停
        vm.toggleInlinePlay()
        assertFalse(engine.playWhenReady)
        assertFalse(vm.inlineState.isPlaying)

        // 缓冲完成后就绪不应把图标翻回暂停图标
        engine.emitReady(2_780_416L)
        assertFalse(vm.inlineState.isPlaying, "缓冲期暂停后 onReady 不得显示正在播放")
    }

    @Test
    fun toggleInlinePlayResumePausesActivePreviewEngine() {
        val events = mutableListOf<String>()
        val kv = MemoryKv()
        val store = Store(kv).also { kotlinx.coroutines.runBlocking { it.init() } }
        val repo = SourceRepository()
        val pageCache = PageCache(kv)
        val detailCache = LruCache<String, VideoItem>(16)
        val altCache = LruCache<String, List<AltItem>>(16)
        val item = VideoItem(
            vod_id = 47014L,
            vod_name = "第二个信号",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$https://jyzy.test/ep1.m3u8",
            _source = "jyzy",
        )
        detailCache.put(UiDeps.detailCacheKey("jyzy", 47014L), item)

        val main = Media3LikeEngine(events, "main")
        val preview = Media3LikeEngine(events, "preview")
        val host = DualHost(main, preview)
        PlaybackSession.init(host)
        PlaybackSession.cancelProgressTickerForTest()

        val deps = object : UiDeps {
            override val sources = repo
            override val store = store
            override val pageCache = pageCache
            override val engineHost = host
            override val castController = NoopCastController
            override val isDebug = false
            override val altSourceCache = altCache
            override val detailCache = detailCache
        }

        val vm = DetailViewModel(
            vodId = 47014L,
            source = "jyzy",
            name = "第二个信号",
            pic = "",
            vodUri = "",
            resumeEpisode = -1,
            autoPlayRequested = true,
            repo = repo,
            store = store,
            engineHost = host,
            deps = deps,
        )
        createdVms += vm
        PlaybackSession.play(
            repo = repo,
            rawUrl = "https://jyzy.test/ep1.m3u8",
            title = "第二个信号",
            vodName = "第二个信号",
            vodId = 47014L,
            source = "jyzy",
            vodUri = "",
            episodeIndex = 0,
            episodeName = "第1集",
            preResolved = "https://jyzy.test/ep1.m3u8",
        )
        vm.attachInlineSurface()

        main.emitReady(2_400_000L)
        assertTrue(main.isPlaying, "主引擎就绪后应在播放")
        // 详情页内嵌点击暂停，切回 resume 分支
        vm.toggleInlinePlay()
        assertFalse(vm.inlineState.isPlaying)
        assertFalse(main.playWhenReady)

        // 预览引擎处于播放态
        preview.play()
        preview.emitReady(2_400_000L)
        assertTrue(preview.isPlaying)
        events.clear()

        vm.toggleInlinePlay()

        assertFalse(preview.isPlaying, "恢复内嵌播放前必须暂停仍在播放的预览引擎")
        assertFalse(preview.playWhenReady)
        assertTrue(main.playWhenReady || main.isPlaying, "主引擎应恢复播放")
        val previewPauseIdx = events.indexOf("preview-pause")
        val mainPlayIdx = events.indexOf("main-play")
        assertTrue(previewPauseIdx >= 0, "预览引擎必须收到 pause；events=$events")
        assertTrue(mainPlayIdx > previewPauseIdx, "必须先暂停预览引擎再恢复主引擎；events=$events")
    }

    private class DiscoverFixture(
        val vm: DetailViewModel,
        val main: Media3LikeEngine,
        val preview: Media3LikeEngine,
        val episodeUrl: String,
        val awaiting: Boolean,
    )

    private fun createDiscoverFixture(
        vodId: Long = 47014L,
        source: String = "jyzy",
        awaiting: Boolean = true,
        stalePreviewUrl: String = "https://jyzy.test/stale.m3u8",
    ): DiscoverFixture {
        val kv = MemoryKv()
        val store = Store(kv).also { kotlinx.coroutines.runBlocking { it.init() } }
        val repo = SourceRepository()
        val pageCache = PageCache(kv)
        val detailCache = LruCache<String, VideoItem>(16)
        val altCache = LruCache<String, List<AltItem>>(16)
        val episodeUrl = "https://jyzy.test/ep1.m3u8"
        val item = VideoItem(
            vod_id = vodId,
            vod_name = "第二个信号",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$$episodeUrl#第2集\$https://jyzy.test/ep2.m3u8",
            _source = source,
        )
        detailCache.put(UiDeps.detailCacheKey(source, vodId), item)
        DiscoverUrlCache.put(DiscoverUrlCache.key(source, vodId, 0), episodeUrl, "", false)

        val main = Media3LikeEngine()
        val preview = Media3LikeEngine()
        preview.setMedia(stalePreviewUrl, "", 0L)
        val host = DualHost(main, preview)
        PlaybackSession.init(host)
        PlaybackSession.cancelProgressTickerForTest()
        if (awaiting) DiscoverReturnController().begin(vodId, source, 0, 1L)

        val deps = object : UiDeps {
            override val sources = repo
            override val store = store
            override val pageCache = pageCache
            override val engineHost = host
            override val castController = NoopCastController
            override val isDebug = false
            override val altSourceCache = altCache
            override val detailCache = detailCache
        }
        val vm = DetailViewModel(
            vodId = vodId,
            source = source,
            name = "第二个信号",
            pic = "",
            vodUri = "",
            resumeEpisode = -1,
            autoPlayRequested = true,
            repo = repo,
            store = store,
            engineHost = host,
            deps = deps,
        )
        createdVms += vm
        return DiscoverFixture(vm, main, preview, episodeUrl, awaiting)
    }

    private fun DiscoverFixture.emitReady() {
        preview.emitReady(2_400_000L)
    }

    @Test
    fun discoverUnresolvedCardPlaysOnPreviewAndDetaches() {
        val fixture = createDiscoverFixture()
        fixture.vm.playInline(0)

        assertTrue(PlaybackSession.engineOrNull() === fixture.preview)
        assertEquals(0, fixture.main.setMediaCount)
        assertEquals(fixture.episodeUrl, fixture.preview.currentUrl)
        assertFalse(PlaybackSession.currentState().adoptedPreview)
    }

    @Test
    fun releaseInlineKeepsPreviewPlayingForUnresolvedCard() = runBlocking {
        val fixture = createDiscoverFixture()
        fixture.vm.playInline(0)
        fixture.emitReady()
        assertTrue(fixture.preview.isPlaying)

        fixture.vm.releaseInline()

        assertTrue(fixture.preview.isPlaying)
        assertEquals(true, DiscoverReturnHandoff.payload.value?.keptPlaying)
        assertFalse(PlaybackSession.currentState().hasSession)
    }

    @Test
    fun releaseInlinePausedReturnDoesNotKeepPlaying() = runBlocking {
        val fixture = createDiscoverFixture()
        fixture.vm.playInline(0)
        fixture.emitReady()
        fixture.vm.pauseInline()
        assertFalse(fixture.preview.isPlaying)

        fixture.vm.releaseInline()

        assertFalse(fixture.preview.isPlaying)
        assertEquals(false, DiscoverReturnHandoff.payload.value?.keptPlaying)
        assertEquals(true, DiscoverReturnHandoff.payload.value?.hasMedia)
        assertEquals(false, DiscoverReturnHandoff.payload.value?.wasPlaying)
    }

    @Test
    fun releaseInlineOtherEpisodeDoesNotKeepPlaying() = runBlocking {
        val fixture = createDiscoverFixture()
        fixture.vm.playInline(0)
        fixture.emitReady()
        fixture.vm.playInline(1)
        fixture.emitReady()

        fixture.vm.releaseInline()

        assertEquals(false, DiscoverReturnHandoff.payload.value?.keptPlaying)
        assertEquals(1, DiscoverReturnHandoff.payload.value?.episodeIndex)
        assertFalse(fixture.preview.isPlaying)
    }

    @Test
    fun nonDiscoverEntryNeverUsesPreviewEngine() {
        val fixture = createDiscoverFixture(awaiting = false)
        fixture.vm.playInline(0)

        assertTrue(PlaybackSession.engineOrNull() === fixture.main)
        assertEquals(fixture.episodeUrl, fixture.main.currentUrl)
        assertNotEquals(fixture.episodeUrl, fixture.preview.currentUrl)
    }
}

package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.playback.PlaybackSession
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.platform.KeyValueStore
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

    private class Media3LikeEngine : PlayerEngine {
        private val listeners = mutableListOf<PlayerListener>()
        private var ready = false
        override var currentUrl: String? = null
            private set
        override var currentPosition: Long = 0L
        override var duration: Long = 2_400_000L
        override var isPlaying: Boolean = false
            private set
        override var playWhenReady: Boolean = false
            private set

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            currentUrl = url
            currentPosition = startPositionMs
            ready = false
            isPlaying = false
        }

        override fun play() {
            playWhenReady = true
            if (ready && !isPlaying) {
                isPlaying = true
                listeners.toList().forEach { it.onPlaying() }
            }
        }

        override fun pause() {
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
        override fun surfaceActive() = Unit
        override fun surfaceInactive() = Unit
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = 1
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
            autoPlayRequested = false,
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
}

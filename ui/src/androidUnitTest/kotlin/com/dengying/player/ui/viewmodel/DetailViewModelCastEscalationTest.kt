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
import androidx.lifecycle.viewModelScope
import com.dengying.player.player.PlayerListener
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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 投屏升级跳转播放页时全屏状态延迟收敛的回归测试：
 * 点击投屏时必须先保持详情页全屏态，直到导航离开触发 `clearInlineUi()`（`ON_STOP`）再收敛回内嵌态，
 * 避免跳入横屏播放页前先被 `ConsumePortraitOrientation()` 闪转成竖屏。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelCastEscalationTest {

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

    private class FakeEngine : PlayerEngine {
        private val listeners = mutableListOf<PlayerListener>()
        override var currentUrl: String? = null
            private set
        override var currentPosition: Long = 0L
        override var duration: Long = 2_400_000L
        override var isPlaying: Boolean = false
            private set

        override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
            currentUrl = url
            currentPosition = startPositionMs
        }

        override fun play() {
            isPlaying = true
            listeners.toList().forEach { it.onPlaying() }
        }

        override fun pause() {
            isPlaying = false
            listeners.toList().forEach { it.onPaused() }
        }

        override fun seekTo(positionMs: Long) {
            currentPosition = positionMs
        }

        override fun setSpeed(speed: Float) {}
        override fun release() {
            listeners.clear()
            currentUrl = null
        }

        override fun addListener(listener: PlayerListener) {
            listeners += listener
        }

        override fun removeListener(listener: PlayerListener) {
            listeners -= listener
        }

        override fun viewHandle(): Any? = null

        fun emitReady(durationMs: Long) {
            duration = durationMs
            listeners.toList().forEach { it.onReady(durationMs) }
        }
    }

    private class FakeEngineHost(private val eng: FakeEngine) : PlayerEngineHost {
        override fun engine(): PlayerEngine = eng
        override fun peek(): PlayerEngine = eng
        override fun surfaceActive() = Unit
        override fun surfaceInactive() = Unit
        override fun forceRelease() = Unit
        override fun surfaceCount(): Int = 1
    }

    private val createdVms = mutableListOf<DetailViewModel>()
    private val createdRepos = mutableListOf<com.dengying.player.data.source.SourceRepository>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        runBlocking {
            createdVms.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
            createdRepos.forEach { it.releaseAltSearch(null) }
        }
        createdVms.clear()
        createdRepos.clear()
        CastOpenIntent.clear()
        PlaybackSession.stop()
        PlaybackSession.cancelProgressTickerForTest()
        Dispatchers.resetMain()
    }

    private fun createDetailVm(): Pair<DetailViewModel, FakeEngine> {
        val kv = MemoryKv()
        val store = Store(kv).also { kotlinx.coroutines.runBlocking { it.init() } }
        val repo = SourceRepository()
        val pageCache = PageCache(kv)
        val detailCache = LruCache<String, VideoItem>(16)
        val altCache = LruCache<String, List<AltItem>>(16)
        val item = VideoItem(
            vod_id = 47014L,
            vod_name = "仙逆",
            vod_play_from = "线路1",
            vod_play_url = "第1集\$https://jyzy.test/ep1.m3u8",
            _source = "jyzy",
        )
        detailCache.put(UiDeps.detailCacheKey("jyzy", 47014L), item)

        val engine = FakeEngine()
        val host = FakeEngineHost(engine)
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
            name = "仙逆",
            pic = "",
            vodUri = "",
            resumeEpisode = -1,
            autoPlayRequested = false,
            repo = repo,
            store = store,
            engineHost = host,
            deps = deps,
        )
        createdRepos += repo
        createdVms += vm
        PlaybackSession.play(
            repo = repo,
            rawUrl = "https://jyzy.test/ep1.m3u8",
            title = "仙逆",
            vodName = "仙逆",
            vodId = 47014L,
            source = "jyzy",
            vodUri = "",
            episodeIndex = 0,
            episodeName = "第1集",
            preResolved = "https://jyzy.test/ep1.m3u8",
        )
        engine.emitReady(2_400_000L)
        vm.enterScreenFullscreen()
        return vm to engine
    }

    @Test
    fun openPlayerForCastKeepsFullscreenUntilPageLeavesAndClearsOnStop() {
        val (vm, _) = createDetailVm()
        assertTrue(vm.screenOnlyFullscreen, "前提：进入详情全屏")

        vm.openPlayerForCast()

        assertNotNull(vm.pendingPlayerRoute, "应生成跳转播放页路由")
        val intent = CastOpenIntent.take()
        assertNotNull(intent, "应记录进入播放页自动展开投屏面板的意图")
        assertEquals(47014L, intent.vodId)
        assertTrue(
            vm.screenOnlyFullscreen,
            "跳转路由刚发出、尚未离屏时不得同步退出全屏，否则会先触发竖屏锁再转横屏",
        )

        vm.clearInlineUi()
        assertFalse(vm.screenOnlyFullscreen, "页面离屏触发 ON_STOP 后应收敛回内嵌态")
    }

    @Test
    fun clearInlineUiWithoutCastEscalationPreservesFullscreen() {
        val (vm, _) = createDetailVm()
        assertTrue(vm.screenOnlyFullscreen)

        vm.clearInlineUi()
        assertTrue(vm.screenOnlyFullscreen, "普通退后台（非投屏升级）不应破坏全屏态")
    }

    @Test
    fun openPlayerForCastDeferredExitAlsoClearsOnResumeFallback() {
        val (vm, _) = createDetailVm()
        assertTrue(vm.screenOnlyFullscreen)

        vm.openPlayerForCast()
        vm.consumePlayerRoute()
        assertTrue(vm.screenOnlyFullscreen)

        vm.consumeDeferredFullscreenExit()
        assertFalse(vm.screenOnlyFullscreen, "恢复到前台时若未经过 ON_STOP，ON_RESUME 兜底也应收敛全屏态")
    }
}

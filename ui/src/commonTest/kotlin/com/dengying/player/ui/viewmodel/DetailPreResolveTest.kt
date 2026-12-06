package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.ui.pages.UrlCacheStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DetailPreResolveTest {

    @Test
    fun hasPlayableCachedDetail_requiresNonBlankPlayUrl() {
        assertFalse(hasPlayableCachedDetail(null))
        assertFalse(hasPlayableCachedDetail(VideoItem(vod_id = 1L, vod_name = "无播放地址", vod_play_url = null)))
        assertFalse(hasPlayableCachedDetail(VideoItem(vod_id = 1L, vod_name = "空播放地址", vod_play_url = "   ")))
        assertTrue(
            hasPlayableCachedDetail(
                VideoItem(
                    vod_id = 1L,
                    vod_name = "完整条目",
                    vod_play_url = "第01集\$https://cdn.example/1.m3u8",
                ),
            ),
        )
    }

    @Test
    fun preResolveSlot_reusesUrlCacheWhenDefaultLineAndSkipsWhenUserPickedLine() = runTest {
        val cache = UrlCacheStore()
        cache.put(UrlCacheStore.key("jyzy", 100L, 0), "https://cdn.example/cached.m3u8", "h", previewOnly = false)

        val slot = PreResolveSlot(cache)
        var calls = 0

        // 默认线路：命中缓存，0 网络调用
        slot.start(
            scope = this,
            source = "jyzy",
            vodId = 100L,
            episodeIdx = 0,
            cacheEligible = true,
        ) {
            calls++
            "https://cdn.example/net.m3u8" to ""
        }
        assertEquals(0, calls)
        assertEquals("https://cdn.example/cached.m3u8" to "h", slot.readyFor(0))

        // 手动切线后：绕过第 0 集缓存，重新解析且不污染缓存
        slot.invalidate()
        slot.start(
            scope = this,
            source = "jyzy",
            vodId = 100L,
            episodeIdx = 0,
            cacheEligible = false,
        ) {
            calls++
            "https://cdn.example/line2.m3u8" to ""
        }
        runCurrent()
        assertEquals(1, calls)
        assertEquals("https://cdn.example/line2.m3u8" to "", slot.readyFor(0))
        assertEquals("https://cdn.example/cached.m3u8", cache.get(UrlCacheStore.key("jyzy", 100L, 0))?.url)
    }

    @Test
    fun preResolveSlot_awaitsInflightWithoutDuplicateResolve() = runTest {
        val cache = UrlCacheStore()
        val slot = PreResolveSlot(cache)
        val gate = CompletableDeferred<Pair<String, String>>()
        var calls = 0

        slot.start(
            scope = this,
            source = "jyzy",
            vodId = 200L,
            episodeIdx = 0,
            cacheEligible = true,
        ) {
            calls++
            gate.await()
        }
        runCurrent()

        val inflight = slot.activeInFlightFor(0)
        assertNotNull(inflight, "预解析未完成前必须暴露在途 Deferred 供 playInline 复用")
        assertNull(slot.readyFor(0))

        gate.complete("https://cdn.example/ep1.m3u8" to "")
        val awaited = inflight.await()
        runCurrent()

        assertEquals(1, calls, "复用在途预解析后不得重复触发第二次解析")
        assertEquals("https://cdn.example/ep1.m3u8" to "", awaited)
        assertEquals("https://cdn.example/ep1.m3u8", cache.get(UrlCacheStore.key("jyzy", 200L, 0))?.url)
    }

    @Test
    fun preResolveSlot_invalidateDiscardsStaleInflightResult() = runTest {
        val cache = UrlCacheStore()
        val slot = PreResolveSlot(cache)
        val gate = CompletableDeferred<Pair<String, String>>()

        slot.start(
            scope = this,
            source = "jyzy",
            vodId = 300L,
            episodeIdx = 0,
            cacheEligible = true,
        ) {
            gate.await()
        }
        runCurrent()

        // 切源/换线触发作废但不取消（模拟在途慢返回）
        slot.invalidate(cancelInFlight = false)
        gate.complete("https://cdn.example/stale.m3u8" to "")
        runCurrent()

        assertNull(slot.readyFor(0), "作废代际的解析结果不得回填到新槽位")
        assertNull(cache.get(UrlCacheStore.key("jyzy", 300L, 0)), "作废代际的解析结果不得写入进程级缓存")
    }
}

package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.ui.UiDeps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IndexDetailCacheSeedTest {

    private fun card(
        id: Long,
        source: String?,
        name: String = "片$id",
        playUrl: String? = null,
    ): VideoItem =
        VideoItem(
            vod_id = id,
            vod_name = name,
            vod_play_url = playUrl,
            _source = source,
        )

    @Test
    fun seedDetailCacheInto_writesEligibleCategoryItemsAndSkipsInvalidOrDouban() {
        val cache = LruCache<String, VideoItem>(UiDeps.DETAIL_CACHE_MAX)
        val doubanCard = card(1L, "douban_home")
        val shanzhaCard = card(2L, "ah_shanzha")
        val noSourceCard = card(3L, null)
        val zeroIdCard = card(0L, "baofeng")
        val validCard = card(101L, "baofeng", playUrl = "第1集\$https://example.test/101.m3u8")

        seedDetailCacheInto(cache, listOf(doubanCard, shanzhaCard, noSourceCard, zeroIdCard, validCard))

        assertEquals(1, cache.size)
        assertNull(cache.get(UiDeps.detailCacheKey("douban_home", 1L)))
        assertNull(cache.get(UiDeps.detailCacheKey("ah_shanzha", 2L)))
        assertNull(cache.get(UiDeps.detailCacheKey("baofeng", 0L)))
        assertSame(validCard, cache.get(UiDeps.detailCacheKey("baofeng", 101L)))
    }

    @Test
    fun seedDetailCacheInto_preservesRichCachedEntryWhenIncomingLacksPlayUrl() {
        val cache = LruCache<String, VideoItem>(UiDeps.DETAIL_CACHE_MAX)
        val fullDetail = card(
            id = 201L,
            source = "baofeng",
            name = "完整详情",
            playUrl = "第1集\$https://example.test/1.m3u8#第2集\$https://example.test/2.m3u8",
        )
        val key = UiDeps.detailCacheKey("baofeng", 201L)
        cache.put(key, fullDetail)

        // 模拟后台刷新 / PageCache / 推荐页播种回填了一条缺少 vod_play_url 的残缺条目
        val partialFromRefresh = card(id = 201L, source = "baofeng", name = "残缺刷新", playUrl = "")
        seedDetailCacheInto(cache, listOf(partialFromRefresh))

        val after = cache.get(key)
        assertSame(fullDetail, after)
        assertEquals("完整详情", after?.vod_name)
    }

    @Test
    fun selectPrefetchTargets_excludesDoubanAndLetsFirstNineCategoryCardsEnter() {
        val cache = LruCache<String, VideoItem>(UiDeps.DETAIL_CACHE_MAX)
        val doubanCards = (1L..9L).map { card(it, "douban_home") }
        val shanzhaCard = card(50L, "ah_shanzha")
        val categoryCards = (101L..112L).map { card(it, "baofeng", playUrl = "") }
        val all = doubanCards + shanzhaCard + categoryCards

        seedDetailCacheInto(cache, all)
        val targets = selectPrefetchTargets(
            items = all,
            detailCache = cache,
            maxCount = 9,
            isSourceEnabled = { true },
        )

        assertEquals(9, targets.size)
        assertTrue(targets.all { it._source == "baofeng" })
        assertEquals((101L..109L).toList(), targets.map { it.vod_id })
    }

    @Test
    fun selectPrefetchTargets_skipsItemsAlreadyHavingPlayUrlAndKeepsEmptyOnes() {
        val cache = LruCache<String, VideoItem>(UiDeps.DETAIL_CACHE_MAX)
        val alreadyPlayable = card(301L, "baofeng", playUrl = "第1集\$https://example.test/301.m3u8")
        val needsPrefetch1 = card(302L, "tv189", playUrl = null)
        val needsPrefetch2 = card(303L, "lzi", playUrl = "")

        seedDetailCacheInto(cache, listOf(alreadyPlayable, needsPrefetch1, needsPrefetch2))
        val targets = selectPrefetchTargets(
            items = listOf(alreadyPlayable, needsPrefetch1, needsPrefetch2),
            detailCache = cache,
            maxCount = 9,
            isSourceEnabled = { true },
        )

        assertEquals(listOf(302L, 303L), targets.map { it.vod_id })
    }
}

package com.dengying.player.domain.page

import com.dengying.player.core.CAPS_CMS
import com.dengying.player.core.CAPS_SEARCH_ONLY
import com.dengying.player.core.CmsSource
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DetailCacheRulesTest {

    private fun item(name: String, playUrl: String?): VideoItem =
        VideoItem(
            vod_id = 100L,
            vod_name = name,
            vod_play_url = playUrl,
            _source = "jyzy",
        )

    @Test
    fun mergeForCache_oldEmptyNewFull_overwritesWithNew() {
        val oldNull = item("old-null", null)
        val oldBlank = item("old-blank", "   ")
        val incoming = item("new-full", "第1集\$https://example.test/1.m3u8")

        assertSame(incoming, DetailCacheRules.mergeForCache(oldNull, incoming))
        assertSame(incoming, DetailCacheRules.mergeForCache(oldBlank, incoming))
    }

    @Test
    fun mergeForCache_oldFullNewEmpty_keepsOld() {
        val existing = item("old-full", "第1集\$https://example.test/1.m3u8")
        val newNull = item("new-null", null)
        val newEmpty = item("new-empty", "")
        val newBlank = item("new-blank", " \t ")

        assertSame(existing, DetailCacheRules.mergeForCache(existing, newNull))
        assertSame(existing, DetailCacheRules.mergeForCache(existing, newEmpty))
        assertSame(existing, DetailCacheRules.mergeForCache(existing, newBlank))
    }

    @Test
    fun mergeForCache_bothFull_overwritesWithNew() {
        val existing = item("old-full", "第1集\$https://example.test/1.m3u8")
        val incoming = item("new-full", "第1集\$https://example.test/1.m3u8#第2集\$https://example.test/2.m3u8")

        val merged = DetailCacheRules.mergeForCache(existing, incoming)
        assertSame(incoming, merged)
        assertEquals("new-full", merged.vod_name)
    }

    @Test
    fun mergeForCache_bothEmpty_overwritesWithNew() {
        val existing = item("old-empty", "")
        val incoming = item("new-empty", null)

        val merged = DetailCacheRules.mergeForCache(existing, incoming)
        assertSame(incoming, merged)
        assertEquals("new-empty", merged.vod_name)
    }

    @Test
    fun mergeForCache_noExisting_returnsNew() {
        val incomingEmpty = item("first-empty", null)
        val incomingFull = item("first-full", "第1集\$https://example.test/1.m3u8")

        assertSame(incomingEmpty, DetailCacheRules.mergeForCache(null, incomingEmpty))
        assertSame(incomingFull, DetailCacheRules.mergeForCache(null, incomingFull))
    }

    @Test
    fun supportsDetailCache_excludesDoubanAndSearchOnlySources() {
        val douban = CmsSource(
            key = "douban_home",
            name = "豆瓣热榜",
            api = "https://frodo.douban.com",
            speed = 4,
            direct = false,
            enabled = true,
            protocol = SourceProtocol.Douban,
            caps = SourceCaps(search = false, category = false, detail = false, token = false, home = true),
        )
        val doubanWithDetailFlag = douban.copy(
            caps = SourceCaps(search = false, category = false, detail = true, token = false, home = true),
        )
        val searchOnly = CmsSource(
            key = "shanzha",
            name = "山楂",
            api = "https://example.test",
            speed = 5,
            direct = false,
            enabled = true,
            protocol = SourceProtocol.Shanzha,
            caps = CAPS_SEARCH_ONLY,
        )
        val cms = CmsSource(
            key = "jyzy",
            name = "金鹰",
            api = "https://example.test/api.php/provide/vod/",
            speed = 1,
            direct = true,
            enabled = true,
            protocol = SourceProtocol.Cms,
            caps = CAPS_CMS,
        )

        assertFalse(DetailCacheRules.supportsDetailCache(douban))
        assertFalse(DetailCacheRules.supportsDetailCache(doubanWithDetailFlag))
        assertFalse(DetailCacheRules.supportsDetailCache(searchOnly))
        assertTrue(DetailCacheRules.supportsDetailCache(cms))
    }
}

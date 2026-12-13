package com.dengying.player.core

import com.dengying.player.domain.ui.UrlGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Hululu007 MacCMS 编译期数据源清单约束测试。 */
class HululuSourceCatalogTest {

    private val huluSources = CmsSources.ALL.filter { it.key.startsWith("hulu_") && it.protocol == SourceProtocol.Cms }

    @Test
    fun `Hululu 源使用 CMS 协议且全部启用`() {
        assertEquals(11, huluSources.size)
        assertTrue(huluSources.all { it.enabled })
        assertTrue(huluSources.all { it.protocol == SourceProtocol.Cms })
        assertTrue(huluSources.all { it.caps == CAPS_CMS })
        assertTrue(huluSources.all { it.tier == 3 })
        assertTrue(huluSources.filter { it.note?.contains("2026-11-20") == true }.all { it.direct })
        assertTrue(huluSources.filter { it.note?.contains("2026-11-21") == true }.all { !it.direct })
        assertTrue(huluSources.filter { it.note?.contains("2026-12-13") == true }.all { it.direct })
    }

    @Test
    fun `Hululu 源 key 与接口基址唯一`() {
        assertEquals(huluSources.size, huluSources.map { it.key }.toSet().size)
        assertEquals(huluSources.size, huluSources.map { it.api }.toSet().size)
        assertTrue(huluSources.all { it.api.contains("provide/vod") })
        assertTrue(huluSources.all {
            it.note?.contains("2026-11-20") == true ||
                it.note?.contains("2026-11-21") == true ||
                it.note?.contains("2026-12-13") == true
        })
        listOf("hulu_qilin", "hulu_freeok").forEach { key ->
            val entry = huluSources.first { it.key == key }
            assertTrue(entry.api.startsWith("https://"), "$key 应使用 HTTPS")
            assertTrue(UrlGuard.checkPlayUrl(entry.api, emptyList()).allowed, "$key 应通过 UrlGuard")
        }
    }
}

/** Hululu007 直播频道编译期清单约束测试。 */
class HululuLiveCatalogTest {
    @Test
    fun `直播频道清单非空且 key 唯一`() {
        val live = CmsSources.DIRECT
        assertEquals(33, live.size)
        assertEquals(live.size, live.map { it.key }.toSet().size)
        assertTrue(live.all { it.key.startsWith("live_hulu_") })
        assertTrue(live.all { it.url.startsWith("http") && ".m3u8" in it.url })
        listOf(
            "live_hulu_cctv1",
            "live_hulu_cctv13",
            "live_hulu_cgtn",
            "live_hulu_dongfang",
            "live_hulu_beijing",
        ).forEach { key -> assertTrue(live.any { it.key == key }, "$key 应存在") }
        assertEquals(live.size, live.map { it.url }.toSet().size)
        assertTrue(live.all { it.name.isNotBlank() })
        assertTrue(live.all { it.group.isNotBlank() })
        assertTrue(live.all { UrlGuard.checkPlayUrl(it.url, emptyList()).allowed })
        assertTrue(live.none { "_audio.m3u8" in it.url })
        assertTrue(live.none { "cdrm" in it.url.lowercase() })
        listOf(
            "live_hulu_cgtn",
            "live_hulu_zhejiang",
            "live_hulu_guangdong",
            "live_hulu_heilongjiang",
            "live_hulu_yanbian",
            "live_hulu_cctvplus1",
            "live_hulu_cctvplus2",
            "live_hulu_cgtn_biz",
            "live_hulu_cgtn_doc",
            "live_hulu_hlj_dushi",
            "live_hulu_hlj_wenti",
            "live_hulu_changli",
        ).forEach { key ->
            val entry = live.first { it.key == key }
            assertTrue(entry.url.startsWith("https://"), "$key 应使用 HTTPS")
            assertTrue(UrlGuard.checkPlayUrl(entry.url, emptyList()).allowed, "$key 应通过 UrlGuard")
        }
    }
}

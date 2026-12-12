package com.dengying.player.domain.playback

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** HLS 后台清晰度变体清单判据测试，覆盖 [HlsVariants.wantsVariants] 与 [HlsVariants.isStale] 的边界条件。 */
class HlsVariantsBackgroundTest {

    @Test
    fun m3u8SuffixIsWanted() {
        assertTrue(HlsVariants.wantsVariants("https://a.example/x/master.m3u8", fromSource = false))
    }

    @Test
    fun m3u8SuffixIsWantedIgnoringCase() {
        assertTrue(HlsVariants.wantsVariants("https://a.example/x/master.M3U8", fromSource = false))
    }

    @Test
    fun queryStringDoesNotHideTheSuffix() {
        assertTrue(
            HlsVariants.wantsVariants(
                "https://a.example/x/master.m3u8?sign=abc&=123",
                fromSource = false,
            )
        )
    }

    @Test
    fun mp4IsNotWanted() {
        assertFalse(HlsVariants.wantsVariants("https://a.example/x/video.mp4", fromSource = false))
    }

    @Test
    fun suffixLookalikeIsNotWanted() {
        assertFalse(HlsVariants.wantsVariants("https://a.example/x/master.m3u8x", fromSource = false))
    }

    @Test
    fun fromSourceAlwaysWants() {
        assertTrue(HlsVariants.wantsVariants("https://a.example/content.php?id=88", fromSource = true))
    }

    @Test
    fun emptyUrlIsNotWanted() {
        assertFalse(HlsVariants.wantsVariants("", fromSource = false))
    }

    @Test
    fun sameUrlIsNotStale() {
        assertFalse(HlsVariants.isStale("https://a/x.m3u8", "https://a/x.m3u8"))
    }

    @Test
    fun changedUrlIsStale() {
        assertTrue(HlsVariants.isStale("https://a/ep1.m3u8", "https://a/ep2.m3u8"))
    }

    @Test
    fun queryOnlyDifferenceIsStale() {
        assertTrue(HlsVariants.isStale("https://a/x.m3u8?ep=1", "https://a/x.m3u8?ep=2"))
    }

    @Test
    fun emptiedUrlIsStale() {
        assertTrue(HlsVariants.isStale("https://a/x.m3u8", ""))
    }
}

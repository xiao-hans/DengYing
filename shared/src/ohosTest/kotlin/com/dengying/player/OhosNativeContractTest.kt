package com.dengying.player

import com.dengying.player.data.download.DownloadStorage
import com.dengying.player.data.net.HttpHeaderCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 鸿蒙原生平台契约测试，随 `ohosArm64Test` / `ohosX64Test` 编译验证鸿蒙端 API 与存储不变式（IMP-06）。 */
class OhosNativeContractTest {

    @Test
    fun httpHeaderCodecMergesDuplicateHeadersWithSemicolon() {
        val raw = "Content-Type: video/mp4\nSet-Cookie: a=1\nSet-Cookie: b=2\nETag: \"v1\""
        val decoded = HttpHeaderCodec.decode(raw)
        assertEquals("video/mp4", decoded["content-type"])
        assertEquals("a=1; b=2", decoded["set-cookie"])
        assertEquals("\"v1\"", decoded["etag"])
    }

    @Test
    fun downloadStorageRejectsTraversalAndMissingSourceRename() {
        assertTrue(DownloadStorage.supported)
        assertFalse(DownloadStorage.writeBytes("../escape.bin", byteArrayOf(1, 2)))
        assertFalse(DownloadStorage.appendBytes("/abs/path.bin", byteArrayOf(1, 2)))
        assertFalse(DownloadStorage.rename("../a", "b"))
    }
}

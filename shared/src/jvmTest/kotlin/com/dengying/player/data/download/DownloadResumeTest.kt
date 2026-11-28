package com.dengying.player.data.download

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadResumeTest {
    @BeforeTest
    fun setUp() {
        DownloadStorage.init(System.getProperty("java.io.tmpdir") + "/dengy-resume-test")
        DownloadStorage.deleteAll()
    }

    @AfterTest
    fun tearDown() {
        DownloadStorage.deleteAll()
    }

    @Test
    fun resumeMetaRoundTrip() {
        val dir = "resume_task"
        assertTrue(DownloadStorage.writeBytes("$dir/part.bin", "partial".encodeToByteArray()))
        val meta = DownloadResumeMeta(
            resolvedUrl = "https://e.test/movie.mp4",
            headers = mapOf("Referer" to "https://e.test/"),
            etag = "\"abc\"",
            lastModified = "Mon, 01 Jan 2024 00:00:00 GMT",
            expectedTotalBytes = 2048L,
        )
        assertTrue(DownloadResumeStore.writeResume(dir, meta))
        assertEquals(meta, DownloadResumeStore.readResume(dir))
        assertEquals("partial", DownloadStorage.readHead("$dir/part.bin", 32)?.decodeToString())
    }

    @Test
    fun hlsPlanRoundTripAndStructureKey() {
        val dir = "hls_task"
        val plan = DownloadHlsPlanData(
            variantUrl = "https://e.test/master.m3u8",
            localPlaylist = "index.m3u8",
            resources = listOf(
                DownloadHlsResource("seg0.ts", "https://e.test/0.ts", 5.0),
                DownloadHlsResource("seg1.ts", "https://e.test/1.ts", 5.0),
            ),
        )
        assertTrue(DownloadResumeStore.writeHlsPlan(dir, plan))
        val restored = DownloadResumeStore.readHlsPlan(dir)
        assertEquals(plan, restored)
        assertEquals(plan.structureKey(), restored?.structureKey())

        val refreshed = restored!!.withUrls(
            listOf(
                DownloadHlsResource("new0.ts", "https://cdn.test/0.ts?token=1", 5.0),
                DownloadHlsResource("new1.ts", "https://cdn.test/1.ts?token=1", 5.0),
            ),
        )
        assertEquals(plan.structureKey(), refreshed.structureKey())
        assertEquals("seg0.ts", refreshed.resources[0].localName)
        assertEquals("https://cdn.test/0.ts?token=1", refreshed.resources[0].url)
    }

    @Test
    fun missingMetadataReturnsNull() {
        assertNull(DownloadResumeStore.readResume("missing"))
        assertNull(DownloadResumeStore.readHlsPlan("missing"))
        assertNull(DownloadStorage.readHead("missing/part.bin", 8))
    }
}

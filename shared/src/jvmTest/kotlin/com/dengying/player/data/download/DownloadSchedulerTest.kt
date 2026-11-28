package com.dengying.player.data.download

import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadSchedulerTest {
    private class MemoryKv : KeyValueStore {
        private val data = HashMap<String, String>()
        override fun getString(key: String, defValue: String): String = data[key] ?: defValue
        override fun allKeys(): Set<String> = data.keys.toSet()
        override fun putString(key: String, value: String, sync: Boolean): Boolean {
            data[key] = value
            return true
        }
        override fun remove(key: String, sync: Boolean): Boolean {
            data.remove(key)
            return true
        }
    }

    private val originalScope = DownloadCenter.scope
    private val originalStreaming = HttpClient.streamingForTest
    private val originalStreamingWithHeaders = HttpClient.streamingWithHeadersForTest
    private val originalText = HttpClient.textForTest
    private val originalFailSegmentsFrom = DownloadCenter.failSegmentsFrom
    private val originalSegmentAttempt = DownloadCenter.onSegmentAttempt
    private val originalRetryDelay = DownloadCenter.onRetryDelay
    private lateinit var kv: MemoryKv

    @BeforeTest
    fun setUp() {
        DownloadStorage.init(System.getProperty("java.io.tmpdir") + "/dengy-scheduler-test")
        DownloadStorage.deleteAll()
        kv = MemoryKv()
        DownloadCenter.resetForTest()
        DownloadCenter.scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        DownloadCenter.failSegmentsFrom = 0
        DownloadCenter.onSegmentAttempt = null
        DownloadCenter.onRetryDelay = null
        DownloadCenter.setUrlResolver(null)
    }

    @AfterTest
    fun tearDown() {
        waitForIdle()
        DownloadCenter.clearAll()
        DownloadStorage.deleteAll()
        DownloadCenter.scope = originalScope
        HttpClient.streamingForTest = originalStreaming
        HttpClient.streamingWithHeadersForTest = originalStreamingWithHeaders
        HttpClient.textForTest = originalText
        DownloadCenter.failSegmentsFrom = originalFailSegmentsFrom
        DownloadCenter.onSegmentAttempt = originalSegmentAttempt
        DownloadCenter.onRetryDelay = originalRetryDelay
        DownloadCenter.setUrlResolver(null)
    }

    private fun waitForIdle() {
        val deadline = System.currentTimeMillis() + 15000
        while (System.currentTimeMillis() < deadline) {
            if (DownloadCenter.snapshot().none {
                    it.status == DownloadCenter.Status.QUEUED ||
                        it.status == DownloadCenter.Status.RUNNING
                }
            ) return
            Thread.sleep(10)
        }
    }

    private fun req(id: Int, url: String) = DownloadCenter.Request(
        vodId = id.toLong(),
        source = "test",
        vodName = "影片",
        vodPic = "",
        episodeIndex = id,
        episodeName = "第$id 集",
        url = url,
        rawEpisodeUrl = url,
    )

    private fun awaitStatus(id: String, status: DownloadCenter.Status) {
        val deadline = System.currentTimeMillis() + 15000
        while (System.currentTimeMillis() < deadline) {
            if (DownloadCenter.snapshot().firstOrNull { it.id == id }?.status == status) return
            Thread.sleep(10)
        }
        assertEquals(status, DownloadCenter.snapshot().firstOrNull { it.id == id }?.status)
    }

    @Test
    fun fiveJobsPeakThreeAndGlobalConnectionPeakThree() {
        DownloadCenter.init(kv)
        var release = false
        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            val current = inFlight.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            onResponse(200, emptyMap())
            try {
                while (!release) delay(10)
                onChunk(MP4)
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, MP4.size.toLong())
            } finally {
                inFlight.decrementAndGet()
            }
        }
        repeat(5) { DownloadCenter.enqueue(req(it + 1, "https://e.test/${it + 1}.mp4")) }
        Thread.sleep(200)
        val states = DownloadCenter.snapshot().map { it.status }
        assertEquals(3, states.count { it == DownloadCenter.Status.RUNNING })
        assertEquals(DownloadCenter.Status.QUEUED, states[3])
        assertEquals(DownloadCenter.Status.QUEUED, states[4])
        release = true
        waitForIdle()
        assertEquals(5, DownloadCenter.snapshot().count { it.status == DownloadCenter.Status.DONE })
        assertTrue(peak.get() <= 3, "connection peak must <=3: ${peak.get()}")
    }

    @Test
    fun directRangeResumeTruncatesWhenServerReturns200() {
        DownloadCenter.init(kv)
        val dir = "v1_test_1"
        assertTrue(DownloadStorage.writeBytes("$dir/video.mp4.part", "old".encodeToByteArray()))
        assertTrue(
            DownloadResumeStore.writeResume(
                dir,
                DownloadResumeMeta("https://e.test/movie.mp4", expectedTotalBytes = MP4.size.toLong()),
            ),
        )
        val ranges = mutableListOf<String>()
        HttpClient.streamingWithHeadersForTest = { _, headers, _, _, onResponse, onChunk ->
            ranges.add(headers["Range"] ?: "")
            onResponse(200, mapOf("content-length" to MP4.size.toString()))
            onChunk(MP4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, MP4.size.toLong())
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)
        assertEquals(listOf("bytes=3-"), ranges)
        assertEquals(MP4.size.toLong(), DownloadStorage.sizeOf("$dir/video.mp4"))
        assertFalse(DownloadStorage.exists("$dir/video.mp4.part"))
    }

    @Test
    fun retryHonorsMaxAttemptsAndKeepsDirectory() {
        DownloadCenter.init(kv)
        var attempts = 0
        val waits = mutableListOf<Long>()
        DownloadCenter.onRetryDelay = { waits += it }
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, _ ->
            attempts++
            onResponse(503, emptyMap())
            HttpClient.HttpBinaryResult(503, ByteArray(0), 0)
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)
        assertEquals(4, attempts)
        assertEquals(3, waits.size)
        assertTrue(waits[0] in 800..1200, "first backoff must be ~1s: ${waits[0]}")
        assertTrue(waits[1] in 1600..2400, "second backoff must be ~2s: ${waits[1]}")
        assertTrue(waits[2] in 3200..4800, "third backoff must be ~4s: ${waits[2]}")
        assertEquals(
            DownloadCenter.Status.FAILED,
            DownloadCenter.snapshot().first { it.id == "v1_test_1" }.status,
        )

        attempts = 0
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            attempts++
            onResponse(200, mapOf("content-length" to MP4.size.toString()))
            onChunk(MP4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, MP4.size.toLong())
        }
        assertTrue(DownloadCenter.retry("v1_test_1"))
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)
        assertEquals(1, attempts)
    }
    @Test
    fun server206AppendsToExistingPart() {
        DownloadCenter.init(kv)
        val dir = "v1_test_1"
        val prefix = MP4.copyOfRange(0, 3)
        assertTrue(DownloadStorage.writeBytes("$dir/video.mp4.part", prefix))
        assertTrue(
            DownloadResumeStore.writeResume(
                dir,
                DownloadResumeMeta("https://e.test/movie.mp4", expectedTotalBytes = MP4.size.toLong()),
            ),
        )
        val seenRanges = mutableListOf<String>()
        HttpClient.streamingWithHeadersForTest = { _, headers, _, _, onResponse, onChunk ->
            seenRanges.add(headers["Range"] ?: "")
            onResponse(206, mapOf("content-range" to "bytes 3-${MP4.lastIndex}/${MP4.size}"))
            onChunk(MP4.copyOfRange(3, MP4.size))
            HttpClient.HttpBinaryResult(206, ByteArray(0), 0, (MP4.size - 3).toLong())
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)
        assertEquals(listOf("bytes=3-"), seenRanges)
        assertEquals(MP4.size.toLong(), DownloadStorage.sizeOf("$dir/video.mp4"))
        assertTrue(MP4.contentEquals(DownloadStorage.readHead("$dir/video.mp4", MP4.size) ?: ByteArray(0)))
    }
    @Test
    fun error502BodyNeverPollutesPart() {
        DownloadCenter.init(kv)
        val dir = "v1_test_1"
        val original = "original-bytes".encodeToByteArray()
        assertTrue(DownloadStorage.writeBytes("$dir/video.mp4.part", original))
        assertTrue(
            DownloadResumeStore.writeResume(
                dir,
                DownloadResumeMeta("https://e.test/movie.mp4", expectedTotalBytes = MP4.size.toLong()),
            ),
        )
        val attempts = AtomicInteger(0)
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            attempts.incrementAndGet()
            onResponse(502, emptyMap())
            onChunk("bad gateway error body".encodeToByteArray())
            HttpClient.HttpBinaryResult(502, ByteArray(0), 0)
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)
        assertEquals(4, attempts.get())
        assertTrue(original.contentEquals(DownloadStorage.readHead("$dir/video.mp4.part", 1024) ?: ByteArray(0)))
        assertFalse(DownloadStorage.exists("$dir/video.mp4"))
    }
    @Test
    fun firstHtmlChunkAbortsWithoutNetworkRetry() {
        DownloadCenter.init(kv)
        val attempts = AtomicInteger(0)
        val html = "<!doctype html><html><body>not a video</body></html>".encodeToByteArray()
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            attempts.incrementAndGet()
            onResponse(200, mapOf("content-length" to html.size.toString()))
            onChunk(html)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, html.size.toLong())
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)
        assertEquals(1, attempts.get())
        assertEquals("下载到的是网页而不是视频，请换源重试", DownloadCenter.snapshot().first().error)
        assertFalse(DownloadStorage.exists("v1_test_1/video.mp4.part"))
    }
    @Test
    fun fiveConsecutiveHlsSegmentFailuresFuseFast() {
        DownloadCenter.init(kv)
        DownloadCenter.failSegmentsFrom = 1
        val attempts = AtomicInteger(0)
        DownloadCenter.onSegmentAttempt = { attempts.incrementAndGet() }
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, M3U8_EIGHT, 0) }
        DownloadCenter.enqueue(req(1, "https://e.test/master.m3u8"))
        awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)
        assertTrue(attempts.get() <= 8, "fuse should stop launching segments: ${attempts.get()}")
        assertEquals("连续分片失败，已停止下载", DownloadCenter.snapshot().first().error)
    }
    @Test
    fun completedHlsSegmentIsSkipped() {
        DownloadCenter.init(kv)
        val dir = "v1_test_1"
        val completed = "completed-segment".encodeToByteArray()
        assertTrue(DownloadStorage.writeBytes("$dir/seg0.ts", completed))
        assertTrue(
            DownloadResumeStore.writeHlsPlan(
                dir,
                DownloadHlsPlanData(
                    variantUrl = "https://e.test/master.m3u8",
                    localPlaylist = "#EXTM3U\nseg0.ts\nseg1.ts\n",
                    resources = listOf(
                        DownloadHlsResource("seg0.ts", "https://e.test/seg0.ts", 1.0),
                        DownloadHlsResource("seg1.ts", "https://e.test/seg1.ts", 1.0),
                    ),
                ),
            ),
        )
        val urls = mutableListOf<String>()
        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            urls.add(url)
            onResponse(200, mapOf("content-length" to MP4.size.toString()))
            onChunk(MP4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, MP4.size.toLong())
        }
        DownloadCenter.enqueue(req(1, "https://e.test/master.m3u8"))
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)
        assertEquals(listOf("https://e.test/seg1.ts"), urls)
        assertTrue(completed.contentEquals(DownloadStorage.readHead("$dir/seg0.ts", 1024) ?: ByteArray(0)))
    }
    @Test
    fun hlsTruncatedSegmentRefusesRename() {
        DownloadCenter.init(kv)
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, M3U8, 0) }
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            onResponse(200, mapOf("content-length" to (MP4.size + 8).toString()))
            onChunk(MP4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, (MP4.size + 8).toLong())
        }
        DownloadCenter.enqueue(req(1, "https://e.test/master.m3u8"))
        awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)
        assertFalse(DownloadStorage.exists("v1_test_1/seg0.ts"))
        assertFalse(DownloadStorage.exists("v1_test_1/seg0.ts.part"))
        assertFalse(DownloadStorage.exists("v1_test_1/index.m3u8"))
    }
    @Test
    fun expired403RefreshesUrlOnceAndContinuesFromPart() {
        DownloadCenter.init(kv)
        val dir = "v1_test_1"
        val prefix = MP4.copyOfRange(0, 3)
        assertTrue(DownloadStorage.writeBytes("$dir/video.mp4.part", prefix))
        assertTrue(
            DownloadResumeStore.writeResume(
                dir,
                DownloadResumeMeta("https://e.test/movie.mp4", expectedTotalBytes = MP4.size.toLong()),
            ),
        )
        val resolverCalls = AtomicInteger(0)
        DownloadCenter.setUrlResolver { _, _, _, _ ->
            resolverCalls.incrementAndGet()
            ResolvedPlayTarget("https://e.test/refreshed.mp4")
        }
        val calls = AtomicInteger(0)
        HttpClient.streamingWithHeadersForTest = { url, headers, _, _, onResponse, onChunk ->
            if (calls.incrementAndGet() == 1) {
                assertEquals("https://e.test/movie.mp4", url)
                onResponse(403, emptyMap())
                HttpClient.HttpBinaryResult(403, ByteArray(0), 0)
            } else {
                assertEquals("https://e.test/refreshed.mp4", url)
                assertEquals("bytes=3-", headers["Range"])
                onResponse(206, mapOf("content-range" to "bytes 3-${MP4.lastIndex}/${MP4.size}"))
                onChunk(MP4.copyOfRange(3, MP4.size))
                HttpClient.HttpBinaryResult(206, ByteArray(0), 0, (MP4.size - 3).toLong())
            }
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)
        assertEquals(1, resolverCalls.get())
        assertEquals(2, calls.get())
        assertTrue(MP4.contentEquals(DownloadStorage.readHead("$dir/video.mp4", MP4.size) ?: ByteArray(0)))
        assertEquals("https://e.test/refreshed.mp4", DownloadResumeStore.readResume(dir)?.resolvedUrl)
    }

    @Test
    fun initRestoresQueuedStateAndMissingDoneFile() {
        val goodId = "v1_test_1"
        val missingId = "v2_test_2"
        kv.putString(
            DownloadCenter.KEY_ITEMS,
            "[${itemJson(goodId, "QUEUED")},${itemJson(missingId, "DONE")}]",
            sync = true,
        )
        DownloadCenter.init(kv)
        val restored = DownloadCenter.snapshot().associateBy { it.id }
        assertEquals(DownloadCenter.Status.QUEUED, restored[goodId]?.status)
        assertEquals(DownloadCenter.Status.FAILED, restored[missingId]?.status)
        assertEquals("本地文件已丢失，请重新下载", restored[missingId]?.error)
    }

    private fun itemJson(id: String, status: String): String = """{
        "id":"$id","vodId":1,"source":"test","vodName":"n","vodPic":"",
        "episodeIndex":1,"episodeName":"e","status":"$status","progress":0.0,
        "bytes":0,"localPath":"","error":"","createdAt":1
    }"""

    companion object {
        private val MP4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".encodeToByteArray() +
            ByteArray(32)
        private const val M3U8 =
            "#EXTM3U\n#EXT-X-TARGETDURATION:10\nseg0.ts\nseg1.ts\nseg2.ts\nseg3.ts\nseg4.ts\n"
        private const val M3U8_EIGHT =
            "#EXTM3U\n#EXT-X-TARGETDURATION:10\n" +
                "seg0.ts\nseg1.ts\nseg2.ts\nseg3.ts\nseg4.ts\nseg5.ts\nseg6.ts\nseg7.ts\n"
    }
}

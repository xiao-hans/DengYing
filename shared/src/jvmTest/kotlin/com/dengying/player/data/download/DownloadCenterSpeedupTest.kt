package com.dengying.player.data.download

import com.dengying.player.data.net.HttpClient
import com.dengying.player.data.net.NetPriority
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class MemoryKv : com.dengying.player.platform.KeyValueStore {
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

/** 下载提速的行为测试：用 fake 传输/存储替身，不依赖真实网络。 */
class DownloadCenterSpeedupTest {
    private lateinit var kv: MemoryKv
    private val originalScope = DownloadCenter.scope
    private val originalStreaming = HttpClient.streamingForTest
    private val originalBinary = HttpClient.binaryForTest
    private val originalText = HttpClient.textForTest
    private val originalProgress = DownloadCenter.onProgress
    private val originalDelay = DownloadCenter.segmentDelayMs
    private val originalFail = DownloadCenter.failSegmentAt

    @BeforeTest
    fun setUp() {
        DownloadStorage.init(System.getProperty("java.io.tmpdir") + "/dengy-download-test")
        DownloadStorage.deleteAll()
        kv = MemoryKv()
        DownloadCenter.resetForTest()
        DownloadCenter.init(kv)
        DownloadCenter.scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        DownloadCenter.segmentDelayMs = 0
        DownloadCenter.failSegmentAt = 0
    }

    @AfterTest
    fun tearDown() {
        waitForIdle()
        DownloadCenter.clearAll()
        DownloadStorage.deleteAll()
        DownloadCenter.resetForTest()
        DownloadCenter.scope = originalScope
        HttpClient.streamingForTest = originalStreaming
        HttpClient.binaryForTest = originalBinary
        HttpClient.textForTest = originalText
        DownloadCenter.onProgress = originalProgress
        DownloadCenter.segmentDelayMs = originalDelay
        DownloadCenter.failSegmentAt = originalFail
    }

    private fun idOfReq(id: Int): String =
        "v${id.toLong()}_test_$id"

    private fun waitForIdle() {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (DownloadCenter.snapshot().none {
                    it.status == DownloadCenter.Status.QUEUED || it.status == DownloadCenter.Status.RUNNING
                }
            ) return
            Thread.sleep(10)
        }
    }

    private fun req(id: Int, url: String) = DownloadCenter.Request(
        vodId = id.toLong(), source = "test", vodName = "n", vodPic = "",
        episodeIndex = id, episodeName = "e", url = url,
    )

    private fun fakeStreaming(mp4: ByteArray = MP4) {
        HttpClient.streamingForTest = { _, _, _, _, onChunk ->
            assertTrue(currentCoroutineContext()[NetPriority]?.background == true,
                "download requests must be background")
            onChunk(mp4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
        }
    }

    private fun awaitStatus(id: String, want: DownloadCenter.Status) {
        val deadline = System.currentTimeMillis() + 15000
        var last: DownloadCenter.Status? = null
        while (System.currentTimeMillis() < deadline) {
            val item = DownloadCenter.snapshot().firstOrNull { it.id == id }
            last = item?.status
            if (item?.status == want) return
            Thread.sleep(10)
        }
        val all = DownloadCenter.snapshot().map { "${it.id}:${it.status}:${it.error}" }
        assertEquals(want, last, "items=$all")
    }

    @Test
    fun hlsSingleTaskBurstsAboveThreeWithinCap() {
        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val largeM3u8 = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
            repeat(24) { i -> append("seg$i.ts\n") }
        }
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, largeM3u8, 0) }
        DownloadCenter.segmentDelayMs = 40
        HttpClient.streamingForTest = { _, _, _, _, onChunk ->
            val now = inFlight.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            try {
                delay(40)
                onChunk(MP4)
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, MP4.size.toLong())
            } finally {
                inFlight.decrementAndGet()
            }
        }
        waitForIdle()
        DownloadCenter.enqueue(req(1, "https://e.test/a.m3u8"))
        awaitStatus(idOfReq(1), DownloadCenter.Status.DONE)
        assertTrue(
            peak.get() <= DownloadCenter.MAX_WORKERS_PER_TASK,
            "peak=${peak.get()} must <= ${DownloadCenter.MAX_WORKERS_PER_TASK}",
        )
        assertTrue(
            peak.get() >= 6,
            "single HLS task should burst >= 6 parallel segments after slow-start, peak=${peak.get()}",
        )
    }

    @Test
    fun fourthJobStaysQueued() {
        val releaseFirst = AtomicBoolean(false)
        val firstThreeActive = CountDownLatch(3)
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, M3U8, 0) }
        HttpClient.streamingForTest = { _, _, _, _, onChunk ->
            firstThreeActive.countDown()
            while (!releaseFirst.get()) delay(10)
            onChunk(MP4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, MP4.size.toLong())
        }
        DownloadCenter.enqueue(req(1, "https://e.test/a.m3u8"))
        DownloadCenter.enqueue(req(2, "https://e.test/b.m3u8"))
        DownloadCenter.enqueue(req(3, "https://e.test/c.m3u8"))
        assertTrue(firstThreeActive.await(5, TimeUnit.SECONDS), "前 3 个任务应进入并发执行")
        DownloadCenter.enqueue(req(4, "https://e.test/d.m3u8"))
        val states = DownloadCenter.snapshot().map { it.status }
        assertEquals(DownloadCenter.Status.QUEUED, states[3], "fourth job must stay QUEUED: $states")
        releaseFirst.set(true)
        awaitStatus(idOfReq(4), DownloadCenter.Status.DONE)
    }

    @Test
    fun singleSegmentFailureCleansTaskDirectory() {
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, M3U8, 0) }
        DownloadCenter.failSegmentAt = 1
        fakeStreaming()
        DownloadCenter.enqueue(req(1, "https://e.test/a.m3u8"))
        awaitStatus(idOfReq(1), DownloadCenter.Status.FAILED)
        val dir = idOfReq(1)
        val item = DownloadCenter.snapshot().first()
        assertEquals(DownloadCenter.Status.FAILED, item.status)
        assertFalse(DownloadStorage.exists("$dir/index.m3u8"), "分片失败后不得生成本地 index.m3u8")
        assertFalse(DownloadStorage.exists("$dir/seg0.ts"), "失败分片不得提交为正式分片")
        assertFalse(DownloadStorage.exists("$dir/seg0.ts.part"), "失败分片的临时 .part 必须清理")
    }

    @Test
    fun htmlFirstChunkIsRejected() {
        val html = "<html><body>x</body></html>".encodeToByteArray()
        fakeStreaming(html)
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus(idOfReq(1), DownloadCenter.Status.FAILED)
        assertTrue(DownloadCenter.snapshot().first().error.contains("网页") || DownloadCenter.snapshot().first().error.contains("下载失败"), DownloadCenter.snapshot().first().error)
    }

    @Test
    fun unknownLengthStillReportsByteProgress() {
        val progresses = mutableListOf<Float>()
        var lastBytes = 0L
        DownloadCenter.onProgress = { _, p -> synchronized(progresses) { progresses.add(p) } }
        HttpClient.streamingForTest = { _, _, _, _, onChunk ->
            repeat(20) {
                onChunk(MP4)
                lastBytes += MP4.size
                delay(5)
            }
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, -1)
        }
        DownloadCenter.enqueue(req(1, "https://e.test/movie.mp4"))
        awaitStatus(idOfReq(1), DownloadCenter.Status.DONE)
        assertEquals(DownloadCenter.Status.DONE, DownloadCenter.snapshot().first().status)
        assertTrue(progresses.all { it <= 0.99f }, "progress must <=0.99 before done: $progresses")
        assertEquals(1f, DownloadCenter.snapshot().first().progress)
        assertTrue(lastBytes > MP4.size)
    }

    @Test
    fun storageRejectsTraversal() {
        assertFalse(DownloadStorage.writeBytes("../evil", MP4))
        assertFalse(DownloadStorage.appendBytes("/abs", MP4))
        assertFalse(DownloadStorage.rename("../a", "b"))
    }

    companion object {
        val MP4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".encodeToByteArray() + ByteArray(32)
        const val M3U8 = "#EXTM3U\n#EXT-X-TARGETDURATION:10\nseg0.ts\nseg1.ts\nseg2.ts\nseg3.ts\nseg4.ts\n"
    }
}

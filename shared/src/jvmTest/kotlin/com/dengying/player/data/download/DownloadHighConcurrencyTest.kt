package com.dengying.player.data.download

import com.dengying.player.data.net.HttpClient
import com.dengying.player.data.net.StreamDisposition
import com.dengying.player.domain.page.ConcurrencyGate
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadHighConcurrencyTest {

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

    private data class IncomingReq(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    private class MiniServer(
        private val handler: (IncomingReq, Socket) -> Unit,
    ) : AutoCloseable {
        private val ss = ServerSocket(0)
        private val closed = AtomicBoolean(false)
        val port: Int get() = ss.localPort
        private val loop = thread(isDaemon = true, name = "dl-hc-srv") {
            while (!closed.get()) {
                val s = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    s.use { sock ->
                        val input = BufferedInputStream(sock.getInputStream())
                        val lines = ArrayList<String>()
                        val buf = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1) break
                            if (b == '\n'.code) {
                                val line = buf.toString().trimEnd('\r')
                                buf.clear()
                                if (line.isEmpty()) break
                                lines += line
                            } else {
                                buf.append(b.toChar())
                            }
                        }
                        if (lines.isEmpty()) return@use
                        val firstParts = lines[0].split(' ')
                        val method = firstParts.getOrElse(0) { "GET" }
                        val path = firstParts.getOrElse(1) { "/" }
                        val hdrs = LinkedHashMap<String, String>()
                        for (i in 1 until lines.size) {
                            val idx = lines[i].indexOf(':')
                            if (idx > 0) {
                                hdrs[lines[i].substring(0, idx).trim().lowercase()] =
                                    lines[i].substring(idx + 1).trim()
                            }
                        }
                        handler(IncomingReq(method, path, hdrs), sock)
                    }
                }
            }
        }

        override fun close() {
            closed.set(true)
            runCatching { ss.close() }
            loop.join(1000)
        }
    }

    private val originalScope = DownloadCenter.scope
    private val originalStreaming = HttpClient.streamingForTest
    private val originalStreamingWithHeaders = HttpClient.streamingWithHeadersForTest
    private val originalText = HttpClient.textForTest
    private val originalDelay = DownloadCenter.segmentDelayMs
    private val originalFailAt = DownloadCenter.failSegmentAt
    private val originalFailFrom = DownloadCenter.failSegmentsFrom
    private val originalRetryDelay = DownloadCenter.onRetryDelay
    private val originalMultiRangeMinBytes = DownloadCenter.multiRangeMinBytes
    private lateinit var kv: MemoryKv

    @BeforeTest
    fun setUp() {
        DownloadStorage.init(System.getProperty("java.io.tmpdir") + "/dengy-hc-test")
        DownloadStorage.deleteAll()
        kv = MemoryKv()
        DownloadCenter.resetForTest()
        DownloadCenter.scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        HttpClient.streamingForTest = null
        HttpClient.streamingWithHeadersForTest = null
        HttpClient.textForTest = null
        DownloadCenter.segmentDelayMs = 0L
        DownloadCenter.failSegmentAt = 0
        DownloadCenter.failSegmentsFrom = 0
        DownloadCenter.onRetryDelay = null
        DownloadCenter.multiRangeMinBytes = 4L * 1024L * 1024L
        DownloadCenter.setUrlResolver(null)
    }

    @AfterTest
    fun tearDown() {
        waitForIdle()
        DownloadCenter.clearAll()
        DownloadStorage.deleteAll()
        DownloadCenter.resetForTest()
        runBlocking { ConcurrencyGate.download.resetForTest() }
        DownloadCenter.scope = originalScope
        HttpClient.streamingForTest = originalStreaming
        HttpClient.streamingWithHeadersForTest = originalStreamingWithHeaders
        HttpClient.textForTest = originalText
        DownloadCenter.segmentDelayMs = originalDelay
        DownloadCenter.failSegmentAt = originalFailAt
        DownloadCenter.failSegmentsFrom = originalFailFrom
        DownloadCenter.onRetryDelay = originalRetryDelay
        DownloadCenter.multiRangeMinBytes = originalMultiRangeMinBytes
        DownloadCenter.setUrlResolver(null)
    }

    private fun waitForIdle() {
        val deadline = System.currentTimeMillis() + 15000
        while (System.currentTimeMillis() < deadline) {
            if (DownloadCenter.snapshot().none {
                    it.status == DownloadCenter.Status.QUEUED || it.status == DownloadCenter.Status.RUNNING
                }
            ) return
            Thread.sleep(10)
        }
    }

    private fun awaitStatus(id: String, want: DownloadCenter.Status) {
        val deadline = System.currentTimeMillis() + 15000
        var last: DownloadCenter.Status? = null
        while (System.currentTimeMillis() < deadline) {
            val item = DownloadCenter.snapshot().firstOrNull { it.id == id }
            last = item?.status
            if (last == want) return
            Thread.sleep(10)
        }
        val all = DownloadCenter.snapshot().map { "${it.id}:${it.status}:${it.error}" }
        assertEquals(want, last, "timeout waiting for $id=$want, snapshot=$all")
    }

    private fun req(ep: Int, url: String) = DownloadCenter.Request(
        vodId = 99L,
        source = "test",
        vodName = "并发测试片",
        vodPic = "",
        episodeIndex = ep,
        episodeName = "第${ep}集",
        url = url,
        rawEpisodeUrl = url,
    )

    private fun idOf(ep: Int) = "v99_test_$ep"

    @Test
    fun fairBudgetNeverStarvesLateTasksAndRebalancesToSixEach() = runBlocking {
        val budget = FairDownloadBudget(totalBudget = 18)
        val ep1Leases = ArrayList<FairDownloadBudget.Lease>()
        val ep2Leases = ArrayList<FairDownloadBudget.Lease>()
        val ep3Leases = ArrayList<FairDownloadBudget.Lease>()

        repeat(12) { ep1Leases += budget.acquire("ep1") }
        repeat(6) { ep2Leases += budget.acquire("ep2") }
        assertEquals(18, budget.totalInUseCount())
        assertEquals(12, budget.inUseOf("ep1"))
        assertEquals(6, budget.inUseOf("ep2"))

        val ep1ExtraWaiter = launch(start = CoroutineStart.UNDISPATCHED) {
            val lease = budget.acquire("ep1")
            budget.release(lease)
        }
        val ep3Waiters = (1..6).map {
            launch(start = CoroutineStart.UNDISPATCHED) {
                ep3Leases += budget.acquire("ep3")
            }
        }

        // 释放 ep1 的 6 个槽位：由于 Least-Active-First，新加入的 ep3（当前在途 0..5）必须全部抢先获得，收敛到 6/6/6
        repeat(6) { budget.release(ep1Leases.removeLast()) }
        withTimeout(2000) {
            while (ep3Leases.size < 6) delay(5)
        }
        assertEquals(6, budget.inUseOf("ep1"))
        assertEquals(6, budget.inUseOf("ep2"))
        assertEquals(6, budget.inUseOf("ep3"))
        assertEquals(18, budget.totalInUseCount())

        // 取消排队中的 waiter 不泄漏槽位
        ep1ExtraWaiter.cancel()
        ep1ExtraWaiter.join()
        assertEquals(18, budget.totalInUseCount())

        ep1Leases.forEach { budget.release(it) }
        ep2Leases.forEach { budget.release(it) }
        ep3Leases.forEach { budget.release(it) }
        ep3Waiters.forEach { it.join() }
        assertEquals(0, budget.totalInUseCount())
    }

    @Test
    fun threeHlsTasksProgressConcurrentlyWithoutStarvation() {
        DownloadCenter.init(kv)
        val playlist24 = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:6\n")
            repeat(24) { i -> append("seg$i.ts\n") }
        }
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, playlist24, 0) }

        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val seenByTask = ConcurrentHashMap.newKeySet<String>()
        val allThreeStarted = CountDownLatch(3)
        val ep1FirstStarted = CountDownLatch(1)
        val ep1CompletedAtMs = AtomicReference<Long>(0L)
        val ep2FirstHitAtMs = AtomicReference<Long>(0L)
        val ep3FirstHitAtMs = AtomicReference<Long>(0L)
        val ep1SegsDone = AtomicInteger(0)

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            val tag = when {
                url.contains("/ep1/") -> "ep1"
                url.contains("/ep2/") -> "ep2"
                else -> "ep3"
            }
            if (seenByTask.add(tag)) {
                val now = System.currentTimeMillis()
                if (tag == "ep2") ep2FirstHitAtMs.set(now)
                if (tag == "ep3") ep3FirstHitAtMs.set(now)
                allThreeStarted.countDown()
                if (tag == "ep1") ep1FirstStarted.countDown()
            }
            val active = inFlight.incrementAndGet()
            peak.updateAndGet { maxOf(it, active) }
            onResponse(200, mapOf("content-length" to SAMPLE_MP4.size.toString()))
            try {
                // ep1 第一片立刻通过打开慢启动窗口，后续分片带短暂延迟确保 3 集同时活跃可见
                val delayMs = if (tag == "ep1" && url.endsWith("seg0.ts")) 5L else 35L
                delay(delayMs)
                onChunk(SAMPLE_MP4)
                if (tag == "ep1" && ep1SegsDone.incrementAndGet() == 24) {
                    ep1CompletedAtMs.set(System.currentTimeMillis())
                }
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, SAMPLE_MP4.size.toLong())
            } finally {
                inFlight.decrementAndGet()
            }
        }

        // 先启动第 1 集让它先占线，再加入第 2、3 集；老版 FIFO 会完全饿死第 2、3 集到第 1 集结束
        assertTrue(DownloadCenter.enqueue(req(1, "https://cdn.test/ep1/index.m3u8")))
        assertTrue(ep1FirstStarted.await(5, TimeUnit.SECONDS))
        assertTrue(DownloadCenter.enqueue(req(2, "https://cdn.test/ep2/index.m3u8")))
        assertTrue(DownloadCenter.enqueue(req(3, "https://cdn.test/ep3/index.m3u8")))

        assertTrue(allThreeStarted.await(5, TimeUnit.SECONDS), "第 2、3 集必须并发启动而不能被第 1 集饿死")
        awaitStatus(idOf(1), DownloadCenter.Status.DONE)
        awaitStatus(idOf(2), DownloadCenter.Status.DONE)
        awaitStatus(idOf(3), DownloadCenter.Status.DONE)

        assertTrue(
            ep2FirstHitAtMs.get() > 0 && ep2FirstHitAtMs.get() <= ep1CompletedAtMs.get(),
            "ep2 应在 ep1 完成前就开始并发下载",
        )
        assertTrue(
            ep3FirstHitAtMs.get() > 0 && ep3FirstHitAtMs.get() <= ep1CompletedAtMs.get(),
            "ep3 应在 ep1 完成前就开始并发下载",
        )
        assertTrue(
            peak.get() in 9..DownloadCenter.DOWNLOAD_CONNECTION_BUDGET,
            "3 集并发峰值应达到 >= 9 且不超过 ${DownloadCenter.DOWNLOAD_CONNECTION_BUDGET}，实际 ${peak.get()}",
        )
    }

    @Test
    fun slowHlsTaskNeverStarvesDirectMp4Tasks() {
        DownloadCenter.init(kv)
        val playlist30 = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
            repeat(30) { i -> append("seg$i.ts\n") }
        }
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, playlist30, 0) }
        val releaseSlowSegments = AtomicBoolean(false)
        val ep1Started = CountDownLatch(1)

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            if (url.endsWith(".ts")) {
                ep1Started.countDown()
                onResponse(200, mapOf("content-length" to SAMPLE_MP4.size.toString()))
                while (!releaseSlowSegments.get()) delay(15)
                onChunk(SAMPLE_MP4)
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, SAMPLE_MP4.size.toLong())
            } else {
                onResponse(200, mapOf("content-length" to SAMPLE_MP4.size.toString()))
                onChunk(SAMPLE_MP4)
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, SAMPLE_MP4.size.toLong())
            }
        }

        assertTrue(DownloadCenter.enqueue(req(1, "https://cdn.test/slow/index.m3u8")))
        assertTrue(ep1Started.await(5, TimeUnit.SECONDS))

        assertTrue(DownloadCenter.enqueue(req(2, "https://cdn.test/fast-2.mp4")))
        assertTrue(DownloadCenter.enqueue(req(3, "https://cdn.test/fast-3.mp4")))

        awaitStatus(idOf(2), DownloadCenter.Status.DONE)
        awaitStatus(idOf(3), DownloadCenter.Status.DONE)
        assertEquals(
            DownloadCenter.Status.RUNNING,
            DownloadCenter.snapshot().first { it.id == idOf(1) }.status,
            "快任务完成后第 1 集慢 HLS 仍在正常运行",
        )

        releaseSlowSegments.set(true)
        awaitStatus(idOf(1), DownloadCenter.Status.DONE)
    }

    @Test
    fun hlsTransientSingleSegmentErrorRetriesInlineWithoutRestartingPlaylist() {
        DownloadCenter.init(kv)
        val playlist10 = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:6\n")
            repeat(10) { i -> append("seg$i.ts\n") }
        }
        val retryDelays = CopyOnWriteArrayList<Long>()
        DownloadCenter.onRetryDelay = { retryDelays += it }
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, playlist10, 0) }

        val attempts = ConcurrentHashMap<String, AtomicInteger>()
        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            val seg = url.substringAfterLast('/')
            val count = attempts.computeIfAbsent(seg) { AtomicInteger(0) }.incrementAndGet()
            if (seg == "seg0.ts") delay(5) else delay(25)
            if (seg == "seg5.ts" && count == 1) {
                onResponse(503, emptyMap())
                HttpClient.HttpBinaryResult(503, ByteArray(0), 0)
            } else {
                onResponse(200, mapOf("content-length" to SAMPLE_MP4.size.toString()))
                onChunk(SAMPLE_MP4)
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, SAMPLE_MP4.size.toLong())
            }
        }

        assertTrue(DownloadCenter.enqueue(req(1, "https://cdn.test/inline-retry/index.m3u8")))
        awaitStatus(idOf(1), DownloadCenter.Status.DONE)

        val item = DownloadCenter.snapshot().first { it.id == idOf(1) }
        assertEquals(0, item.retryAttempt, "单个分片瞬断应行内重试恢复，不得触发整集重启")
        assertTrue(retryDelays.isEmpty(), "不应进入整集退避等待: $retryDelays")
        assertEquals(2, attempts["seg5.ts"]?.get())
    }

    @Test
    fun directMp4MultiRangeParallelDownloadResumeAndFallback() {
        DownloadCenter.init(kv)
        DownloadCenter.multiRangeMinBytes = 64 * 1024L

        val payload256k = ByteArray(256 * 1024) { ((it * 31 + 7) and 0xFF).toByte() }
        // 头部避免被识别为 HTML
        payload256k[0] = 0
        payload256k[1] = 0
        payload256k[2] = 0
        payload256k[3] = 0x18

        // Case A: 正常多 Range 并发下载
        val rangeInFlight = AtomicInteger(0)
        val rangePeak = AtomicInteger(0)
        MiniServer { req, sock ->
            val out = sock.getOutputStream()
            val range = req.headers["range"]
            if (range == null) {
                val hdr = "HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\nContent-Length: ${payload256k.size}\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n"
                out.write(hdr.encodeToByteArray())
                out.write(payload256k)
                out.flush()
            } else {
                val spec = range.substringAfter("bytes=").split('-')
                val s = spec[0].toInt()
                val e = spec[1].toInt()
                val len = e - s + 1
                val cur = rangeInFlight.incrementAndGet()
                rangePeak.updateAndGet { maxOf(it, cur) }
                try {
                    Thread.sleep(30)
                    val hdr = "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $s-$e/${payload256k.size}\r\nContent-Length: $len\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n"
                    out.write(hdr.encodeToByteArray())
                    out.write(payload256k, s, len)
                    out.flush()
                } finally {
                    rangeInFlight.decrementAndGet()
                }
            }
        }.use { srv ->
            assertTrue(DownloadCenter.enqueue(req(1, "http://127.0.0.1:${srv.port}/a.mp4")))
            awaitStatus(idOf(1), DownloadCenter.Status.DONE)
            val dir = idOf(1)
            assertTrue(rangePeak.get() >= 3, "多 Range 并发峰值应 >= 3，实际 ${rangePeak.get()}")
            assertTrue(DownloadStorage.exists("$dir/video.mp4"))
            assertFalse(DownloadStorage.exists("$dir/chunks.json"))
            assertFalse(DownloadStorage.exists("$dir/video.mp4.part"))
            val onDisk = java.io.File(System.getProperty("java.io.tmpdir") + "/dengy-hc-test/$dir/video.mp4").readBytes()
            assertContentEquals(payload256k, onDisk)
        }

        // Case B: 中途失败保留 chunks.json 并精准续传剩余分块
        val failUpperHalf = AtomicBoolean(true)
        val rangesAfterRetry = CopyOnWriteArrayList<String>()
        val recordingRanges = AtomicBoolean(false)
        DownloadCenter.onRetryDelay = { /* 加速 4xx/5xx 失败用例 */ }
        MiniServer { req, sock ->
            val out = sock.getOutputStream()
            val range = req.headers["range"]
            if (range == null) {
                val hdr = "HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\nContent-Length: ${payload256k.size}\r\nETag: \"v2\"\r\nConnection: close\r\n\r\n"
                out.write(hdr.encodeToByteArray())
                out.flush()
            } else {
                if (recordingRanges.get()) rangesAfterRetry.add(range)
                val spec = range.substringAfter("bytes=").split('-')
                val s = spec[0].toInt()
                val e = spec[1].toInt()
                if (failUpperHalf.get() && s >= 128 * 1024) {
                    // 418 为不可重试客户端错误，让当前分块一次失败而不反复 5xx 退避 7 秒
                    out.write("HTTP/1.1 418 Im a teapot\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".encodeToByteArray())
                    out.flush()
                } else {
                    val len = e - s + 1
                    val hdr = "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $s-$e/${payload256k.size}\r\nContent-Length: $len\r\nETag: \"v2\"\r\nConnection: close\r\n\r\n"
                    out.write(hdr.encodeToByteArray())
                    out.write(payload256k, s, len)
                    out.flush()
                }
            }
        }.use { srv ->
            assertTrue(DownloadCenter.enqueue(req(2, "http://127.0.0.1:${srv.port}/b.mp4")))
            awaitStatus(idOf(2), DownloadCenter.Status.FAILED)
            val dir2 = idOf(2)
            val savedPlan = DownloadResumeStore.readMultiRange(dir2)
            assertTrue(savedPlan != null && savedPlan.chunks.any { it.done }, "失败后应保留已完成分块进度")

            failUpperHalf.set(false)
            recordingRanges.set(true)
            assertTrue(DownloadCenter.retry(idOf(2)))
            awaitStatus(idOf(2), DownloadCenter.Status.DONE)
            assertTrue(
                rangesAfterRetry.none { it.startsWith("bytes=0-") },
                "续传不应重复请求已完成的首个分块: $rangesAfterRetry",
            )
            val onDisk2 = java.io.File(System.getProperty("java.io.tmpdir") + "/dengy-hc-test/$dir2/video.mp4").readBytes()
            assertContentEquals(payload256k, onDisk2)
        }

        // Case C: 服务端声明 Accept-Ranges: bytes 但实际忽略 Range 返回 200 → 无缝回退单流下载
        MiniServer { _, sock ->
            val out = sock.getOutputStream()
            val hdr = "HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\nContent-Length: ${payload256k.size}\r\nConnection: close\r\n\r\n"
            out.write(hdr.encodeToByteArray())
            out.write(payload256k)
            out.flush()
        }.use { srv ->
            assertTrue(DownloadCenter.enqueue(req(3, "http://127.0.0.1:${srv.port}/c.mp4")))
            awaitStatus(idOf(3), DownloadCenter.Status.DONE)
            val dir3 = idOf(3)
            assertFalse(DownloadStorage.exists("$dir3/chunks.json"))
            val onDisk3 = java.io.File(System.getProperty("java.io.tmpdir") + "/dengy-hc-test/$dir3/video.mp4").readBytes()
            assertContentEquals(payload256k, onDisk3)
        }
    }

    @Test
    fun downloadLaneNeverBlocksForegroundOutboundGate() = runBlocking {
        ConcurrencyGate.download.resetForTest()
        ConcurrencyGate.outbound.resetForTest()
        MiniServer { _, sock ->
            val out = sock.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".encodeToByteArray())
            out.flush()
        }.use { srv ->
            repeat(ConcurrencyGate.DOWNLOAD_LIMIT) {
                assertTrue(ConcurrencyGate.download.acquire(background = true))
            }
            assertEquals(ConcurrencyGate.DOWNLOAD_LIMIT, ConcurrencyGate.download.activeCount())
            assertEquals(0, ConcurrencyGate.outbound.activeCount())

            val apiRes = withTimeout(2000) {
                HttpClient.get("http://127.0.0.1:${srv.port}/ping")
            }
            assertEquals(200, apiRes.status)
            assertEquals("ok", apiRes.body)

            repeat(ConcurrencyGate.DOWNLOAD_LIMIT) {
                ConcurrencyGate.download.release(background = true)
            }
        }
    }

    @Test
    fun bufferedAppendAndOffsetSinkIntegrityAndTraversalGuard() {
        assertNull(DownloadStorage.openAppendSink("../escape.bin"))
        assertNull(DownloadStorage.openAppendSink("/abs.bin"))
        assertNull(DownloadStorage.openOffsetSink("../escape.bin", 0))
        assertNull(DownloadStorage.openOffsetSink("/abs.bin", 0))
        assertNull(DownloadStorage.openOffsetSink("valid.bin", -1L))
        assertFalse(DownloadStorage.preallocate("../escape.bin", 64))
        assertFalse(DownloadStorage.preallocate("valid.bin", -5L))

        val appendSink = requireNotNull(DownloadStorage.openAppendSink("sink_test/append.bin", bufferSize = 8192))
        val a = ByteArray(1000) { (it and 0x7F).toByte() }
        val b = ByteArray(15000) { ((it + 33) and 0x7F).toByte() }
        assertTrue(appendSink.write(a))
        assertTrue(appendSink.write(b))
        assertTrue(appendSink.flush())
        appendSink.close()
        appendSink.close()
        assertFalse(appendSink.write(byteArrayOf(1)))
        val appendBytes = java.io.File(System.getProperty("java.io.tmpdir") + "/dengy-hc-test/sink_test/append.bin").readBytes()
        assertContentEquals(a + b, appendBytes)

        val expected = ByteArray(128 * 1024) { ((it * 13 + 5) and 0xFF).toByte() }
        assertTrue(DownloadStorage.preallocate("sink_test/offset.bin", expected.size.toLong()))
        val chunkSize = 32 * 1024
        val threads = (0 until 4).map { idx ->
            thread {
                val offset = (idx * chunkSize).toLong()
                val sink = requireNotNull(DownloadStorage.openOffsetSink("sink_test/offset.bin", offset, bufferSize = 8192))
                assertTrue(sink.write(expected, idx * chunkSize, chunkSize))
                assertTrue(sink.flush())
                sink.close()
            }
        }
        threads.forEach { it.join(3000) }
        val offsetBytes = java.io.File(System.getProperty("java.io.tmpdir") + "/dengy-hc-test/sink_test/offset.bin").readBytes()
        assertContentEquals(expected, offsetBytes)
    }

    @Test
    fun hlsAimdRampsUpAndBacksOffOnRateLimit() {
        DownloadCenter.init(kv)
        val playlist32 = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:6\n")
            repeat(32) { i -> append("seg$i.ts\n") }
        }
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, playlist32, 0) }
        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val seg15Hits = AtomicInteger(0)
        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            val seg = url.substringAfterLast('/')
            val cur = inFlight.incrementAndGet()
            peak.updateAndGet { maxOf(it, cur) }
            try {
                if (seg == "seg0.ts") {
                    delay(5)
                } else {
                    delay(35)
                }
                if (seg == "seg15.ts" && seg15Hits.incrementAndGet() == 1) {
                    onResponse(429, emptyMap())
                    HttpClient.HttpBinaryResult(429, ByteArray(0), 0)
                } else {
                    onResponse(200, mapOf("content-length" to SAMPLE_MP4.size.toString()))
                    onChunk(SAMPLE_MP4)
                    HttpClient.HttpBinaryResult(200, ByteArray(0), 0, SAMPLE_MP4.size.toLong())
                }
            } finally {
                inFlight.decrementAndGet()
            }
        }

        assertTrue(DownloadCenter.enqueue(req(10, "https://cdn.test/aimd/index.m3u8")))
        awaitStatus(idOf(10), DownloadCenter.Status.DONE)
        assertTrue(peak.get() >= 10, "AIMD 应在首片成功后迅速拉高并发至 >= 10，实际 ${peak.get()}")
        assertEquals(2, seg15Hits.get(), "429 后应退避降窗并行内重试一次完成")
        assertEquals(0, DownloadCenter.snapshot().first { it.id == idOf(10) }.retryAttempt)
    }

    @Test
    fun httpStreamGetReusesKeepAliveConnectionOnCleanEof() = runBlocking {
        val acceptCount = AtomicInteger(0)
        val body = SAMPLE_MP4
        val ss = ServerSocket(0)
        val closed = AtomicBoolean(false)
        val loop = thread(isDaemon = true, name = "ka-srv") {
            while (!closed.get()) {
                val sock = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                acceptCount.incrementAndGet()
                thread(isDaemon = true) {
                    sock.use { s ->
                        val input = BufferedInputStream(s.getInputStream())
                        val out = s.getOutputStream()
                        while (!closed.get()) {
                            val lines = ArrayList<String>()
                            val buf = StringBuilder()
                            var eof = false
                            while (true) {
                                val b = input.read()
                                if (b == -1) {
                                    eof = true
                                    break
                                }
                                if (b == '\n'.code) {
                                    val line = buf.toString().trimEnd('\r')
                                    buf.clear()
                                    if (line.isEmpty()) break
                                    lines += line
                                } else {
                                    buf.append(b.toChar())
                                }
                            }
                            if (eof || lines.isEmpty()) break
                            val hdr = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: keep-alive\r\n\r\n"
                            out.write(hdr.encodeToByteArray())
                            out.write(body)
                            out.flush()
                        }
                    }
                }
            }
        }
        try {
            repeat(6) { idx ->
                val collected = java.io.ByteArrayOutputStream()
                val res = HttpClient.sendStreamingWithHeaders(
                    url = "http://127.0.0.1:${ss.localPort}/seg$idx.ts",
                    headers = mapOf("Accept-Encoding" to "identity"),
                    onResponse = { code, _ -> if (code == 200) StreamDisposition.PROCEED else StreamDisposition.ABORT },
                    onChunk = { chunk -> collected.write(chunk) },
                )
                assertEquals(200, res.status)
                assertContentEquals(body, collected.toByteArray())
            }
            assertTrue(
                acceptCount.get() < 6,
                "连续 6 次 streamGet 完整读完 EOF 后应复用 Keep-Alive TCP 连接，实际 accept=${acceptCount.get()}",
            )
        } finally {
            closed.set(true)
            runCatching { ss.close() }
            loop.join(1000)
        }
    }

    companion object {
        private val SAMPLE_MP4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".encodeToByteArray() + ByteArray(32)
    }
}

package com.dengying.player.data.download

import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 下载链路可靠性回归测试：覆盖真实回环 HTTP 传输、断点续传、队列取消、重启恢复、配额计数、HLS 熔断与持久化失败。
 */
class DownloadReliabilityRegressionTest {

    private class MemoryKv(
        var allowWrite: Boolean = true,
    ) : KeyValueStore {
        private val data = HashMap<String, String>()
        override fun getString(key: String, defValue: String): String = data[key] ?: defValue
        override fun allKeys(): Set<String> = data.keys.toSet()
        override fun putString(key: String, value: String, sync: Boolean): Boolean {
            if (!allowWrite) return false
            data[key] = value
            return true
        }
        override fun remove(key: String, sync: Boolean): Boolean {
            if (!allowWrite) return false
            data.remove(key)
            return true
        }
    }

    private data class IncomingRequest(
        val path: String,
        val headers: Map<String, String>,
    )

    private class LoopbackHttpServer(
        private val handler: (IncomingRequest, Socket) -> Unit,
    ) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        @Volatile
        private var closed = false
        private val worker = thread(isDaemon = true, name = "dload-loopback-$port") {
            while (!closed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    socket.use { sock ->
                        sock.soTimeout = 5000
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                        val requestLine = reader.readLine() ?: return@use
                        val path = requestLine.split(' ').getOrNull(1) ?: "/"
                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] =
                                    line.substring(idx + 1).trim()
                            }
                        }
                        handler(IncomingRequest(path, headers), sock)
                    }
                }
            }
        }

        override fun close() {
            closed = true
            runCatching { server.close() }
            worker.join(1000)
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
        DownloadStorage.init(System.getProperty("java.io.tmpdir") + "/dengy-reliability-test")
        DownloadStorage.deleteAll()
        kv = MemoryKv()
        DownloadCenter.resetForTest()
        DownloadCenter.scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        DownloadCenter.failSegmentsFrom = 0
        DownloadCenter.onSegmentAttempt = null
        DownloadCenter.onRetryDelay = null
        DownloadCenter.setUrlResolver(null)
        HttpClient.streamingForTest = null
        HttpClient.streamingWithHeadersForTest = null
        HttpClient.textForTest = null
    }

    @AfterTest
    fun tearDown() {
        waitForIdle()
        DownloadCenter.clearAll()
        DownloadStorage.deleteAll()
        DownloadCenter.resetForTest()
        DownloadCenter.scope = originalScope
        HttpClient.streamingForTest = originalStreaming
        HttpClient.streamingWithHeadersForTest = originalStreamingWithHeaders
        HttpClient.textForTest = originalText
        DownloadCenter.failSegmentsFrom = originalFailSegmentsFrom
        DownloadCenter.onSegmentAttempt = originalSegmentAttempt
        DownloadCenter.onRetryDelay = originalRetryDelay
        DownloadCenter.setUrlResolver(null)
    }

    private fun req(id: Int, url: String, rawUrl: String = url) = DownloadCenter.Request(
        vodId = id.toLong(),
        source = "test",
        vodName = "测试影片",
        vodPic = "",
        episodeIndex = id,
        episodeName = "第${id}集",
        url = url,
        rawEpisodeUrl = rawUrl,
    )

    private fun waitForIdle(timeoutMs: Long = 15_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (DownloadCenter.snapshot().none {
                    it.status == DownloadCenter.Status.QUEUED ||
                        it.status == DownloadCenter.Status.RUNNING
                }
            ) return
            Thread.sleep(10)
        }
    }

    private fun awaitStatus(id: String, want: DownloadCenter.Status, timeoutMs: Long = 15_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val item = DownloadCenter.snapshot().firstOrNull { it.id == id }
            if (item?.status == want) return
            if ((want == DownloadCenter.Status.DONE && item?.status == DownloadCenter.Status.FAILED) ||
                (want == DownloadCenter.Status.FAILED && item?.status == DownloadCenter.Status.DONE)
            ) {
                val all = DownloadCenter.snapshot().map { "${it.id}:${it.status}:${it.error}" }
                assertEquals(want, item.status, "unexpected terminal status, items=$all")
            }
            Thread.sleep(10)
        }
        val all = DownloadCenter.snapshot().map { "${it.id}:${it.status}:${it.error}" }
        assertEquals(want, DownloadCenter.snapshot().firstOrNull { it.id == id }?.status, "items=$all")
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(10)
        }
        return cond()
    }

    private fun sampleMp4(size: Int = 64): ByteArray =
        ByteArray(size) { ((it * 3) % 127 + 1).toByte() }.also {
            it[0] = 0
            it[1] = 0
            it[2] = 0
            it[3] = 0x18
            "ftypisom".encodeToByteArray().copyInto(it, 4)
        }

    private fun persistedItemJson(
        id: String,
        ep: Int,
        status: String,
        rawEpisodeUrl: String = "https://e.test/ep$ep.mp4",
    ): String = """{
        "id":"$id","vodId":$ep,"source":"test","vodName":"测试影片","vodPic":"",
        "episodeIndex":$ep,"episodeName":"第${ep}集","status":"$status","progress":0.0,
        "bytes":0,"localPath":"","error":"","createdAt":$ep,"rawEpisodeUrl":"$rawEpisodeUrl"
    }"""

    @Test
    fun bug01_prematureChunkedEofNeverMarksDone() {
        val chunk = ByteArray(1024) { (it % 127 + 1).toByte() }
        chunk[0] = 0
        chunk[1] = 0
        chunk[2] = 0
        chunk[3] = 0x18
        "ftypisom".encodeToByteArray().copyInto(chunk, 4)

        LoopbackHttpServer { _, sock ->
            val out = sock.getOutputStream()
            out.write(
                (
                    "HTTP/1.1 200 OK\r\n" +
                        "Transfer-Encoding: chunked\r\n" +
                        "Content-Type: video/mp4\r\n\r\n" +
                        "${chunk.size.toString(16)}\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            out.write(chunk)
            out.write("\r\n".toByteArray(Charsets.ISO_8859_1))
            out.flush()
            // 故意省略结束块 0\r\n\r\n 并立刻断开，制造 Premature EOF
        }.use { server ->
            DownloadCenter.init(kv)
            DownloadCenter.enqueue(req(1, "http://127.0.0.1:${server.port}/truncated.mp4"))
            awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)

            val item = DownloadCenter.snapshot().first { it.id == "v1_test_1" }
            assertEquals(DownloadCenter.Status.FAILED, item.status, "提前断流绝不能标记为 DONE")
            assertFalse(DownloadStorage.exists("v1_test_1/video.mp4"), "残缺文件绝不能提交为正式文件")
        }
    }

    @Test
    fun bug06_firstMp4DownloadWritesResumeMetaAndResumesWithRange() {
        val fullPayload = ByteArray(2048) { ((it * 7) % 127 + 1).toByte() }
        fullPayload[0] = 0
        fullPayload[1] = 0
        fullPayload[2] = 0
        fullPayload[3] = 0x18
        "ftypisom".encodeToByteArray().copyInto(fullPayload, 4)

        val seenRanges = CopyOnWriteArrayList<String>()
        val seenIfRanges = CopyOnWriteArrayList<String>()
        val calls = AtomicInteger(0)

        LoopbackHttpServer { request, sock ->
            val call = calls.incrementAndGet()
            seenRanges.add(request.headers["range"] ?: "")
            seenIfRanges.add(request.headers["if-range"] ?: "")
            val out = sock.getOutputStream()
            if (call == 1) {
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Length: ${fullPayload.size}\r\n" +
                            "ETag: \"v1\"\r\n" +
                            "Content-Type: video/mp4\r\n\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                out.write(fullPayload, 0, 1024)
                out.flush()
                // 首次下载写完一半后断流
            } else {
                val tail = fullPayload.copyOfRange(1024, fullPayload.size)
                out.write(
                    (
                        "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Range: bytes 1024-${fullPayload.lastIndex}/${fullPayload.size}\r\n" +
                            "Content-Length: ${tail.size}\r\n" +
                            "ETag: \"v1\"\r\n" +
                            "Content-Type: video/mp4\r\n\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                out.write(tail)
                out.flush()
            }
        }.use { server ->
            DownloadCenter.init(kv)
            val url = "http://127.0.0.1:${server.port}/movie.mp4"
            DownloadCenter.enqueue(req(1, url))
            awaitStatus("v1_test_1", DownloadCenter.Status.DONE)

            assertEquals(listOf("", "bytes=1024-"), seenRanges, "重试必须携带断点 Range 头")
            assertEquals(listOf("", "\"v1\""), seenIfRanges, "重试必须携带 ETag 对应的 If-Range 头")
            val meta = DownloadResumeStore.readResume("v1_test_1")
            assertNotNull(meta, "首次 MP4 下载必须落盘 resume.json")
            assertEquals(fullPayload.size.toLong(), meta.expectedTotalBytes)
            assertEquals("\"v1\"", meta.etag)
            assertEquals(fullPayload.size.toLong(), DownloadStorage.sizeOf("v1_test_1/video.mp4"))
            assertTrue(
                fullPayload.contentEquals(DownloadStorage.readHead("v1_test_1/video.mp4", fullPayload.size) ?: ByteArray(0)),
                "断点续传拼装后的最终文件必须与完整载荷逐字节一致",
            )
        }
    }

    @Test
    fun bug07_realHttp403TriggersUrlRefreshOnce() {
        val mp4 = ByteArray(128) { (it + 1).toByte() }
        mp4[0] = 0
        mp4[1] = 0
        mp4[2] = 0
        mp4[3] = 0x18
        "ftypisom".encodeToByteArray().copyInto(mp4, 4)

        val paths = CopyOnWriteArrayList<String>()
        val refreshCalls = AtomicInteger(0)

        LoopbackHttpServer { request, sock ->
            paths.add(request.path)
            val out = sock.getOutputStream()
            if (request.path == "/expired.mp4") {
                out.write(
                    (
                        "HTTP/1.1 403 Forbidden\r\n" +
                            "Content-Length: 9\r\n\r\n" +
                            "Forbidden"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                out.flush()
            } else {
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Length: ${mp4.size}\r\n" +
                            "Content-Type: video/mp4\r\n\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                out.write(mp4)
                out.flush()
            }
        }.use { server ->
            DownloadCenter.init(kv)
            DownloadCenter.setUrlResolver { _, _, _, _ ->
                refreshCalls.incrementAndGet()
                ResolvedPlayTarget("http://127.0.0.1:${server.port}/fresh.mp4")
            }
            DownloadCenter.enqueue(req(1, "http://127.0.0.1:${server.port}/expired.mp4"))
            awaitStatus("v1_test_1", DownloadCenter.Status.DONE)

            assertEquals(1, refreshCalls.get(), "403 必须触发一次地址刷新")
            assertEquals(listOf("/expired.mp4", "/fresh.mp4"), paths, "刷新后必须改用新地址请求")
            assertEquals(mp4.size.toLong(), DownloadStorage.sizeOf("v1_test_1/video.mp4"))
        }
    }

    @Test
    fun bug02_removeQueuedFourthTaskNeverDownloads() {
        val mp4 = sampleMp4()
        val firstThreeStarted = CountDownLatch(3)
        val releaseFirstThree = AtomicBoolean(false)
        val requestedUrls = CopyOnWriteArrayList<String>()

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            requestedUrls.add(url)
            onResponse(200, mapOf("content-length" to mp4.size.toString()))
            firstThreeStarted.countDown()
            while (!releaseFirstThree.get()) delay(10)
            onChunk(mp4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
        }

        DownloadCenter.init(kv)
        repeat(4) { i ->
            assertTrue(DownloadCenter.enqueue(req(i + 1, "https://e.test/${i + 1}.mp4")))
        }
        assertTrue(firstThreeStarted.await(5, TimeUnit.SECONDS))
        assertTrue(awaitCondition {
            DownloadCenter.snapshot().firstOrNull { it.id == "v4_test_4" }?.status == DownloadCenter.Status.QUEUED
        })

        assertTrue(DownloadCenter.remove("v4_test_4"))
        releaseFirstThree.set(true)
        waitForIdle()
        Thread.sleep(100)

        assertFalse(requestedUrls.contains("https://e.test/4.mp4"), "已删除的第 4 个排队任务绝不能发起请求: $requestedUrls")
        assertFalse(DownloadStorage.exists("v4_test_4/video.mp4"), "已删除的第 4 个任务绝不能落盘")
    }

    @Test
    fun bug02_clearAllDropsQueuedTasksAndNeverWritesFiles() {
        val mp4 = sampleMp4()
        val firstThreeStarted = CountDownLatch(3)
        val releaseFirstThree = AtomicBoolean(false)
        val requestedUrls = CopyOnWriteArrayList<String>()

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            requestedUrls.add(url)
            onResponse(200, mapOf("content-length" to mp4.size.toString()))
            firstThreeStarted.countDown()
            while (!releaseFirstThree.get()) delay(10)
            onChunk(mp4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
        }

        DownloadCenter.init(kv)
        repeat(5) { i ->
            assertTrue(DownloadCenter.enqueue(req(i + 1, "https://e.test/${i + 1}.mp4")))
        }
        assertTrue(firstThreeStarted.await(5, TimeUnit.SECONDS))

        assertTrue(DownloadCenter.clearAll())
        releaseFirstThree.set(true)
        Thread.sleep(200)

        assertTrue(DownloadCenter.snapshot().isEmpty(), "清空后任务列表必须为空")
        assertFalse(requestedUrls.contains("https://e.test/4.mp4"), "清空后排队任务 4 绝不能再启动: $requestedUrls")
        assertFalse(requestedUrls.contains("https://e.test/5.mp4"), "清空后排队任务 5 绝不能再启动: $requestedUrls")
        assertFalse(DownloadStorage.exists("v4_test_4/video.mp4"))
        assertFalse(DownloadStorage.exists("v5_test_5/video.mp4"))
    }

    @Test
    fun bug03_coldStartRestoresMoreThanThreeTasks() {
        val mp4 = sampleMp4()
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            delay(20)
            onResponse(200, mapOf("content-length" to mp4.size.toString()))
            onChunk(mp4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
        }

        val jsonItems = (1..5).map { i ->
            val id = "v${i}_test_$i"
            DownloadResumeStore.writeResume(
                id,
                DownloadResumeMeta("https://e.test/$i.mp4", expectedTotalBytes = mp4.size.toLong()),
            )
            persistedItemJson(id, i, "QUEUED", "https://e.test/$i.mp4")
        }
        kv.putString(DownloadCenter.KEY_ITEMS, "[${jsonItems.joinToString(",")}]", sync = true)

        DownloadCenter.init(kv)
        assertTrue(
            awaitCondition(10_000L) {
                DownloadCenter.snapshot().count { it.status == DownloadCenter.Status.DONE } == 5
            },
            "冷启动恢复超过 3 个任务时必须全部调度完成: ${DownloadCenter.snapshot().map { it.id to it.status }}",
        )
    }

    @Test
    fun bug04_coldStartWithoutResumeMetaResolvesUrlAndNeverRequestsEmpty() {
        val mp4 = sampleMp4()
        val requestedUrls = CopyOnWriteArrayList<String>()
        val resolverCalls = AtomicInteger(0)

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            requestedUrls.add(url)
            if (url.isEmpty()) {
                HttpClient.HttpBinaryResult(0, ByteArray(0), 0)
            } else {
                onResponse(200, mapOf("content-length" to mp4.size.toString()))
                onChunk(mp4)
                HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
            }
        }
        DownloadCenter.setUrlResolver { _, _, _, raw ->
            resolverCalls.incrementAndGet()
            assertEquals("https://origin.test/play/1", raw)
            ResolvedPlayTarget("https://cdn.test/resolved-1.mp4")
        }

        kv.putString(
            DownloadCenter.KEY_ITEMS,
            "[${persistedItemJson("v1_test_1", 1, "RUNNING", "https://origin.test/play/1")}]",
            sync = true,
        )

        DownloadCenter.init(kv)
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)

        assertEquals(1, resolverCalls.get(), "无 resume.json 时必须通过解析器重新解析有效地址")
        assertFalse(requestedUrls.any { it.isEmpty() }, "绝不能发起空 URL 请求: $requestedUrls")
        assertEquals(listOf("https://cdn.test/resolved-1.mp4"), requestedUrls)
    }

    @Test
    fun bug04_coldStartWithHlsPlanRoutesToHlsWithoutResumeMeta() {
        val segBytes = sampleMp4(32)
        val requestedUrls = CopyOnWriteArrayList<String>()
        val dir = "v1_test_1"

        assertTrue(
            DownloadResumeStore.writeHlsPlan(
                dir,
                DownloadHlsPlanData(
                    variantUrl = "https://cdn.test/master.m3u8",
                    localPlaylist = "#EXTM3U\n#EXTINF:5.0,\nseg0.ts\n",
                    resources = listOf(DownloadHlsResource("seg0.ts", "https://cdn.test/seg0.ts", 5.0)),
                ),
            ),
        )
        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            requestedUrls.add(url)
            onResponse(200, mapOf("content-length" to segBytes.size.toString()))
            onChunk(segBytes)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, segBytes.size.toLong())
        }

        kv.putString(
            DownloadCenter.KEY_ITEMS,
            "[${persistedItemJson(dir, 1, "RUNNING", "https://origin.test/ep/1")}]",
            sync = true,
        )

        DownloadCenter.init(kv)
        awaitStatus(dir, DownloadCenter.Status.DONE)

        assertEquals(listOf("https://cdn.test/seg0.ts"), requestedUrls, "存在 hls_plan.json 时必须走 HLS 分片续传")
        assertTrue(DownloadStorage.exists("$dir/index.m3u8"), "恢复 HLS 完成后必须生成本地 index.m3u8")
        assertFalse(DownloadStorage.exists("$dir/video.mp4"))
    }

    @Test
    fun bug05_retryRestoredFailedTaskWithoutResumeMetaSucceeds() {
        val mp4 = sampleMp4()
        val requestedUrls = CopyOnWriteArrayList<String>()

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            requestedUrls.add(url)
            onResponse(200, mapOf("content-length" to mp4.size.toString()))
            onChunk(mp4)
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
        }
        DownloadCenter.setUrlResolver { _, _, _, raw ->
            assertEquals("https://origin.test/failed-ep", raw)
            ResolvedPlayTarget("https://cdn.test/retried.mp4")
        }

        kv.putString(
            DownloadCenter.KEY_ITEMS,
            "[${persistedItemJson("v1_test_1", 1, "FAILED", "https://origin.test/failed-ep")}]",
            sync = true,
        )

        DownloadCenter.init(kv)
        assertTrue(DownloadCenter.retry("v1_test_1"), "重启后 FAILED 任务在有 rawEpisodeUrl/resolver 时必须允许 retry")
        awaitStatus("v1_test_1", DownloadCenter.Status.DONE)
        assertEquals(listOf("https://cdn.test/retried.mp4"), requestedUrls)
    }

    @Test
    fun bug10_pauseOnSystemQuotaNeverExceedsMaxActiveJobs() {
        val mp4 = sampleMp4()
        val firstThreeStarted = CountDownLatch(3)
        val allowNewToFinish = CountDownLatch(1)
        val inFlightNew = AtomicInteger(0)
        val peakNew = AtomicInteger(0)
        val peakRunningItems = AtomicInteger(0)

        HttpClient.streamingWithHeadersForTest = { url, _, _, _, onResponse, onChunk ->
            if (url.contains("/old-")) {
                onResponse(200, mapOf("content-length" to mp4.size.toString()))
                firstThreeStarted.countDown()
                while (true) delay(10)
                @Suppress("UNREACHABLE_CODE")
                HttpClient.HttpBinaryResult(0, ByteArray(0), 0)
            } else {
                val cur = inFlightNew.incrementAndGet()
                peakNew.updateAndGet { maxOf(it, cur) }
                peakRunningItems.updateAndGet {
                    maxOf(it, DownloadCenter.snapshot().count { item -> item.status == DownloadCenter.Status.RUNNING })
                }
                onResponse(200, mapOf("content-length" to mp4.size.toString()))
                try {
                    allowNewToFinish.await(5, TimeUnit.SECONDS)
                    onChunk(mp4)
                    HttpClient.HttpBinaryResult(200, ByteArray(0), 0, mp4.size.toLong())
                } finally {
                    inFlightNew.decrementAndGet()
                }
            }
        }

        DownloadCenter.init(kv)
        repeat(3) { i ->
            assertTrue(DownloadCenter.enqueue(req(i + 1, "https://e.test/old-${i + 1}.mp4")))
        }
        assertTrue(firstThreeStarted.await(5, TimeUnit.SECONDS))

        DownloadCenter.pauseOnSystemQuota("配额耗尽")

        repeat(6) { i ->
            assertTrue(DownloadCenter.enqueue(req(i + 10, "https://e.test/new-${i + 10}.mp4")))
        }
        Thread.sleep(250)
        val runningCount = DownloadCenter.snapshot().count { it.status == DownloadCenter.Status.RUNNING }
        allowNewToFinish.countDown()
        waitForIdle()

        assertTrue(
            runningCount <= DownloadCenter.MAX_ACTIVE_JOBS && peakRunningItems.get() <= DownloadCenter.MAX_ACTIVE_JOBS,
            "配额暂停后重新入队，同时 RUNNING 数绝不能超过 3: snapshotRunning=$runningCount peakRunning=${peakRunningItems.get()} peakInFlight=${peakNew.get()}",
        )
        assertEquals(6, DownloadCenter.snapshot().count { it.status == DownloadCenter.Status.DONE })
    }

    @Test
    fun bug11_hlsCircuitBreakerStopsRemainingThirtySegments() {
        val playlist = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
            repeat(30) { i ->
                append("#EXTINF:5.0,\nseg$i.ts\n")
            }
        }
        val segmentRequests = AtomicInteger(0)
        HttpClient.textForTest = { _, _, _, _ -> HttpClient.HttpResult(200, playlist, 0) }
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, _ ->
            segmentRequests.incrementAndGet()
            delay(20)
            onResponse(503, emptyMap())
            HttpClient.HttpBinaryResult(503, ByteArray(0), 0)
        }

        DownloadCenter.init(kv)
        assertTrue(DownloadCenter.enqueue(req(1, "https://e.test/thirty.m3u8")))
        awaitStatus("v1_test_1", DownloadCenter.Status.FAILED)

        assertTrue(
            segmentRequests.get() <= 7,
            "连续失败 5 次熔断后不得继续请求剩余分片（期望 <=7，实际 ${segmentRequests.get()}）",
        )
        assertEquals("连续分片失败，已停止下载", DownloadCenter.snapshot().first().error)
    }

    @Test
    fun bug12_kvPersistFailureRejectsEnqueueAndLeavesNoGhostState() {
        val requests = AtomicInteger(0)
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            requests.incrementAndGet()
            onResponse(200, emptyMap())
            onChunk(sampleMp4())
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0)
        }

        kv.allowWrite = false
        DownloadCenter.init(kv)

        val accepted = DownloadCenter.enqueue(req(1, "https://e.test/fail-persist.mp4"))
        Thread.sleep(150)

        assertFalse(accepted, "KV 持久化失败时 enqueue 必须返回 false")
        assertTrue(DownloadCenter.snapshot().isEmpty(), "KV 持久化失败时不能残留内存幽灵任务")
        assertEquals(0, requests.get(), "KV 持久化失败时绝不能发起下载请求")
    }

    @Test
    fun risk05_concurrentProgressObserversAndRemovalsStayConsistent() {
        val chunk = sampleMp4(256)
        val errors = CopyOnWriteArrayList<Throwable>()
        HttpClient.streamingWithHeadersForTest = { _, _, _, _, onResponse, onChunk ->
            onResponse(200, mapOf("content-length" to (chunk.size * 20).toString()))
            repeat(20) {
                onChunk(chunk)
                delay(5)
            }
            HttpClient.HttpBinaryResult(200, ByteArray(0), 0, (chunk.size * 20).toLong())
        }

        DownloadCenter.init(kv)
        val churnDone = AtomicBoolean(false)
        val observerThread = thread(isDaemon = true) {
            while (!churnDone.get()) {
                val obs: (List<DownloadCenter.Item>) -> Unit = { list -> list.size }
                try {
                    DownloadCenter.addObserver(obs)
                    DownloadCenter.snapshot()
                    DownloadCenter.removeObserver(obs)
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        }

        try {
            repeat(6) { i ->
                assertTrue(DownloadCenter.enqueue(req(i + 1, "https://e.test/stress-${i + 1}.mp4")))
            }
            Thread.sleep(30)
            DownloadCenter.remove("v2_test_2")
            DownloadCenter.remove("v5_test_5")
            waitForIdle()
        } finally {
            churnDone.set(true)
            observerThread.join(2000)
        }

        assertTrue(errors.isEmpty(), "并发进度更新、观察者增删与任务移除不得抛出异常: $errors")
        val remainingIds = DownloadCenter.snapshot().map { it.id }.toSet()
        assertFalse("v2_test_2" in remainingIds)
        assertFalse("v5_test_5" in remainingIds)
        assertEquals(setOf("v1_test_1", "v3_test_3", "v4_test_4", "v6_test_6"), remainingIds)
        assertTrue(DownloadCenter.snapshot().all { it.status == DownloadCenter.Status.DONE })
    }

    @Test
    fun imp02_http412And416RangeValidationMatrix() {
        val fullPayload = sampleMp4(1024)
        val calls = AtomicInteger(0)
        val seenRanges = CopyOnWriteArrayList<String>()

        LoopbackHttpServer { request, sock ->
            val call = calls.incrementAndGet()
            seenRanges.add(request.headers["range"] ?: "")
            val out = sock.getOutputStream()
            if (call == 1) {
                // 首次携带旧 ETag 触发 412，要求清理旧 .part 并从头重下
                out.write("HTTP/1.1 412 Precondition Failed\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                out.flush()
            } else {
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Length: ${fullPayload.size}\r\n" +
                            "ETag: \"v2\"\r\n" +
                            "Content-Type: video/mp4\r\n\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                out.write(fullPayload)
                out.flush()
            }
        }.use { server ->
            val url = "http://127.0.0.1:${server.port}/rotated.mp4"
            val dir = "v1_test_1"
            assertTrue(DownloadStorage.writeBytes("$dir/video.mp4.part", fullPayload.copyOfRange(0, 256)))
            assertTrue(
                DownloadResumeStore.writeResume(
                    dir,
                    DownloadResumeMeta(
                        resolvedUrl = url,
                        etag = "\"v1\"",
                        expectedTotalBytes = fullPayload.size.toLong(),
                    ),
                ),
            )
            DownloadCenter.init(kv)
            DownloadCenter.enqueue(req(1, url))
            awaitStatus(dir, DownloadCenter.Status.DONE)

            assertEquals(listOf("bytes=256-", ""), seenRanges, "412 后必须丢弃失效分片并不带 Range 从头重下")
            assertEquals("\"v2\"", DownloadResumeStore.readResume(dir)?.etag)
            assertEquals(fullPayload.size.toLong(), DownloadStorage.sizeOf("$dir/video.mp4"))
        }

        // 第二组：.part 已完整，服务端返回 416 时直接提交正式文件
        DownloadCenter.clearAll()
        DownloadStorage.deleteAll()
        DownloadCenter.resetForTest()
        val calls416 = AtomicInteger(0)
        LoopbackHttpServer { _, sock ->
            calls416.incrementAndGet()
            val out = sock.getOutputStream()
            out.write(
                (
                    "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                        "Content-Range: bytes */${fullPayload.size}\r\n" +
                        "Content-Length: 0\r\n\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            out.flush()
        }.use { server ->
            val url = "http://127.0.0.1:${server.port}/already-full.mp4"
            val dir = "v2_test_2"
            assertTrue(DownloadStorage.writeBytes("$dir/video.mp4.part", fullPayload))
            assertTrue(
                DownloadResumeStore.writeResume(
                    dir,
                    DownloadResumeMeta(
                        resolvedUrl = url,
                        etag = "\"v2\"",
                        expectedTotalBytes = fullPayload.size.toLong(),
                    ),
                ),
            )
            DownloadCenter.init(kv)
            DownloadCenter.enqueue(req(2, url))
            awaitStatus(dir, DownloadCenter.Status.DONE)

            assertEquals(1, calls416.get(), "416 且本地 .part 已达完整长度时应直接提交，不再重下")
            assertEquals(fullPayload.size.toLong(), DownloadStorage.sizeOf("$dir/video.mp4"))
            assertFalse(DownloadStorage.exists("$dir/video.mp4.part"))
        }
    }

    @Test
    fun clearAllMidHlsStreamLeavesZeroFilesOnDisk() {
        val dir = "v1_test_1"
        val segChunk1 = ByteArray(1024) { 0x47 }
        val segChunk2 = ByteArray(1024) { 0x48 }
        val firstChunkWritten = CountDownLatch(1)
        val allowDelayedChunk = CountDownLatch(1)
        val delayedWriteDone = CountDownLatch(1)
        val playlist = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:10\n")
            repeat(6) { i -> append("#EXTINF:5.0,\nseg$i.ts\n") }
        }

        LoopbackHttpServer { request, sock ->
            val out = sock.getOutputStream()
            if (request.path.endsWith(".m3u8")) {
                val body = playlist.toByteArray()
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nContent-Type: application/vnd.apple.mpegurl\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1),
                )
                out.write(body)
                out.flush()
            } else {
                val total = segChunk1.size + segChunk2.size
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Length: $total\r\nContent-Type: video/mp2t\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1),
                )
                out.write(segChunk1)
                out.flush()
                if (request.path.endsWith("seg0.ts")) {
                    firstChunkWritten.countDown()
                    allowDelayedChunk.await(5, TimeUnit.SECONDS)
                    runCatching {
                        out.write(segChunk2)
                        out.flush()
                    }
                    delayedWriteDone.countDown()
                } else {
                    allowDelayedChunk.await(5, TimeUnit.SECONDS)
                    runCatching {
                        out.write(segChunk2)
                        out.flush()
                    }
                }
            }
        }.use { server ->
            DownloadCenter.init(kv)
            assertTrue(DownloadCenter.enqueue(req(1, "http://127.0.0.1:${server.port}/live.m3u8")))
            assertTrue(firstChunkWritten.await(5, TimeUnit.SECONDS), "首分片应开始写入")
            Thread.sleep(60)

            assertTrue(DownloadCenter.clearAll())
            allowDelayedChunk.countDown()
            delayedWriteDone.await(2, TimeUnit.SECONDS)
            Thread.sleep(300)

            assertTrue(DownloadCenter.snapshot().isEmpty())
            assertFalse(
                DownloadStorage.exists(dir),
                "clearAll 后在途分片不得再写入或重建任务目录，残余=${DownloadStorage.listParts(dir)}",
            )
            assertTrue(
                DownloadStorage.listParts(dir).isEmpty(),
                "clearAll 后磁盘不得残留任何 .part 分片",
            )
        }
    }
}

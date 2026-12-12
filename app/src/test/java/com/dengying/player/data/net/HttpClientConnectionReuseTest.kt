package com.dengying.player.data.net

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 验证 `HttpClient` 的 HTTP/1.1 keep-alive 连接复用与异常连接丢弃契约。
 *
 * 通过本地裸 `ServerSocket` 统计真实 `accept()` 连接数（因 Android 单元测试环境不包含 `com.sun.net.httpserver`），覆盖正常 2xx 复用、读完响应流后 `disconnect()` 不破坏连接池、302 无响应体丢弃连接及 404 读完错误正文后复用连接等场景。
 */
class HttpClientConnectionReuseTest {

    private lateinit var server: KeepAliveServer

    @Before
    fun setUp() {
        server = KeepAliveServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    /** 验证对同一主机连续发起 3 次 GET 请求时，底层仅建立 1 条 TCP 连接并复用 keep-alive 连接池。 */
    @Test
    fun repeatedGetReusesSingleConnection() = runBlocking {
        repeat(3) {
            val r = HttpClient.get("${server.base}/json")
            assertEquals("请求应成功", 200, r.status)
            assertTrue("应拿到响应体", r.body.contains("\"ok\":true"))
        }

        assertEquals("3 次请求应真的到达服务端", 3, server.hits.get())
        assertEquals(
            "3 次 GET 应复用同一条 TCP 连接（服务端只 accept 一次）；" +
                "出现多个说明连接池失效",
            1,
            server.connectionCount(),
        )
    }

    /** 验证响应流读取完毕并关闭后，再调用 `disconnect()` 为空操作且不影响同一主机的后续连接复用。 */
    @Test
    fun unconditionalDisconnectAfterDrainedBodyIsNoOp() {
        repeat(3) {
            val conn = URL("${server.base}/json").openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                assertEquals(200, conn.responseCode)
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }

        assertEquals("对照：3 次请求到达服务端", 3, server.hits.get())
        assertEquals(
            "对照：响应体读干净后 disconnect() 是空操作，连接已回池，" +
                "故仍只 accept 1 次。若这里变成 3，说明连接池行为变了，" +
                "「删掉 disconnect 以启用复用」的伪优化就该重新评估",
            1,
            server.connectionCount(),
        )
    }

    /** 验证 302 响应无可用响应体导致流无法读净时，必须丢弃该 socket（两次请求分别建立连接），避免污染后续请求的连接池。 */
    @Test
    fun unreadableRedirectBodyDiscardsSocketInsteadOfPoisoningPool() = runBlocking {
        val r302 = HttpClient.get("${server.base}/redirect")
        assertEquals("3xx 按失败口径返回（不跟随重定向）", 302, r302.status)

        val r200 = HttpClient.get("${server.base}/json")
        assertEquals("毒连接不应污染后续请求", 200, r200.status)
        assertTrue(r200.body.contains("\"ok\":true"))

        assertEquals(
            "302 的响应体读不干净，该 socket 必须丢弃；" +
                "故 302 与 200 应各占一条连接（accept 2 次）",
            2,
            server.connectionCount(),
        )
    }

    /** 验证 404 错误响应在 `errorStream` 正文读取干净后，底层连接仍可回池复用，且调用方能够完整读取错误页面正文。 */
    @Test
    fun errorResponseWithReadableBodyStillReusesConnection() = runBlocking {
        val r1 = HttpClient.get("${server.base}/missing")
        assertEquals(404, r1.status)
        assertTrue("应读到错误页正文（用于区分网关劫持页与站点改版）", r1.body.contains("nope"))

        val r2 = HttpClient.get("${server.base}/json")
        assertEquals(200, r2.status)

        assertEquals(
            "404 正文已读干净，连接应回池复用（accept 1 次）",
            1,
            server.connectionCount(),
        )
    }

    /**
     * 最小化 HTTP/1.1 keep-alive 测试服务端。
     *
     * 负责接受连接、统计真实 `accept()` 次数并返回定长响应，以 `accept()` 计数作为底层 TCP 连接数的唯一判据。
     */
    private class KeepAliveServer {

        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

        /** 服务端累计 `accept()` 返回的真实 TCP 连接总数（不依赖易受本地端口复用干扰的客户端源端口去重）。 */
        private val accepted = AtomicInteger(0)

        /** 服务端见过的客户端源端口集合——仅作诊断用，不作断言判据 */
        private val clientPorts = ConcurrentHashMap.newKeySet<Int>()

        /** 请求命中次数（确认请求真的到达了服务端，而不是被缓存/短路） */
        val hits = AtomicInteger(0)

        @Volatile
        private var running = true

        private val workers = CopyOnWriteArrayList<Thread>()

        val base: String get() = "http://127.0.0.1:${server.localPort}"

        fun connectionCount(): Int = accepted.get()

        fun start() {
            val acceptor = Thread {
                while (running) {
                    val socket = try {
                        server.accept()
                    } catch (e: IOException) {
                        break
                    }
                    accepted.incrementAndGet()
                    clientPorts.add(socket.port)
                    val worker = Thread { serve(socket) }
                    worker.isDaemon = true
                    workers.add(worker)
                    worker.start()
                }
            }
            acceptor.isDaemon = true
            acceptor.start()
        }

        fun stop() {
            running = false
            try {
                server.close()
            } catch (e: Exception) {
            }
        }

        /** 在**同一条 socket** 上循环处理请求——这就是 keep-alive */
        private fun serve(socket: Socket) {
            try {
                socket.use { sock ->
                    sock.soTimeout = 5000
                    val input = sock.getInputStream().buffered()
                    val output = sock.getOutputStream()
                    while (running) {
                        val requestLine = readLine(input) ?: break
                        if (requestLine.isEmpty()) continue
                        val path = requestLine.split(' ').getOrNull(1) ?: break
                        while (true) {
                            val header = readLine(input) ?: return
                            if (header.isEmpty()) break
                        }
                        hits.incrementAndGet()
                        when (path) {
                            "/json" -> respond(output, 200, """{"ok":true,"list":[1,2,3]}""")
                            "/missing" -> respond(output, 404, """{"err":"nope"}""")
                            "/redirect" -> {
                                output.write(
                                    (
                                        "HTTP/1.1 302 Found\r\n" +
                                            "Location: /json\r\n" +
                                            "Content-Length: 100\r\n" +
                                            "Connection: keep-alive\r\n\r\n" +
                                            "0123456789"
                                        ).toByteArray(Charsets.UTF_8),
                                )
                                output.flush()
                            }
                            else -> respond(output, 404, "{}")
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }

        private fun respond(output: OutputStream, code: Int, body: String) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val reason = if (code == 200) "OK" else "Error"
            val head = "HTTP/1.1 $code $reason\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: keep-alive\r\n\r\n"
            output.write(head.toByteArray(Charsets.UTF_8))
            output.write(bytes)
            output.flush()
        }

        private fun readLine(input: InputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c == -1) return if (sb.isEmpty()) null else sb.toString()
                if (c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
            }
        }
    }
}

package com.dengying.player.data.net

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * `HttpClient` 在 Android 端连接复用与异常响应丢弃契约的仪器测试。
 *
 * 通过本地最小 HTTP/1.1 keep-alive 服务端统计 `accept()` 次数，验证流读尽后的连接复用以及响应体未读尽且无 `errorStream` 时丢弃 socket 的行为。
 */
@RunWith(AndroidJUnit4::class)
class HttpClientConnectionReuseDeviceTest {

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

    /** 验证对同一主机连续发起 3 次 GET 请求时应复用连接，仅建立 1 条 TCP 连接。 */
    @Test
    fun newImplementationReusesConnection() = runBlocking {
        repeat(3) {
            val r = HttpClient.get("${server.base}/json")
            assertEquals("请求应成功", 200, r.status)
            assertTrue("应拿到响应体", r.body.contains("\"ok\":true"))
        }

        assertEquals("3 次请求应真的到达服务端", 3, server.hits.get())
        assertEquals(
            "3 次 GET 应复用同一条 TCP 连接（服务端只 accept 一次）；" +
                "accept 多次说明连接池失效",
            1,
            server.connectionCount(),
        )
    }

    /** 验证响应体读尽后调用 `disconnect()` 不会关闭已归还连接池的连接，连续 3 次请求仍只建立 1 条 TCP 连接。 */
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
            "对照：真机上响应体读干净后 disconnect() 同样是空操作，" +
                "连接已回池，故仍只 accept 1 次。若这里变成 3，说明真机连接池" +
                "行为与 JVM 不同，「删掉 disconnect 以启用复用」需重新评估",
            1,
            server.connectionCount(),
        )
    }

    /** 验证响应体未读尽且 `getErrorStream()` 为 `null`（如定长 302 响应截断）时必须丢弃底层 socket，避免后续请求读到残留数据。 */
    @Test
    fun unreadableRedirectBodyDiscardsSocket() = runBlocking {
        val r302 = HttpClient.get("${server.base}/redirect")
        assertEquals("3xx 按失败口径返回（不跟随重定向）", 302, r302.status)

        val r200 = HttpClient.get("${server.base}/json")
        assertEquals("毒连接不应污染后续请求", 200, r200.status)
        assertTrue(r200.body.contains("\"ok\":true"))

        assertEquals(
            "302 响应体读不干净，该 socket 必须丢弃；故 302 与 200 应各占一条连接",
            2,
            server.connectionCount(),
        )
    }

    /** 本地最小 HTTP/1.1 keep-alive 测试服务端，负责接受连接、累计 `accept()` 次数并返回定长响应。 */
    private class KeepAliveServer {

        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

        /** `accept()` 返回次数 = 真实 TCP 连接数 */
        private val accepted = AtomicInteger(0)

        /** 请求命中次数（确认请求真的到达服务端，而不是被缓存/短路） */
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

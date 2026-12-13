package com.dengying.player.data.net

import com.dengying.player.platform.Log
import com.dengying.player.platform.Clock
import com.dengying.player.player.PlaybackProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/**
 * [HttpTransport] 的 JVM 与 Android 共用实现，基于 `HttpURLConnection` 执行请求。
 *
 * 读取完成后无条件调用 `disconnect()` 释放异常连接，不主动设置 `Accept-Encoding` 以启用系统透明 gzip 解压，并通过 `instanceFollowRedirects = false` 禁用自动重定向。
 */
actual object HttpTransport {

    actual val supportsEarlyStreamAbort: Boolean = true

    actual val recommendedDownloadConnections: Int = 48

    /** 常规请求读取缓冲区（64 KB）。 */
    private const val IO_BUFFER = 64 * 1024

    /** 流式大文件/分片下载读取缓冲区（128 KB），减少高并发下的内核读系统调用。 */
    private const val STREAM_IO_BUFFER = 128 * 1024

    /** 响应体读取缓冲区的预分配上限（4 MB），当 `Content-Length` 超过该值时退回默认动态扩容策略以防内存溢出。 */
    private const val MAX_PRESIZE = 4L * 1024 * 1024

    actual suspend fun send(
        method: String,
        url: String,
        body: ByteArray?,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        binary: Boolean,
    ): RawResponse = withContext(Dispatchers.IO) {
        val connRef = AtomicReference<HttpURLConnection?>(null)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { connRef.getAndSet(null)?.disconnect() }
            }
        }
        var conn: HttpURLConnection? = null
        var status = 0
        var text = ""
        var bytes = ByteArray(0)
        var respHeaders: Map<String, String> = emptyMap()
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = false
                useCaches = false
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            connRef.set(conn)
            coroutineContext.ensureActive()
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
            }
            val tConn = Clock.nowMs()
            status = conn.responseCode
            respHeaders = try {
                conn.headerFields.orEmpty()
                    .filterKeys { it != null }
                    .mapKeys { (k, _) -> k.lowercase() }
                    .mapValues { (_, v) -> v.filterNotNull().joinToString("; ") }
            } catch (e: Exception) {
                emptyMap()
            }
            val connectCost = Clock.nowMs() - tConn
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            var readCost = 0L
            var bodyLen = 0
            if (stream != null) {
                val hint = try {
                    conn.contentLengthLong
                } catch (e: Exception) {
                    -1L
                }
                val tRead = Clock.nowMs()
                stream.use { input ->
                    val out = if (hint in 1L..MAX_PRESIZE) ByteArrayOutputStream(hint.toInt())
                    else ByteArrayOutputStream()
                    input.copyTo(out, IO_BUFFER)
                    bodyLen = out.size()
                    if (binary) {
                        bytes = out.toByteArray()
                    } else {
                        text = out.toString(Charsets.UTF_8.name())
                    }
                }
                readCost = Clock.nowMs() - tRead
            }
            if (connectCost + readCost > 300) {
                PlaybackProbe.note(
                    "net-split",
                    "conn=${connectCost}ms read=${readCost}ms len=$bodyLen url=${url.take(40)}",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            status = 0
            logNetFail(method, url, e)
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            status = 0
            logNetFail(method, url, e)
        } finally {
            cancelHandle?.dispose()
            try {
                connRef.getAndSet(null)?.disconnect()
            } catch (e: Exception) {
            }
        }
        RawResponse(status, text, bytes, respHeaders)
    }

    /**
     * JVM/Android 的流式 GET。连接与超时策略与 [send] 一致，响应体不落地成
     * 一个大 ByteArray，而是按 IO_BUFFER 逐块交给调用方。
     */
    actual suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse = withContext(Dispatchers.IO) {
        streamGet(url, headers, connectMs, readMs, { _, _ -> StreamDisposition.PROCEED }, onChunk)
    }

    actual suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse = withContext(Dispatchers.IO) {
        val connRef = AtomicReference<HttpURLConnection?>(null)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { connRef.getAndSet(null)?.disconnect() }
            }
        }
        var status = 0
        var respHeaders: Map<String, String> = emptyMap()
        var eofReached = false
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = false
                useCaches = false
                var hasConnectionHeader = false
                for ((k, v) in headers) {
                    if (k.equals("Connection", ignoreCase = true)) hasConnectionHeader = true
                    setRequestProperty(k, v)
                }
                if (!hasConnectionHeader) setRequestProperty("Connection", "keep-alive")
            }
            connRef.set(conn)
            coroutineContext.ensureActive()
            status = conn.responseCode
            respHeaders = try {
                conn.headerFields.orEmpty()
                    .filterKeys { it != null }
                    .mapKeys { (k, _) -> k.lowercase() }
                    .mapValues { (_, v) -> v.filterNotNull().joinToString("; ") }
            } catch (e: Exception) {
                emptyMap()
            }
            val disposition = onResponse(status, respHeaders)
            val proceed = status in 200..299 && disposition == StreamDisposition.PROCEED
            if (proceed) {
                val stream = conn.inputStream
                val buffer = ByteArray(STREAM_IO_BUFFER)
                stream.use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) {
                            eofReached = true
                            break
                        }
                        coroutineContext.ensureActive()
                        onChunk(buffer.copyOf(read))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamAbortException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            status = 0
            logNetFail("STREAM", url, e)
        } finally {
            cancelHandle?.dispose()
            if (!eofReached) {
                try {
                    connRef.getAndSet(null)?.disconnect()
                } catch (_: Exception) {
                }
            } else {
                connRef.set(null)
            }
        }
        RawResponse(status, "", ByteArray(0), respHeaders)
    }

    /** 记录网络请求失败的诊断日志；不做阻塞式 DNS 反查，避免网络抖动时诊断本身拖慢线程。 */
    private fun logNetFail(method: String, url: String, e: Exception) {
        val host = try {
            URL(url).host
        } catch (e2: Exception) {
            "?"
        }
        Log.w(
            "DY/Net",
            "$method $host ${e.javaClass.simpleName}: ${e.message ?: ""}",
        )
    }
}

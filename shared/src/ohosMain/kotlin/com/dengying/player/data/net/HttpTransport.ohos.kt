package com.dengying.player.data.net

import com.dengying.player.data.download.DownloadStorage
import com.dengying.player.platform.PlatformLock
import kotlin.experimental.ExperimentalNativeApi
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.posix.EINTR
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.RTLD_NOLOAD
import platform.posix.close
import platform.posix.dlopen
import platform.posix.dlsym
import platform.posix.errno
import platform.posix.open
import platform.posix.read
import platform.posix.remove
import platform.posix.write
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/**
 * [HttpTransport] 的 OHOS 实现，通过 C 桥接将请求转发至 ArkTS `@kit.NetworkKit` 执行并异步回调结果。
 *
 * 支持 HTTPS、POST 请求体（经 Base64 跨 `.so` 传递）及超时控制；桥接异常或非法负载一律折叠为 `status = 0` 不抛异常，在调用方协程挂起并由 JS 线程恢复，不占用计算线程池。
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
actual object HttpTransport {

    actual val supportsEarlyStreamAbort: Boolean = false

    actual val recommendedDownloadConnections: Int = 18

    /** 等待回注的续体：id → (resume 函数, 是否二进制响应)。锁在 [pendingLock] 下访问。 */
    private class Slot(
        val resumeWith: (RawResponse) -> Unit,
        val binary: Boolean,
    )

    private class StreamResult(
        val status: Int,
        val headers: Map<String, String>,
        val writeFailed: Boolean,
    )

    private class StreamSlot(
        val tmpPath: String,
        var fd: Int,
        val resumeWith: (StreamResult) -> Unit,
        var aborted: Boolean = false,
        var writeFailed: Boolean = false,
    )

    private val pending = HashMap<Long, Slot>()
    private val streamPending = HashMap<Long, StreamSlot>()
    private val pendingLock = PlatformLock()
    private var nextId = 1L

    private var runningFlag = false
    private var startedAtMs = 0L
    private val testLock = PlatformLock()

    fun testRunning(): Boolean = testLock.withLock { runningFlag }
    fun testStartedAt(): Long = testLock.withLock { startedAtMs }
    fun beginTest(): Boolean = testLock.withLock {
        if (runningFlag) false else {
            runningFlag = true
            startedAtMs = com.dengying.player.platform.Clock.elapsedMs()
            true
        }
    }
    fun endTest() {
        testLock.withLock { runningFlag = false }
    }

    /** dlopen 结果缓存：桥的 .so 进程内常驻，只解析一次符号。 */
    private var submitSymbol: CPointer<CFunction<(CPointer<ByteVar>) -> Int>>? = null
    private var submitResolved = false

    actual suspend fun send(
        method: String,
        url: String,
        body: ByteArray?,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        binary: Boolean,
    ): RawResponse {
        val bridge = resolveSubmitSymbol()
        if (bridge == null) {
            return RawResponse(0, "", ByteArray(0))
        }

        val requestId: Long = pendingLock.withLock { nextId++ }
        val requestJson = buildRequestJson(
            requestId, method, url, body, headers, connectMs, readMs, binary,
        )

        val timeoutMs = connectMs.toLong() + readMs.toLong() + 3000L
        val response = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val slot = Slot({ r -> cont.resume(r) }, binary)
                pendingLock.withLock { pending[requestId] = slot }
                cont.invokeOnCancellation {
                    pendingLock.withLock { pending.remove(requestId) }
                }

                val accepted = memScoped {
                    val cstr = requestJson.cstr
                    bridge.invoke(cstr.ptr)
                }
                if (accepted != 0) {
                    val orphan = pendingLock.withLock { pending.remove(requestId) }
                    orphan?.resumeWith(RawResponse(0, "", ByteArray(0)))
                }
            }
        }
        if (response == null) {
            pendingLock.withLock { pending.remove(requestId) }
            com.dengying.player.platform.Log.w("DY/Http", "timeout ${timeoutMs}ms id=$requestId url=$url")
            return RawResponse(0, "", ByteArray(0))
        }
        return response
    }

    /** 解析桥导出符号；失败返回 null。 */
    private fun resolveSubmitSymbol(): CPointer<CFunction<(CPointer<ByteVar>) -> Int>>? {
        if (submitResolved) return submitSymbol
        val handle = dlopen("libentry.so", RTLD_NOLOAD)
        val symbol = handle?.let { dlsym(it, "dengy_http_submit") }
        @Suppress("UNCHECKED_CAST")
        submitSymbol = symbol as? CPointer<CFunction<(CPointer<ByteVar>) -> Int>>
        submitResolved = true
        return submitSymbol
    }

    /**
     * 将 ArkTS 执行完成的 HTTP 响应回注给对应的挂起协程。
     *
     * 由顶层 [httpComplete] 函数作为 `@CName` 入口转发调用，避免 `object` 成员签名携带 receiver 导致 C 桥接参数错位。
     */
    internal fun complete(
        id: Long,
        status: Int,
        binary: Int,
        payloadBase64: CPointer<ByteVar>?,
        payloadLen: Int,
        headerText: CPointer<ByteVar>?,
        headerLen: Int,
    ) {
        val isBinary = binary != 0
        val slot = pendingLock.withLock { pending.remove(id) }
            ?: Slot({}, isBinary)
        val headers = decodeHeaderText(headerText, headerLen)
        val response = decodePayload(status, payloadBase64, payloadLen, slot.binary, headers)
        slot.resumeWith(response)
    }

    /** 桥以逐行 `name: value` 传回响应头；缺省/空串折叠为空表（旧桥兼容）。 */
    private fun decodeHeaderText(headerText: CPointer<ByteVar>?, headerLen: Int): Map<String, String> {
        if (headerText == null || headerLen <= 0) return emptyMap()
        return HttpHeaderCodec.decode(headerText.toKString())
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodePayload(
        status: Int,
        payloadBase64: CPointer<ByteVar>?,
        payloadLen: Int,
        binary: Boolean,
        headers: Map<String, String>,
    ): RawResponse {
        if (payloadBase64 == null || payloadLen <= 0) {
            return RawResponse(status, "", ByteArray(0), headers)
        }
        val bytes = try {
            Base64.decode(payloadBase64.toKString())
        } catch (error: IllegalArgumentException) {
            return RawResponse(0, "", ByteArray(0), emptyMap())
        }
        return if (binary) {
            RawResponse(status, "", bytes, headers)
        } else {
            RawResponse(status, bytes.decodeToString(), ByteArray(0), headers)
        }
    }

    private fun buildRequestJson(
        id: Long,
        method: String,
        url: String,
        body: ByteArray?,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        binary: Boolean,
        stream: Boolean = false,
    ): String = buildString {
        append("{\"id\":").append(id)
        append(",\"method\":\"").append(jsonEscape(method)).append('"')
        append(",\"url\":\"").append(jsonEscape(url)).append('"')
        if (body != null && body.isNotEmpty()) {
            append(",\"body\":\"").append(jsonEscape(b64Encode(body))).append('"')
        }
        append(",\"headers\":{")
        headers.entries.forEachIndexed { index, (key, value) ->
            if (index > 0) append(',')
            append('"').append(jsonEscape(key)).append("\":\"").append(jsonEscape(value)).append('"')
        }
        append('}')
        append(",\"connectMs\":").append(connectMs)
        append(",\"readMs\":").append(readMs)
        append(",\"binary\":").append(if (binary) "true" else "false")
        if (stream) append(",\"stream\":true")
        append('}')
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun b64Encode(bytes: ByteArray): String = Base64.encode(bytes)

    private fun jsonEscape(text: String): String = buildString {
        for (ch in text) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') {
                    append("\\u00").append(ch.code.toString(16).padStart(2, '0'))
                } else {
                    append(ch)
                }
            }
        }
    }

    /**
     * 鸿蒙流式 GET：经 ArkTS `http.HttpRequest.requestInStream` 分块接收响应体并落至沙盒临时文件，绕开 `request()` 的 5 MiB 默认上限与整包 Base64 内存峰值。
     *
     * 请求完成后按真实 HTTP 状态码与响应头触发 [onResponse]，仅 2xx 且返回 [StreamDisposition.PROCEED] 时逐块回调 [onChunk]；异常或取消立即清理临时文件。
     */
    actual suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse = streamGet(url, headers, connectMs, readMs, { _, _ -> StreamDisposition.PROCEED }, onChunk)

    actual suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse {
        val bridge = resolveSubmitSymbol() ?: return RawResponse(-1, "", ByteArray(0))
        val requestId = pendingLock.withLock { nextId++ }
        val tmpPath = DownloadStorage.tempStreamPath(requestId) ?: return RawResponse(-1, "", ByteArray(0))
        val writeFd = open(tmpPath, O_WRONLY or O_CREAT or O_TRUNC, 420.convert<UInt>())
        if (writeFd < 0) return RawResponse(-1, "", ByteArray(0))

        val requestJson = buildRequestJson(
            requestId, "GET", url, null, headers, connectMs, readMs, binary = true, stream = true,
        )
        val timeoutMs = connectMs.toLong() + readMs.toLong() + 3000L
        var completed: StreamResult? = null
        try {
            completed = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val slot = StreamSlot(tmpPath, writeFd, { r -> if (cont.isActive) cont.resume(r) })
                    pendingLock.withLock { streamPending[requestId] = slot }
                    cont.invokeOnCancellation {
                        pendingLock.withLock {
                            streamPending.remove(requestId)?.let { removed ->
                                removed.aborted = true
                                closeStreamFdLocked(removed)
                            }
                        }
                    }

                    val accepted = memScoped {
                        val cstr = requestJson.cstr
                        bridge.invoke(cstr.ptr)
                    }
                    if (accepted != 0) {
                        val orphan = pendingLock.withLock {
                            streamPending.remove(requestId)?.also { closeStreamFdLocked(it) }
                        }
                        orphan?.resumeWith(StreamResult(0, emptyMap(), writeFailed = false))
                    }
                }
            }
            if (completed == null) {
                pendingLock.withLock {
                    streamPending.remove(requestId)?.let { removed ->
                        removed.aborted = true
                        closeStreamFdLocked(removed)
                    }
                }
                return RawResponse(0, "", ByteArray(0))
            }
            if (completed.writeFailed || completed.status <= 0) {
                return RawResponse(0, "", ByteArray(0), completed.headers)
            }
            val disposition = onResponse(completed.status, completed.headers)
            if (completed.status in 200..299 && disposition == StreamDisposition.PROCEED) {
                val readOk = streamTempFile(tmpPath, onChunk)
                if (!readOk) return RawResponse(0, "", ByteArray(0), completed.headers)
            }
            return RawResponse(completed.status, "", ByteArray(0), completed.headers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamAbortException) {
            throw e
        } catch (_: Exception) {
            return RawResponse(0, "", ByteArray(0), completed?.headers.orEmpty())
        } finally {
            pendingLock.withLock {
                streamPending.remove(requestId)?.let { closeStreamFdLocked(it) }
            }
            remove(tmpPath)
        }
    }

    internal fun onStreamChunk(id: Long, data: CPointer<ByteVar>?, len: Int): Int {
        if (data == null || len <= 0) return 1
        return pendingLock.withLock {
            val slot = streamPending[id] ?: return@withLock 0
            if (slot.aborted || slot.fd < 0) return@withLock 0
            var off = 0
            while (off < len) {
                val written = write(slot.fd, data.plus(off), (len - off).convert<ULong>()).convert<Int>()
                if (written < 0 && errno == EINTR) continue
                if (written <= 0) {
                    slot.writeFailed = true
                    slot.aborted = true
                    closeStreamFdLocked(slot)
                    return@withLock 0
                }
                off += written
            }
            1
        }
    }

    internal fun onStreamEnd(id: Long, status: Int, headerText: CPointer<ByteVar>?, headerLen: Int) {
        val slot = pendingLock.withLock {
            streamPending.remove(id)?.also { closeStreamFdLocked(it) }
        } ?: return
        val headers = decodeHeaderText(headerText, headerLen)
        val effectiveStatus = if (slot.writeFailed || slot.aborted) 0 else status
        slot.resumeWith(StreamResult(effectiveStatus, headers, slot.writeFailed))
    }

    private fun closeStreamFdLocked(slot: StreamSlot) {
        if (slot.fd >= 0) {
            close(slot.fd)
            slot.fd = -1
        }
    }

    private suspend fun streamTempFile(path: String, onChunk: (ByteArray) -> Unit): Boolean {
        val inFd = open(path, O_RDONLY)
        if (inFd < 0) return false
        return try {
            memScoped {
                val buf = allocArray<ByteVar>(32768)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = read(inFd, buf, 32768.convert<ULong>()).convert<Int>()
                    if (n == 0) break
                    if (n < 0) {
                        if (errno == EINTR) continue
                        return@memScoped false
                    }
                    onChunk(ByteArray(n) { buf[it] })
                }
                true
            }
        } finally {
            close(inFd)
        }
    }
}

/** 流式下载分块回注入口（C 侧 `dlsym` 取址调用）；返回 1=继续接收，0=中止当前连接。 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("dengy_http_stream_chunk")
fun httpStreamChunk(
    id: Long,
    data: CPointer<ByteVar>?,
    len: Int,
): Int = HttpTransport.onStreamChunk(id, data, len)

/** 流式下载结束回注入口（C 侧 `dlsym` 取址调用）。 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("dengy_http_stream_end")
fun httpStreamEnd(
    id: Long,
    status: Int,
    headerText: CPointer<ByteVar>?,
    headerLen: Int,
) {
    HttpTransport.onStreamEnd(id, status, headerText, headerLen)
}

/**
 * 桥回调入口（C 侧 `dlsym(handle, "dengy_http_complete")` 取址调用）。
 * 必须是顶层函数：@CName 标在 object 成员上会多出 receiver 参数，
 * 桥按 5 参签名调用时整体错位——首个实参（id=1）被当 receiver 解引用，SIGSEGV。
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("dengy_http_complete")
fun httpComplete(
    id: Long,
    status: Int,
    binary: Int,
    payloadBase64: CPointer<ByteVar>?,
    payloadLen: Int,
    headerText: CPointer<ByteVar>?,
    headerLen: Int,
) {
    HttpTransport.complete(id, status, binary, payloadBase64, payloadLen, headerText, headerLen)
}

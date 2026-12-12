package com.dengying.player.data.net

import com.dengying.player.platform.PlatformLock
import kotlin.experimental.ExperimentalNativeApi
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.posix.RTLD_NOLOAD
import platform.posix.dlopen
import platform.posix.dlsym
import kotlin.coroutines.resume

/**
 * [HttpTransport] 的 OHOS 实现，通过 C 桥接将请求转发至 ArkTS `@kit.NetworkKit` 执行并异步回调结果。
 *
 * 支持 HTTPS、POST 请求体（经 Base64 跨 `.so` 传递）及超时控制；桥接异常或非法负载一律折叠为 `status = 0` 不抛异常，在调用方协程挂起并由 JS 线程恢复，不占用计算线程池。
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
actual object HttpTransport {

    /** 等待回注的续体：id → (resume 函数, 是否二进制响应)。锁在 [pendingLock] 下访问。 */
    private class Slot(
        val resumeWith: (RawResponse) -> Unit,
        val binary: Boolean,
    )

    private val pending = HashMap<Long, Slot>()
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
     * 本期 iOS/OHOS 不做流式下载，显式返回 -1 让 HttpClient 回退到整段下载。
     * 回退仍走原平台传输与统一闸门，行为与提速前一致。
     */
    actual suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse = RawResponse(-1, "", ByteArray(0))

    actual suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse = RawResponse(-1, "", ByteArray(0))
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

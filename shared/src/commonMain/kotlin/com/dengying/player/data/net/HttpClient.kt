package com.dengying.player.data.net

import com.dengying.player.data.json.JsonX
import com.dengying.player.domain.page.ConcurrencyGate
import com.dengying.player.platform.Clock
import com.dengying.player.player.PlaybackProbe
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * 统一 HTTP 客户端，作为源适配层唯一出网入口，基于平台 [HttpTransport] 实现且不引入第三方网络库。
 *
 * 全部请求经由 [ConcurrencyGate] 全局并发闸门限流，在闸门外计算包含排队时间的 `elapsedMs`；网络异常统一折叠为 `status = 0` 不向外抛出，不做 UA 轮换或代理。
 */
object HttpClient {
    /** 仅测试注入：伪造整段二进制请求，生产恒为 null */
    internal var binaryForTest: (suspend (
        url: String,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
    ) -> HttpBinaryResult)? = null
    /** 仅测试注入：伪造文本请求，生产恒为 null */
    internal var textForTest: (suspend (
        url: String,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
    ) -> HttpResult)? = null
    /** 仅测试注入：伪造文本 POST，生产恒为 null */
    internal var postForTest: (suspend (
        url: String,
        body: String,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
    ) -> HttpResult)? = null
    /** 仅测试注入：伪造二进制 POST，生产恒为 null */
    internal var postBinaryForTest: (suspend (
        url: String,
        body: ByteArray,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
    ) -> HttpBinaryResult)? = null
    /** 仅测试注入：伪造流式请求，生产恒为 null */
    internal var streamingForTest: (suspend (
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onChunk: (ByteArray) -> Unit,
    ) -> HttpBinaryResult)? = null
    /** 仅测试注入：两阶段流式请求，生产恒为 null */
    internal var streamingWithHeadersForTest: (suspend (
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        onChunk: (ByteArray) -> Unit,
    ) -> HttpBinaryResult)? = null

    /** 系统 UA（默认） */
    const val UA_SYSTEM: String = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36"

    /** 桌面端 User-Agent 常量，供要求桌面端标识的视频源使用。 */
    const val UA_PC: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    data class HttpResult(
        val status: Int,
        val body: String,
        val elapsedMs: Long,
        /** 响应头（头名小写）：登录链路读 `set-cookie` 用，见 [HttpTransport.RawResponse] */
        val headers: Map<String, String> = emptyMap(),
    )

    data class HttpBinaryResult(
        val status: Int,
        val bytes: ByteArray,
        val elapsedMs: Long,
        /** 响应头里的 content-length；未知时为 -1（按分片估算进度的兜底） */
        val contentLength: Long = -1L,
        /** 完整响应头（头名小写）；默认空，兼容现有构造点 */
        val headers: Map<String, String> = emptyMap(),
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is HttpBinaryResult) return false
            return status == other.status &&
                elapsedMs == other.elapsedMs &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int =
            (status * 31 + elapsedMs.hashCode()) * 31 + bytes.contentHashCode()
    }

    private fun mergeHeaders(
        headers: Map<String, String>?,
        accept: String = "application/json, text/plain, */*",
    ): MutableMap<String, String> {
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = UA_SYSTEM
        h["Accept"] = accept
        if (headers != null) h.putAll(headers)
        return h
    }

    /**
     * 在并发闸门保护下执行单次 HTTP 请求并维持系统连接池与透明 gzip 解压行为，连接会在读流结束后按需断开兜底。
     *
     * @return 请求被并发闸门丢弃时返回 `null`，调用方据此设置 `elapsedMs = 0`
     */
    private suspend fun send(
        method: String,
        url: String,
        body: ByteArray?,
        headers: MutableMap<String, String>,
        connectMs: Int,
        readMs: Int,
        binary: Boolean,
    ): Any? {
        val t0 = Clock.elapsedMs()
        val priority = currentCoroutineContext()[NetPriority]
        val isBg = priority?.background == true
        val isDownload = priority?.download == true
        val reqGroup = currentCoroutineContext()[NetRequestGroup]?.group
        val gate = if (isDownload) ConcurrencyGate.download else ConcurrencyGate.outbound
        var waitedMs = 0L
        val pair = gate.run(background = isBg, group = reqGroup) {
            waitedMs = Clock.elapsedMs() - t0
            val raw = HttpTransport.send(method, url, body, headers, connectMs, readMs, binary)
            raw to (Clock.elapsedMs() - t0)
        } ?: return null
        if (waitedMs > 50) {
            PlaybackProbe.note("net-queue", "${waitedMs}ms url=${url.take(60)}")
        }
        val raw = pair.first
        val elapsed = pair.second
        return if (binary) {
            HttpBinaryResult(raw.status, raw.bytes, elapsed, contentLengthOf(raw.headers))
        } else {
            HttpResult(raw.status, raw.text, elapsed, raw.headers)
        }
    }

    /** 发起 HTTP GET 请求；被并发闸门取消丢弃时返回 `status = 0` 且 `elapsedMs = 0`，用以区分未发出与请求失败。 */
    suspend fun get(
        url: String,
        headers: Map<String, String>? = null,
        connectMs: Int = 8000,
        readMs: Int = 10000,
    ): HttpResult {
        textForTest?.let { return it(url, headers, connectMs, readMs) }
        val r = send("GET", url, null, mergeHeaders(headers), connectMs, readMs, false)
        return (r as? HttpResult) ?: HttpResult(0, "", 0)
    }

    /** 经统一并发闸门与平台传输层发起原始字节 GET 请求，用于离线下载分片及直链媒体；默认读超时为 30 秒，可按需覆盖。 */
    suspend fun getBinary(
        url: String,
        headers: Map<String, String>? = null,
        connectMs: Int = 8000,
        readMs: Int = 30000,
    ): HttpBinaryResult {
        binaryForTest?.let { return it(url, headers, connectMs, readMs) }
        val r = send("GET", url, null, mergeHeaders(headers), connectMs, readMs, true)
        return (r as? HttpBinaryResult) ?: HttpBinaryResult(0, ByteArray(0), 0)
    }

    /**
     * 流式 GET 请求，通过回调分块输出响应体以避免整文件驻留堆内存。
     *
     * 传输层不支持流式（返回 `status = -1`）时自动回退为 [getBinary] 并整块回调，仍受统一并发闸门与 [NetPriority] 约束。
     */
    suspend fun sendStreaming(
        url: String,
        headers: Map<String, String>? = null,
        connectMs: Int = 8000,
        readMs: Int = 30000,
        onChunk: (ByteArray) -> Unit,
    ): HttpBinaryResult {
        return sendStreamingWithHeaders(
            url, headers, connectMs, readMs,
            onResponse = { _, _ -> StreamDisposition.PROCEED },
            onChunk = onChunk,
        )
    }

    /**
     * 两阶段流式 GET 请求：先读取响应状态与响应头并由 [onResponse] 决定是否继续读取响应体。
     *
     * 非 2xx 响应及 [StreamDisposition.ABORT] 均不向 [onChunk] 投递错误体；不支持流式时自动回退整段请求，网络异常折叠为 `status = 0`，[CancellationException] 与 [StreamAbortException] 原样透传。
     */
    suspend fun sendStreamingWithHeaders(
        url: String,
        headers: Map<String, String>? = null,
        connectMs: Int = 8000,
        readMs: Int = 30000,
        onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        onChunk: (ByteArray) -> Unit,
    ): HttpBinaryResult {
        streamingForTest?.let {
            val disposition = onResponse(200, emptyMap())
            return if (disposition == StreamDisposition.PROCEED) {
                it(url, mergeHeaders(headers), connectMs, readMs, onChunk)
            } else {
                HttpBinaryResult(200, ByteArray(0), 0)
            }
        }
        streamingWithHeadersForTest?.let {
            return it(url, mergeHeaders(headers), connectMs, readMs, onResponse, onChunk)
        }
        val t0 = Clock.elapsedMs()
        val priority = currentCoroutineContext()[NetPriority]
        val isBg = priority?.background == true
        val isDownload = priority?.download == true
        val reqGroup = currentCoroutineContext()[NetRequestGroup]?.group
        val gate = if (isDownload) ConcurrencyGate.download else ConcurrencyGate.outbound
        val merged = mergeHeaders(headers)
        val pair = gate.run(background = isBg, group = reqGroup) {
            val raw = HttpTransport.streamGet(url, merged, connectMs, readMs, onResponse, onChunk)
            raw to (Clock.elapsedMs() - t0)
        } ?: return HttpBinaryResult(0, ByteArray(0), 0)
        val raw = pair.first
        if (raw.status != -1) {
            return HttpBinaryResult(raw.status, ByteArray(0), pair.second, contentLengthOf(raw.headers), raw.headers)
        }
        val bytes = HttpTransport.send("GET", url, null, merged, connectMs, readMs, true)
        val disposition =
            if (bytes.status > 0) onResponse(bytes.status, bytes.headers) else StreamDisposition.ABORT
        if (bytes.status in 200..299 && disposition == StreamDisposition.PROCEED) {
            onChunk(bytes.bytes)
        }
        return HttpBinaryResult(
            bytes.status, ByteArray(0), Clock.elapsedMs() - t0, contentLengthOf(bytes.headers), bytes.headers,
        )
    }

    private fun contentLengthOf(headers: Map<String, String>): Long =
        headers["content-length"]?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: -1L

    /** POST（body 为字符串；调用方自行序列化） */
    suspend fun post(
        url: String,
        body: String,
        headers: Map<String, String>? = null,
        connectMs: Int = 8000,
        readMs: Int = 10000,
        accept: String = "application/json, text/plain, */*",
    ): HttpResult {
        postForTest?.let { return it(url, body, headers, connectMs, readMs) }
        val r = send(
            "POST", url, body.encodeToByteArray(),
            mergeHeaders(headers, accept), connectMs, readMs, false,
        )
        return (r as? HttpResult) ?: HttpResult(0, "", 0)
    }

    /** 以原始二进制字节流收发请求体与响应体的 HTTP POST 请求，适用于 protobuf 等非文本接口。 */
    suspend fun postBinary(
        url: String,
        body: ByteArray,
        headers: Map<String, String>? = null,
        connectMs: Int = 8000,
        readMs: Int = 10000,
    ): HttpBinaryResult {
        postBinaryForTest?.let { return it(url, body, headers, connectMs, readMs) }
        val r = send("POST", url, body, mergeHeaders(headers), connectMs, readMs, true)
        return (r as? HttpBinaryResult) ?: HttpBinaryResult(0, ByteArray(0), 0)
    }

    /** GET 便捷返回（失败返回空串；仅历史 CMS 路径保持原语义用） */
    suspend fun getText(url: String, connectMs: Int = 8000, readMs: Int = 10000): String {
        val r = get(url, null, connectMs, readMs)
        return if (r.status == 200) r.body else ""
    }

    /** 安全解析 JSON 对象；输入为空串、去空白后以 `<` 起始（如 HTML 错误页）或解析失败时返回 `null`。 */
    fun safeJson(text: String): JsonObject? {
        if (text.isEmpty()) return null
        val t = text.trim()
        if (t.startsWith("<")) return null
        return JsonX.parseObject(t)
    }

    /** 安全 JSON 数组解析：非数组返回 null（判空规则同上） */
    fun safeJsonArray(text: String): JsonArray? {
        if (text.isEmpty()) return null
        val t = text.trim()
        if (!t.startsWith("[")) return null
        return JsonX.parseArray(t)
    }
}

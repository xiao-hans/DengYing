package com.dengying.player.data.net

/** 流式响应在读取 body 前的处理决策。 */
enum class StreamDisposition { PROCEED, ABORT }

/** 流式回调主动中止：传输层必须原样透传，不能折叠为 status = 0。 */
class StreamAbortException(message: String) : Exception(message)

/**
 * 单次原始 HTTP 往返结果，不含耗时与并发闸门信息（由 [HttpClient] 在闸门外补充 `elapsedMs`）。
 *
 * [text] 与 [bytes] 按 `binary` 标志互斥填充，避免二进制载荷经字符串编解码损坏。
 */
data class RawResponse(
    val status: Int,
    val text: String,
    val bytes: ByteArray,
    /** 响应头映射表（头名小写，同名多头以 `"; "` 拼接），默认为空，仅供需要读取特定头（如 `set-cookie`）的调用方使用。 */
    val headers: Map<String, String> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawResponse) return false
        return status == other.status && text == other.text && bytes.contentEquals(other.bytes) &&
            headers == other.headers
    }

    override fun hashCode(): Int {
        var result = status
        result = 31 * result + text.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + headers.hashCode()
        return result
    }
}

/**
 * 无状态平台 HTTP 传输门面，仅负责实际网络收发、读取响应流与失败诊断日志。
 *
 * 并发限流、请求头合并、UA 常量、超时默认值、耗时统计及错误折叠均保留在跨平台 [HttpClient] 层，且不自行维护连接池以复用系统网络栈。
 */
expect object HttpTransport {

    /**
     * 两阶段 `streamGet` 是否在读取响应体前触发 [onResponse]，从而支持 200 响应在读流前零流量中止（用于直链升级多 Range）。
     */
    val supportsEarlyStreamAbort: Boolean

    /** 当前平台网络栈与 I/O 线程池建议的最大并行下载连接预算。 */
    val recommendedDownloadConnections: Int

    /**
     * 发送一次 HTTP 请求并读完响应体，由各平台在后台线程执行。
     * 实现须不抛异常（网络错误折为 `status = 0`）、不跟随重定向（3xx 原样返回）、2xx 读 `inputStream` 其余读 `errorStream`、不设置 `Accept-Encoding` 以保留系统透明解压，并在结束时无条件 `disconnect()`。
     *
     * @param method HTTP 请求方法，如 `GET`、`POST`
     * @param body 请求体；`null` 表示无请求体
     * @param headers 由 [HttpClient.mergeHeaders] 合并后的完整请求头
     * @param binary `true` 时填充 [RawResponse.bytes]，`false` 时填充 [RawResponse.text]
     */
    suspend fun send(
        method: String,
        url: String,
        body: ByteArray?,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        binary: Boolean,
    ): RawResponse

    /**
     * 流式 GET：在传输层逐块回调响应体，避免将整个文件读入堆内存。
     * 遵循与 [send] 相同的传输契约（后台线程执行、不跟随重定向、不设 `Accept-Encoding`、异常折为 `status = 0`）；`onChunk` 接收短生命周期缓冲区须立即消费，回调抛异常视为失败，平台不支持流式时返回 `status = -1` 由上层回退整段下载。
     */
    suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse

    /**
     * 两阶段流式 GET：拿到状态码和响应头后先调用 [onResponse]，仅 2xx 且返回 [StreamDisposition.PROCEED] 时才读取响应体。
     * 平台不支持流式时返回 `status = -1`，由 [HttpClient] 回退整段请求。
     */
    suspend fun streamGet(
        url: String,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        onChunk: (ByteArray) -> Unit,
    ): RawResponse
}

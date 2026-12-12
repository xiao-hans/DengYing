package com.dengying.player.data.net

import com.dengying.player.platform.toByteArray
import com.dengying.player.platform.toNSData
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.BetaInteropApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSError
import platform.Foundation.NSData
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.HTTPMethod
import platform.Foundation.HTTPBody
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume

/**
 * [HttpTransport] 的 iOS 平台实现，基于 `NSURLSession` 在内部工作线程执行请求。
 *
 * 网络异常统一折叠为状态码 `0` 而不抛异常，通过 [RedirectBlocker] 禁止自动跟随重定向以保留 3xx 原始响应，请求结束时清理会话。
 */
@OptIn(ExperimentalForeignApi::class)
actual object HttpTransport {

    actual suspend fun send(
        method: String,
        url: String,
        body: ByteArray?,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        binary: Boolean,
    ): RawResponse {
        val nsUrl = NSURL.URLWithString(url) ?: return emptyResponse()
        val request = NSMutableURLRequest.requestWithURL(nsUrl)
        request.HTTPMethod = method
        request.setTimeoutInterval(readMs.toDouble() / 1000.0)
        headers.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
        if (body != null) request.HTTPBody = body.toNSData()
        val config = NSURLSessionConfiguration.ephemeralSessionConfiguration().apply {
            timeoutIntervalForRequest = readMs.toDouble() / 1000.0
            timeoutIntervalForResource = (connectMs + readMs).toDouble() / 1000.0
        }
        val delegate = RedirectBlocker()
        val session = NSURLSession.sessionWithConfiguration(
            configuration = config,
            delegate = delegate,
            delegateQueue = NSOperationQueue.mainQueue,
        )
        return suspendCancellableCoroutine { cont ->
            val handler: (NSData?, NSURLResponse?, NSError?) -> Unit = { data, response, error ->
                val result = if (error != null) {
                    emptyResponse()
                } else {
                    val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
                    val bytes = data?.toByteArray() ?: ByteArray(0)
                    val text = if (binary) "" else decodeUtf8(bytes)
                    val hs = (response as? NSHTTPURLResponse)?.allHeaderFields
                    val headers = hs?.entries
                        ?.groupBy({ (k, _) -> (k as? String)?.lowercase() ?: "" },
                            { (_, v) -> v?.toString() ?: "" })
                        ?.mapValues { (_, v) -> v.joinToString("; ") }
                        ?: emptyMap()
                    RawResponse(status = status, text = text, bytes = bytes, headers = headers)
                }
                session.finishTasksAndInvalidate()
                if (cont.isActive) cont.resume(result)
            }
            val task = session.dataTaskWithRequest(request, handler)
            cont.invokeOnCancellation {
                task.cancel()
                session.invalidateAndCancel()
            }
            task.resume()
        }
    }

    private fun emptyResponse() = RawResponse(status = 0, text = "", bytes = ByteArray(0))

    @OptIn(BetaInteropApi::class)
    private fun decodeUtf8(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return NSString.create(data = bytes.toNSData(), encoding = NSUTF8StringEncoding)?.toString() ?: ""
    }

    /** 拦截 `NSURLSession` 重定向的委托实现，对所有重定向回调均返回 `null` 以阻止自动跟随 3xx 响应。 */
    @OptIn(ExperimentalForeignApi::class)
    private class RedirectBlocker : NSObject(), NSURLSessionTaskDelegateProtocol {
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            completionHandler(null)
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

package com.dengying.player.data.net

import com.dengying.player.platform.PlatformLock
import com.dengying.player.platform.toByteArray
import com.dengying.player.platform.toNSData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.HTTPBody
import platform.Foundation.HTTPMethod
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [HttpTransport] 的 iOS 平台实现，基于 `NSURLSession` 在后台串行队列执行请求与流式分块下载。
 *
 * 网络异常统一折叠为状态码 `0` 而不抛异常，通过重定向拦截委托禁止自动跟随 3xx 响应，请求结束时清理会话。
 */
@OptIn(ExperimentalForeignApi::class)
actual object HttpTransport {

    actual val supportsEarlyStreamAbort: Boolean = true

    actual val recommendedDownloadConnections: Int = 18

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
        val config = sessionConfig(connectMs, readMs)
        val delegate = RedirectBlocker()
        val session = NSURLSession.sessionWithConfiguration(
            configuration = config,
            delegate = delegate,
            delegateQueue = null,
        )
        return suspendCancellableCoroutine { cont ->
            val handler: (NSData?, NSURLResponse?, NSError?) -> Unit = { data, response, error ->
                val result = if (error != null) {
                    emptyResponse()
                } else {
                    val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
                    val bytes = data?.toByteArray() ?: ByteArray(0)
                    val text = if (binary) "" else decodeUtf8(bytes)
                    RawResponse(
                        status = status,
                        text = text,
                        bytes = bytes,
                        headers = extractHeaders(response),
                    )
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

    /**
     * 基于 `NSURLSessionDataDelegateProtocol` 的 iOS 真实流式 GET：
     * 响应头到达即触发 [onResponse]，仅 2xx 且返回 [StreamDisposition.PROCEED] 时在后台串行队列逐块回调 [onChunk]，
     * 避免大文件整包缓存在 `NSData` 堆内存或阻塞主线程（RISK-02）。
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
        val nsUrl = NSURL.URLWithString(url) ?: return emptyResponse()
        val request = NSMutableURLRequest.requestWithURL(nsUrl)
        request.HTTPMethod = "GET"
        request.setTimeoutInterval(readMs.toDouble() / 1000.0)
        headers.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
        val config = sessionConfig(connectMs, readMs)

        return suspendCancellableCoroutine { cont ->
            val lock = PlatformLock()
            var finished = false
            var sessionRef: NSURLSession? = null

            fun finishOnce(result: RawResponse?, error: Throwable?) {
                val shouldResume = lock.withLock {
                    if (finished) false else {
                        finished = true
                        true
                    }
                }
                if (!shouldResume) return
                sessionRef?.finishTasksAndInvalidate()
                if (!cont.isActive) return
                if (error != null) {
                    cont.resumeWithException(error)
                } else {
                    cont.resume(result ?: emptyResponse())
                }
            }

            val delegate = StreamDataDelegate(
                onResponse = onResponse,
                onChunk = onChunk,
                onFinish = ::finishOnce,
            )
            val session = NSURLSession.sessionWithConfiguration(
                configuration = config,
                delegate = delegate,
                delegateQueue = null,
            )
            sessionRef = session
            val task = session.dataTaskWithRequest(request)
            cont.invokeOnCancellation {
                val alreadyDone = lock.withLock {
                    if (finished) true else {
                        finished = true
                        false
                    }
                }
                if (!alreadyDone) {
                    task.cancel()
                    session.invalidateAndCancel()
                }
            }
            task.resume()
        }
    }

    private fun sessionConfig(connectMs: Int, readMs: Int): NSURLSessionConfiguration =
        NSURLSessionConfiguration.ephemeralSessionConfiguration().apply {
            timeoutIntervalForRequest = readMs.toDouble() / 1000.0
            timeoutIntervalForResource = (connectMs + readMs).toDouble() / 1000.0
        }

    private fun extractHeaders(response: NSURLResponse?): Map<String, String> {
        val hs = (response as? NSHTTPURLResponse)?.allHeaderFields ?: return emptyMap()
        return hs.entries
            .groupBy(
                { (k, _) -> (k as? String)?.lowercase() ?: "" },
                { (_, v) -> v?.toString() ?: "" },
            )
            .filterKeys { it.isNotEmpty() }
            .mapValues { (_, v) -> v.joinToString("; ") }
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
     * 流式下载专用委托，运行在 `NSURLSession` 内部后台串行队列：
     * - 阻止 3xx 自动重定向；
     * - 响应头就绪后回调 [onResponse]，非 2xx 或 [StreamDisposition.ABORT] 立即取消正文接收并保留真实状态码；
     * - 2xx 允许接收时逐块将 `NSData` 交给 [onChunk]，传输中断或回调异常在 `didCompleteWithError` 统一折叠为 `status = 0`（[StreamAbortException] / [CancellationException] 原样透传）。
     */
    @OptIn(ExperimentalForeignApi::class)
    private class StreamDataDelegate(
        private val onResponse: (status: Int, headers: Map<String, String>) -> StreamDisposition,
        private val onChunk: (ByteArray) -> Unit,
        private val onFinish: (RawResponse?, Throwable?) -> Unit,
    ) : NSObject(), NSURLSessionDataDelegateProtocol {

        private var responseStatus: Int = 0
        private var responseHeaders: Map<String, String> = emptyMap()
        private var allowBody: Boolean = false
        private var stoppedByDisposition: Boolean = false
        private var propagatedError: Throwable? = null
        private var callbackFailed: Boolean = false

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            completionHandler(null)
        }

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveResponse: NSURLResponse,
            completionHandler: (NSURLSessionResponseDisposition) -> Unit,
        ) {
            responseStatus = (didReceiveResponse as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
            responseHeaders = extractHeaders(didReceiveResponse)
            val disposition = try {
                onResponse(responseStatus, responseHeaders)
            } catch (e: CancellationException) {
                propagatedError = e
                completionHandler(NSURLSessionResponseCancel)
                return
            } catch (e: StreamAbortException) {
                propagatedError = e
                completionHandler(NSURLSessionResponseCancel)
                return
            } catch (_: Throwable) {
                callbackFailed = true
                completionHandler(NSURLSessionResponseCancel)
                return
            }
            if (responseStatus in 200..299 && disposition == StreamDisposition.PROCEED) {
                allowBody = true
                completionHandler(NSURLSessionResponseAllow)
            } else {
                allowBody = false
                stoppedByDisposition = true
                completionHandler(NSURLSessionResponseCancel)
            }
        }

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveData: NSData,
        ) {
            if (!allowBody || callbackFailed || propagatedError != null) return
            if (didReceiveData.length == 0uL) return
            val bytes = didReceiveData.toByteArray()
            if (bytes.isEmpty()) return
            try {
                onChunk(bytes)
            } catch (e: CancellationException) {
                propagatedError = e
                allowBody = false
                dataTask.cancel()
            } catch (e: StreamAbortException) {
                propagatedError = e
                allowBody = false
                dataTask.cancel()
            } catch (_: Throwable) {
                callbackFailed = true
                allowBody = false
                dataTask.cancel()
            }
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?,
        ) {
            val propagated = propagatedError
            if (propagated != null) {
                onFinish(null, propagated)
                return
            }
            if (callbackFailed) {
                onFinish(RawResponse(status = 0, text = "", bytes = ByteArray(0), headers = responseHeaders), null)
                return
            }
            if (stoppedByDisposition) {
                onFinish(
                    RawResponse(status = responseStatus, text = "", bytes = ByteArray(0), headers = responseHeaders),
                    null,
                )
                return
            }
            if (didCompleteWithError != null || responseStatus <= 0) {
                onFinish(RawResponse(status = 0, text = "", bytes = ByteArray(0), headers = responseHeaders), null)
                return
            }
            onFinish(
                RawResponse(status = responseStatus, text = "", bytes = ByteArray(0), headers = responseHeaders),
                null,
            )
        }
    }
}

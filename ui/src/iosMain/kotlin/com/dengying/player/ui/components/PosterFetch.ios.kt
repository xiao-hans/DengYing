package com.dengying.player.ui.components

import com.dengying.player.platform.toByteArray
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.setValue
import platform.Foundation.dataTaskWithRequest
import platform.darwin.NSObject
import kotlin.coroutines.resume

/**
 * 海报字节下载的 iOS 实现，基于 `NSURLSession` 在后台工作线程请求图片数据。
 *
 * 通过 [FollowRedirects] 显式跟随 CDN 重定向，并在请求结束后释放会话；非 2xx、空响应体、超时或异常时返回 `null`。
 */
@OptIn(ExperimentalForeignApi::class)
actual object PosterFetch {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    actual suspend fun fetch(url: String): ByteArray? {
        val nsUrl = NSURL.URLWithString(url) ?: return null
        val request = NSMutableURLRequest.requestWithURL(nsUrl)
        request.setTimeoutInterval(READ_MS.toDouble() / 1000.0)
        posterReferer(url)?.let { request.setValue(it, forHTTPHeaderField = "Referer") }
        val config = NSURLSessionConfiguration.ephemeralSessionConfiguration().apply {
            timeoutIntervalForRequest = READ_MS.toDouble() / 1000.0
            timeoutIntervalForResource = (CONNECT_MS + READ_MS).toDouble() / 1000.0
        }
        val delegate = FollowRedirects()
        val session = NSURLSession.sessionWithConfiguration(
            configuration = config,
            delegate = delegate,
            delegateQueue = NSOperationQueue.mainQueue,
        )
        return suspendCancellableCoroutine { cont ->
            val handler: (NSData?, NSURLResponse?, NSError?) -> Unit = { data, response, error ->
                val result = if (error != null) {
                    null
                } else {
                    val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
                    val bytes = data?.toByteArray()
                    if (status in 200..299 && bytes != null && bytes.isNotEmpty()) bytes else null
                }
                session.finishTasksAndInvalidate()
                if (cont.isActive) cont.resume(result)
            }
            val task: NSURLSessionTask = session.dataTaskWithRequest(request, handler)
            cont.invokeOnCancellation {
                task.cancel()
                session.invalidateAndCancel()
            }
            task.resume()
        }
    }

    /** 显式允许 `NSURLSession` 跟随 HTTP 重定向的代理，用于支持图床 CDN 的 302 跳转。 */
    @OptIn(ExperimentalForeignApi::class)
    private class FollowRedirects : NSObject(), NSURLSessionTaskDelegateProtocol {
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) {
            completionHandler(newRequest)
        }
    }
}

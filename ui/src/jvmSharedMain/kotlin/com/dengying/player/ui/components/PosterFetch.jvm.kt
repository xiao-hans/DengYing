package com.dengying.player.ui.components

import com.dengying.player.platform.Log
import com.dengying.player.platform.ioDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 读响应体的缓冲区大小。与 `HttpClient.IO_BUFFER` 同一口径：
 * `InputStream.copyTo` 默认 8192，海报 50-200KB 要读几十次。
 */
private const val IO_BUFFER = 32 * 1024

/**
 * 预分配上限。与 `HttpClient.MAX_PRESIZE` 同一口径：
 * `Content-Length` 是 CDN 自己报的，坏值可能很大，超过就退回默认增长策略。
 */
private const val MAX_PRESIZE = 4L * 1024 * 1024

/**
 * 海报字节下载的 JVM/Android 共享实现，使用 `HttpURLConnection` 请求图片数据。
 *
 * 独立配置跟随重定向、图片 `Accept` 请求头与 8 秒超时，不复用禁止重定向的 `HttpTransport`。
 */
actual object PosterFetch {
    actual suspend fun fetch(url: String): ByteArray? = withContext(ioDispatcher) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                useCaches = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36",
                )
                setRequestProperty("Accept", "image/*")
                posterReferer(url)?.let { setRequestProperty("Referer", it) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w("DY/Net", "poster HTTP $code ${url.take(100)}")
                return@withContext null
            }
            val hint = try {
                conn.contentLengthLong
            } catch (e: Exception) {
                -1L
            }
            conn.inputStream.use { input ->
                val out = if (hint in 1L..MAX_PRESIZE) ByteArrayOutputStream(hint.toInt())
                else ByteArrayOutputStream()
                input.copyTo(out, IO_BUFFER)
                out.toByteArray()
            }
        } catch (e: Exception) {
            Log.w("DY/Net", "poster ${url.take(100)} ${e.message ?: ""}")
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (e: Exception) {
            }
        }
    }
}

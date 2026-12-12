package com.dengying.player.ui.components

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.dengying.player.data.net.HttpTransport
import com.dengying.player.platform.Log
import org.jetbrains.skia.Image

/**
 * 海报解码的 HarmonyOS 实现，通过 Skiko `Image.makeFromEncoded` 将字节数组解码为 [ImageBitmap]，不抛异常且失败时返回 `null`。
 */
actual object PosterDecoder {
    actual fun decode(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return try {
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        } catch (e: Throwable) {
            null
        }
    }
}

/** 海报字节下载的 HarmonyOS 实现，复用 [HttpTransport] 发起请求（底层默认跟随 302 重定向）并透传 `Referer` 等请求头。 */
actual object PosterFetch {
    actual suspend fun fetch(url: String): ByteArray? {
        return try {
            val referer = posterReferer(url)
            val headers = if (referer != null) mapOf("Referer" to referer) else emptyMap()
            val resp = HttpTransport.send(
                method = "GET",
                url = url,
                body = null,
                headers = headers,
                connectMs = 8_000,
                readMs = 10_000,
                binary = true,
            )
            if (resp.status in 200..299 && resp.bytes.isNotEmpty()) resp.bytes else null
        } catch (e: Exception) {
            Log.w("DY/Poster", "fetch failed $url: ${e.message}")
            null
        }
    }
}

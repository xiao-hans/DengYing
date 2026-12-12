package com.dengying.player.ui.components

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

/**
 * 海报解码的 iOS 实现，通过 Skiko `Image.makeFromEncoded` 将字节数组解码为 [ImageBitmap]。
 *
 * 不执行 IO 且不抛出异常，输入为空或解码失败时返回 `null`。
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

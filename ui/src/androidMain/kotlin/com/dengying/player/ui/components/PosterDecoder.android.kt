package com.dengying.player.ui.components

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * `[PosterDecoder]` 的 Android 实现，使用 `BitmapFactory.decodeByteArray` 解码为 `ImageBitmap`。
 *
 * 内部捕获解码与 `OutOfMemoryError` 异常并按原尺寸返回，不做降采样。
 */
actual object PosterDecoder {
    actual fun decode(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        } catch (e: Throwable) {
            null
        }
    }
}

package com.dengying.player.ui.components

import androidx.compose.ui.graphics.ImageBitmap

/**
 * 海报图片字节的跨平台解码门面。
 *
 * 各平台 `actual` 须满足：仅在内存解码不做 IO、不抛出异常（损坏字节、不支持格式或 OOM 一律返回 `null`），返回值可直接用于 Compose `Image`。
 */
expect object PosterDecoder {
    /**
     * 将内存中的图片字节解码为 `ImageBitmap`。
     *
     * @param bytes 图片原始字节（支持 JPEG / PNG / WebP）
     * @return 解码后的图像；解码失败或发生 OOM 时返回 `null`
     */
    fun decode(bytes: ByteArray): ImageBitmap?
}

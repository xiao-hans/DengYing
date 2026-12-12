package com.dengying.player.ui.components

/** 下载体积的人类可读文本；小于 1 MB 时按 KB 显示。 */
fun formatBytesText(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val mb = safe / (1024L * 1024L)
    if (mb > 0L) return "$mb MB"
    val kb = safe / 1024L
    return "$kb KB"
}

/** 实时下载速度的人类可读文本；不足 1 KB/s 时返回空串。 */
fun formatSpeedText(bytesPerSec: Long): String {
    if (bytesPerSec < 1024L) return ""
    val mib = 1024L * 1024L
    if (bytesPerSec >= mib) {
        val tenths = (bytesPerSec * 10L) / mib
        return "${tenths / 10L}.${tenths % 10L} MB/s"
    }
    return "${bytesPerSec / 1024L} KB/s"
}

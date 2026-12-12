package com.dengying.player.player

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.writeToFile
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs

/**
 * [PlaybackProbe] 的 iOS 实现，将播放状态诊断日志追加写入 `playback.log`。
 *
 * 使用 POSIX `fopen(..., "a")` 与 `fputs` 在调用线程同步追加并静默忽略 I/O 失败，通过 `NSFileManager` 幂等创建目录。
 * `init` 前所有调用为空操作，日志仅记录状态名与长度而不包含完整 URL，`dumpSharePage` 将页面落盘为同目录下的 `sharepage.html`。
 */
@OptIn(ExperimentalForeignApi::class)
actual object PlaybackProbe {

    private var dir: String? = null

    actual fun init(dir: String) {
        this.dir = dir
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = dir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
    }

    actual fun note(tag: String, detail: String) {
        val file = logPath() ?: return
        appendLine(file, "[$tag] $detail\n")
    }

    actual fun reset() {
        val file = logPath() ?: return
        NSFileManager.defaultManager.removeItemAtPath(file, error = null)
    }

    /**
     * 将分享页原始 HTML 字节落盘至 `sharepage.html`。
     *
     * 直接写入 `NSData` 原始字节，避免额外的字符串编解码损耗。
     */
    actual fun dumpSharePage(url: String) {
        val logFile = logPath() ?: return
        val htmlFile = logFile.substringBeforeLast('/') + "/sharepage.html"
        val nsUrl = NSURL.URLWithString(url) ?: return
        val request = NSURLRequest.requestWithURL(nsUrl)
        NSURLSession.sharedSession.dataTaskWithRequest(request) { data, _, error ->
            if (data == null || error != null) {
                note("sharePage-dump-failed", "len=0")
                return@dataTaskWithRequest
            }
            data.writeToFile(htmlFile, atomically = true)
            note("sharePage-dumped", "len=${data.length}")
        }.resume()
    }

    private fun logPath(): String? = dir?.let { "$it/playback.log" }

    private fun appendLine(file: String, line: String) {
        val handle = fopen(file, "a") ?: return
        try {
            fputs(line, handle)
        } finally {
            fclose(handle)
        }
    }
}

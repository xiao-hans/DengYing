package com.dengying.player.player

import com.dengying.player.platform.Log

/**
 * `[PlaybackProbe]` 的 OHOS 实现，通过系统 HiLog 输出探针事件。
 *
 * 日志仅记录长度与状态而不包含完整播放地址与请求头，`dumpSharePage` 为空实现。
 */
actual object PlaybackProbe {

    private const val TAG = "DY/Probe"

    actual fun init(dir: String) {
    }

    actual fun note(tag: String, detail: String) {
        Log.w(TAG, "[$tag] $detail")
    }

    actual fun reset() {
    }

    actual fun dumpSharePage(url: String) {
    }
}

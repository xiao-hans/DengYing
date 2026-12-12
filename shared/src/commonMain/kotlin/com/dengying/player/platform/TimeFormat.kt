package com.dengying.player.platform

/**
 * 跨平台本地时间格式化门面。
 *
 * 仅提供固定格式的紧凑本地时间戳，避免各平台格式化 pattern 语法不一致导致的兼容性差异。
 */
expect object TimeFormat {

    /** 将 Unix epoch 毫秒时间戳按设备本地时区格式化为 `yyyyMMddHHmmss`（固定使用 ASCII 数字 0-9）。 */
    fun compactLocalTimestamp(epochMs: Long): String
}

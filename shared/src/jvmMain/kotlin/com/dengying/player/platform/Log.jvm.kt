package com.dengying.player.platform

/**
 * [Log] 的 JVM 实现，基于 `java.util.logging.Logger` 输出带时间戳和级别的日志。
 *
 * 支持在测试中通过 `Logger.addHandler` 重定向输出，且不对 tag 长度作截断。
 */
actual object Log {

    private val logger: java.util.logging.Logger =
        java.util.logging.Logger.getLogger("com.dengying.player")

    actual fun w(tag: String, message: String) {
        logger.warning("[$tag] $message")
    }

    actual fun w(tag: String, message: String, error: Throwable) {
        logger.log(java.util.logging.Level.WARNING, "[$tag] $message", error)
    }
}

package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import platform.PerformanceAnalysisKit.HiLog.LOG_APP
import platform.PerformanceAnalysisKit.HiLog.LOG_WARN
import platform.PerformanceAnalysisKit.HiLog.OH_LOG_Print

/**
 * [Log] 的 OHOS 实现，底层封装 HiLog（`OH_LOG_Print`）输出系统日志。
 *
 * 使用编译期字面量格式串 `%{public}s` 传参以满足 HiLog 隐私与校验要求，采用应用自定义域 `0xD001` 并保留完整 `tag` 不做截断。
 */
@OptIn(ExperimentalForeignApi::class)
actual object Log {

    private const val DOMAIN: UInt = 0xD001u

    actual fun w(tag: String, message: String) {
        OH_LOG_Print(LOG_APP, LOG_WARN, DOMAIN, tag, "%{public}s", message)
    }

    actual fun w(tag: String, message: String, error: Throwable) {
        val detail = "${error::class.simpleName ?: "Throwable"}: ${error.message ?: ""}"
        OH_LOG_Print(LOG_APP, LOG_WARN, DOMAIN, tag, "%{public}s | %{public}s", message, detail)
    }
}

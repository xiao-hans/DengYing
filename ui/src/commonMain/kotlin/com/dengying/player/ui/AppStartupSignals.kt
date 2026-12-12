package com.dengying.player.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 冷启动阶段的进程级内容就绪信号，用于协调首页首帧与后台低优先级请求的出网时序。
 *
 * 首帧或首个可播地址就绪后触发 `[markFirstContent]` / `[markFirstPlayableUrl]`；等待方通过带超时的挂起函数让路，信号一旦完成不再重置。
 */
internal object AppStartupSignals {
    private val firstContent = CompletableDeferred<Unit>()
    private val firstPlayableUrl = CompletableDeferred<Unit>()

    fun markFirstContent() {
        firstContent.complete(Unit)
    }

    fun markFirstPlayableUrl() {
        firstPlayableUrl.complete(Unit)
    }

    suspend fun awaitFirstContent(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { firstContent.await() } != null

    suspend fun awaitFirstPlayableUrl(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { firstPlayableUrl.await() } != null
}

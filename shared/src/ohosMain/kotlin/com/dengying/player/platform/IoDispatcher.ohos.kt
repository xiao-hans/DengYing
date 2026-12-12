package com.dengying.player.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.newFixedThreadPoolContext

/**
 * [ioDispatcher] 的 OHOS 实现，提供固定容量为 16 的阻塞 I/O 线程池，避免占用 `Dispatchers.Default` 计算池。
 *
 * 在网络请求挂起等待 ArkTS 桥接回调期间提供并发余量以防本地存储协程饥饿，实际出网并发由 `ConcurrencyGate` 限制；全局生命周期内单例存在。
 */
@OptIn(DelicateCoroutinesApi::class)
actual val ioDispatcher: CoroutineDispatcher = newFixedThreadPoolContext(16, "dy-io")

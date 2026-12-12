package com.dengying.player.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.newFixedThreadPoolContext

/**
 * [ioDispatcher] 的 iOS 实现，提供 4 线程的固定线程池。
 *
 * 专用于阻塞 I/O 操作，避免占用受 CPU 核数限制的 `Dispatchers.Default`。
 */
@OptIn(DelicateCoroutinesApi::class)
actual val ioDispatcher: CoroutineDispatcher = newFixedThreadPoolContext(4, "dy-io")

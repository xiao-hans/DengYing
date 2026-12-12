package com.dengying.player.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** [ioDispatcher] 的 JVM 与 Android 共用实现，直接委托给专用于阻塞 I/O 的 `Dispatchers.IO`。 */
actual val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

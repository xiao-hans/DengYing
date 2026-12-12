package com.dengying.player.platform

import kotlinx.coroutines.CoroutineDispatcher

/** 跨平台阻塞 IO 协程调度器，供存储读写等阻塞调用使用，避免占用计算线程池。 */
expect val ioDispatcher: CoroutineDispatcher

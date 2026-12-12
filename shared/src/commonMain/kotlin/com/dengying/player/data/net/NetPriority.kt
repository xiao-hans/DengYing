package com.dengying.player.data.net

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 出网优先级协程上下文元素，由 `HttpClient` 读取并传给并发闸门。
 * [Foreground] 用于用户直接等待的请求，[Background] 用于后台预搜且仅占用部分闸门空位以防阻塞前台请求；通过协程上下文传播以避免污染各层函数签名。
 */
class NetPriority private constructor(
    val background: Boolean,
    val download: Boolean = false,
) : AbstractCoroutineContextElement(NetPriority) {

    companion object Key : CoroutineContext.Key<NetPriority> {

        /** 用户正在等结果的请求（默认档） */
        val Foreground: NetPriority = NetPriority(background = false, download = false)

        /** 后台预取类请求：可让位给前台 */
        val Background: NetPriority = NetPriority(background = true, download = false)

        /** 离线下载流式通道：走独立下载并发闸门，不挤占 API/播放并发且仍保持后台标识 */
        val Download: NetPriority = NetPriority(background = true, download = true)
    }
}

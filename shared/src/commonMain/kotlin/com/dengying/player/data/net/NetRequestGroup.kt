package com.dengying.player.data.net

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 出网请求分组协程上下文元素，由 [HttpClient] 读取并传给 [com.dengying.player.domain.page.ConcurrencyGate]。
 *
 * 用于按搜索会话或业务域隔离排队取消，避免取消搜索误伤下载、详情与首页请求。
 */
class NetRequestGroup(val group: String) : AbstractCoroutineContextElement(NetRequestGroup) {
    companion object Key : CoroutineContext.Key<NetRequestGroup>
}

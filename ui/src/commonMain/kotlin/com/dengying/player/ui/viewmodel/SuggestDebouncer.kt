package com.dengying.player.ui.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 输入联想请求防抖器，在连续输入停顿指定时长后才触发一次实际请求。
 *
 * 接收外部 `CoroutineScope` 以支持可控调度；每次 [submit] 会取消前一次未完成等待，[block] 执行时仍需自行校验请求发起后的会话竞态。
 */
class SuggestDebouncer(
    private val scope: CoroutineScope,
    private val delayMs: Long,
) {

    private var job: Job? = null

    /** 当前是否有等待中的任务（仅供测试与调试） */
    val pending: Boolean get() = job?.isActive == true

    /**
     * 提交一次联想请求，取消前次未完成的等待并在延迟 [delayMs] 后执行 [block]。
     *
     * @return 本次防抖调度的 [Job]
     */
    fun submit(block: suspend () -> Unit): Job {
        job?.cancel()
        val j = scope.launch {
            delay(delayMs)
            block()
        }
        job = j
        return j
    }

    /** 主动取消（例如输入被清空、页面离开） */
    fun cancel() {
        job?.cancel()
        job = null
    }
}

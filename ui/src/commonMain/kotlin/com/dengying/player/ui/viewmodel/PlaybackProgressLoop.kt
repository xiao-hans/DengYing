package com.dengying.player.ui.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 播放进度推进循环，同一时刻仅允许存在一个运行中的 `Job`。
 * 重复启动会先取消既有循环，避免状态写入与协程累积。
 *
 * @param scope 循环所属协程作用域
 * @param intervalMs 推进间隔（毫秒）
 * @param onTick 每次推进回调；可在回调内调用 [stop] 终止循环
 */
internal class PlaybackProgressLoop(
    private val scope: CoroutineScope,
    private val intervalMs: Long = 1_000L,
    private val onTick: suspend () -> Unit,
) {

    private var job: Job? = null

    /** 当前是否有循环在跑（排障/测试用） */
    val isRunning: Boolean get() = job?.isActive == true

    /**
     * 启动循环。已在运行时**直接返回**，不会新建 Job——这正是重复 `onPlaying`
     * 不再累积协程的保证。
     */
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                while (isActive) {
                    delay(intervalMs)
                    onTick()
                }
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
    }

    /** 取消循环；未启动或已结束时为无操作。 */
    fun stop() {
        val running = job ?: return
        job = null
        running.cancel()
    }
}

package com.dengying.player.domain.page

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 全局出站并发闸门，用于约束 `HttpClient` 层的最大同时请求数。
 *
 * 支持前后台优先级分流（见 [com.dengying.player.data.net.NetPriority]）：后台任务最多使用 `limit - reservedForForeground` 个空位，归还空位时按 FIFO 唤醒且前台队列优先。
 *
 * 通过 `peak()` 记录历史并发峰值，`cancelQueued()` 仅丢弃排队中的任务而不中断已执行的请求。
 */
class ConcurrencyGate(limit: Int, reservedForForeground: Int = 0) {

    /** 上限至少为 1：为 0 会让所有请求永久挂起，是配置错误 */
    private val limit: Int = if (limit >= 1) limit else 1

    /** 保留给前台请求的并发空位数，取值范围夹在 `[0, limit - 1]` 之间；为 `0` 时关闭前后台分流。 */
    private val reserved: Int =
        if (reservedForForeground < 0) 0
        else if (reservedForForeground > limit - 1) limit - 1
        else reservedForForeground

    /** 后台档可用上限 */
    private val backgroundLimit: Int = limit - reserved

    private val mutex = Mutex()
    private var active = 0

    /** `active` 里属于后台档的那部分：判后台是否到配额只能靠它，`active` 分不出档 */
    private var activeBg = 0

    private var peakCount = 0

    private class Waiter(
        val deferred: CompletableDeferred<Boolean>,
        val group: String?,
        var granted: Boolean = false,
    )

    /** 前台等待者队列 */
    private val fgWaiters = ArrayDeque<Waiter>()

    /** 后台等待者队列。单独一条是为了让 `release` 能按档分配空位 */
    private val bgWaiters = ArrayDeque<Waiter>()

    /** 当前上限 */
    fun getLimit(): Int = limit

    /** 后台档可用上限 */
    fun getBackgroundLimit(): Int = backgroundLimit

    /** 当前正在执行的任务数 */
    suspend fun activeCount(): Int = mutex.withLock { active }

    /** 当前正在执行的后台任务数 */
    suspend fun activeBackgroundCount(): Int = mutex.withLock { activeBg }

    /** 正在等待空位的任务数（前台 + 后台） */
    suspend fun pendingCount(): Int = mutex.withLock { fgWaiters.size + bgWaiters.size }

    /** 正在等待空位的前台任务数 */
    suspend fun pendingForegroundCount(): Int = mutex.withLock { fgWaiters.size }

    /** 返回历史记录中的最大并发请求数。 */
    suspend fun peak(): Int = mutex.withLock { peakCount }

    /** 清空峰值记录（单测在每例开始处调用，避免用例间互相污染） */
    suspend fun resetPeak() {
        mutex.withLock { peakCount = active }
    }

    /**
     * 申请一个并发空位；无可用空位时挂起，直到获取成功或等待被 [cancelQueued] 丢弃。
     *
     * 返回 `false` 时调用方应跳过任务，通常优先使用 [run] 而非手动配对调用。
     *
     * @param background 是否以后台优先级申请；后台任务仅可使用非保留空位且唤醒优先级低于前台
     * @param group 可选请求分组标识，供 [cancelQueued] 按会话或业务域隔离取消
     * @return 是否成功获得空位
     */
    suspend fun acquire(background: Boolean = false, group: String? = null): Boolean {
        val waiter: Waiter? = mutex.withLock {
            if (canTake(background)) {
                take(background)
                null
            } else {
                Waiter(CompletableDeferred(), group).also {
                    if (background) bgWaiters.addLast(it) else fgWaiters.addLast(it)
                }
            }
        }
        if (waiter == null) return true

        try {
            return waiter.deferred.await()
        } catch (e: CancellationException) {
            val needRelease = withContext(NonCancellable) {
                mutex.withLock {
                    fgWaiters.remove(waiter)
                    bgWaiters.remove(waiter)
                    waiter.granted
                }
            }
            if (needRelease) {
                withContext(NonCancellable) { release(background) }
            }
            throw e
        }
    }

    /** 在 `mutex` 内调用 */
    private fun canTake(background: Boolean): Boolean =
        active < limit && (!background || activeBg < backgroundLimit)

    /** 在 `mutex` 内调用 */
    private fun take(background: Boolean) {
        active++
        if (background) activeBg++
        if (active > peakCount) peakCount = active
    }

    /** 归还一个并发空位，并唤醒配额允许且等待最久的下一个任务；若当前无活跃计数则静默忽略。 */
    suspend fun release(background: Boolean = false) {
        mutex.withLock {
            if (active <= 0) return
            active--
            if (background && activeBg > 0) activeBg--

            val fg = fgWaiters.removeFirstOrNull()
            if (fg != null) {
                take(background = false)
                fg.granted = true
                fg.deferred.complete(true)
                return
            }
            val bg = bgWaiters.firstOrNull()
            if (bg != null && canTake(background = true)) {
                bgWaiters.removeFirst()
                take(background = true)
                bg.granted = true
                bg.deferred.complete(true)
            }
        }
    }

    /**
     * 取消尚在排队等待空位的任务，不影响已在执行中的请求。
     *
     * 指定 [group] 时仅取消属于该分组的排队者，避免取消搜索误伤下载、首页或详情请求；为 `null` 时取消全部排队者。
     *
     * @return 被丢弃的排队任务数量
     */
    suspend fun cancelQueued(group: String? = null): Int {
        val pending: List<Waiter> = mutex.withLock {
            if (group == null) {
                val snapshot = fgWaiters.toList() + bgWaiters.toList()
                fgWaiters.clear()
                bgWaiters.clear()
                snapshot
            } else {
                val dropped = ArrayList<Waiter>()
                val fgIter = fgWaiters.iterator()
                while (fgIter.hasNext()) {
                    val w = fgIter.next()
                    if (w.group == group) {
                        fgIter.remove()
                        dropped.add(w)
                    }
                }
                val bgIter = bgWaiters.iterator()
                while (bgIter.hasNext()) {
                    val w = bgIter.next()
                    if (w.group == group) {
                        bgIter.remove()
                        dropped.add(w)
                    }
                }
                dropped
            }
        }
        for (w in pending) w.deferred.complete(false)
        return pending.size
    }

    /**
     * 在并发闸门控制下执行挂起任务，并在结束或异常时自动归还空位。
     *
     * @param background 是否以后台优先级申请；后台任务仅可使用非保留空位且唤醒优先级低于前台
     * @param group 可选请求分组标识，供 [cancelQueued] 按会话或业务域隔离取消
     * @return 任务执行结果；若在排队期间被 [cancelQueued] 丢弃则返回 `null`
     */
    suspend fun <T> run(background: Boolean = false, group: String? = null, fn: suspend () -> T): T? {
        if (!acquire(background, group)) return null
        try {
            return fn()
        } finally {
            withContext(NonCancellable) { release(background) }
        }
    }

    /** 仅用于单测复位：清空所有状态，等待中的任务不会被唤醒（测试应确保无在途任务） */
    suspend fun resetForTest() {
        mutex.withLock {
            active = 0
            activeBg = 0
            peakCount = 0
            fgWaiters.clear()
            bgWaiters.clear()
        }
    }

    companion object {
        /** 全局出站并发上限（默认 `6`）。 */
        const val OUTBOUND_LIMIT = 6

        /** 保留给前台请求的并发空位数，确保详情、搜索与翻页请求在后台预搜活跃时仍可优先执行。 */
        const val FOREGROUND_RESERVED = 2

        /** 离线下载独立出站并发上限：与 API 闸门隔离，支撑 3 任务 × 多分片全速并发。 */
        const val DOWNLOAD_LIMIT = 48

        /** 全局单例：`HttpClient` 的 API/详情/播放出网路径经它 */
        val outbound: ConcurrencyGate by lazy {
            ConcurrencyGate(OUTBOUND_LIMIT, FOREGROUND_RESERVED)
        }

        /** 离线下载专用并发闸门，避免挤压前台 API 与搜索请求。 */
        val download: ConcurrencyGate by lazy {
            ConcurrencyGate(DOWNLOAD_LIMIT, reservedForForeground = 0)
        }
    }
}

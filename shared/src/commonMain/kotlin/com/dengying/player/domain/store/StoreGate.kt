package com.dengying.player.domain.store

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 本地存储就绪状态机，确保未就绪期间的写操作不静默丢失。
 *
 * `Pending` 时读返回空、写挂起等待初始化收敛；`Ready` 时正常读写；`Failed` 时读返回空、写返回 `false` 并在下次写入前自动重试一次。状态迁移由 [Mutex] 串行化，挂起初始化动作在锁外执行。
 */
class StoreGate {

    enum class State { Pending, Ready, Failed }

    /** 写入前应做的动作 */
    enum class Verdict { Proceed, Wait, Reject }

    /** 存储初始化挂起动作：成功时正常返回，失败时抛出异常（原因取 `message`）。 */

    private val lock = Mutex()

    @kotlin.concurrent.Volatile
    private var state: State = State.Pending

    @kotlin.concurrent.Volatile
    private var failureReason: String = ""

    @kotlin.concurrent.Volatile
    private var opener: GateOpener? = null

    /** 在途初始化；用 CompletableDeferred 而不是 Deferred，便于在锁内创建、锁外等待 */
    @kotlin.concurrent.Volatile
    private var inflight: CompletableDeferred<Boolean>? = null

    /** 协程作用域，由持有者在构造后注入；负责承载初始化任务 */
    @kotlin.concurrent.Volatile
    var scope: CoroutineScope? = null

    /** 绑定初始化动作（可重复绑定，用于重试） */
    fun bind(opener: GateOpener) {
        this.opener = opener
    }

    /** 当前状态 */
    fun state(): State = state

    /** 最近一次失败原因；无失败返回空串 */
    fun reason(): String = failureReason

    /** 是否已有初始化在途 */
    fun isInflight(): Boolean = inflight != null

    /**
     * 根据初始化结果同步推进状态迁移。
     *
     * @param ok 初始化是否成功
     * @param reason 失败原因说明（成功时忽略）
     */
    fun settleWith(ok: Boolean, reason: String) {
        if (ok) {
            state = State.Ready
            failureReason = ""
        } else {
            state = State.Failed
            failureReason = reason
        }
    }

    /** 写操作前的判定（同步） */
    fun verdict(): Verdict = when (state) {
        State.Ready -> Verdict.Proceed
        State.Pending -> Verdict.Wait
        State.Failed -> Verdict.Reject
    }

    /** 失败态才需要重试 */
    fun shouldRetry(): Boolean = state == State.Failed && opener != null

    /** 是否可写（供挂起之后判定，避免状态在等待期间被改写而读到陈旧值） */
    fun isReady(): Boolean = state == State.Ready

    /**
     * 启动初始化流程；若已就绪或正在初始化则复用现有结果。
     *
     * 状态迁移与任务创建在锁内完成，初始化动作本身在锁外执行。
     *
     * @return 当前是否处于就绪态
     */
    suspend fun start(): Boolean {
        if (isReady()) return true

        var created: GateOpener? = null
        val existing: CompletableDeferred<Boolean>? = lock.withLock {
            if (state == State.Ready) return true
            inflight?.let { return@withLock it }

            val fn = opener
            if (fn == null) {
                settleWith(false, "no opener bound")
                return@withLock CompletableDeferred<Boolean>().also { it.complete(false) }
            }
            val gate = CompletableDeferred<Boolean>()
            inflight = gate
            state = State.Pending
            created = fn
            gate
        }

        if (created == null) return existing!!.await()

        val fn: GateOpener = created
        val gate: CompletableDeferred<Boolean> = existing!!

        val sc = scope
        val job: Deferred<Unit>? = sc?.async {
            try {
                fn()
                settleWith(true, "")
            } catch (t: Throwable) {
                settleWith(false, t.message ?: "unknown")
            } finally {
                lock.withLock { inflight = null }
                gate.complete(isReady())
            }
        }

        if (job == null) {
            try {
                fn()
                settleWith(true, "")
            } catch (t: Throwable) {
                settleWith(false, t.message ?: "unknown")
            } finally {
                lock.withLock { inflight = null }
                gate.complete(isReady())
            }
        } else {
            job.await()
        }

        return isReady()
    }

    /**
     * 清除在途状态并重新执行初始化。
     *
     * @return 重试后是否处于就绪态
     */
    suspend fun retry(): Boolean {
        if (isReady()) return true
        lock.withLock { inflight = null }
        return start()
    }

    /**
     * 写入前获取存储写入许可：等待初始化收敛，或在失败态下触发一次重试。
     *
     * 等待与重试路径互斥，单次调用至多触发一次初始化。
     *
     * @return 当前是否允许执行写入
     */
    suspend fun acquire(): Boolean {
        return when (state()) {
            State.Pending -> {
                start()
                isReady()
            }
            State.Failed -> {
                if (opener != null) retry()
                isReady()
            }
            State.Ready -> true
        }
    }

    /** 仅用于单测复位：清空所有状态 */
    suspend fun resetForTest() {
        lock.withLock {
            state = State.Pending
            failureReason = ""
            inflight = null
        }
    }
}

/** 初始化动作：成功即返回，失败即抛出（原因取 message）。 */
typealias GateOpener = suspend () -> Unit

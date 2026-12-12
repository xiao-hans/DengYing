package com.dengying.player.data.download

import com.dengying.player.platform.PlatformLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * 面向多任务并发下载的无饥饿公平连接调度器。
 *
 * 与单一 FIFO `Semaphore` 不同：当第 1 集占满多条连接时，第 2、3 集首次申请（当前活跃连接数为 `0`）会优先拿到释放出的空位，
 * 并按 **Least-Active-First（在途最少任务优先）** 收敛到每任务配额均衡（例如 3 集同时跑时从 12 → 6/6/6），且在有闲置预算时保持工作守恒。
 */
internal class FairDownloadBudget(val totalBudget: Int) {

    init {
        require(totalBudget >= 1) { "totalBudget must be >= 1, was $totalBudget" }
    }

    /** 绑定任务与代际号的资源租约，用于跨测试重置时安全忽略已过期协程的归还调用。 */
    class Lease internal constructor(
        val taskId: String,
        val generation: Long,
    )

    private class Waiter(
        val taskId: String,
        val seq: Long,
        val generation: Long,
        val deferred: CompletableDeferred<Unit> = CompletableDeferred(),
        var granted: Boolean = false,
    )

    private val lock = PlatformLock()
    private var generation: Long = 0L
    private var nextSeq: Long = 0L
    private var totalInUse: Int = 0
    private val perTaskInUse = HashMap<String, Int>()
    private val waitersByTask = LinkedHashMap<String, ArrayDeque<Waiter>>()

    suspend fun acquire(taskId: String): Lease {
        val immediateOrWaiter = lock.withLock {
            val curGen = generation
            val myInUse = perTaskInUse[taskId] ?: 0
            val minOtherWaiting = minOtherWaitingInUseLocked(excludeTaskId = taskId)
            val canGrantNow = totalInUse < totalBudget &&
                (minOtherWaiting == null || myInUse < minOtherWaiting)
            if (canGrantNow) {
                totalInUse++
                perTaskInUse[taskId] = myInUse + 1
                Lease(taskId, curGen) to null
            } else {
                val waiter = Waiter(taskId = taskId, seq = ++nextSeq, generation = curGen)
                waitersByTask.getOrPut(taskId) { ArrayDeque() }.addLast(waiter)
                null to waiter
            }
        }
        val directLease = immediateOrWaiter.first
        if (directLease != null) return directLease

        val waiter = requireNotNull(immediateOrWaiter.second)
        try {
            waiter.deferred.await()
            return Lease(taskId, waiter.generation)
        } catch (e: CancellationException) {
            val needRelease = lock.withLock {
                val q = waitersByTask[taskId]
                q?.remove(waiter)
                if (q != null && q.isEmpty()) waitersByTask.remove(taskId)
                waiter.granted && waiter.generation == generation
            }
            if (needRelease) {
                withContext(NonCancellable) {
                    release(Lease(taskId, waiter.generation))
                }
            }
            throw e
        }
    }

    fun release(lease: Lease) {
        val toWake = ArrayList<CompletableDeferred<Unit>>(1)
        lock.withLock {
            if (lease.generation != generation) return@withLock
            if (totalInUse > 0) totalInUse--
            val cur = perTaskInUse[lease.taskId] ?: 0
            if (cur <= 1) perTaskInUse.remove(lease.taskId) else perTaskInUse[lease.taskId] = cur - 1

            while (totalInUse < totalBudget) {
                val bestTid = pickNextWaitingTaskLocked() ?: break
                val q = waitersByTask[bestTid] ?: break
                val w = q.removeFirstOrNull() ?: break
                if (q.isEmpty()) waitersByTask.remove(bestTid)
                w.granted = true
                totalInUse++
                perTaskInUse[bestTid] = (perTaskInUse[bestTid] ?: 0) + 1
                toWake.add(w.deferred)
            }
        }
        for (deferred in toWake) {
            deferred.complete(Unit)
        }
    }

    suspend inline fun <T> withPermit(taskId: String, crossinline block: suspend () -> T): T {
        val lease = acquire(taskId)
        return try {
            block()
        } finally {
            release(lease)
        }
    }

    fun resetForTest() {
        val cancelled = ArrayList<CompletableDeferred<Unit>>()
        lock.withLock {
            generation++
            totalInUse = 0
            perTaskInUse.clear()
            for (q in waitersByTask.values) {
                for (w in q) cancelled.add(w.deferred)
            }
            waitersByTask.clear()
        }
        for (deferred in cancelled) {
            deferred.cancel()
        }
    }

    internal fun inUseOf(taskId: String): Int = lock.withLock { perTaskInUse[taskId] ?: 0 }

    internal fun totalInUseCount(): Int = lock.withLock { totalInUse }

    private fun minOtherWaitingInUseLocked(excludeTaskId: String): Int? {
        var minVal: Int? = null
        for ((tid, q) in waitersByTask) {
            if (tid == excludeTaskId || q.isEmpty()) continue
            val inUse = perTaskInUse[tid] ?: 0
            if (minVal == null || inUse < minVal) minVal = inUse
        }
        return minVal
    }

    private fun pickNextWaitingTaskLocked(): String? {
        var bestTid: String? = null
        var bestInUse = Int.MAX_VALUE
        var bestSeq = Long.MAX_VALUE
        for ((tid, q) in waitersByTask) {
            val head = q.firstOrNull() ?: continue
            val inUse = perTaskInUse[tid] ?: 0
            if (inUse < bestInUse || (inUse == bestInUse && head.seq < bestSeq)) {
                bestTid = tid
                bestInUse = inUse
                bestSeq = head.seq
            }
        }
        return bestTid
    }
}

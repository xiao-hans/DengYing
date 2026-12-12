package com.dengying.player.domain.page

/**
 * 分类列表的两阶段分批加载策略，不依赖平台层。
 *
 * 将拉取过程拆分为「首批快速上屏」与「后台补齐目标条数」两个阶段，避免首屏长时间等待的同时防止列表反复重排；补齐阶段受 [PageBudget] 预算约束。
 */
object ListBatch {

    /** 触发首批上屏所需的最小条目数，足以填满三列首屏网格。 */
    const val FIRST_BATCH_MIN = 8

    /** 单次分类聚合的目标条目数，达到该数量或任务耗尽后停止继续拉取。 */
    const val FULL_BATCH_TARGET = 30

    /**
     * 判断当前累积结果是否满足首批上屏条件。
     *
     * @param mergedCount 已合并的条目数
     * @param alreadyEmitted 是否已经完成首批上屏
     * @return 是否应立即向 UI 提交当前首批结果
     */
    fun shouldEmitFirstBatch(mergedCount: Int, alreadyEmitted: Boolean): Boolean =
        !alreadyEmitted && mergedCount >= FIRST_BATCH_MIN

    /** 判断是否应停止继续拉取；当已达到目标条目数或无剩余任务时返回 `true`。 */
    fun shouldStop(mergedCount: Int, remainingTasks: Int): Boolean =
        mergedCount >= FULL_BATCH_TARGET || remainingTasks <= 0

    /**
     * 计算当前阶段允许的子分类并发拉取数；首批阶段采用较高并发以缩短首屏等待，首批上屏后回落至 `2` 以减少对前台请求的竞争。
     *
     * @param firstEmitted 首批是否已上屏
     * @param gateLimit 全局出站并发闸门上限
     */
    fun concurrencyFor(firstEmitted: Boolean, gateLimit: Int): Int {
        val limit = if (gateLimit >= 1) gateLimit else 1
        return if (!firstEmitted) {
            (limit / 2).coerceAtLeast(2).coerceAtMost(4)
        } else {
            2
        }
    }

    /**
     * 计算滑动窗口内可同时派发的任务上限，取并发上限与剩余任务数的较小值。
     *
     * @param firstEmitted 首批是否已上屏
     * @param gateLimit 全局出站并发闸门上限
     * @param remaining 尚未派发的任务数
     * @return 可同时执行的任务数上限（大于等于 `0`）
     */
    fun windowFor(firstEmitted: Boolean, gateLimit: Int, remaining: Int): Int {
        if (remaining <= 0) return 0
        val want = concurrencyFor(firstEmitted, gateLimit)
        return if (want < remaining) want else remaining
    }
}

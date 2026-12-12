package com.dengying.player.domain.page

/**
 * 页面级聚合请求的统一时间预算与完成度定义，不依赖平台层。
 *
 * 用于在多源聚合时限制总等待时长，并在超时时返回已有结果与明确的完成度状态。
 */
object PageBudget {

    /** 单请求连接超时（ms），与 [HttpClient] 默认值一致 */
    const val CONNECT_TIMEOUT_MS = 8_000L

    /** 单请求读取超时（ms） */
    const val READ_TIMEOUT_MS = 10_000L

    /** 页面级聚合总时间预算（单位：毫秒），超时后即以已有结果收口渲染。 */
    const val PAGE_BUDGET_MS = 12_000L

    /**
     * 跨源候选检索（[com.dengying.player.data.source.SourceRepository.findAltSources]）的时间预算（单位：毫秒），避免因等待慢源而拖慢详情或换线流程。
     */
    const val ALT_SOURCES_BUDGET_MS = 6_000L

    /** 分类表解析阶段的时间预算（单位：毫秒），超时后先使用已解析的分类映射继续拉取列表。 */
    const val TYPE_RESOLVE_BUDGET_MS = 3_000L

    /** 一次聚合的完成度 */
    enum class Outcome {
        /** 全部源跑完 */
        Complete,

        /** 预算耗尽，结果可能不完整 */
        Expired,

        /** 用户主动取消 */
        Cancelled,
    }

    /** 聚合结束时的不完整提示；完整时为空串 */
    const val NOTICE_INCOMPLETE = "部分结果：已显示先返回的内容，网络较慢的来源未等到"

    /** 取消时的提示；与"不完整"区分——取消是用户主动的，不是网络慢 */
    const val NOTICE_CANCELLED = ""

    /** 由完成度给出提示文案；完整时为空串 */
    fun outcomeNotice(kind: Outcome): String = when (kind) {
        Outcome.Expired -> NOTICE_INCOMPLETE
        Outcome.Cancelled -> NOTICE_CANCELLED
        Outcome.Complete -> ""
    }

    /** 已收口的结果与完成度 */
    data class Budgeted<T>(
        val items: List<T>,
        val outcome: Outcome,
        /** 已用毫秒，供日志与诊断 */
        val elapsedMs: Long,
    )

    /** 判断是否已收集到足够条目以提前结束聚合，无需等待剩余慢源。 */
    fun shouldSettle(have: Int, need: Int): Boolean = have >= need

    /**
     * 由给定的候选截止时刻算出"下一个该醒来的时刻"，用于把多个等待合并成一次。
     *
     * @return 剩余毫秒中最小的那个；全部已过则返回 0
     */
    fun nextWakeMs(nowMs: Long, deadlines: List<Long>): Long {
        var best = -1L
        for (d in deadlines) {
            val left = d - nowMs
            if (left <= 0) return 0L
            if (best < 0 || left < best) best = left
        }
        return if (best < 0) 0L else best
    }
}

/**
 * 聚合时间预算计时钟，自构造时刻起计算经过时长与剩余预算。
 *
 * 内部维护可变的聚合结果状态（`outcome` 与结束时间戳），`expired()` 判定预算是否耗尽，`remaining()` 返回剩余毫秒数。
 */
class PageClock(
    private val startMs: Long,
    budgetMs: Long = PageBudget.PAGE_BUDGET_MS,
) {
    private val budgetMs: Long = if (budgetMs >= 1) budgetMs else 1
    private var outcome: PageBudget.Outcome = PageBudget.Outcome.Complete
    private var endMs: Long = 0

    /** 从聚合开始到 `nowMs` 已过的毫秒；不返回负数 */
    fun elapsed(nowMs: Long): Long {
        val d = nowMs - startMs
        return if (d > 0) d else 0
    }

    /** 距预算耗尽还剩多少毫秒；已耗尽返回 0（不返回负数） */
    fun remaining(nowMs: Long): Long {
        val left = budgetMs - elapsed(nowMs)
        return if (left > 0) left else 0
    }

    /** 总预算是否已耗尽 */
    fun expired(nowMs: Long): Boolean = elapsed(nowMs) >= budgetMs

    /** 预算上限 */
    fun getBudgetMs(): Long = budgetMs

    /** 标记本次聚合的结束状态；仅首次非 `Complete` 标记生效，避免超时结果被后续取消覆盖。 */
    fun markOutcome(kind: PageBudget.Outcome, nowMs: Long) {
        if (outcome != PageBudget.Outcome.Complete) return
        outcome = kind
        endMs = nowMs
    }

    /** 本次聚合的完成度 */
    fun getOutcome(): PageBudget.Outcome = outcome

    /** 是否完整（未超时、未取消） */
    fun isComplete(): Boolean = outcome == PageBudget.Outcome.Complete

    /** 实际耗时的毫秒数（未标记结束时按 `nowMs` 计） */
    fun durationMs(nowMs: Long): Long = if (endMs > 0) endMs - startMs else elapsed(nowMs)

    /** 截止时刻（供 `nextWakeMs` 与 `delay` 使用） */
    fun deadlineMs(): Long = startMs + budgetMs
}

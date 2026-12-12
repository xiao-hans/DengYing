package com.dengying.player.domain.source

/**
 * 基于 8 样本滚动窗口的源健康度评估规则（仅驻留内存，不持久化）。
 *
 * `tier` 仍为排序主键，健康分仅在同 `tier` 内将连续失败的 `Suspicious` 源排至末尾而不删除；`SuccessNoData` 不扣分，全部源均处于 `Suspicious` 时仍兜底全试。
 */
object SourceHealthRules {

    /** 滚动窗口上限（固定 8 样本） */
    const val HEALTH_WINDOW = 8

    /** 一次源交互的结果分类 */
    enum class Outcome {
        /** 拿到可用数据 */
        Ok,

        /** 请求成功但无数据（该源没有这片）——**不扣分** */
        SuccessNoData,

        /** 请求失败（超时、4xx/5xx、解析失败） */
        Failed,
    }

    /** 源的可用性判定 */
    enum class State {
        /** 健康：可正常参与聚合 */
        Active,

        /** 可疑：排末尾但不删除 */
        Suspicious,
    }

    /**
     * 分数下限。取 -8 使"窗口内全失败"恰好落到最低分，
     * 且不设更低——分数再低也不会改变排序结果，只会让显示数字无意义地大。
     */
    private const val SCORE_MIN = -8

    /** 健康分上限，防止历史连续成功累加过高而掩盖近期失败。 */
    private const val SCORE_MAX = 8

    /** 判定为可疑状态的分数阈值（-2），避免单次偶发失败即触发降级。 */
    private const val SUSPICIOUS_THRESHOLD = -2

    /** 单源的健康记录 */
    data class Health(
        /** 源标识（`CmsSource.key`） */
        val key: String,
        /** 滚动窗口内的分数 */
        val score: Int,
        /** 已记录的样本数（不超过窗口上限） */
        val samples: Int,
        /** 最近一次结果 */
        val lastOutcome: Outcome,
    )

    /** 新建一条健康记录（初始分数 0：无历史即中性，不预判好坏） */
    fun newHealth(key: String) = Health(key, 0, 0, Outcome.Ok)

    /**
     * 将单次请求结果并入健康记录并返回新实例（不修改原记录）。
     *
     * 计分规则：`Ok` 计 +1、`SuccessNoData` 计 0、`Failed` 计 -1，分值钳制在 `[-8, +8]`，按最近样本窗口计数且不做时间衰减。
     */
    fun record(h: Health, outcome: Outcome): Health {
        val delta = when (outcome) {
            Outcome.Ok -> 1
            Outcome.Failed -> -1
            Outcome.SuccessNoData -> 0
        }
        val next = (h.score + delta).coerceIn(SCORE_MIN, SCORE_MAX)
        val n = h.samples + 1
        return Health(
            key = h.key,
            score = next,
            samples = if (n > HEALTH_WINDOW) HEALTH_WINDOW else n,
            lastOutcome = outcome,
        )
    }

    /** 由记录判定可用性 */
    fun stateOf(h: Health): State =
        if (h.score <= SUSPICIOUS_THRESHOLD) State.Suspicious else State.Active

    /**
     * 按健康分对列表进行稳定排序（同分保持输入顺序），仅后置可疑项而不删除任何源。
     *
     * @return 排序后的完整列表
     */
    fun <T> sortByHealth(
        items: List<T>,
        keyOf: (T) -> String,
        healthOf: (String) -> Health?,
    ): List<T> {
        return items.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<T>> { healthOf(keyOf(it.value))?.score ?: 0 }
                    .thenBy { it.index }
            )
            .map { it.value }
    }

    /**
     * 判断是否需要兜底尝试全部源，避免弱网下全部源处于可疑状态时误报无结果。
     *
     * @return 列表非空且所有源均为可疑状态时返回 true
     */
    fun needFallbackAll(healths: List<Health>): Boolean {
        if (healths.isEmpty()) return false
        return healths.all { stateOf(it) == State.Suspicious }
    }

    /** 供调试视图显示的一行摘要 */
    data class Row(
        val key: String,
        val state: State,
        val score: Int,
        val samples: Int,
        val lastOutcome: Outcome,
        /** 一句话说明，供人工排查 */
        val note: String,
    )

    /** 将健康记录转换为调试视图行，包含当前状态、分数、样本数及最近一次结果。 */
    fun toRow(h: Health): Row {
        val st = stateOf(h)
        val note = when {
            h.samples == 0 -> "本次启动尚无记录"
            st == State.Suspicious -> "窗口内连续失败，已排在末尾（仍会尝试）"
            h.lastOutcome == Outcome.Failed -> "最近一次失败，继续观察"
            h.lastOutcome == Outcome.SuccessNoData -> "请求正常但无该片，不计为故障"
            else -> "正常"
        }
        return Row(h.key, st, h.score, h.samples, h.lastOutcome, note)
    }

    /** 批量生成调试视图行，可疑的排前面（人工排查先看有问题的） */
    fun toRows(healths: List<Health>): List<Row> =
        healths.map { toRow(it) }.sortedWith(
            compareBy<Row> { if (it.state == State.Suspicious) 0 else 1 }
                .thenBy { it.score }
                .thenBy { it.key }
        )
}

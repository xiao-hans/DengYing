package com.dengying.player.domain.ui

/**
 * 破坏性操作（如清空历史记录）的二次确认文案与默认焦点策略。
 *
 * 默认焦点置于取消键以防止连续点击误操作；确认前不产生写入，取消无副作用，不适用于逐条取消的收藏项。
 */
object ConfirmSpec {

    data class Spec(
        val title: String,
        val message: String,
        /** 确认键文案（动作动词开头，避免「确定」这种无信息文案） */
        val confirmText: String,
        val cancelText: String,
        /** 默认焦点是否落在取消键（破坏性操作固定为 true） */
        val focusCancel: Boolean,
    )

    /** 观看记录清空确认 */
    fun historyClearSpec(): Spec = Spec(
        title = "清空播放历史",
        message = "将删除全部观看记录与续播点，删除后无法恢复。",
        confirmText = "清空",
        cancelText = "取消",
        focusCancel = true,
    )

    /** 搜索历史清空确认 */
    fun searchHistoryClearSpec(): Spec = Spec(
        title = "清空搜索历史",
        message = "将删除全部搜索关键词，删除后无法恢复。",
        confirmText = "清空",
        cancelText = "取消",
        focusCancel = true,
    )

    /** 校验确认弹窗配置是否满足破坏性操作规范（确认键须有明确动作文案，且默认焦点位于取消键）。 */
    fun isDestructiveSpecValid(spec: Spec): Boolean {
        if (spec.confirmText.isEmpty() || spec.cancelText.isEmpty()) return false
        if (spec.confirmText == spec.cancelText) return false
        return spec.focusCancel
    }
}

package com.dengying.player.domain.ui

/**
 * 可点击热区尺寸校验与补齐计算工具（最小热区标准为 44dp 见方，数值语义与 vp 一致）。
 *
 * 支持根据实际热区宽高判定是否达标，并计算使元素达到最小热区所需的外扩内边距。
 */
object TouchTarget {

    /** 最小热区边长（dp） */
    const val MIN_TOUCH_DP = 44f

    data class Target(
        val name: String,
        val where: String,
        /** 声明热区宽（dp） */
        val w: Float,
        /** 声明热区高（dp） */
        val h: Float,
        val hasDisabledState: Boolean,
    )

    data class Verdict(
        val name: String,
        val where: String,
        val ok: Boolean,
        /** 未达标时的说明；达标时为空串 */
        val reason: String,
    )

    /** 判定目标热区的宽和高是否均达到最小触控尺寸（44dp）。 */
    fun checkTarget(t: Target): Verdict {
        val bad = ArrayList<String>(2)
        if (t.w < MIN_TOUCH_DP) bad += "宽 ${t.w}dp"
        if (t.h < MIN_TOUCH_DP) bad += "高 ${t.h}dp"
        if (bad.isEmpty()) return Verdict(t.name, t.where, true, "")
        return Verdict(t.name, t.where, false, "${bad.joinToString("、")} < ${MIN_TOUCH_DP}dp")
    }

    /** 批量核对；返回未达标项（达标的被滤掉，报告只关心问题） */
    fun failingTargets(list: List<Target>): List<Verdict> =
        list.map { checkTarget(it) }.filter { !it.ok }

    /** 根据视觉尺寸与单侧内边距计算实际触控热区尺寸（`visual + padding * 2`）。 */
    fun hitSize(visual: Float, padding: Float): Float = visual + padding * 2

    /** 计算使热区达到 44dp 所需的最小单侧内边距（已达标返回 0，不足时向上取整至 0.5dp）。 */
    fun paddingToReach44(visual: Float): Float {
        if (visual >= MIN_TOUCH_DP) return 0f
        val need = (MIN_TOUCH_DP - visual) / 2
        return kotlin.math.ceil(need * 2) / 2
    }
}

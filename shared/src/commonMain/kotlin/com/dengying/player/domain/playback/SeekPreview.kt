package com.dengying.player.domain.playback

/**
 * 横向滑动 seek 预览的纯计算逻辑。
 *
 * 基于手势按压瞬间的显式起点（来自 [UiState]）计算目标位置与时间差值，避免受实时播放进度推进影响。
 */
object SeekPreview {

    /** 引擎位置与待生效 seek 目标之间的允许容差（单位：毫秒）；超出容差时不采信引擎旧位置以防止界面进度跳变。 */
    const val ADOPT_TOLERANCE_MS: Long = 1500L

    /**
     * 将滑动位移映射为目标播放位置，按滑过一屏宽度对应全片时长的比例换算并限制在 `0..totalMs` 范围内。
     *
     * @param fromMs 手势起点位置（毫秒），非当前实时播放位置
     * @param deltaX 累计横向位移（像素，向右为正）
     * @param viewWidth 播放画面宽度（像素）
     * @param totalMs 影片总时长（毫秒），`<= 0` 时保持起点不变
     */
    fun targetOf(fromMs: Long, deltaX: Float, viewWidth: Float, totalMs: Long): Long {
        if (totalMs <= 0L) return fromMs.coerceAtLeast(0L)
        if (viewWidth <= 0f) return fromMs.coerceIn(0L, totalMs)
        val ratio = (deltaX / viewWidth).toDouble()
        val raw = fromMs + (totalMs.toDouble() * ratio).toLong()
        return raw.coerceIn(0L, totalMs)
    }

    /** 方向：目标在起点右侧为快进。相等时归快进（与 [deltaLabel] 的空串同源，不矛盾）。 */
    fun isForward(fromMs: Long, targetMs: Long): Boolean = targetMs >= fromMs

    /** 生成相对手势起点的进度差值文案（如 `+1:20` 或 `-0:35`），不足 1 秒时返回空串。 */
    fun deltaLabel(fromMs: Long, targetMs: Long): String {
        val d = (targetMs - fromMs) / 1000
        if (d == 0L) return ""
        val sign = if (d > 0) "+" else "-"
        val a = kotlin.math.abs(d)
        val m = a / 60
        val s = a % 60
        return "$sign$m:${s.toString().padStart(2, '0')}"
    }

    /**
     * 判断 seek 提交后是否应采信引擎上报的当前播放位置。
     *
     * @param engineMs 引擎当前上报的播放位置（毫秒）
     * @param pendingTargetMs 待生效的 seek 目标位置（毫秒），`0` 表示无待生效 seek
     */
    fun shouldAdoptEnginePosition(
        engineMs: Long,
        pendingTargetMs: Long,
        toleranceMs: Long = ADOPT_TOLERANCE_MS,
    ): Boolean {
        if (pendingTargetMs <= 0L) return true
        return kotlin.math.abs(engineMs - pendingTargetMs) <= toleranceMs
    }
}

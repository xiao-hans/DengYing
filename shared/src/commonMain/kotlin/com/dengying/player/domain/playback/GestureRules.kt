package com.dengying.player.domain.playback

/**
 * 全屏播放手势的方向仲裁纯函数集合，不依赖平台 UI 状态。
 *
 * 未越过阈值时返回 [Action.Undecided]；横向位移不小于竖向时归为 [Action.Seek]；竖向主导时按起点左右半屏分别对应亮度（不可调时返回 [Action.Discard]）与音量，越过阈值后单次锁定。
 */
object GestureRules {

    /** 手势判定结果 */
    enum class Action {
        /** 位移不足，尚未定模 */
        Undecided,

        /** 横向滑动 → seek */
        Seek,

        /** 竖向滑动 + 起点在左半屏 → 亮度 */
        Brightness,

        /** 竖向滑动 + 起点在右半屏 → 音量 */
        Volume,

        /** 竖向意图明确但该侧不可调 → 本次手势作废 */
        Discard,
    }

    /** 手势方向判定的最小位移阈值（单位：像素），用于区分有效滑动与点击或轻微抖动。 */
    const val THRESHOLD_PX: Float = 20f

    /**
     * 根据累计位移、起点位置与画面参数判定单次手势动作。
     *
     * @param totalX 累计横向位移（像素，向右为正）
     * @param totalY 累计竖向位移（像素，向下为正）
     * @param startX 手势起点的横坐标（像素）
     * @param viewWidth 播放画面宽度（像素）
     * @param brightnessAvailable 当前是否支持调节亮度
     */
    fun decide(
        totalX: Float,
        totalY: Float,
        startX: Float,
        viewWidth: Float,
        brightnessAvailable: Boolean,
        threshold: Float = THRESHOLD_PX,
    ): Action {
        val ax = kotlin.math.abs(totalX)
        val ay = kotlin.math.abs(totalY)
        if (ax <= threshold && ay <= threshold) return Action.Undecided
        if (ax >= ay) return Action.Seek
        return if (startX <= viewWidth / 2f) {
            if (brightnessAvailable) Action.Brightness else Action.Discard
        } else {
            Action.Volume
        }
    }
}

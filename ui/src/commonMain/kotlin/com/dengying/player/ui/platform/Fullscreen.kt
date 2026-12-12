package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

/**
 * 全屏与窗口方向控制的跨平台契约。
 *
 * 不单独维护「是否全屏」布尔状态，方向状态以平台窗口实际配置为准；[enter] 仅发起请求且不保证生效，[exit] 显式切回竖屏。各平台 `actual` 须保证幂等、无窗口时不抛异常，并在全屏期间保持屏幕常亮、退出时恢复。
 */
expect class FullscreenState {
    /**
     * 进入全屏模式，请求调整窗口方向并隐藏系统栏。
     *
     * @param landscape 为 false 时仅隐藏系统栏而不旋转为横屏，适用于竖向视频
     */
    fun enter(landscape: Boolean)

    /** 退出全屏：**显式回竖屏**（不是"恢复进入前的方向快照"） */
    fun exit()
}

/** 获取并记住当前窗口的 [FullscreenState] 控制句柄；不支持全屏控制的平台返回空操作实现。 */
@Composable
expect fun rememberFullscreenState(): FullscreenState

/** 在竖屏页面组合期间将窗口方向显式收敛回竖屏，用于消除全屏页退出后可能残留的横屏状态。 */
@Composable
expect fun ConsumePortraitOrientation()

/**
 * 屏幕亮度调节的跨平台契约，仅作用于当前窗口覆写值而不修改系统全局亮度设置。
 *
 * 初始读取顺序为窗口覆写值、系统亮度、默认值 `0.5`，有效调节范围为 `0.01..1`；离开播放页时须调用 [restore] 撤销窗口覆写。
 */
expect class BrightnessController {
    /** 当前值（0..1）。作为一次手势的调节起点；连续手势必须从上次结果继续 */
    fun current(): Float

    /**
     * 将当前窗口亮度调整为 `base + fraction`。
     *
     * @param base 本次手势起点亮度（由 [current] 获取）
     * @param fraction 手势累计位移与画面高度的比值，上滑为正
     * @return 钳位后实际生效的亮度值
     */
    fun adjust(base: Float, fraction: Float): Float

    /** 离开播放页：撤掉窗口覆写，把亮度交还系统 */
    fun restore()
}

/**
 * 获取当前窗口的 [BrightnessController]。
 *
 * @return 无法取得窗口句柄时返回 null，调用方应据此禁用亮度手势
 */
@Composable
expect fun rememberBrightnessController(): BrightnessController?

/**
 * 媒体音量调节的跨平台契约。
 *
 * 仅调节媒体音量流并按平台整数档位取整钳位，调节时不触发系统音量弹窗。
 */
expect class VolumeController {
    /** 当前媒体音量（0..1）。作为一次手势的调节起点 */
    fun currentFraction(): Float

    /**
     * 将媒体音量调整为 `base + fraction`。
     *
     * @param base 本次手势起点音量比例（由 [currentFraction] 获取）
     * @param fraction 手势累计位移与画面高度的比值，上滑为正
     * @return 实际生效的音量比例（`0..1`）
     */
    fun adjust(base: Float, fraction: Float): Float
}

/** 取得音量控制器。拿不到音频服务时返回 null。 */
@Composable
expect fun rememberVolumeController(): VolumeController?

/**
 * 判断当前窗口是否处于横屏状态。
 *
 * 结果直接取自平台真实方向配置，调用方不应自行维护独立的全屏或横竖屏布尔状态。
 */
@Composable
expect fun rememberIsLandscape(): Boolean

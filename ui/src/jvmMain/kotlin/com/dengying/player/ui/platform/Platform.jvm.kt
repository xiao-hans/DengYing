package com.dengying.player.ui.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.dengying.player.player.PlayerEngine

/**
 * JVM 桌面端视频画面占位实现，仅绘制黑色背景占位并保持与移动端一致的组件签名。
 *
 * 桌面目标仅用于跨平台编译与组合验证，平台交互能力均以无异常的空操作或同域返回值占位。
 */

/** 桌面无画面承载能力：只画一块黑底，占住调用方给定的尺寸。 */
@Composable
actual fun VideoSurface(
    engine: PlayerEngine?,
    modifier: Modifier,
    zoomMode: VideoZoomMode,
    onBind: (bound: Boolean) -> Unit,
) {
    Box(modifier.fillMaxSize().background(Color.Black))
}

/** 桌面无窗口方向概念：所有动作都是空操作。 */
actual class FullscreenState internal constructor() {
    actual fun enter(landscape: Boolean) {
    }

    actual fun exit() {
    }
}

/** 桌面恒返回空实现（不返回 null：调用方不该因"没有全屏能力"而改变 UI 分支）。 */
@Composable
actual fun rememberFullscreenState(): FullscreenState = FullscreenState()

/** 桌面无方向收敛需求，空操作。 */
@Composable
actual fun ConsumePortraitOrientation() {
}

/** JVM 桌面端亮度控制器占位实现，内部为空操作并由 `adjust` 直接返回钳位后的目标亮度值。 */
actual class BrightnessController internal constructor() {
    private var last = Float.NaN

    actual fun current(): Float {
        if (!last.isNaN()) return last
        last = 0.5f
        return last
    }

    actual fun adjust(base: Float, fraction: Float): Float {
        val v = (base + fraction).coerceIn(0.01f, 1f)
        last = v
        return v
    }

    actual fun restore() {
        last = Float.NaN
    }
}

@Composable
actual fun rememberBrightnessController(): BrightnessController? = BrightnessController()

/** JVM 桌面端音量控制器占位实现，内部为空操作并按标准整数音量档位量化返回目标值。 */
actual class VolumeController internal constructor() {
    private companion object {
        /** 与 Android 侧典型 STREAM_MUSIC 档位一致，仅用于数值同域 */
        const val MAX_STEPS = 15
    }

    actual fun currentFraction(): Float = 0.5f

    actual fun adjust(base: Float, fraction: Float): Float {
        val target = ((base + fraction) * MAX_STEPS).toInt().coerceIn(0, MAX_STEPS)
        return target.toFloat() / MAX_STEPS
    }
}

@Composable
actual fun rememberVolumeController(): VolumeController? = VolumeController()

/** JVM 桌面端方向状态判断，固定返回 `false` 以保持竖屏版式而不随窗口宽高比切换。 */
@Composable
actual fun rememberIsLandscape(): Boolean = false

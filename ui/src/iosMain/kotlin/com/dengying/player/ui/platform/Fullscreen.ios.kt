package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.CoreGraphics.CGRectMake
import platform.MediaPlayer.MPVolumeView
import platform.UIKit.UIApplication
import platform.UIKit.UIInterfaceOrientation
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationMask
import platform.UIKit.UIInterfaceOrientationMaskLandscape
import platform.UIKit.UIInterfaceOrientationMaskPortrait
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISlider
import platform.UIKit.UIViewController
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.UIWindowSceneGeometryPreferencesIOS

/**
 * iOS 端的全屏状态与方向控制实现，通过 `UIWindowScene.requestGeometryUpdateWithPreferences` 配合 [IosOrientationLock.mask] 切换界面方向。
 *
 * 本端不提供窗口级亮度控制（[rememberBrightnessController] 返回 `null`）；音量控制通过低透明度的 1×1 [MPVolumeView] 子滑块读写。
 */
@OptIn(ExperimentalForeignApi::class)
actual class FullscreenState internal constructor() {

    actual fun enter(landscape: Boolean) {
        UIApplication.sharedApplication.idleTimerDisabled = true
        IosOrientationLock.request(
            if (landscape) UIInterfaceOrientationMaskLandscape else UIInterfaceOrientationMaskPortrait,
        )
    }

    actual fun exit() {
        UIApplication.sharedApplication.idleTimerDisabled = false
        IosOrientationLock.request(UIInterfaceOrientationMaskPortrait)
    }
}

@Composable
actual fun rememberFullscreenState(): FullscreenState = remember { FullscreenState() }

/**
 * 在当前页面处于 `RESUMED` 生命周期状态时重置 [IosOrientationLock] 以恢复竖屏。
 *
 * 仅在前台活跃态收敛方向，避免转场重组期间覆盖播放页刚请求的横屏状态。
 */
@Composable
actual fun ConsumePortraitOrientation() {
    val owner = LocalLifecycleOwner.current
    SideEffect {
        if (owner.lifecycle.currentState == Lifecycle.State.RESUMED) {
            IosOrientationLock.request(UIInterfaceOrientationMaskPortrait)
        }
    }
}

/** iOS 端亮度控制器，因平台缺少窗口级亮度 API，实际由 [rememberBrightnessController] 返回 `null` 以禁用亮度手势。 */
actual class BrightnessController internal constructor() {

    /** 进入播放页时的系统亮度，用于 [restore] */
    private var saved: Double? = null

    /** 读取 `UIScreen.mainScreen.brightness` 返回当前屏幕亮度（范围 0..1）。 */
    actual fun current(): Float = platform.UIKit.UIScreen.mainScreen.brightness.toFloat()

    /** 按基准值与偏移比例调整 `UIScreen.mainScreen.brightness` 并限制在 `[0.01, 1.0]`，首次调整时记录原始亮度以便恢复。 */
    actual fun adjust(base: Float, fraction: Float): Float {
        if (saved == null) saved = platform.UIKit.UIScreen.mainScreen.brightness
        val target = (base + fraction).coerceIn(0.01f, 1f)
        platform.UIKit.UIScreen.mainScreen.brightness = target.toDouble()
        return target
    }

    /** 写回进入前的系统亮度；未改过则什么都不做 */
    actual fun restore() {
        saved?.let { platform.UIKit.UIScreen.mainScreen.brightness = it }
        saved = null
    }
}

@Composable
actual fun rememberBrightnessController(): BrightnessController? = null

/** iOS 端音量控制器，通过驱动系统音量滑块调节音量并返回量化后的实际读回值。 */
@OptIn(ExperimentalForeignApi::class)
actual class VolumeController internal constructor() {

    private val slider: UISlider? = findSystemVolumeSlider()

    actual fun currentFraction(): Float = slider?.value ?: 0.5f

    actual fun adjust(base: Float, fraction: Float): Float {
        val s = slider ?: return (base + fraction).coerceIn(0f, 1f)
        s.setValue((base + fraction).coerceIn(0f, 1f), animated = false)
        return s.value
    }
}

@Composable
actual fun rememberVolumeController(): VolumeController? = remember { VolumeController() }

/** Swift 宿主控制器与 `:ui` 模块共享的方向掩码状态，初始锁定为竖屏（`UIInterfaceOrientationMaskPortrait`）。 */
@OptIn(ExperimentalForeignApi::class)
object IosOrientationLock {

    /** 当前允许的方向码，外壳的 `supportedInterfaceOrientations` 读它 */
    var mask: UIInterfaceOrientationMask = UIInterfaceOrientationMaskPortrait
        private set

    fun request(newMask: UIInterfaceOrientationMask) {
        mask = newMask
        applyToActiveScene(newMask)
    }

    /** 通知顶层视图控制器刷新支持的方向掩码，并请求当前活跃 `UIWindowScene` 按 [newMask] 执行转屏；无可用窗口或场景时静默返回。 */
    private fun applyToActiveScene(newMask: UIInterfaceOrientationMask) {
        val scene = activeScene() ?: return
        scene.requestGeometryUpdateWithPreferences(
            UIWindowSceneGeometryPreferencesIOS(newMask),
        ) { _ -> Unit }
    }

    /** 沿活跃窗口的 `rootViewController` 向下查找当前正在展示的最顶层 [UIViewController]。 */
    internal fun activeTopViewController(): UIViewController? {
        var vc = activeWindow()?.rootViewController ?: return null
        while (true) {
            vc = vc.presentedViewController ?: return vc
        }
    }

    private fun activeScene(): UIWindowScene? =
        UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
            .firstOrNull { it.activationState == UISceneActivationStateForegroundActive }

    private fun activeWindow(): UIWindow? {
        val sceneWindow = activeScene()?.windows
            ?.filterIsInstance<UIWindow>()
            ?.firstOrNull { it.isKeyWindow() }
        if (sceneWindow != null) return sceneWindow
        return UIApplication.sharedApplication.windows
            .filterIsInstance<UIWindow>()
            .firstOrNull { it.isKeyWindow() }
    }
}

/** 在应用窗口层级中查找或读取 [MPVolumeView]，返回其内部用于控制系统音量的 `UISlider`；未找到时返回 `null`。 */
@OptIn(ExperimentalForeignApi::class)
private fun findSystemVolumeSlider(): UISlider? {
    val window = UIApplication.sharedApplication.windows
        .filterIsInstance<UIWindow>()
        .firstOrNull { it.isKeyWindow() } ?: return null
    val container = UIView(frame = CGRectMake(0.0, 0.0, 1.0, 1.0)).apply {
        alpha = 0.01
    }
    val volumeView = MPVolumeView(frame = container.bounds)
    container.addSubview(volumeView)
    window.addSubview(container)
    return volumeView.subviews.filterIsInstance<UISlider>().firstOrNull()
}

/** 通过读取活跃 `UIWindowScene.interfaceOrientation` 判断当前是否处于横屏方向。 */
@Composable
actual fun rememberIsLandscape(): Boolean {
    val scene = remember {
        UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
            .firstOrNull()
    }
    val orientation: UIInterfaceOrientation? = scene?.interfaceOrientation
    return when (orientation) {
        UIInterfaceOrientationLandscapeLeft, UIInterfaceOrientationLandscapeRight -> true
        else -> false
    }
}

/** 将 `AVAudioSession` 配置为 `AVAudioSessionCategoryPlayback` 并激活，确保静音开关不中断媒体播放。 */
@OptIn(ExperimentalForeignApi::class)
internal fun configureAudioSession() {
    val session = AVAudioSession.sharedInstance()
    session.setCategory(AVAudioSessionCategoryPlayback, error = null)
    session.setActive(true, error = null)
}

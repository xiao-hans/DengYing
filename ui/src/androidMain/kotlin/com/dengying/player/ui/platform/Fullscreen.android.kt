package com.dengying.player.ui.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt

/**
 * 基于 `requestedOrientation` 与 `WindowInsetsController` 创建 Android 端 `[FullscreenState]`。
 *
 * 横屏状态以系统 `LocalConfiguration.orientation` 为准，使用 `USER_LANDSCAPE` / `USER_PORTRAIT` 切换方向以尊重系统自动旋转设置，并通过 `OnBackPressedCallback` 接管横屏返回键。
 */
@Composable
actual fun rememberFullscreenState(): FullscreenState {
    val context = LocalContext.current
    val activity = context.findActivity()
    val componentActivity = context.findComponentActivity()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    SideEffect {
        val act = activity ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
        if (isLandscape) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val callback = remember {
        object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
                clearKeepScreenOn(activity)
            }
        }
    }
    val dispatcher = componentActivity?.onBackPressedDispatcher
    DisposableEffect(dispatcher) {
        dispatcher?.addCallback(callback)
        onDispose { callback.remove() }
    }
    SideEffect { callback.isEnabled = isLandscape }

    return remember(activity) { FullscreenState(activity) }
}

/** 竖屏页面收敛方向。见 expect 声明的理由。 */
@Composable
actual fun ConsumePortraitOrientation() {
    val activity = LocalContext.current.findActivity()
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    SideEffect {
        if (owner.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
            clearKeepScreenOn(activity)
        }
    }
}

/** `[FullscreenState]` 的 Android 实现，封装窗口方向切换与系统栏显隐控制。 */
actual class FullscreenState internal constructor(
    private val activity: Activity?,
) {
    actual fun enter(landscape: Boolean) {
        val act = activity ?: return
        act.requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        }
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    actual fun exit() {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        clearKeepScreenOn(activity)
    }
}

/** 清掉常亮标志；拿不到 Activity 时静默降级。 */
private fun clearKeepScreenOn(activity: Activity?) {
    activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}

/** 从 Context 往上找 Activity（Compose 里拿到的常是 ContextWrapper） */
internal fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/** 沿 `ContextWrapper` 链查找宿主 `ComponentActivity`，未找到时返回 `null`。 */
internal fun Context.findComponentActivity(): androidx.activity.ComponentActivity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is androidx.activity.ComponentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * `[rememberIsLandscape]` 的 Android 实现，根据 `LocalConfiguration.orientation` 判断当前是否处于横屏。
 */
@Composable
actual fun rememberIsLandscape(): Boolean {
    val configuration = LocalConfiguration.current
    return configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
}

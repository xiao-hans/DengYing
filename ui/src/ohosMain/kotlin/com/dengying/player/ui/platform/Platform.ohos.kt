package com.dengying.player.ui.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.dengying.player.platform.OhosScreenLevels
import com.dengying.player.platform.OhosShellControl
import com.dengying.player.platform.OhosWindowControl
import com.dengying.player.player.OhosPlayerEngineHost
import com.dengying.player.player.OhosVideoSurfaceBridge
import com.dengying.player.player.PlayerEngine

/** HarmonyOS 平台的 UI 平台能力 `actual` 实现，针对系统权限或能力受限的接口提供语义一致的降级实现。 */

/**
 * 绑定并透出位于 Compose 层下方的 ArkTS 全屏 `XComponent` 视频表面（经 [OhosVideoSurfaceBridge] 传入 `OH_AVPlayer_SetVideoSurface`）。
 *
 * 在组合生命周期内维护 `OhosPlayerEngineHost` 的活跃表面计数（归零时暂停而不释放），并在表面未就绪时绘制黑底、就绪后透明以透出下层视频，同时通过 `onBind` 上报绑定状态。受限于全屏 `XComponent` 机制，当前视频铺满窗口而未与 Compose 播放器框或内嵌小窗做坐标对齐。
 */
@Composable
actual fun VideoSurface(
    engine: PlayerEngine?,
    modifier: Modifier,
    zoomMode: VideoZoomMode,
    onBind: (bound: Boolean) -> Unit,
) {
    var surfaceReady by remember { mutableStateOf(OhosVideoSurfaceBridge.isReady()) }

    DisposableEffect(engine) {
        if (engine != null) OhosPlayerEngineHost.surfaceActive()
        val listener: (Boolean) -> Unit = { surfaceReady = it }
        OhosVideoSurfaceBridge.addReadyListener(listener)
        onDispose {
            OhosVideoSurfaceBridge.removeReadyListener(listener)
            if (engine != null) OhosPlayerEngineHost.surfaceInactive()
        }
    }

    val bound = engine != null && surfaceReady
    LaunchedEffect(bound) { onBind(bound) }

    Box(
        modifier
            .fillMaxSize()
            .background(if (bound) Color.Transparent else Color.Black)
    )
}

/**
 * HarmonyOS 窗口方向与系统栏控制实现，通过 [OhosWindowControl] 将请求转发给 ArkTS `EntryAbility` 侧执行。
 *
 * 该操作仅发出控制请求而不保证生效，当 ArkTS 侧未注册接收端时静默降级且不抛出异常。
 */
actual class FullscreenState internal constructor() {
    actual fun enter(landscape: Boolean) {
        OhosShellControl.call(OhosShellControl.OP_KEEP_SCREEN_ON, "")
        OhosWindowControl.requestLandscape(landscape)
    }

    actual fun exit() {
        OhosShellControl.call(OhosShellControl.OP_RESTORE_SCREEN_ON, "")
        OhosWindowControl.requestLandscape(false)
    }
}

@Composable
actual fun rememberFullscreenState(): FullscreenState = FullscreenState()

@Composable
actual fun ConsumePortraitOrientation() {
    SideEffect { OhosWindowControl.requestLandscape(false) }
}

/**
 * 通过壳通道调用 ArkUI `window.setWindowBrightness` 调节当前窗口亮度，不修改系统全局亮度。
 *
 * 初始亮度优先取自 [OhosScreenLevels]（缺失时回退为 `0.5f`），调用 `restore` 时传入 `-1` 将亮度交还系统控制。
 */
actual class BrightnessController internal constructor() {
    private var last = Float.NaN

    actual fun current(): Float {
        if (!last.isNaN()) return last
        val known = OhosScreenLevels.brightness
        last = if (known.isNaN()) 0.5f else known
        return last
    }

    actual fun adjust(base: Float, fraction: Float): Float {
        val v = (base + fraction).coerceIn(0.01f, 1f)
        last = v
        OhosShellControl.call(OhosShellControl.OP_SET_BRIGHTNESS, v.toString())
        return v
    }

    actual fun restore() {
        if (last.isNaN()) return
        last = Float.NaN
        OhosShellControl.call(OhosShellControl.OP_RESTORE_BRIGHTNESS, "")
    }
}

@Composable
actual fun rememberBrightnessController(): BrightnessController? =
    remember { BrightnessController() }

/**
 * HarmonyOS 端音量控制占位类型，仅用于对齐 `expect` 声明；[rememberVolumeController] 返回 `null` 以禁用手势调节。
 *
 * 普通应用缺乏修改系统媒体音量的受限权限（`ohos.permission.ACCESS_NOTIFICATION_POLICY`），且 `PlayerEngine` 契约未提供播放器音量接口，因此不提供实际写操作。
 */
actual class VolumeController internal constructor() {
    actual fun currentFraction(): Float = 0.5f

    actual fun adjust(base: Float, fraction: Float): Float =
        (base + fraction).coerceIn(0f, 1f)
}

/** 拿不到可写音量通道 → 返回 null，全屏音量手势按「不可用」处理。 */
@Composable
actual fun rememberVolumeController(): VolumeController? = null

/** 系统返回：注册进 [OhosBackStack]，由 ArkTS 的 `onBackPressed` 触发。 */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val current = rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose {  }
        val handler: () -> Unit = { current.value() }
        OhosBackStack.register(handler)
        onDispose { OhosBackStack.unregister(handler) }
    }
}

/** 鸿蒙没有 `OnBackPressedDispatcher`，导航层必须自己注册路由级返回处理。 */
actual val systemBackNeedsHost: Boolean = true

/**
 * HarmonyOS 系统返回键的后进先出（LIFO）处理器栈，负责接收 `UIAbility.onBackPressed()` 经 [dengyUiBack] 分发的返回事件。
 *
 * 因返回键需即时决定是否拦截且 Compose 与 ArkUI 共享同一主线程，分发过程会在 UI 线程同步执行处理器并立即返回是否消费；返回 `false` 时由系统按默认行为退出应用。
 */
object OhosBackStack {
    private val handlers = mutableListOf<() -> Unit>()

    fun register(handler: () -> Unit) {
        handlers.add(handler)
    }

    fun unregister(handler: () -> Unit) {
        handlers.remove(handler)
    }

    /** @return true 表示已有处理器消费了这次返回。 */
    fun dispatch(): Boolean {
        val handler = handlers.lastOrNull() ?: return false
        handler()
        return true
    }
}

/** libentry.so 的 `dispatchBack()` 经 dlsym 调用本函数。 */
@kotlin.native.CName("dengy_ui_back")
fun dengyUiBack(): Int = if (OhosBackStack.dispatch()) 1 else 0

/** 方向：ArkTS 壳通过 NAPI 推送窗口方向，组合订阅后重组全屏分支。 */
@Composable
actual fun rememberIsLandscape(): Boolean {
    val bridge = remember { OhosVideoSurfaceBridge }
    var landscape by remember { mutableStateOf(bridge.isLandscape()) }
    DisposableEffect(bridge) {
        val listener: (Boolean) -> Unit = { landscape = it }
        bridge.addLandscapeListener(listener)
        onDispose { bridge.removeLandscapeListener(listener) }
    }
    return landscape
}

package com.dengying.player.ui.platform

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

/**
 * Android 端窗口亮度控制器，仅调节当前 `Activity` 窗口亮度并在退出时恢复初始设置。
 *
 * 系统窗口与音频 API 访问均收口于本文件，具体边界与默认值策略见 `expect` 声明。
 */
actual class BrightnessController(private val activity: Activity) {

    /** 本次播放会话内由本类写入的值；NaN 表示尚未写入（[restore] 无事可做） */
    private var lastSet = Float.NaN

    actual fun current(): Float {
        if (!lastSet.isNaN()) return lastSet
        val w = activity.window.attributes.screenBrightness
        if (w in 0f..1f) {
            lastSet = w
            return w
        }
        return try {
            Settings.System.getInt(
                activity.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
            ) / 255f
        } catch (e: Exception) {
            0.5f
        }
    }

    actual fun adjust(base: Float, fraction: Float): Float {
        val v = (base + fraction).coerceIn(0.01f, 1f)
        lastSet = v
        activity.window.attributes = activity.window.attributes.apply {
            screenBrightness = v
        }
        return v
    }

    actual fun restore() {
        if (lastSet.isNaN()) return
        lastSet = Float.NaN
        activity.window.attributes = activity.window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }
}

/** Android 端媒体音量控制器，使用 `AudioManager` 调节媒体流音量（可使用 `Application` 上下文构造）。 */
actual class VolumeController(context: Context) {

    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val maxVolume: Int = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    actual fun currentFraction(): Float =
        if (maxVolume <= 0) 0f
        else am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume

    actual fun adjust(base: Float, fraction: Float): Float {
        if (maxVolume <= 0) return 0f
        val target = ((base + fraction) * maxVolume).roundToInt().coerceIn(0, maxVolume)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return target.toFloat() / maxVolume
    }
}

@Composable
actual fun rememberBrightnessController(): BrightnessController? {
    val activity = LocalContext.current.findActivity()
    return remember(activity) { activity?.let { BrightnessController(it) } }
}

@Composable
actual fun rememberVolumeController(): VolumeController? {
    val ctx = LocalContext.current
    return remember(ctx) { VolumeController(ctx.applicationContext) }
}

package com.dengying.player.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlin.concurrent.Volatile
import platform.posix.RTLD_NOLOAD
import platform.posix.dlopen
import platform.posix.dlsym

/**
 * 保存由鸿蒙壳通过 NAPI 注入的应用版本信息（读取自 `bundleManager`）。
 *
 * 未注入时保持默认空值，使上层版本检查按无版本信息处理并跳过更新提示。
 */
object OhosAppInfo {

    @Volatile
    var versionName: String = ""
        private set

    @Volatile
    var versionCode: Long = 0L
        private set

    /** 当前 HAP 是否为调试构建（由鸿蒙壳从 `bundleManager` 注入）；未注入时默认按 `false` 处理。 */
    @Volatile
    var isDebug: Boolean = false
        private set

    fun setVersion(name: String, code: Long, debug: Boolean) {
        versionName = name
        versionCode = code
        isDebug = debug
    }
}

/**
 * 通过 `dlsym` 调用 `dengy_request_orientation` 向 ArkTS 反向请求调整窗口方向与系统栏状态。
 *
 * 未注册宿主实现时 [requestLandscape] 返回 `false` 并静默降级，不抛出异常。
 */
@OptIn(ExperimentalForeignApi::class)
object OhosWindowControl {

    private var resolved = false
    private var requestSymbol: CPointer<CFunction<(Int) -> Int>>? = null

    /**
     * 请求窗口进入或退出横屏全屏模式。
     *
     * @param landscape `true` 表示请求横屏并收起系统栏，`false` 表示请求竖屏并恢复系统栏
     * @return 请求是否已成功投递至 ArkTS（不保证窗口方向必然切换）
     */
    fun requestLandscape(landscape: Boolean): Boolean {
        val fn = resolve() ?: return false
        return runCatching { fn(if (landscape) 1 else 0) == 1 }.getOrDefault(false)
    }

    private fun resolve(): CPointer<CFunction<(Int) -> Int>>? {
        if (resolved) return requestSymbol
        val handle = dlopen("libentry.so", RTLD_NOLOAD)
        val symbol = handle?.let { dlsym(it, "dengy_request_orientation") }
        @Suppress("UNCHECKED_CAST")
        requestSymbol = symbol as? CPointer<CFunction<(Int) -> Int>>
        resolved = true
        return requestSymbol
    }
}

/**
 * 通过 `dlsym` 调用 `dengy_shell_call` 向 ArkTS 反向请求执行系统壳动作（打开外部链接、写入剪贴板）。
 *
 * 未注册宿主实现时返回 `false`，交由上层按平台不支持处理。
 */
@OptIn(ExperimentalForeignApi::class)
object OhosShellControl {

    /** 用系统浏览器打开链接。arg 必须是 https URL，校验在调用方。 */
    const val OP_OPEN_URL = 1

    /** 把文本写进系统剪贴板。 */
    const val OP_COPY_TEXT = 2

    /** 设置当前窗口亮度。arg 是 0.01..1 的浮点字符串（只影响本窗口，不改系统设置）。 */
    const val OP_SET_BRIGHTNESS = 3

    /** 撤掉窗口亮度覆写，交还系统亮度。arg 可为空。 */
    const val OP_RESTORE_BRIGHTNESS = 4

    /** 全屏期间保持屏幕常亮。arg 可为空。 */
    const val OP_KEEP_SCREEN_ON = 5

    /** 退出全屏，恢复系统息屏策略。arg 可为空。 */
    const val OP_RESTORE_SCREEN_ON = 6

    private var resolved = false
    private var callSymbol: CPointer<CFunction<(Int, CPointer<ByteVar>) -> Int>>? = null

    /**
     * 投递一条壳动作。
     *
     * @return 是否已投递给 ArkTS（true 只代表投递成功，不保证系统动作已完成）
     */
    fun call(op: Int, arg: String): Boolean {
        if (op <= 0) return false
        val fn = resolve() ?: return false
        return runCatching {
            memScoped {
                fn(op, arg.cstr.ptr) == 1
            }
        }.getOrDefault(false)
    }

    private fun resolve(): CPointer<CFunction<(Int, CPointer<ByteVar>) -> Int>>? {
        if (resolved) return callSymbol
        val handle = dlopen("libentry.so", RTLD_NOLOAD)
        val symbol = handle?.let { dlsym(it, "dengy_shell_call") }
        @Suppress("UNCHECKED_CAST")
        callSymbol = symbol as? CPointer<CFunction<(Int, CPointer<ByteVar>) -> Int>>
        resolved = true
        return callSymbol
    }
}

/**
 * C 侧通过 `dlsym` 调用的应用版本注入回调入口。
 *
 * 必须保持为顶层函数，避免 `@CName` 附带 receiver 参数导致 C 侧调用签名错位。
 */
@OptIn(ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)
@kotlin.native.CName("dengy_set_app_version")
fun setAppVersionFromShell(name: CPointer<ByteVar>?, code: Long, debug: Int) {
    OhosAppInfo.setVersion(name?.toKString() ?: "", code, debug != 0)
}

/**
 * 保存壳侧推送的屏幕亮度与媒体音量基准值（ArkTS 到 Kotlin）。
 *
 * 未获取时保持 `NaN`，调用方回退使用 `0.5`。
 */
object OhosScreenLevels {
    @Volatile
    var brightness: Float = Float.NaN
        private set

    /** ArkTS 推一次真值；负值表示「读不到」（跟随系统亮度），不覆盖已有值。 */
    fun setBrightness(brightness: Float) {
        if (brightness >= 0f) this.brightness = brightness.coerceIn(0f, 1f)
    }
}

/** 壳回调入口（C 侧 `dlsym(handle, "dengy_set_screen_info")` 取址调用）。 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
@kotlin.native.CName("dengy_set_screen_info")
fun setScreenInfoFromShell(brightness: Float) {
    OhosScreenLevels.setBrightness(brightness)
}

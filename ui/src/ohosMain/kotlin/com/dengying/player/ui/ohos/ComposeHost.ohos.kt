@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
package com.dengying.player.ui.ohos
import androidx.compose.ui.window.ComposeArkUIViewController
import com.dengying.player.playback.PlaybackSession
import com.dengying.player.ui.navigation.DengYingNavHost
import com.dengying.player.ui.theme.DengYingTheme
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.initMainHandler
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_value
import kotlin.experimental.ExperimentalNativeApi
/**
 * 供 ArkTS 宿主获取 Compose 根视图控制器的 NAPI 顶层入口（导出符号 `MainArkUIViewController`）。
 *
 * 创建控制器前先初始化主线程消息处理器并注入鸿蒙依赖，随后挂载共享主题与导航路由树。
 */

@CName("MainArkUIViewController")
fun mainArkUIViewController(env: napi_env): napi_value {
    initMainHandler(env)
    installOhosUiDeps()
    PlaybackSession.init(OhosUiDeps.engineHost)
    return ComposeArkUIViewController(env) {
        DengYingTheme { DengYingNavHost() }
    }
}

package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

/** iOS 端系统返回拦截的空实现，返回手势与按钮由导航容器层级处理。 */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
}

/** iOS：没有系统返回键（左缘右滑由页面内的手势处理），不需要注册。 */
actual val systemBackNeedsHost: Boolean = false

package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

/** JVM 桌面端系统返回拦截的空实现，因桌面窗口无系统返回键且需保证组合预览不中断。 */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
}

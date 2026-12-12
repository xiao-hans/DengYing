package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

/**
 * `[PlatformBackHandler]` 的 Android 实现，直接委派给 `androidx.activity.compose.BackHandler`。
 */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled = enabled, onBack = onBack)
}

/** Android：`NavHost` 已通过 `OnBackPressedDispatcher` 接管，不需要应用自己注册。 */
actual val systemBackNeedsHost: Boolean = false

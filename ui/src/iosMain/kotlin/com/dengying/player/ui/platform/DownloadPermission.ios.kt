package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

@Composable
actual fun rememberDownloadPermissionGate(): (() -> Unit) -> Unit = { action -> action() }

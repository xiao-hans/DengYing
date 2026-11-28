package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

/**
 * 下载入口的通知权限闸门。Android 13+ 首次请求 `POST_NOTIFICATIONS`，
 * 其他平台直接执行下载闭包。
 */
@Composable
expect fun rememberDownloadPermissionGate(): (() -> Unit) -> Unit

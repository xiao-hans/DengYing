package com.dengying.player.ui.platform

/** 标识 iOS 端视频画面位于 Compose 布局树内部（经 `UIKitView` 嵌入），根布局无需透明让位。 */
actual val videoSurfaceIsBelowCompose: Boolean = false

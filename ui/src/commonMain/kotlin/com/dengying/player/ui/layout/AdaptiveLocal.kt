package com.dengying.player.ui.layout

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 向整棵 UI 树下发当前窗口 [AdaptiveSpec] 的 `CompositionLocal`，默认值为紧凑手机规格。
 *
 * 窗口尺寸仅在导航根节点测量一次并通过本对象分发，子页面不应重复包裹 `BoxWithConstraints`。
 */
internal val LocalAdaptiveSpec = staticCompositionLocalOf { AdaptiveSpec.compact() }

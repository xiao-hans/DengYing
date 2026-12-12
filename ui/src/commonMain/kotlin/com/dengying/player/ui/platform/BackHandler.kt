package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable

/**
 * 跨平台系统返回事件拦截门面。
 *
 * 仅在 [enabled] 为 true 时拦截返回事件，否则继续向下传递；[enabled] 需为可观察状态以便在变更时刷新注册。各平台 `actual` 须随组合生命周期自动注销回调，无系统返回键的平台可为空实现且不得抛异常。
 */
@Composable
expect fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit)

/**
 * 标识当前平台是否需要由应用导航层自行注册系统返回处理器。
 *
 * 为 true 时（如鸿蒙）由 `NavGraph` 接管路由级返回退栈；为 false 时（如 Android）交由平台 `NavHost` 默认机制处理。
 */
expect val systemBackNeedsHost: Boolean

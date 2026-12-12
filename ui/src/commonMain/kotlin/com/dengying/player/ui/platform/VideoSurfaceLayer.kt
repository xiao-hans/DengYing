package com.dengying.player.ui.platform

/**
 * 标识当前平台的原生视频层是否位于 Compose 渲染树之下，决定播放页根背景是否允许透明透出视频。
 *
 * 鸿蒙侧视频渲染在底层 `XComponent` 上需为 true；Android 侧视图位于 Compose 树内（透明会露出 `windowBackground`）及无视频层平台均须为 false。
 */
expect val videoSurfaceIsBelowCompose: Boolean

/**
 * 判断播放页根背景是否应设为透明以透出下层原生视频画面；任一条件不满足时均保持不透明黑底。
 *
 * @param videoBelowCompose 平台视频层是否位于 Compose 之下，参见 [videoSurfaceIsBelowCompose]
 * @param surfaceBound 引擎是否已通过 `VideoSurface.onBind(true)` 绑定播放面
 * @param prepared 引擎是否已就绪（`onReady`）
 * @param buffering 是否处于缓冲中（缓冲态保持黑底防闪烁）
 * @param hasError 是否处于错误态（错误文案需黑底衬托）
 */
fun shouldRevealVideoSurface(
    videoBelowCompose: Boolean,
    surfaceBound: Boolean,
    prepared: Boolean,
    buffering: Boolean,
    hasError: Boolean,
): Boolean = videoBelowCompose && surfaceBound && prepared && !buffering && !hasError

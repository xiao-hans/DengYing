package com.dengying.player.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dengying.player.player.PlayerEngine

/**
 * 播放画面承载视图的跨平台门面。
 *
 * 各平台 `actual` 须在引擎实例变化时重建宿主视图（如使用 `key(engine)`），关闭视图内置控制器与缓冲指示，保持 `RESIZE_MODE_FIT` 缩放，并在 `PlayerEngine.viewHandle()` 转型失败时按 null 处理而不抛异常。
 *
 * @param engine 当前播放引擎实例；为 null 时渲染空画面
 * @param modifier 布局尺寸修饰符（通常为 `fillMaxSize()`）
 * @param onBind 绑定状态回调，参数表示本次是否成功绑定播放器
 */
/** 画面缩放模式：保留比例 / 裁剪铺满 / 拉伸铺满。 */
enum class VideoZoomMode { FIT, COVER, FILL }

@Composable
expect fun VideoSurface(
    engine: PlayerEngine?,
    modifier: Modifier = Modifier,
    zoomMode: VideoZoomMode = VideoZoomMode.FIT,
    onBind: (bound: Boolean) -> Unit = {},
)

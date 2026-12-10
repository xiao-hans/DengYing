package com.dengying.player.ui.components

import androidx.compose.runtime.compositionLocalOf
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop

/** 空采样源单例（用于无背景采样时的安全降级及身份比对）。 */
val NoopBackdrop: Backdrop = emptyBackdrop()

/**
 * 当前页面浮层可采样的 `com.kyant.backdrop.Backdrop` 句柄。
 *
 * - 在 [GlassPage] 的 `overlay` 子树中提供页面内容层的真实 `LayerBackdrop`（实时采样滚动海报与文字）；
 * - 在 [GlassAtmospherePage]（如详情页，含视频渲染面）中提供大气光影 `CanvasBackdrop`；
 * - 未包裹时安全退化为 [NoopBackdrop]，单测与预览绝不崩溃。
 */
val LocalBackdrop = compositionLocalOf<Backdrop> { NoopBackdrop }

/**
 * 标记当前组合是否位于被 [com.kyant.backdrop.backdrops.layerBackdrop] 录制的内容层内部。
 *
 * 硬约束：被录制内容层内部的组件禁止反向采样同一份 `LayerBackdrop`（否则自引用引发
 * RenderThread 栈溢出）。该标记让 [GlassSurface] 与交互件在被采样层内部自动走干净的内容面/独立局部采样。
 */
val LocalGlassInSampledContent = compositionLocalOf { false }

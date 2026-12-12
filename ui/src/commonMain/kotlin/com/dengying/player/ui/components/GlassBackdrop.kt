package com.dengying.player.ui.components

import androidx.compose.runtime.compositionLocalOf
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop

/** 空采样源单例（用于无背景采样时的安全降级及身份比对）。 */
val NoopBackdrop: Backdrop = emptyBackdrop()

/**
 * 提供当前页面浮层可采样的 `Backdrop` 实例。
 *
 * 在 [GlassPage] 浮层中提供页面内容层的 `LayerBackdrop`，在 [GlassAtmospherePage] 中提供大气光影 `CanvasBackdrop`，未包裹时安全退化为 [NoopBackdrop]。
 */
val LocalBackdrop = compositionLocalOf<Backdrop> { NoopBackdrop }

/**
 * 标记当前组合是否处于 `layerBackdrop` 录制的内容层内部。
 *
 * 用于阻止内部组件反向采样同一份 `LayerBackdrop` 引发自引用栈溢出，使 [GlassSurface] 与交互控件自动切换为内容面或独立局部采样。
 */
val LocalGlassInSampledContent = compositionLocalOf { false }

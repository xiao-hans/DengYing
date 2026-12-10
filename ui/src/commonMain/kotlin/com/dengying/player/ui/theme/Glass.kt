package com.dengying.player.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 液态玻璃光学 token —— 配合 `com.kyant.backdrop`（Kyant0/AndroidLiquidGlass 2.0.2）使用。
 *
 * 严格遵循 Apple HIG Liquid Glass 分层口径：
 * - [regularSurface]：常规悬浮功能层（顶栏、搜索栏、Dock 底座、按钮、分段器）
 * - [thickSurface]：大段文字浮层（弹窗、选集抽屉、投屏面板），高可读性
 * - [clearSurface]：媒体/视频上方悬浮控件（对齐 HIG 35% 暗霜层，深浅统一）
 * - [fill] / [border]：静态内容卡片与轻量胶囊（保留历史属性名平滑兼容，彻底移除旧版黑框与深色刺眼白底 Bug）
 */
@Immutable
data class GlassScheme(
    /** 常规液态玻璃表面叠色（Regular variant） */
    val regularSurface: Color,
    /** 厚重液态玻璃表面叠色（Thick variant：弹窗/抽屉/面板） */
    val thickSurface: Color,
    /** 透明媒体液态玻璃叠色（Clear variant：播放器与海报浮层，35% 暗霜） */
    val clearSurface: Color,
    /** Dock / 分段器静息态活跃透镜叠色 */
    val lensRestSurface: Color,
    /** 物理高光颜色（45° 菲涅耳定向高光） */
    val highlightColor: Color,
    /** 液态浮层柔和投影色 */
    val ambientShadow: Color,
    /** 弹窗背后的背景压暗遮罩 */
    val dialogDim: Color,
    /** 静态内容卡/兼容层底色（浅色纯白、深色黑曜抬升面） */
    val fill: Color,
    /** 强可读玻璃面板底色（修复旧版深色 0xC7FFFFFF 刺眼白底缺陷） */
    val fillStrong: Color,
    /** 视频上方暗玻璃底色（深浅同值） */
    val darkFill: Color,
    /** 液态采样叠色别名（等价 [regularSurface]） */
    val liquidTint: Color,
    /** 极细光学边线（告别旧版 43% 脏黑描边） */
    val border: Color,
    /** 主动作按钮强调底色（琥珀灯影） */
    val actionFill: Color,
    /** 主动作按钮前景文字色 */
    val actionText: Color,
    /** 投影色 */
    val shadow: Color,
    /** 未选中胶囊底色 */
    val chipFill: Color,
    /** 选中胶囊底色 */
    val chipSelectedFill: Color,
    /** Dock / 分段器高光面板底色 */
    val dockHighlight: Color,
    /** 静态卡片顶光高光峰值 alpha */
    val sheenAlpha: Float,
)

fun lightGlassFor(accent: ThemeAccent): GlassScheme = GlassScheme(
    regularSurface = Color(0x88FAF9F6),
    thickSurface = Color(0xCCFCFBF8),
    clearSurface = Color(0x590C0E14),
    lensRestSurface = Color(0x1A111110),
    highlightColor = Color(0xB8FFFFFF),
    ambientShadow = Color(0x1A12100C),
    dialogDim = Color(0x3D1C1B18),
    fill = Color(0xFFFFFFFF),
    fillStrong = Color(0xE8FCFBF8),
    darkFill = Color(0x660B0D13),
    liquidTint = Color(0x88FAF9F6),
    border = Color(0x16111110),
    actionFill = accent.lightBrand,
    actionText = accent.lightOnBrand,
    shadow = Color(0x1612100C),
    chipFill = Color(0xFFECEAE4),
    chipSelectedFill = Color(0xFFFFFFFF),
    dockHighlight = Color(0xE6FFFFFF),
    sheenAlpha = 0.22f,
)

fun darkGlassFor(accent: ThemeAccent): GlassScheme = GlassScheme(
    regularSurface = Color(0x8A1A1D26),
    thickSurface = Color(0xD1161922),
    clearSurface = Color(0x590C0E14),
    lensRestSurface = Color(0x24FFFFFF),
    highlightColor = Color(0x70FFFFFF),
    ambientShadow = Color(0x59000000),
    dialogDim = Color(0x8F050609),
    fill = Color(0xFF14161D),
    fillStrong = Color(0xE6161922),
    darkFill = Color(0x660B0D13),
    liquidTint = Color(0x8A1A1D26),
    border = Color(0x1EFFFFFF),
    actionFill = accent.darkBrand,
    actionText = accent.darkOnBrand,
    shadow = Color(0x59000000),
    chipFill = Color(0xFF1E212B),
    chipSelectedFill = Color(0xFF2B2F3D),
    dockHighlight = Color(0x2EFFFFFF),
    sheenAlpha = 0.08f,
)

val LightGlass = lightGlassFor(ThemeAccent.BLUE)

val DarkGlass = darkGlassFor(ThemeAccent.BLUE)

/** 当前主题的玻璃方案，由 [com.dengying.player.ui.theme.DengYingTheme] 提供。 */
val LocalGlassScheme = staticCompositionLocalOf { LightGlass }

/** 液态玻璃语义 token 访问入口。 */
object Glass {
    val RegularSurface: Color @Composable get() = LocalGlassScheme.current.regularSurface
    val ThickSurface: Color @Composable get() = LocalGlassScheme.current.thickSurface
    val ClearSurface: Color @Composable get() = LocalGlassScheme.current.clearSurface
    val LensRestSurface: Color @Composable get() = LocalGlassScheme.current.lensRestSurface
    val HighlightColor: Color @Composable get() = LocalGlassScheme.current.highlightColor
    val AmbientShadow: Color @Composable get() = LocalGlassScheme.current.ambientShadow
    val DialogDim: Color @Composable get() = LocalGlassScheme.current.dialogDim
    val Fill: Color @Composable get() = LocalGlassScheme.current.fill
    val FillStrong: Color @Composable get() = LocalGlassScheme.current.fillStrong
    val DarkFill: Color @Composable get() = LocalGlassScheme.current.darkFill
    val LiquidTint: Color @Composable get() = LocalGlassScheme.current.liquidTint
    val Border: Color @Composable get() = LocalGlassScheme.current.border
    val ActionFill: Color @Composable get() = LocalGlassScheme.current.actionFill
    val ActionText: Color @Composable get() = LocalGlassScheme.current.actionText
    val Shadow: Color @Composable get() = LocalGlassScheme.current.shadow
    val ChipFill: Color @Composable get() = LocalGlassScheme.current.chipFill
    val ChipSelectedFill: Color @Composable get() = LocalGlassScheme.current.chipSelectedFill
    val DockHighlight: Color @Composable get() = LocalGlassScheme.current.dockHighlight
    val SheenAlpha: Float @Composable get() = LocalGlassScheme.current.sheenAlpha
}

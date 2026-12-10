package com.dengying.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow

/** 液态玻璃光学档位（对应 Apple HIG Liquid Glass 材质分层）。 */
enum class GlassVariant {
    /** 常规悬浮功能层（顶栏、搜索框、Dock 底座、按钮、分段器） */
    Regular,

    /** 文本密集浮层（弹窗、选集抽屉、投屏面板），高可读性 */
    Thick,

    /** 视频/图片上方透明媒体玻璃（35% 暗霜层 + 清晰亮边） */
    Clear,
}

/**
 * 全站核心表面原语（基于 `Kyant0/AndroidLiquidGlass 2.0.2`）：
 *
 * - **`liquid = true`（且未处在被采样内容层内）**：走真实 `com.kyant.backdrop.drawBackdrop`
 *   光学管线（Vibrancy + 硬件模糊 + SDF 圆角透镜折射 + 45° 菲涅耳高光 + 环境投影）。
 * - **`liquid = false`（或在被采样内容层内）**：遵循 Apple HIG 内容层纪律，渲染为干净的
 *   分层实体卡片（浅色纯白柔影、深色黑曜抬升面 + 0.5dp 顶部微亮高光边），彻底告别旧版
 *   黑框塑料卡与深色发白问题。
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    fill: Color = Glass.Fill,
    elevation: Dp = 8.dp,
    liquid: Boolean = true,
    variant: GlassVariant = GlassVariant.Regular,
    chromaticAberration: Boolean = false,
    backdrop: Backdrop = LocalBackdrop.current,
    content: @Composable BoxScope.() -> Unit,
) {
    val inSampled = LocalGlassInSampledContent.current
    val isDark = Palette.IsDark
    val stdFill = Glass.Fill
    val darkFill = Glass.DarkFill
    val fillStrong = Glass.FillStrong

    val resolvedVariant = when {
        variant != GlassVariant.Regular -> variant
        fill == darkFill -> GlassVariant.Clear
        fill == fillStrong -> GlassVariant.Thick
        else -> GlassVariant.Regular
    }

    val useLiquid = liquid && !inSampled
    if (useLiquid) {
        val regularSurf = Glass.RegularSurface
        val thickSurf = Glass.ThickSurface
        val clearSurf = Glass.ClearSurface
        val highlightColor = Glass.HighlightColor
        val ambientShadow = Glass.AmbientShadow

        val surfaceTint = when {
            fill != stdFill && fill != darkFill && fill != fillStrong -> fill
            resolvedVariant == GlassVariant.Clear -> clearSurf
            resolvedVariant == GlassVariant.Thick -> thickSurf
            else -> regularSurf
        }

        val blurDp = when (resolvedVariant) {
            GlassVariant.Clear -> 4.dp
            GlassVariant.Regular -> if (isDark) 8.dp else 6.dp
            GlassVariant.Thick -> if (isDark) 14.dp else 18.dp
        }
        val refractHeightDp = when (resolvedVariant) {
            GlassVariant.Clear -> 10.dp
            GlassVariant.Regular -> 12.dp
            GlassVariant.Thick -> 18.dp
        }
        val refractAmountDp = when (resolvedVariant) {
            GlassVariant.Clear -> 20.dp
            GlassVariant.Regular -> 24.dp
            GlassVariant.Thick -> 34.dp
        }
        val highlightAlpha = when (resolvedVariant) {
            GlassVariant.Clear -> 0.80f
            GlassVariant.Regular -> if (isDark) 0.72f else 0.96f
            GlassVariant.Thick -> if (isDark) 0.58f else 0.85f
        }
        val hasRealBackdrop = backdrop !== NoopBackdrop

        Box(
            modifier = modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    if (hasRealBackdrop) {
                        if (resolvedVariant == GlassVariant.Thick) {
                            colorControls(
                                brightness = if (isDark) 0f else 0.14f,
                                saturation = 1.45f,
                            )
                        } else {
                            vibrancy()
                        }
                        blur(blurDp.toPx())
                        val minHalf = (size.minDimension * 0.45f).coerceAtLeast(1f)
                        val rHeight = refractHeightDp.toPx().coerceAtMost(minHalf)
                        val rAmount = refractAmountDp.toPx().coerceAtMost(size.minDimension * 0.65f)
                        lens(
                            refractionHeight = rHeight,
                            refractionAmount = rAmount,
                            depthEffect = true,
                            chromaticAberration = chromaticAberration,
                        )
                    }
                },
                highlight = {
                    Highlight(
                        width = 0.65.dp,
                        blurRadius = 0.35.dp,
                        alpha = highlightAlpha,
                        style = HighlightStyle.Default(
                            color = if (resolvedVariant == GlassVariant.Clear) {
                                Color.White.copy(alpha = 0.55f)
                            } else {
                                highlightColor
                            },
                            angle = 45f,
                            falloff = 1.15f,
                        ),
                    )
                },
                shadow = {
                    if (elevation > 0.dp) {
                        Shadow(
                            radius = (elevation * 1.5f).coerceAtMost(28.dp),
                            offset = DpOffset(0.dp, (elevation * 0.35f).coerceAtMost(8.dp)),
                            color = ambientShadow,
                        )
                    } else {
                        null
                    }
                },
                onDrawSurface = {
                    drawRect(surfaceTint)
                },
            ),
            content = content,
        )
    } else {
        // Content Layer：干净分层实体卡片（浅色纯白柔影 / 深色影院黑曜抬升面 + 顶部微亮高光边）
        val cardFill = if (fill == stdFill) Palette.CardBg else fill
        val borderColor = Palette.CardBorder
        val shadowColor = Palette.CardShadow
        val cardElevation = if (isDark) 0.dp else (elevation * 0.45f).coerceAtMost(5.dp)

        Box(
            modifier = modifier
                .then(
                    if (cardElevation > 0.dp) {
                        Modifier.shadow(
                            elevation = cardElevation,
                            shape = shape,
                            ambientColor = shadowColor,
                            spotColor = shadowColor,
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(shape)
                .drawWithCache {
                    val outline = shape.createOutline(size, layoutDirection, this)
                    val strokePx = 0.75.dp.toPx()
                    val topRim = Brush.verticalGradient(
                        colors = listOf(
                            if (isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.90f),
                            borderColor,
                        ),
                        startY = 0f,
                        endY = size.height,
                    )
                    onDrawWithContent {
                        drawOutline(outline, color = cardFill, style = Fill)
                        drawContent()
                        drawOutline(outline, brush = topRim, style = Stroke(strokePx))
                    }
                },
            content = content,
        )
    }
}

/**
 * 现代圆角胶囊：分类标签 / 播放源切换 / 设置档位共用。
 *
 * - 选中态使用琥珀灯影柔色底 + 琥珀边框与高对比文字（`accentSelected=true`）
 *   或抬升亮面卡片，彻底告别旧版粗糙黑边框。
 */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean = false,
    quiet: Boolean = false,
    compact: Boolean = false,
    accentSelected: Boolean = false,
    onClick: () -> Unit = {},
) {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    val accentSoft = Palette.AccentSoft
    val selFill = if (selected && accentSelected) accentSoft else Glass.ChipSelectedFill
    val idleFill = Glass.ChipFill
    val borderColor = when {
        selected && accentSelected -> accent.copy(alpha = if (isDark) 0.75f else 0.65f)
        selected -> if (isDark) Color.White.copy(alpha = 0.22f) else Palette.CardBorder
        else -> Palette.CardBorder
    }

    Box(
        modifier = Modifier
            .height(if (compact) 30.dp else 34.dp)
            .then(
                when {
                    selected && accentSelected -> Modifier
                        .clip(CapsuleShape)
                        .background(selFill, CapsuleShape)
                        .border(1.25.dp, borderColor, CapsuleShape)

                    selected -> Modifier
                        .then(
                            if (!isDark) {
                                Modifier.shadow(
                                    elevation = 3.dp,
                                    shape = CapsuleShape,
                                    ambientColor = Palette.CardShadow,
                                    spotColor = Palette.CardShadow,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .clip(CapsuleShape)
                        .background(selFill, CapsuleShape)
                        .border(0.75.dp, borderColor, CapsuleShape)

                    quiet -> Modifier
                        .clip(CapsuleShape)

                    else -> Modifier
                        .clip(CapsuleShape)
                        .background(idleFill, CapsuleShape)
                        .border(0.5.dp, borderColor, CapsuleShape)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 11.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected && accentSelected) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(accent, CircleShape),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    selected && accentSelected -> accent
                    selected -> Palette.TextPrimary
                    quiet -> Palette.TextSecondary
                    else -> Palette.TextPrimary
                },
            )
        }
    }
}

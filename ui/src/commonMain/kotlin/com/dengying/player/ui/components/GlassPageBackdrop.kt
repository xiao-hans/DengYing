package com.dengying.player.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

private data class AtmosphereBrushes(
    val base: Color,
    val topLeft: Brush,
    val topRight: Brush,
    val bottom: Brush,
)

private fun buildAtmosphereBrushes(
    w: Float,
    h: Float,
    isDark: Boolean,
    accent: Color,
): AtmosphereBrushes {
    val maxDim = maxOf(w, h, 1f)
    return if (isDark) {
        AtmosphereBrushes(
            base = Color(0xFF090A0E),
            topLeft = Brush.radialGradient(
                colors = listOf(Color(0xFF1A2236).copy(alpha = 0.44f), Color.Transparent),
                center = Offset(w * 0.12f, h * 0.04f),
                radius = maxDim * 0.85f,
            ),
            topRight = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.12f), Color.Transparent),
                center = Offset(w * 0.92f, h * 0.08f),
                radius = maxDim * 0.72f,
            ),
            bottom = Brush.radialGradient(
                colors = listOf(Color(0xFF151926).copy(alpha = 0.42f), Color.Transparent),
                center = Offset(w * 0.50f, h * 1.02f),
                radius = maxDim * 0.75f,
            ),
        )
    } else {
        AtmosphereBrushes(
            base = Color(0xFFF5F4F0),
            topLeft = Brush.radialGradient(
                colors = listOf(Color(0xFFFFFFFF).copy(alpha = 0.85f), Color.Transparent),
                center = Offset(w * 0.10f, h * 0.02f),
                radius = maxDim * 0.80f,
            ),
            topRight = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.08f), Color.Transparent),
                center = Offset(w * 0.94f, h * 0.06f),
                radius = maxDim * 0.78f,
            ),
            bottom = Brush.radialGradient(
                colors = listOf(Color(0xFFDDE3EE).copy(alpha = 0.26f), Color.Transparent),
                center = Offset(w * 0.50f, h * 1.00f),
                radius = maxDim * 0.75f,
            ),
        )
    }
}

internal fun DrawScope.drawPageAtmosphere(isDark: Boolean, accent: Color = Color(0xFF5EB0FF)) {
    val b = buildAtmosphereBrushes(size.width, size.height, isDark, accent)
    drawRect(b.base)
    drawRect(b.topLeft)
    drawRect(b.topRight)
    drawRect(b.bottom)
}

private fun Modifier.cachedPageAtmosphere(isDark: Boolean, accent: Color): Modifier =
    drawWithCache {
        val b = buildAtmosphereBrushes(size.width, size.height, isDark, accent)
        onDrawBehind {
            drawRect(b.base)
            drawRect(b.topLeft)
            drawRect(b.topRight)
            drawRect(b.bottom)
        }
    }

/**
 * 液态玻璃页面骨架容器，由 `layerBackdrop` 录制的内容层与兄弟浮层（`overlay`）组成。
 *
 * 缓存背景渐变并单次录制内容绘制以避免重复分配与过绘，同时在内容子树内将 `LocalGlassInSampledContent` 设为 `true` 防止自引用采样。
 */
@Composable
fun GlassPage(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    val pageBackdrop = rememberLayerBackdrop()

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(pageBackdrop)
                .cachedPageAtmosphere(isDark, accent),
        ) {
            CompositionLocalProvider(LocalGlassInSampledContent provides true) {
                content()
            }
        }
        CompositionLocalProvider(
            LocalBackdrop provides pageBackdrop,
            LocalGlassInSampledContent provides false,
        ) {
            overlay()
        }
    }
}

/**
 * 非内容采样页面的大气光影宿主（用于含视频渲染面的 `DetailScreen`）：
 * 不录制 `VideoSurface`（零额外视频帧拷贝开销），为悬浮顶栏提供真实 `CanvasBackdrop` 折射。
 */
@Composable
fun GlassAtmospherePage(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    val canvasBackdrop = rememberCanvasBackdrop {
        drawPageAtmosphere(isDark, accent)
    }
    CompositionLocalProvider(
        LocalBackdrop provides canvasBackdrop,
        LocalGlassInSampledContent provides false,
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .cachedPageAtmosphere(isDark, accent),
            content = content,
        )
    }
}

/** 仅绘制大气光影底色（兼容旧调用点）。 */
@Composable
fun Modifier.glassPageBackdrop(): Modifier {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    return this.cachedPageAtmosphere(isDark, accent)
}

/**
 * Apple HIG Scroll Edge Effect：在悬浮顶栏/底部 Dock 边缘放置柔和渐隐薄幕，
 * 经 `drawWithCache` 缓存渐变画刷，滚动期间零每帧对象分配。
 */
@Composable
fun BoxScope.ScrollEdgeScrim(
    top: Boolean,
    height: Dp = if (top) 88.dp else 96.dp,
    modifier: Modifier = Modifier,
) {
    val bg = Palette.AppBg
    Box(
        modifier = modifier
            .align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
            .fillMaxWidth()
            .height(height)
            .drawWithCache {
                val brush = Brush.verticalGradient(
                    if (top) {
                        listOf(bg.copy(alpha = 0.72f), bg.copy(alpha = 0.28f), Color.Transparent)
                    } else {
                        listOf(Color.Transparent, bg.copy(alpha = 0.30f), bg.copy(alpha = 0.78f))
                    },
                )
                onDrawBehind { drawRect(brush) }
            },
    )
}

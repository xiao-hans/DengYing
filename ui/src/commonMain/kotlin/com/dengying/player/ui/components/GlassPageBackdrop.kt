package com.dengying.player.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.theme.DyVisual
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
    primary: Color,
    secondary: Color,
    vividPoster: Boolean = false,
): AtmosphereBrushes {
    val maxDim = maxOf(w, h, 1f)
    return if (isDark) {
        AtmosphereBrushes(
            base = Color(0xFF090A0E),
            topLeft = Brush.radialGradient(
                colors = listOf(primary.copy(alpha = if (vividPoster) 0.39f else 0.26f), Color.Transparent),
                center = Offset(w * 0.14f, h * 0.04f),
                radius = maxDim * 0.85f,
            ),
            topRight = Brush.radialGradient(
                colors = listOf(secondary.copy(alpha = if (vividPoster) 0.31f else 0.22f), Color.Transparent),
                center = Offset(w * 0.90f, h * 0.10f),
                radius = maxDim * 0.78f,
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
                colors = listOf(primary.copy(alpha = if (vividPoster) 0.23f else 0.14f), Color.Transparent),
                center = Offset(w * 0.12f, h * 0.02f),
                radius = maxDim * 0.82f,
            ),
            topRight = Brush.radialGradient(
                colors = listOf(secondary.copy(alpha = if (vividPoster) 0.18f else 0.12f), Color.Transparent),
                center = Offset(w * 0.92f, h * 0.08f),
                radius = maxDim * 0.80f,
            ),
            bottom = Brush.radialGradient(
                colors = listOf(Color(0xFFDDE3EE).copy(alpha = 0.26f), Color.Transparent),
                center = Offset(w * 0.50f, h * 1.00f),
                radius = maxDim * 0.75f,
            ),
        )
    }
}

internal fun DrawScope.drawPageAtmosphere(
    isDark: Boolean,
    accent: Color = Color(0xFF5EB0FF),
    secondary: Color = accent,
) {
    val b = buildAtmosphereBrushes(
        w = size.width,
        h = size.height,
        isDark = isDark,
        primary = accent,
        secondary = secondary,
    )
    drawRect(b.base)
    drawRect(b.topLeft)
    drawRect(b.topRight)
    drawRect(b.bottom)
}

private class AtmosphereBrushCache(private val vividPoster: Boolean = false) {
    private var lastSize = Size.Unspecified
    private var lastIsDark = false
    private var lastPrimary = Color.Unspecified
    private var lastSecondary = Color.Unspecified
    private var cached: AtmosphereBrushes? = null

    fun draw(
        scope: DrawScope,
        isDark: Boolean,
        primary: Color,
        secondary: Color,
    ) {
        val currentSize = scope.size
        val existing = cached
        val brushes = if (
            existing != null &&
            lastSize == currentSize &&
            lastIsDark == isDark &&
            lastPrimary == primary &&
            lastSecondary == secondary
        ) {
            existing
        } else {
            buildAtmosphereBrushes(
                w = currentSize.width,
                h = currentSize.height,
                isDark = isDark,
                primary = primary,
                secondary = secondary,
                vividPoster = vividPoster,
            ).also {
                cached = it
                lastSize = currentSize
                lastIsDark = isDark
                lastPrimary = primary
                lastSecondary = secondary
            }
        }
        scope.drawRect(brushes.base)
        scope.drawRect(brushes.topLeft)
        scope.drawRect(brushes.topRight)
        scope.drawRect(brushes.bottom)
    }
}

/**
 * 独立的环境光叶子节点：仅订阅 [ambientState] 与色值过渡并在绘制阶段读取，
 * 避免海报切色动画引发宿主页面、`content()` 与 `overlay()` 重组。
 */
@Composable
private fun PageAtmosphereCanvas(
    isDark: Boolean,
    fallbackPrimary: Color,
    fallbackSecondary: Color,
    ambientState: State<AmbientPair?>?,
    staticPrimary: Color?,
    staticSecondary: Color?,
    useAmbient: Boolean,
    modifier: Modifier = Modifier,
) {
    val dynamicPair = ambientState?.value
    val targetPri = if (useAmbient) (dynamicPair?.primary ?: staticPrimary ?: fallbackPrimary) else fallbackPrimary
    val targetSec = if (useAmbient) (dynamicPair?.secondary ?: staticSecondary ?: fallbackSecondary) else fallbackSecondary
    val colorSpec = tween<Color>(durationMillis = 520, easing = DyMotion.FluidEase)
    val effPrimaryState = animateColorAsState(targetValue = targetPri, animationSpec = colorSpec, label = "ambPri")
    val effSecondaryState = animateColorAsState(targetValue = targetSec, animationSpec = colorSpec, label = "ambSec")
    val hasPoster = useAmbient && dynamicPair != null
    val brushCache = remember(hasPoster) { AtmosphereBrushCache(hasPoster) }

    Box(
        modifier = modifier.drawBehind {
            brushCache.draw(
                scope = this,
                isDark = isDark,
                primary = effPrimaryState.value,
                secondary = effSecondaryState.value,
            )
        },
    )
}

/**
 * 液态玻璃页面骨架容器，由 `layerBackdrop` 录制的内容层与兄弟浮层（`overlay`）组成。
 *
 * 环境光绘制隔离于 [PageAtmosphereCanvas] 叶子节点，切色期间 `GlassPage`、`content` 与 `overlay` 零重组。
 */
@Composable
fun GlassPage(
    modifier: Modifier = Modifier,
    ambientPrimary: Color? = null,
    ambientSecondary: Color? = null,
    ambientActive: Boolean = true,
    ambientState: State<AmbientPair?>? = null,
    content: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    val defaultSec = Palette.BrandSecondary
    val useAmbient = DyVisual.isVivid && ambientActive
    val pageBackdrop = rememberLayerBackdrop()

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(pageBackdrop),
        ) {
            PageAtmosphereCanvas(
                isDark = isDark,
                fallbackPrimary = accent,
                fallbackSecondary = defaultSec,
                ambientState = ambientState,
                staticPrimary = ambientPrimary,
                staticSecondary = ambientSecondary,
                useAmbient = useAmbient,
                modifier = Modifier.matchParentSize(),
            )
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
 * 不录制 `VideoSurface`（零额外视频帧拷贝开销），为悬浮顶栏提供真实 `CanvasBackdrop` 折射与海报 Ambilight 环境光。
 */
@Composable
fun GlassAtmospherePage(
    modifier: Modifier = Modifier,
    ambientPrimary: Color? = null,
    ambientSecondary: Color? = null,
    ambientActive: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    val defaultSec = Palette.BrandSecondary
    val useAmbient = DyVisual.isVivid && ambientActive
    val colorSpec = tween<Color>(durationMillis = 380, easing = DyMotion.FluidEase)
    val effPrimaryState = animateColorAsState(
        targetValue = if (useAmbient) (ambientPrimary ?: accent) else accent,
        animationSpec = colorSpec,
        label = "atmAmbPri",
    )
    val effSecondaryState = animateColorAsState(
        targetValue = if (useAmbient) (ambientSecondary ?: defaultSec) else defaultSec,
        animationSpec = colorSpec,
        label = "atmAmbSec",
    )

    val backdropBrushCache = remember { AtmosphereBrushCache() }
    val bgBrushCache = remember { AtmosphereBrushCache() }
    val canvasBackdrop = rememberCanvasBackdrop {
        backdropBrushCache.draw(
            scope = this,
            isDark = isDark,
            primary = effPrimaryState.value,
            secondary = effSecondaryState.value,
        )
    }
    CompositionLocalProvider(
        LocalBackdrop provides canvasBackdrop,
        LocalGlassInSampledContent provides false,
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        bgBrushCache.draw(
                            scope = this,
                            isDark = isDark,
                            primary = effPrimaryState.value,
                            secondary = effSecondaryState.value,
                        )
                    },
            )
            content()
        }
    }
}

/** 仅绘制大气光影底色（兼容旧调用点）。 */
@Composable
fun Modifier.glassPageBackdrop(): Modifier {
    val isDark = Palette.IsDark
    val accent = Palette.Brand
    val secondary = Palette.BrandSecondary
    return this.drawWithCache {
        val b = buildAtmosphereBrushes(
            w = size.width,
            h = size.height,
            isDark = isDark,
            primary = accent,
            secondary = secondary,
        )
        onDrawBehind {
            drawRect(b.base)
            drawRect(b.topLeft)
            drawRect(b.topRight)
            drawRect(b.bottom)
        }
    }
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

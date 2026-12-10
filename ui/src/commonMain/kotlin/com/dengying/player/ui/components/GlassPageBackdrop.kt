package com.dengying.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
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

/**
 * 「琥珀灯影」页面大气光影画布。
 *
 * - 浅色「暖玉瓷白」：暖白画布 `#F5F4F0` + 顶部极淡天光与微暖琥珀漫射，
 *   界面肉眼干净如玉，同时让悬浮液态玻璃在空白区也有真实明暗可折射。
 * - 深色「影院黑曜」：影院黑曜 `#090A0E` + 顶部极克制的影院冷蓝与灯影暖金微晕，
 *   保留剧场纵深感，不染脏黑底。
 */
internal fun DrawScope.drawPageAtmosphere(isDark: Boolean) {
    val w = size.width
    val h = size.height
    val maxDim = maxOf(w, h, 1f)

    if (isDark) {
        drawRect(Color(0xFF090A0E))
        // 左上：极微影院深蓝天光
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFF1A2236).copy(alpha = 0.44f), Color.Transparent),
                center = Offset(w * 0.12f, h * 0.04f),
                radius = maxDim * 0.85f,
            ),
        )
        // 右上：极克制灯影暖琥珀微光
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFF3A240E).copy(alpha = 0.34f), Color.Transparent),
                center = Offset(w * 0.92f, h * 0.08f),
                radius = maxDim * 0.72f,
            ),
        )
        // 底部：给底部 Dock 背后一点沉稳冷光层次
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFF151926).copy(alpha = 0.42f), Color.Transparent),
                center = Offset(w * 0.50f, h * 1.02f),
                radius = maxDim * 0.75f,
            ),
        )
    } else {
        drawRect(Color(0xFFF5F4F0))
        // 左上：清晨柔光
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFFFFFFFF).copy(alpha = 0.85f), Color.Transparent),
                center = Offset(w * 0.10f, h * 0.02f),
                radius = maxDim * 0.80f,
            ),
        )
        // 右上：极淡暖玉琥珀漫射
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFFEED9BC).copy(alpha = 0.24f), Color.Transparent),
                center = Offset(w * 0.94f, h * 0.06f),
                radius = maxDim * 0.78f,
            ),
        )
        // 底部：极淡冷珠光给 Dock 透镜折射层次
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFFDDE3EE).copy(alpha = 0.26f), Color.Transparent),
                center = Offset(w * 0.50f, h * 1.00f),
                radius = maxDim * 0.75f,
            ),
        )
    }
}

/**
 * 液态玻璃页面骨架：**被采样内容层（`layerBackdrop`）+ 兄弟浮层（`overlay`）**。
 *
 * - `content` 经 `com.kyant.backdrop.backdrops.layerBackdrop` 录制进独立图层，
 *   所有悬浮顶栏、搜索胶囊、`LiquidBottomDock`、弹窗放在兄弟 `overlay` 中实时折射背后海报与文字。
 * - `LocalGlassInSampledContent` 在 `content` 内为 `true`，确保结构上杜绝自引用递归。
 */
@Composable
fun GlassPage(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val isDark = Palette.IsDark
    val pageBackdrop = rememberLayerBackdrop {
        drawPageAtmosphere(isDark)
        drawContent()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(pageBackdrop)
                .drawBehind { drawPageAtmosphere(isDark) },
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
    val canvasBackdrop = rememberCanvasBackdrop {
        drawPageAtmosphere(isDark)
    }
    CompositionLocalProvider(
        LocalBackdrop provides canvasBackdrop,
        LocalGlassInSampledContent provides false,
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .drawBehind { drawPageAtmosphere(isDark) },
            content = content,
        )
    }
}

/** 仅绘制大气光影底色（兼容旧调用点）。 */
@Composable
fun Modifier.glassPageBackdrop(): Modifier {
    val isDark = Palette.IsDark
    return this.drawBehind { drawPageAtmosphere(isDark) }
}

/**
 * Apple HIG Scroll Edge Effect：在悬浮顶栏/底部 Dock 边缘放置柔和渐隐薄幕，
 * 让滚动内容优雅溶入悬浮液态玻璃下方，而非生硬截断，且不画不透明实底条。
 */
@Composable
fun BoxScope.ScrollEdgeScrim(
    top: Boolean,
    height: Dp = if (top) 88.dp else 96.dp,
    modifier: Modifier = Modifier,
) {
    val bg = Palette.AppBg
    val colors = if (top) {
        listOf(
            bg.copy(alpha = 0.72f),
            bg.copy(alpha = 0.28f),
            Color.Transparent,
        )
    } else {
        listOf(
            Color.Transparent,
            bg.copy(alpha = 0.30f),
            bg.copy(alpha = 0.78f),
        )
    }
    Box(
        modifier = modifier
            .align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
            .fillMaxWidth()
            .height(height)
            .background(Brush.verticalGradient(colors)),
    )
}

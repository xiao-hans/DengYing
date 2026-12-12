package com.dengying.player.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.theme.Palette

/**
 * 液态玻璃下拉刷新指示器：
 * - 拉动阶段按下拉进度实时绘出弧线并随手旋转，越过刷新阈值（100%）触发一次轻触感确认；
 * - 松手进入刷新态后平滑切换旋转环，刷新结束弹性缩回淡出，零 1 帧硬切。
 */
@Composable
fun GlassPullIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    val fraction = state.distanceFraction
    val active = isRefreshing || fraction > 0.02f
    val haptics = LocalHapticFeedback.current
    var thresholdCrossed by remember { mutableStateOf(false) }

    LaunchedEffect(fraction >= 1f, fraction < 0.2f, isRefreshing) {
        if (!isRefreshing && fraction >= 1f && !thresholdCrossed) {
            thresholdCrossed = true
            haptics.confirm()
        } else if (fraction < 0.2f && !isRefreshing) {
            thresholdCrossed = false
        }
    }

    val targetAlpha = when {
        isRefreshing -> 1f
        fraction > 0.02f -> (0.35f + fraction * 0.65f).coerceIn(0f, 1f)
        else -> 0f
    }
    val targetScale = when {
        isRefreshing -> 1f
        fraction > 0.02f -> (0.72f + fraction.coerceAtMost(1.15f) * 0.28f).coerceIn(0.72f, 1.06f)
        else -> 0.65f
    }
    val alpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (active) 90 else 180, easing = DyMotion.FluidEase),
        label = "pullAlpha",
    )
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = DyMotion.TactileSpring,
        label = "pullScale",
    )

    if (alpha < 0.01f && !active) return

    val brand = Palette.Brand
    GlassSurface(
        modifier = modifier
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
                translationY = if (isRefreshing) 0f else (fraction.coerceAtMost(1.25f) - 1f) * 14f
            }
            .size(40.dp),
        shape = CircleShape,
        elevation = 10.dp,
        liquid = true,
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (isRefreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = brand,
                    strokeWidth = 2.dp,
                )
            } else {
                val sweep = (fraction.coerceIn(0f, 1f) * 300f).coerceAtLeast(18f)
                val startAngle = -90f + fraction * 160f
                Canvas(modifier = Modifier.size(18.dp)) {
                    drawArc(
                        color = brand,
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}

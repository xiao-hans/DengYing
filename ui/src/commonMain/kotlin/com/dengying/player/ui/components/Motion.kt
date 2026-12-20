package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 全局流体动效与触感标准，统一提供五次缓出曲线与物理弹簧参数。
 *
 * 所有按压缩放均作用于 `graphicsLayer` 绘制层，避免触发布局重测以保障列表滚动帧率。
 */
object DyMotion {
    /** Apple 风格五次缓出：起手跟手、落地柔和 */
    val FluidEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** 退场缓入曲线：收得干脆利落 */
    val ExitEase = CubicBezierEasing(0.32f, 0f, 0.67f, 0f)

    /** 卡片/胶囊按压弹性回弹 */
    val TactileSpring = spring<Float>(
        dampingRatio = 0.72f,
        stiffness = 540f,
    )

    /** 导航页、抽屉、分页与分段器干脆到位（无拖沓晃动） */
    val SnappySpring = spring<Float>(
        dampingRatio = 0.86f,
        stiffness = 440f,
    )

    /** 弹窗与浮层绽放弹簧 */
    val BloomSpring = spring<Float>(
        dampingRatio = 0.78f,
        stiffness = 420f,
    )

    /** 主题与态色平滑过渡 */
    val ColorTween = tween<Color>(
        durationMillis = 220,
        easing = FastOutSlowInEasing,
    )

    /** 导航推页物理弹簧：顺滑初速 + 120Hz 长阻尼尾韵，零生硬截断，原生支持预测返回跟手。 */
    val NavSlideSpring = spring<IntOffset>(
        dampingRatio = 0.92f,
        stiffness = 340f,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

    /** 导航退页物理弹簧：略干脆利落，松手或点返回毫不拖泥带水。 */
    val NavPopSlideSpring = spring<IntOffset>(
        dampingRatio = 0.94f,
        stiffness = 380f,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

    /** 底层页面退入景深/回升前景的缩放弹簧。 */
    val NavDepthSpring = spring<Float>(
        dampingRatio = 0.92f,
        stiffness = 350f,
    )

    /** 页面推入时长（ms，供辅助淡入等场景使用） */
    const val NAV_ENTER_MS = 320

    /** 页面弹出时长（ms） */
    const val NAV_POP_MS = 270
}

/** 导航转场中页面的空间层级角色。 */
internal enum class NavSheetRole {
    /** 前景滑入/剥离的液态玻璃卡片页（带动态圆角、边缘镜面高光与景深投影）。 */
    ForegroundSheet,

    /** 底层退入景深/浮回前景的承托页（带丝绒暗幕，保持自身 100% 不透明绝不透底闪白）。 */
    BackgroundDepth,
}

/** 纯函数判定导航转场角色：push 时目标为前景、旧页为景深；pop 时退场页为前景、回显页为景深。 */
internal fun resolveNavSheetRole(
    isCurrentEntry: Boolean,
    isPop: Boolean,
): NavSheetRole = if (isCurrentEntry != isPop) {
    NavSheetRole.ForegroundSheet
} else {
    NavSheetRole.BackgroundDepth
}

/**
 * 空间导航转场包裹层，在纯 KMP 下提供前景滑页与景深底页联动动效。
 *
 * 静息态（`motion <= 0.002f`）零裁剪零额外绘制；运动期间前景页呈 26dp 圆角、0.75dp 前导高光与景深投影，底页覆盖半透明暗幕并保持自身 100% 不透明以配合预测返回。
 */
@Composable
internal fun AnimatedVisibilityScope.NavTransitionSheet(
    isDark: Boolean,
    isCurrentEntry: Boolean,
    isPop: Boolean,
    verticalModal: Boolean = false,
    content: @Composable () -> Unit,
) {
    val role = resolveNavSheetRole(isCurrentEntry = isCurrentEntry, isPop = isPop)
    val isForeground = role == NavSheetRole.ForegroundSheet
    val motionState = transition.animateFloat(
        transitionSpec = { DyMotion.NavDepthSpring },
        label = "navSheetMotion",
    ) { state ->
        when (state) {
            EnterExitState.Visible -> 0f
            EnterExitState.PreEnter, EnterExitState.PostExit -> 1f
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithContent {
                val clamped = motionState.value.coerceIn(0f, 1f)
                val active = clamped > 0.002f
                val edgeStrength = if (active && isForeground) (clamped * 3.2f).coerceIn(0f, 1f) else 0f
                if (active && isForeground) {
                    val shadowAlpha = (if (isDark) 0.56f else 0.22f) * edgeStrength
                    val shadowBandPx = 28.dp.toPx()
                    if (verticalModal) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = shadowAlpha)),
                                startY = -shadowBandPx,
                                endY = 0f,
                            ),
                            topLeft = Offset(0f, -shadowBandPx),
                            size = Size(size.width, shadowBandPx),
                        )
                    } else {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = shadowAlpha)),
                                startX = -shadowBandPx,
                                endX = 0f,
                            ),
                            topLeft = Offset(-shadowBandPx, 0f),
                            size = Size(shadowBandPx, size.height),
                        )
                    }
                }
                drawContent()
                if (active) {
                    if (isForeground) {
                        val rimAlpha = (if (isDark) 0.24f else 0.58f) * edgeStrength
                        val rimPx = 0.75.dp.toPx()
                        if (verticalModal) {
                            drawRect(
                                color = Color.White.copy(alpha = rimAlpha),
                                topLeft = Offset.Zero,
                                size = Size(size.width, rimPx),
                            )
                        } else {
                            drawRect(
                                color = Color.White.copy(alpha = rimAlpha),
                                topLeft = Offset.Zero,
                                size = Size(rimPx, size.height),
                            )
                        }
                    } else {
                        val maxDim = if (isDark) 0.44f else 0.16f
                        drawRect(Color.Black.copy(alpha = maxDim * clamped))
                    }
                }
            }
            .graphicsLayer {
                val clamped = motionState.value.coerceIn(0f, 1f)
                if (clamped > 0.002f && isForeground) {
                    val edgeStrength = (clamped * 3.2f).coerceIn(0f, 1f)
                    shape = RoundedCornerShape((26f * edgeStrength).dp)
                    clip = true
                } else {
                    clip = false
                }
            },
    ) {
        content()
    }
}

/** 轻触感反馈（跨平台安全封装，静默忽略不支持振动的环境）。 */
fun HapticFeedback.tick() {
    runCatching { performHapticFeedback(HapticFeedbackType.TextHandleMove) }
}

/** 强一点的阈值触感（下拉刷新达标 / 长按倍速激活 / 重要切换）。 */
fun HapticFeedback.confirm() {
    runCatching { performHapticFeedback(HapticFeedbackType.LongPress) }
}

/**
 * 弹性触控按压修饰符，为可点击组件提供物理微压回弹效果。
 *
 * 变换严格在 `graphicsLayer` 阶段执行，不触发重测且不干扰 `LazyColumn`、`LazyRow` 或 `HorizontalPager` 的滑动手势。
 */
fun Modifier.tactileClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    pressedAlpha: Float = 0.92f,
    haptic: Boolean = false,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val scaleAnim = remember { Animatable(1f) }
    val alphaAnim = remember { Animatable(1f) }
    LaunchedEffect(interactionSource, enabled, pressedScale, pressedAlpha) {
        if (!enabled) {
            scaleAnim.snapTo(1f)
            alphaAnim.snapTo(1f)
            return@LaunchedEffect
        }
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    launch { scaleAnim.animateTo(pressedScale, DyMotion.TactileSpring) }
                    launch { alphaAnim.animateTo(pressedAlpha, tween(durationMillis = 90)) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    launch { scaleAnim.animateTo(1f, DyMotion.TactileSpring) }
                    launch { alphaAnim.animateTo(1f, tween(durationMillis = 90)) }
                }
            }
        }
    }
    val haptics = LocalHapticFeedback.current
    this
        .graphicsLayer {
            val s = scaleAnim.value
            scaleX = s
            scaleY = s
            alpha = alphaAnim.value
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            role = role,
            onClick = {
                if (haptic) haptics.tick()
                onClick()
            },
        )
}

/**
 * 支持长按的弹性触控修饰符（用于详情页剧集格：点播 + 长按下载）。
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tactileCombinedClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.935f,
    hapticOnClick: Boolean = false,
    hapticOnLongClick: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val scaleAnim = remember { Animatable(1f) }
    LaunchedEffect(interactionSource, enabled, pressedScale) {
        if (!enabled) {
            scaleAnim.snapTo(1f)
            return@LaunchedEffect
        }
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    launch { scaleAnim.animateTo(pressedScale, DyMotion.TactileSpring) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    launch { scaleAnim.animateTo(1f, DyMotion.TactileSpring) }
                }
            }
        }
    }
    val haptics = LocalHapticFeedback.current
    this
        .graphicsLayer {
            val s = scaleAnim.value
            scaleX = s
            scaleY = s
        }
        .combinedClickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = {
                if (hapticOnClick) haptics.tick()
                onClick()
            },
            onLongClick = onLongClick?.let { longAction ->
                {
                    if (hapticOnLongClick) haptics.confirm()
                    longAction()
                }
            },
        )
}

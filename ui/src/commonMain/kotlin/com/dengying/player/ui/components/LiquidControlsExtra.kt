/*
 * LiquidToggle, LiquidProgressSlider, LiquidSegmentedControl, and LiquidDialogContainer
 * adapted from Kyant0/AndroidLiquidGlass 2.0.2 catalog components (Apache License 2.0).
 */

package com.dengying.player.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.theme.ThemeAccent
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

/**
 * 液态玻璃开关（源自 `Kyant0/AndroidLiquidGlass 2.0.2` `LiquidToggle`）：
 * 静息态呈现纯净胶囊滑块，点击或拖拽瞬间化作透明色散折射液滴，可流畅滑动切换。
 *
 * 在 `GlassPage` 的被采样内容层内部同样安全：自动只采样自身独立的 `trackBackdrop`，不触发自引用。
 */
@Composable
fun LiquidToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = Palette.IsDark
    val accentColor = Palette.Brand
    val trackColor = if (isDark) Color(0xFF787880).copy(alpha = 0.36f) else Color(0xFF787880).copy(alpha = 0.22f)
    val outerBackdrop = if (LocalGlassInSampledContent.current) NoopBackdrop else LocalBackdrop.current

    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val dragWidth = with(density) { 20f.dp.toPx() }
    val animationScope = rememberCoroutineScope()
    var didDrag by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(if (checked) 1f else 0f) }

    val dampedDragAnimation = remember(animationScope, isLtr, dragWidth) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = fraction,
            valueRange = 0f..1f,
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.42f,
            onDragStarted = {},
            onDragStopped = {
                if (didDrag) {
                    val next = targetValue >= 0.5f
                    fraction = if (next) 1f else 0f
                    onCheckedChange(next)
                    didDrag = false
                } else {
                    val next = fraction < 0.5f
                    fraction = if (next) 1f else 0f
                    onCheckedChange(next)
                }
            },
            onDrag = { _, dragAmount ->
                if (!didDrag && abs(dragAmount.x) > 1.5f) {
                    didDrag = true
                }
                val delta = dragAmount.x / dragWidth
                fraction =
                    if (isLtr) (fraction + delta).fastCoerceIn(0f, 1f)
                    else (fraction - delta).fastCoerceIn(0f, 1f)
            },
        )
    }

    LaunchedEffect(dampedDragAnimation) {
        snapshotFlow { fraction }.collectLatest { f ->
            dampedDragAnimation.updateValue(f)
        }
    }
    LaunchedEffect(checked) {
        val target = if (checked) 1f else 0f
        if (abs(target - fraction) > 0.01f) {
            fraction = target
            dampedDragAnimation.animateToValue(target)
        }
    }

    val trackBackdrop = rememberLayerBackdrop()

    Box(
        modifier = modifier.height(32.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .layerBackdrop(trackBackdrop)
                .clip(CapsuleShape)
                .drawBehind {
                    val f = dampedDragAnimation.value
                    drawRect(lerp(trackColor, accentColor, f))
                }
                .size(58.dp, 28.dp),
        )

        Box(
            Modifier
                .graphicsLayer {
                    val f = dampedDragAnimation.value
                    val pad = 2f.dp.toPx()
                    translationX =
                        if (isLtr) lerp(pad, pad + dragWidth, f)
                        else lerp(-pad, -(pad + dragWidth), f)
                }
                .semantics { role = Role.Switch }
                .then(dampedDragAnimation.modifier)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(
                        outerBackdrop,
                        rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            val p = dampedDragAnimation.pressProgress
                            val sx = lerp(2f / 3f, 0.78f, p)
                            val sy = lerp(0f, 0.78f, p)
                            scale(sx, sy) { drawBackdrop() }
                        },
                    ),
                    shape = { CapsuleShape },
                    effects = {
                        val p = dampedDragAnimation.pressProgress
                        blur(6f.dp.toPx() * (1f - p))
                        lens(
                            refractionHeight = 5f.dp.toPx() * p,
                            refractionAmount = 10f.dp.toPx() * p,
                            chromaticAberration = true,
                        )
                    },
                    highlight = {
                        val p = dampedDragAnimation.pressProgress
                        Highlight.Ambient.copy(
                            width = Highlight.Ambient.width / 1.4f,
                            blurRadius = Highlight.Ambient.blurRadius / 1.4f,
                            alpha = p,
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 5.dp,
                            offset = DpOffset(0.dp, 2.dp),
                            color = Color.Black.copy(alpha = 0.14f),
                        )
                    },
                    innerShadow = {
                        val p = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 4f.dp * p,
                            alpha = p,
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 50f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val p = dampedDragAnimation.pressProgress
                        drawRect(Color.White.copy(alpha = 1f - p * 0.92f))
                    },
                )
                .size(34.dp, 24.dp),
        )
    }
}

/**
 * 液态玻璃分段控制器（用于分类条、主题切换、长按加速档位）：
 * 支持点击与拖拽滑动，选中胶囊具真实液态折射透镜、弹簧回弹与速度形变。
 */
@Composable
fun LiquidSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 42.dp,
    floating: Boolean = false,
) {
    if (items.isEmpty()) return

    val isDark = Palette.IsDark
    val inSampled = LocalGlassInSampledContent.current
    val outerBackdrop = if (floating && !inSampled) LocalBackdrop.current else NoopBackdrop
    val hasOuterBackdrop = outerBackdrop !== NoopBackdrop

    val trackFill = if (floating && !inSampled) Glass.RegularSurface else Palette.SearchBg
    val pillFill = if (isDark) Color(0xFF2B2F3D) else Color.White
    val highlightColor = Glass.HighlightColor
    val shadowColor = Glass.AmbientShadow
    val count = items.size
    val clampedIdx = selectedIndex.coerceIn(0, count - 1)

    val trackBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    var currentIdx by remember { mutableIntStateOf(clampedIdx) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.CenterStart,
    ) {
        val innerPadPx = with(density) { 3.dp.toPx() }
        val cellWidthPx = ((constraints.maxWidth.toFloat() - innerPadPx * 2f) / count).coerceAtLeast(1f)

        val dragAnim = remember(animationScope, count, cellWidthPx, isLtr) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = clampedIdx.toFloat(),
                valueRange = 0f..(count - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 1.09f,
                onDragStarted = {},
                onDragStopped = {
                    val target = targetValue.fastRoundToInt().fastCoerceIn(0, count - 1)
                    currentIdx = target
                    animateToValue(target.toFloat())
                    onSelect(target)
                },
                onDrag = { _, dragAmount ->
                    val next = (targetValue + dragAmount.x / cellWidthPx * if (isLtr) 1f else -1f)
                        .fastCoerceIn(0f, (count - 1).toFloat())
                    updateValue(next)
                },
            )
        }

        LaunchedEffect(clampedIdx) {
            if (currentIdx != clampedIdx) {
                currentIdx = clampedIdx
                dragAnim.animateToValue(clampedIdx.toFloat())
            }
        }

        // 底层轨道容器
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(trackBackdrop)
                .then(
                    if (hasOuterBackdrop) {
                        Modifier.drawBackdrop(
                            backdrop = outerBackdrop,
                            shape = { CapsuleShape },
                            effects = {
                                vibrancy()
                                blur(6.dp.toPx())
                                lens(12.dp.toPx(), 20.dp.toPx(), depthEffect = true)
                            },
                            highlight = {
                                Highlight(
                                    width = 0.65.dp,
                                    blurRadius = 0.3.dp,
                                    alpha = if (isDark) 0.72f else 0.92f,
                                    style = HighlightStyle.Default(color = highlightColor),
                                )
                            },
                            shadow = {
                                Shadow(
                                    radius = 16.dp,
                                    offset = DpOffset(0.dp, 5.dp),
                                    color = shadowColor,
                                )
                            },
                            onDrawSurface = { drawRect(trackFill) },
                        )
                    } else {
                        Modifier
                            .clip(CapsuleShape)
                            .background(trackFill, CapsuleShape)
                    },
                ),
        )

        // 滑动液态胶囊指示器（拖拽时化作透明色散折射透镜）
        Box(
            modifier = Modifier
                .padding(horizontal = 3.dp)
                .graphicsLayer {
                    translationX =
                        if (isLtr) dragAnim.value * cellWidthPx
                        else size.width - (dragAnim.value + 1f) * cellWidthPx
                }
                .then(dragAnim.modifier)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(outerBackdrop, trackBackdrop),
                    shape = { CapsuleShape },
                    effects = {
                        val p = dragAnim.pressProgress
                        lens(
                            refractionHeight = 7.dp.toPx() * p,
                            refractionAmount = 12.dp.toPx() * p,
                            chromaticAberration = true,
                        )
                    },
                    highlight = {
                        val p = dragAnim.pressProgress
                        Highlight(
                            width = 0.6.dp,
                            blurRadius = 0.3.dp,
                            alpha = lerp(if (isDark) 0.5f else 0.85f, 1f, p),
                            style = HighlightStyle.Default(color = highlightColor),
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 8.dp,
                            offset = DpOffset(0.dp, 2.dp),
                            color = shadowColor,
                            alpha = if (isDark) 0.55f else 0.65f,
                        )
                    },
                    innerShadow = {
                        val p = dragAnim.pressProgress
                        InnerShadow(radius = 5.dp * p, alpha = p * 0.7f)
                    },
                    layerBlock = {
                        scaleX = dragAnim.scaleX
                        scaleY = dragAnim.scaleY
                        val v = dragAnim.velocity / 12f
                        scaleX /= 1f - (v * 0.6f).fastCoerceIn(-0.16f, 0.16f)
                        scaleY *= 1f - (v * 0.2f).fastCoerceIn(-0.16f, 0.16f)
                    },
                    onDrawSurface = {
                        val p = dragAnim.pressProgress
                        drawRect(pillFill.copy(alpha = lerp(0.94f, 0.28f, p)))
                    },
                )
                .height(height - 6.dp)
                .fillMaxWidth(1f / count),
        )

        // 前景可点文字行
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { idx, label ->
                val active = idx == clampedIdx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            currentIdx = idx
                            dragAnim.animateToValue(idx.toFloat())
                            onSelect(idx)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Palette.Brand else Palette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 播放器液态玻璃进度条（源自 `Kyant0/AndroidLiquidGlass 2.0.2` `LiquidSlider`）：
 * - 静息态呈现极简影院暖金进度线 + 精致圆白胶囊；
 * - 拖动寻址瞬间，滑块膨胀为色散透明折射液滴并透视下方轨道。
 */
@Composable
fun LiquidProgressSlider(
    fraction: Float,
    enabled: Boolean,
    onSeekCommit: (Float) -> Unit,
    onScrubbing: (dragging: Boolean, fraction: Float) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 28.dp,
    accentColor: Color = Palette.CinemaAccent,
) {
    val trackBackdrop = rememberLayerBackdrop()
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    var scrubbing by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackWidth = constraints.maxWidth.coerceAtLeast(1)

        val dragAnim = remember(animationScope, trackWidth, isLtr, enabled) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = fraction.fastCoerceIn(0f, 1f),
                valueRange = 0f..1f,
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 1.65f,
                onDragStarted = {
                    if (enabled) {
                        scrubbing = true
                        onScrubbing(true, value)
                    }
                },
                onDragStopped = {
                    if (enabled && scrubbing) {
                        scrubbing = false
                        onScrubbing(false, targetValue)
                        onSeekCommit(targetValue)
                    }
                },
                onDrag = { _, dragAmount ->
                    if (!enabled) return@DampedDragAnimation
                    val delta = dragAmount.x / trackWidth * if (isLtr) 1f else -1f
                    val next = (targetValue + delta).fastCoerceIn(0f, 1f)
                    updateValue(next)
                    onScrubbing(true, next)
                },
            )
        }

        LaunchedEffect(fraction, scrubbing) {
            if (!scrubbing) {
                dragAnim.snapValue(fraction.fastCoerceIn(0f, 1f))
            }
        }

        // 轨道层（供液态滑块实时折射）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .layerBackdrop(trackBackdrop),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .clip(CapsuleShape)
                    .background(Color.White.copy(alpha = 0.28f))
                    .then(
                        if (!enabled) {
                            Modifier
                        } else {
                            Modifier.pointerInput(trackWidth, isLtr) {
                                detectTapGestures { pos ->
                                    val ratio = (pos.x / trackWidth).fastCoerceIn(0f, 1f)
                                    val target = if (isLtr) ratio else 1f - ratio
                                    dragAnim.animateToValue(target)
                                    onSeekCommit(target)
                                }
                            }
                        },
                    )
                    .height(4.dp)
                    .fillMaxWidth(),
            )

            Box(
                Modifier
                    .clip(CapsuleShape)
                    .background(accentColor)
                    .height(4.dp)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val w = (constraints.maxWidth * dragAnim.progress).fastRoundToInt()
                            .coerceIn(0, constraints.maxWidth)
                        layout(w, placeable.height) { placeable.place(0, 0) }
                    },
            )
        }

        // 液态玻璃滑块：静息纤巧圆胶囊，拖动时膨胀为透明色散折射液滴
        if (enabled) {
            Box(
                Modifier
                    .graphicsLayer {
                        val rawX = -size.width / 2f + trackWidth * dragAnim.progress
                        translationX = rawX.fastCoerceIn(
                            -size.width / 4f,
                            trackWidth - size.width * 3f / 4f,
                        ) * if (isLtr) 1f else -1f
                    }
                    .then(dragAnim.modifier)
                    .drawBackdrop(
                        backdrop = rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            val p = dragAnim.pressProgress
                            scale(lerp(0.75f, 1.15f, p), lerp(0f, 1.15f, p)) { drawBackdrop() }
                        },
                        shape = { CapsuleShape },
                        effects = {
                            val p = dragAnim.pressProgress
                            blur(4f.dp.toPx() * (1f - p))
                            lens(
                                refractionHeight = 6f.dp.toPx() * p,
                                refractionAmount = 10f.dp.toPx() * p,
                                chromaticAberration = true,
                            )
                        },
                        highlight = {
                            val p = dragAnim.pressProgress
                            Highlight.Ambient.copy(
                                width = 0.6.dp,
                                blurRadius = 0.3.dp,
                                alpha = p,
                            )
                        },
                        shadow = {
                            Shadow(
                                radius = 6.dp,
                                offset = DpOffset(0.dp, 2.dp),
                                color = Color.Black.copy(alpha = 0.35f),
                            )
                        },
                        innerShadow = {
                            val p = dragAnim.pressProgress
                            InnerShadow(radius = 3.dp * p, alpha = p)
                        },
                        layerBlock = {
                            scaleX = dragAnim.scaleX
                            scaleY = dragAnim.scaleY
                            val v = dragAnim.velocity / 12f
                            scaleX /= 1f - (v * 0.65f).fastCoerceIn(-0.2f, 0.2f)
                            scaleY *= 1f - (v * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                        },
                        onDrawSurface = {
                            val p = dragAnim.pressProgress
                            drawRect(Color.White.copy(alpha = 1f - p * 0.88f))
                        },
                    )
                    .size(22.dp, 14.dp),
            )
        }
    }
}

/**
 * 统一液态玻璃弹窗容器（源自 `Kyant0/AndroidLiquidGlass 2.0.2` `DialogContent`）：
 * 柔和深浅自适应遮罩 + `Thick` 液态玻璃圆角主体（`RoundedCornerShape(30.dp)` + 深度折射 + 菲涅耳高光），
 * 替代原生生硬的 Material3 `AlertDialog`。
 */
@Composable
fun LiquidDialogContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop = LocalBackdrop.current,
    content: @Composable ColumnScope.() -> Unit,
) {
    PlatformBackHandler { onDismiss() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Glass.DialogDim)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            )
            .padding(horizontal = 24.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val isDark = Palette.IsDark
        val hasBackdrop = backdrop !== NoopBackdrop
        val surfaceTint = Glass.ThickSurface
        val highlightColor = Glass.HighlightColor
        val shadowColor = Glass.AmbientShadow

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .pointerInput(Unit) { detectTapGestures { } }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { RoundedCornerShape(30.dp) },
                    effects = {
                        if (hasBackdrop) {
                            colorControls(
                                brightness = if (isDark) 0f else 0.16f,
                                saturation = 1.5f,
                            )
                            blur(if (isDark) 14f.dp.toPx() else 18f.dp.toPx())
                            lens(22f.dp.toPx(), 42f.dp.toPx(), depthEffect = true)
                        }
                    },
                    highlight = {
                        Highlight(
                            width = 0.75.dp,
                            blurRadius = 0.4.dp,
                            alpha = if (isDark) 0.68f else 0.92f,
                            style = HighlightStyle.Default(
                                color = highlightColor,
                                angle = 45f,
                                falloff = 1.15f,
                            ),
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 32.dp,
                            offset = DpOffset(0.dp, 12.dp),
                            color = shadowColor,
                        )
                    },
                    onDrawSurface = { drawRect(surfaceTint) },
                )
                .padding(24.dp),
            content = content,
        )
    }
}

/**
 * 光学玻璃主题色球（设置页主题色网格与顶栏灯影菜单共用）。
 *
 * 自带左上角菲涅耳光泽渐变、弹性选中外环与居中矢量勾选，深浅主题自动切色。
 */
@Composable
fun ThemeAccentOrb(
    accent: ThemeAccent,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
) {
    val isDark = Palette.IsDark
    val orbColor = if (isDark) accent.swatchDark else accent.swatchLight
    val checkTint = if (isDark) accent.darkOnBrand else accent.lightOnBrand
    val ringColor by animateColorAsState(
        targetValue = if (selected) orbColor else Color.Transparent,
        animationSpec = tween(180),
        label = "accentOrbRing",
    )
    val orbScale by animateFloatAsState(
        targetValue = if (selected) 1.0f else 0.92f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "accentOrbScale",
    )
    val sheen = remember(orbColor) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.40f),
                Color.White.copy(alpha = 0.06f),
                Color.Transparent,
            ),
        )
    }

    Box(
        modifier = modifier
            .size(size + 8.dp)
            .clip(CircleShape)
            .border(width = 2.dp, color = ringColor, shape = CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = accent.label
                this.selected = selected
                role = Role.RadioButton
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = orbScale
                    scaleY = orbScale
                }
                .clip(CircleShape)
                .background(orbColor, CircleShape)
                .background(sheen, CircleShape)
                .border(
                    width = 0.6.dp,
                    color = Color.White.copy(alpha = if (isDark) 0.30f else 0.48f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Canvas(modifier = Modifier.size(size * 0.48f)) {
                    val path = Path().apply {
                        moveTo(this@Canvas.size.width * 0.16f, this@Canvas.size.height * 0.52f)
                        lineTo(this@Canvas.size.width * 0.42f, this@Canvas.size.height * 0.78f)
                        lineTo(this@Canvas.size.width * 0.86f, this@Canvas.size.height * 0.24f)
                    }
                    drawPath(
                        path = path,
                        color = checkTint,
                        style = Stroke(
                            width = 2.2.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }
            }
        }
    }
}

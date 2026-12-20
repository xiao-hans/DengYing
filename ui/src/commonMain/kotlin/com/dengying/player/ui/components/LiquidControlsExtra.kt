/*
 * LiquidToggle, LiquidProgressSlider, LiquidSegmentedControl, and LiquidDialogContainer
 * adapted from Kyant0/AndroidLiquidGlass 2.0.2 catalog components (Apache License 2.0).
 */

package com.dengying.player.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * 液态玻璃开关组件。
 *
 * 静息态呈胶囊滑块，点击或拖拽时切换为透明折射液滴形变；内部仅采样自身独立的 `trackBackdrop`，在 `GlassPage` 内容层内使用也不会触发自引用。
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
    val haptics = LocalHapticFeedback.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val dragWidth = with(density) { 20f.dp.toPx() }
    val animationScope = rememberCoroutineScope()
    val latestChecked by rememberUpdatedState(checked)
    val latestOnCheckedChange by rememberUpdatedState(onCheckedChange)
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
                    if (next != latestChecked) haptics.tick()
                    fraction = if (next) 1f else 0f
                    latestOnCheckedChange(next)
                    didDrag = false
                } else {
                    val next = fraction < 0.5f
                    haptics.tick()
                    fraction = if (next) 1f else 0f
                    latestOnCheckedChange(next)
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
    val latestOnSelect by rememberUpdatedState(onSelect)
    var currentIdx by remember { mutableIntStateOf(clampedIdx) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.CenterStart,
    ) {
        val innerPadPx = with(density) { 3.dp.toPx() }
        val cellWidthPx = ((constraints.maxWidth.toFloat() - innerPadPx * 2f) / count).coerceAtLeast(1f)

        val haptics = LocalHapticFeedback.current
        var lastHovered by remember { mutableIntStateOf(clampedIdx) }
        val dragAnim = remember(animationScope, count, cellWidthPx, isLtr) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = clampedIdx.toFloat(),
                valueRange = 0f..(count - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 1.09f,
                onDragStarted = {
                    lastHovered = targetValue.fastRoundToInt().fastCoerceIn(0, count - 1)
                },
                onDragStopped = {
                    val target = targetValue.fastRoundToInt().fastCoerceIn(0, count - 1)
                    if (target != currentIdx) haptics.tick()
                    currentIdx = target
                    animateToValue(target.toFloat())
                    latestOnSelect(target)
                },
                onDrag = { _, dragAmount ->
                    val next = (targetValue + dragAmount.x / cellWidthPx * if (isLtr) 1f else -1f)
                        .fastCoerceIn(0f, (count - 1).toFloat())
                    val hovered = next.fastRoundToInt().fastCoerceIn(0, count - 1)
                    if (hovered != lastHovered) {
                        lastHovered = hovered
                        haptics.tick()
                    }
                    updateValue(next)
                },
            )
        }

        LaunchedEffect(clampedIdx, dragAnim) {
            if (currentIdx != clampedIdx || abs(dragAnim.targetValue - clampedIdx.toFloat()) > 0.01f) {
                currentIdx = clampedIdx
                dragAnim.animateToValue(clampedIdx.toFloat())
            }
        }

        val lensActive by remember(dragAnim) {
            derivedStateOf { dragAnim.pressProgress > 0.001f }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (lensActive) Modifier.layerBackdrop(trackBackdrop) else Modifier)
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

        Box(
            modifier = Modifier
                .padding(horizontal = 3.dp)
                .graphicsLayer {
                    translationX =
                        if (isLtr) dragAnim.value * cellWidthPx
                        else size.width - (dragAnim.value + 1f) * cellWidthPx
                }
                .then(dragAnim.modifier)
                .height(height - 6.dp)
                .fillMaxWidth(1f / count),
        ) {
            if (lensActive) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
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
                                val stretch = (abs(dragAnim.velocity) / 12f).fastCoerceIn(0f, 0.18f)
                                scaleX /= 1f - stretch
                                scaleY *= 1f - stretch * 0.34f
                            },
                            onDrawSurface = {
                                val p = dragAnim.pressProgress
                                drawRect(pillFill.copy(alpha = lerp(0.94f, 0.28f, p)))
                            },
                        ),
                )
            } else {
                val restFill = pillFill.copy(alpha = 0.94f)
                val restRim = highlightColor.copy(alpha = if (isDark) 0.28f else 0.62f)
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            scaleX = dragAnim.scaleX
                            scaleY = dragAnim.scaleY
                            val stretch = (abs(dragAnim.velocity) / 12f).fastCoerceIn(0f, 0.18f)
                            scaleX /= 1f - stretch
                            scaleY *= 1f - stretch * 0.34f
                        }
                        .drawWithCache {
                            val outline = CapsuleShape.createOutline(size, layoutDirection, this)
                            val stroke = Stroke(width = 0.6.dp.toPx())
                            onDrawBehind {
                                drawOutline(outline, color = restFill, style = Fill)
                                drawOutline(outline, color = restRim, style = stroke)
                            }
                        },
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { idx, label ->
                val active = idx == clampedIdx
                val labelColor by animateColorAsState(
                    targetValue = if (active) Palette.Brand else Palette.TextSecondary,
                    animationSpec = DyMotion.ColorTween,
                    label = "segLabelColor",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (currentIdx != idx) haptics.tick()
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
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 播放器液态玻璃进度条。
 *
 * 播放态已播轨道呈正弦波纹，暂停、缓冲或拖动时平滑收直；拖动期间轨道加粗、滑块膨胀为折射液滴并按手势速度输出阻尼摆角供预览浮卡联动，纯 Compose Canvas 实现三端一致。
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
    isPlaying: Boolean = false,
    onScrubTilt: ((Float) -> Unit)? = null,
) {
    val trackBackdrop = rememberLayerBackdrop()
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val haptics = LocalHapticFeedback.current
    val animationScope = rememberCoroutineScope()
    val latestOnSeekCommit by rememberUpdatedState(onSeekCommit)
    val latestOnScrubbing by rememberUpdatedState(onScrubbing)
    val latestOnScrubTilt by rememberUpdatedState(onScrubTilt)
    var scrubbing by remember { mutableStateOf(false) }

    val tiltAnim = remember { Animatable(0f) }
    var lastDragPulse by remember { mutableIntStateOf(0) }
    LaunchedEffect(lastDragPulse, scrubbing) {
        if (scrubbing) {
            kotlinx.coroutines.delay(55)
        }
        tiltAnim.animateTo(
            targetValue = 0f,
            animationSpec = spring(dampingRatio = 0.52f, stiffness = 260f),
        )
    }
    LaunchedEffect(tiltAnim.value) {
        latestOnScrubTilt?.invoke(tiltAnim.value)
    }

    val waveAmp by animateFloatAsState(
        targetValue = if (enabled && isPlaying && !scrubbing) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 240f),
        label = "sliderWaveAmp",
    )
    var wavePhase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(waveAmp > 0.005f) {
        if (waveAmp <= 0.005f) return@LaunchedEffect
        var lastNanos = 0L
        val twoPi = (2.0 * PI).toFloat()
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNanos = frameNanos
                wavePhase = (wavePhase + dt * 5.2f) % twoPi
            }
        }
    }

    val trackStrokeDp by animateFloatAsState(
        targetValue = if (scrubbing) 5.5f else 3.4f,
        animationSpec = DyMotion.TactileSpring,
        label = "sliderTrackStroke",
    )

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
                        haptics.tick()
                        latestOnScrubbing(true, value)
                    }
                },
                onDragStopped = {
                    if (enabled && scrubbing) {
                        scrubbing = false
                        latestOnScrubbing(false, targetValue)
                        latestOnSeekCommit(targetValue)
                    }
                },
                onDrag = { _, dragAmount ->
                    if (!enabled) return@DampedDragAnimation
                    val dir = if (isLtr) 1f else -1f
                    val delta = dragAmount.x / trackWidth * dir
                    val next = (targetValue + delta).fastCoerceIn(0f, 1f)
                    updateValue(next)
                    val impulseTilt = (dragAmount.x * dir * 0.95f).fastCoerceIn(-16f, 16f)
                    if (abs(impulseTilt) > 0.35f) {
                        lastDragPulse++
                        animationScope.launch {
                            tiltAnim.animateTo(
                                targetValue = impulseTilt,
                                animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
                            )
                        }
                    }
                    latestOnScrubbing(true, next)
                },
            )
        }

        LaunchedEffect(fraction, scrubbing) {
            if (!scrubbing) {
                dragAnim.snapValue(fraction.fastCoerceIn(0f, 1f))
            }
        }

        val wavePath = remember { Path() }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .layerBackdrop(trackBackdrop)
                .then(
                    if (!enabled) {
                        Modifier
                    } else {
                        Modifier.pointerInput(trackWidth, isLtr) {
                            detectTapGestures { pos ->
                                val ratio = (pos.x / trackWidth).fastCoerceIn(0f, 1f)
                                val target = if (isLtr) ratio else 1f - ratio
                                haptics.tick()
                                dragAnim.animateToValue(target)
                                latestOnSeekCommit(target)
                            }
                        }
                    },
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp),
            ) {
                val cy = size.height / 2f
                val strokePx = trackStrokeDp.dp.toPx()
                val activeW = (size.width * dragAnim.progress).fastCoerceIn(0f, size.width)

                drawLine(
                    color = Color.White.copy(alpha = 0.26f),
                    start = Offset(0f, cy),
                    end = Offset(size.width, cy),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round,
                )

                if (activeW > 0.5f) {
                    if (waveAmp <= 0.01f) {
                        drawLine(
                            color = accentColor.copy(alpha = 0.28f),
                            start = Offset(0f, cy),
                            end = Offset(activeW, cy),
                            strokeWidth = strokePx + 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        drawLine(
                            color = accentColor,
                            start = Offset(0f, cy),
                            end = Offset(activeW, cy),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    } else {
                        val ampPx = 2.3.dp.toPx() * waveAmp
                        val waveLenPx = 22.dp.toPx().coerceAtLeast(12f)
                        val k = (2.0 * PI / waveLenPx).toFloat()
                        val taperPx = 8.dp.toPx()
                        val stepPx = 3.dp.toPx().coerceAtLeast(2f)

                        wavePath.reset()
                        var x = 0f
                        var first = true
                        while (x <= activeW) {
                            val edgeStart = (x / taperPx).fastCoerceIn(0f, 1f)
                            val edgeEnd = ((activeW - x) / taperPx).fastCoerceIn(0f, 1f)
                            val envelope = edgeStart * edgeEnd
                            val y = cy + sin(x * k - wavePhase) * ampPx * envelope
                            if (first) {
                                wavePath.moveTo(x, y)
                                first = false
                            } else {
                                wavePath.lineTo(x, y)
                            }
                            if (x == activeW) break
                            x = (x + stepPx).coerceAtMost(activeW)
                        }

                        drawPath(
                            path = wavePath,
                            color = accentColor.copy(alpha = 0.26f),
                            style = Stroke(
                                width = strokePx + 3.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                        drawPath(
                            path = wavePath,
                            color = accentColor,
                            style = Stroke(
                                width = strokePx,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }
            }
        }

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
                                width = 0.65.dp,
                                blurRadius = 0.3.dp,
                                alpha = lerp(0.55f, 1f, p),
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
                            val stretch = (abs(dragAnim.velocity) / 14f).fastCoerceIn(0f, 0.22f)
                            scaleX /= 1f - stretch
                            scaleY *= 1f - stretch * 0.32f
                            rotationZ = tiltAnim.value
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
 * 统一液态玻璃弹窗容器，提供深浅自适应遮罩与 30dp 圆角折射主体。
 *
 * 支持向下拖拽关闭：未达阈值时弹簧回弹，超过阈值或快速下甩时飞出关闭，上拉施加阻尼限制。
 */
@Composable
fun LiquidDialogContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop = LocalBackdrop.current,
    swipeToDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val dimAnim = remember { Animatable(0f) }
    val scaleAnim = remember { Animatable(0.90f) }
    val dragOffsetY = remember { Animatable(0f) }
    var dialogHeightPx by remember { mutableFloatStateOf(360f) }
    var dismissing by remember { mutableStateOf(false) }

    fun dismissSmooth(initialVelocity: Float = 0f) {
        if (dismissing) return
        dismissing = true
        scope.launch {
            launch { dimAnim.animateTo(0f, tween(durationMillis = 160, easing = DyMotion.ExitEase)) }
            if (initialVelocity > 0f || dragOffsetY.value > 12f) {
                launch {
                    dragOffsetY.animateTo(
                        targetValue = (dialogHeightPx * 0.85f).coerceAtLeast(240f),
                        animationSpec = spring(dampingRatio = 0.92f, stiffness = 420f),
                        initialVelocity = initialVelocity,
                    )
                }
            } else {
                launch { scaleAnim.animateTo(0.93f, tween(durationMillis = 160, easing = DyMotion.ExitEase)) }
            }
            kotlinx.coroutines.delay(155)
            latestOnDismiss()
        }
    }

    PlatformBackHandler { dismissSmooth() }

    LaunchedEffect(Unit) {
        dimAnim.animateTo(1f, tween(durationMillis = 190, easing = DyMotion.FluidEase))
    }
    LaunchedEffect(Unit) {
        scaleAnim.animateTo(1f, DyMotion.BloomSpring)
    }

    val dimBase = Glass.DialogDim
    val dragDismissProgress = (dragOffsetY.value / dialogHeightPx.coerceAtLeast(1f)).fastCoerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val effectiveAlpha = dimBase.alpha * dimAnim.value * (1f - dragDismissProgress * 0.65f)
                drawRect(dimBase.copy(alpha = effectiveAlpha.fastCoerceIn(0f, 1f)))
            }
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = { dismissSmooth() },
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
                .onSizeChanged { dialogHeightPx = it.height.toFloat().coerceAtLeast(180f) }
                .graphicsLayer {
                    val s = scaleAnim.value * (1f - dragDismissProgress * 0.045f)
                    scaleX = s
                    scaleY = s
                    translationY = dragOffsetY.value
                    alpha = (dimAnim.value * (1f - dragDismissProgress * 0.35f)).fastCoerceIn(0f, 1f)
                }
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                )
                .pointerInput(swipeToDismiss) {
                    if (!swipeToDismiss) return@pointerInput
                    val velocityTracker = VelocityTracker()
                    detectVerticalDragGestures(
                            onDragStart = { velocityTracker.resetTracking() },
                            onVerticalDrag = { change, dragAmount ->
                                if (dismissing) return@detectVerticalDragGestures
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val current = dragOffsetY.value
                                val next = if (current + dragAmount < 0f) {
                                    (current + dragAmount * 0.24f).coerceAtLeast(-42f)
                                } else {
                                    current + dragAmount
                                }
                                scope.launch { dragOffsetY.snapTo(next) }
                            },
                            onDragCancel = {
                                scope.launch {
                                    dragOffsetY.animateTo(0f, DyMotion.BloomSpring)
                                }
                            },
                            onDragEnd = {
                                if (dismissing) return@detectVerticalDragGestures
                                val velY = velocityTracker.calculateVelocity().y
                                if (shouldDismissSwipe(
                                        dragOffsetPx = dragOffsetY.value,
                                        velocityPxPerSec = velY,
                                        containerSizePx = dialogHeightPx,
                                    )
                                ) {
                                    dismissSmooth(initialVelocity = velY.coerceAtLeast(0f))
                                } else {
                                    scope.launch {
                                        dragOffsetY.animateTo(
                                            targetValue = 0f,
                                            animationSpec = DyMotion.BloomSpring,
                                            initialVelocity = velY,
                                        )
                                    }
                                }
                            },
                        )
                }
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
                .padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            if (swipeToDismiss) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 12.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CapsuleShape)
                        .background(
                            if (isDark) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.16f),
                        ),
                )
            }
            content()
        }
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

    val haptics = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .size(size + 8.dp)
            .clip(CircleShape)
            .border(width = 2.dp, color = ringColor, shape = CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (!selected) haptics.tick()
                onClick()
            }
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

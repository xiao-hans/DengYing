/*
 * LiquidBottomDock adapted from Kyant0/AndroidLiquidGlass 2.0.2 LiquidBottomTabs (Apache License 2.0).
 */

package com.dengying.player.ui.components

import com.dengying.player.ui.theme.DyVisual
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

data class DockSpec(
    val key: String,
    val label: String,
    val icon: DyIcon,
)

internal enum class DockLensActionType { NONE, SNAP, ANIMATE }

internal data class DockLensAction(
    val type: DockLensActionType,
    val target: Float = 0f,
) {
    companion object {
        val None = DockLensAction(DockLensActionType.NONE)
        fun snap(target: Float) = DockLensAction(DockLensActionType.SNAP, target)
        fun animate(target: Float) = DockLensAction(DockLensActionType.ANIMATE, target)
    }
}

private data class DockSyncSnapshot(
    val selectedIndex: Int,
    val pagerPosition: Float?,
    val isPagerScrolling: Boolean,
    val isPagerUserDragging: Boolean,
    val isDockDragging: Boolean,
)

/**
 * 管理底部 Dock 液态透镜与外部 Pager 之间的同步状态。
 *
 * 触发 [onDockSelect] 后锁定 [pendingDockTarget] 避免与程序化切页抢控；仅在用户手指横滑（[isPagerUserDragging]）及后续惯性滑动期间开启 1:1 跟手追踪，并实时读取当前 `selectedIndex`。
 */
internal class DockLensSyncTracker(
    initialIndex: Int,
    tabsCount: Int,
) {
    private val maxIndex: Int = (tabsCount - 1).coerceAtLeast(0)
    private var lastSelectedIndex: Int = initialIndex.coerceIn(0, maxIndex)
    private var pendingDockTarget: Int? = null
    private var trackingPagerGesture: Boolean = false
    private var wasPagerScrolling: Boolean = false

    fun onDockDragStart() {
        trackingPagerGesture = false
        pendingDockTarget = null
    }

    fun onDockSelect(index: Int) {
        val clamped = index.coerceIn(0, maxIndex)
        trackingPagerGesture = false
        pendingDockTarget = if (clamped == lastSelectedIndex) null else clamped
    }

    fun step(
        selectedIndex: Int,
        pagerPosition: Float?,
        isPagerScrolling: Boolean,
        isPagerUserDragging: Boolean,
        isDockDragging: Boolean,
        currentLensTarget: Float,
    ): DockLensAction {
        val clampedSelected = selectedIndex.coerceIn(0, maxIndex)
        val selectedChanged = clampedSelected != lastSelectedIndex
        lastSelectedIndex = clampedSelected

        val scrollJustEnded = wasPagerScrolling && !isPagerScrolling
        wasPagerScrolling = isPagerScrolling

        if (isDockDragging) {
            trackingPagerGesture = false
            pendingDockTarget = null
            return DockLensAction.None
        }

        if (isPagerUserDragging && pagerPosition != null) {
            trackingPagerGesture = true
            pendingDockTarget = null
            return DockLensAction.snap(pagerPosition.coerceIn(0f, maxIndex.toFloat()))
        }

        if (trackingPagerGesture && isPagerScrolling && pagerPosition != null) {
            return DockLensAction.snap(pagerPosition.coerceIn(0f, maxIndex.toFloat()))
        }

        val pending = pendingDockTarget
        if (pending != null) {
            if (clampedSelected == pending) {
                pendingDockTarget = null
            }
            return DockLensAction.None
        }

        if (scrollJustEnded) {
            val wasTracking = trackingPagerGesture
            trackingPagerGesture = false
            val target = clampedSelected.toFloat()
            val delta = abs(currentLensTarget - target)
            return when {
                delta <= 0.001f -> DockLensAction.None
                wasTracking && delta <= 0.08f -> DockLensAction.snap(target)
                else -> DockLensAction.animate(target)
            }
        }

        if (selectedChanged && !trackingPagerGesture) {
            val target = clampedSelected.toFloat()
            if (abs(currentLensTarget - target) > 0.01f) {
                return DockLensAction.animate(target)
            }
        }

        if (!isPagerScrolling && trackingPagerGesture) {
            trackingPagerGesture = false
            val target = clampedSelected.toFloat()
            val delta = abs(currentLensTarget - target)
            if (delta > 0.001f) {
                return if (delta <= 0.08f) DockLensAction.snap(target) else DockLensAction.animate(target)
            }
        }

        return DockLensAction.None
    }
}

/**
 * 渲染底部液态玻璃悬浮导航栏。
 *
 * 外壳使用 `drawBackdrop` 透射背后内容，活跃指示器采用双层 `CombinedBackdrop` 悬浮透镜并支持点击与横滑拖选，兼顾平板 420dp 限宽与安全导航栏高度上限（≤56dp）。
 */
@Composable
fun BottomDock(
    items: List<DockSpec>,
    selectedKey: String,
    onSelect: (DockSpec) -> Unit,
    modifier: Modifier = Modifier,
    /** 可选：Pager 实时浮点页码（`currentPage + currentPageOffsetFraction`），横滑时让透镜 1:1 跟手滑行。 */
    pagerPosition: (() -> Float)? = null,
    /** 可选：Pager 当前是否处于滚动或惯性滑停中（`pagerState.isScrollInProgress`）。 */
    isPagerScrolling: (() -> Boolean)? = null,
    /** 可选：Pager 当前是否正由用户手指拖拽（`pagerState.interactionSource.collectIsDraggedAsState()`）。 */
    isPagerUserDragging: (() -> Boolean)? = null,
) {
    if (items.isEmpty()) return

    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val navBottom = WindowInsets.navigationBars.getBottom(density)
        .let { with(density) { it.toDp() } }
        .coerceAtMost(56.dp)

    val vivid = DyVisual.isVivid
    val isDark = Palette.IsDark
    val accentColor = Palette.Brand
    val containerColor = Glass.RegularSurface.let { it.copy(alpha = it.alpha * 0.86f) }
    val lensRestColor = Glass.LensRestSurface
    val highlightColor = Glass.HighlightColor
    val shadowColor = Glass.AmbientShadow
    val inactiveTint = Palette.TextSecondary
    val pageBackdrop = LocalBackdrop.current
    val hasPageBackdrop = pageBackdrop !== NoopBackdrop

    val tabsBackdrop = rememberLayerBackdrop()
    val tabsCount = items.size
    val selectedIndex = items.indexOfFirst { it.key == selectedKey }.coerceIn(0, tabsCount - 1)
    val latestItems by rememberUpdatedState(items)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)
    val latestPagerPosition by rememberUpdatedState(pagerPosition)
    val latestIsPagerScrolling by rememberUpdatedState(isPagerScrolling)
    val latestIsPagerUserDragging by rememberUpdatedState(isPagerUserDragging)

    Box(
        modifier = modifier
            .padding(bottom = navBottom)
            .padding(horizontal = 20.dp)
            .padding(bottom = 10.dp, top = 4.dp)
            .widthIn(max = 420.dp)
            .fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterStart,
        ) {
            val tabWidthPx = with(density) {
                ((constraints.maxWidth.toFloat() - 8f.dp.toPx()) / tabsCount).coerceAtLeast(1f)
            }

            val offsetAnimation = remember { Animatable(0f) }
            val panelOffset by remember(density, constraints.maxWidth) {
                derivedStateOf {
                    val maxW = constraints.maxWidth.coerceAtLeast(1)
                    val fraction = (offsetAnimation.value / maxW).fastCoerceIn(-1f, 1f)
                    with(density) {
                        4f.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
                    }
                }
            }

            val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
            val animationScope = rememberCoroutineScope()
            var lastHapticIndex by remember { mutableIntStateOf(selectedIndex) }
            val syncTracker = remember(tabsCount) {
                DockLensSyncTracker(initialIndex = selectedIndex, tabsCount = tabsCount)
            }

            val dampedDragAnimation = remember(animationScope, tabsCount, tabWidthPx, isLtr, syncTracker) {
                DampedDragAnimation(
                    animationScope = animationScope,
                    initialValue = latestSelectedIndex.toFloat(),
                    valueRange = 0f..(tabsCount - 1).toFloat(),
                    visibilityThreshold = 0.001f,
                    initialScale = 1f,
                    pressedScale = 1.18f,
                    onDragStarted = {
                        syncTracker.onDockDragStart()
                        lastHapticIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                        haptics.tick()
                    },
                    onDragStopped = {
                        val currentItems = latestItems
                        val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, currentItems.lastIndex)
                        val changed = latestSelectedIndex != targetIndex
                        syncTracker.onDockSelect(targetIndex)
                        animateToValue(targetIndex.toFloat())
                        if (changed) haptics.tick()
                        latestOnSelect(currentItems[targetIndex])
                        animationScope.launch {
                            offsetAnimation.animateTo(0f, spring(0.66f, 380f, 0.5f))
                        }
                    },
                    onDrag = { _, dragAmount ->
                        val next = (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                        val hovered = next.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                        if (hovered != lastHapticIndex) {
                            lastHapticIndex = hovered
                            haptics.tick()
                        }
                        updateValue(next)
                        animationScope.launch {
                            offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                        }
                    },
                )
            }

            LaunchedEffect(dampedDragAnimation, syncTracker) {
                snapshotFlow {
                    val scrolling = latestIsPagerScrolling?.invoke() ?: false
                    val userDragging = latestIsPagerUserDragging?.invoke() ?: false
                    val pos = if (scrolling || userDragging) latestPagerPosition?.invoke() else null
                    DockSyncSnapshot(
                        selectedIndex = latestSelectedIndex,
                        pagerPosition = pos,
                        isPagerScrolling = scrolling,
                        isPagerUserDragging = userDragging,
                        isDockDragging = dampedDragAnimation.isUserDragging,
                    )
                }.collect { snap ->
                    val action = syncTracker.step(
                        selectedIndex = snap.selectedIndex,
                        pagerPosition = snap.pagerPosition,
                        isPagerScrolling = snap.isPagerScrolling,
                        isPagerUserDragging = snap.isPagerUserDragging,
                        isDockDragging = snap.isDockDragging,
                        currentLensTarget = dampedDragAnimation.targetValue,
                    )
                    when (action.type) {
                        DockLensActionType.NONE -> Unit
                        DockLensActionType.SNAP -> {
                            if (snap.isPagerUserDragging || snap.isPagerScrolling) {
                                dampedDragAnimation.snapValueWithVelocity(action.target)
                            } else {
                                dampedDragAnimation.snapValue(action.target)
                            }
                        }
                        DockLensActionType.ANIMATE -> dampedDragAnimation.animateToValue(action.target)
                    }
                }
            }

            val interactiveHighlight = remember(animationScope, tabWidthPx, isLtr) {
                InteractiveHighlight(
                    animationScope = animationScope,
                    position = { size, _ ->
                        Offset(
                            if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset
                            else size.width - (dampedDragAnimation.value + 0.5f) * tabWidthPx + panelOffset,
                            size.height / 2f,
                        )
                    },
                )
            }

            Row(
                modifier = Modifier
                    .graphicsLayer { translationX = panelOffset }
                    .drawBackdrop(
                        backdrop = pageBackdrop,
                        shape = { CapsuleShape },
                        effects = {
                            if (hasPageBackdrop) {
                                vibrancy()
                                blur(3.5f.dp.toPx())
                                lens(20f.dp.toPx(), 24f.dp.toPx(), depthEffect = true)
                            }
                        },
                        highlight = {
                            Highlight(
                                width = 0.7.dp,
                                blurRadius = 0.35.dp,
                                alpha = if (isDark) 0.72f else 0.96f,
                                style = HighlightStyle.Default(
                                    color = highlightColor,
                                    angle = 45f,
                                    falloff = 1.15f,
                                ),
                            )
                        },
                        shadow = {
                            Shadow(
                                radius = 24.dp,
                                offset = DpOffset(0.dp, 8.dp),
                                color = shadowColor,
                            )
                        },
                        layerBlock = {
                            val progress = dampedDragAnimation.pressProgress
                            val scale = lerp(1f, 1f + 12f.dp.toPx() / size.width.coerceAtLeast(1f), progress)
                            scaleX = scale
                            scaleY = scale
                        },
                        onDrawSurface = { drawRect(containerColor) },
                    )
                    .then(interactiveHighlight.modifier)
                    .height(62.dp)
                    .fillMaxWidth()
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val isSelected = index == selectedIndex
                    val tabTint by animateColorAsState(
                        targetValue = if (isSelected) accentColor else inactiveTint,
                        animationSpec = DyMotion.ColorTween,
                        label = "dockTabTint",
                    )
                    DockTabCell(
                        item = item,
                        tint = tabTint,
                        bold = isSelected,
                        scale = { 1f },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                            ) {
                                if (latestSelectedIndex != index) haptics.tick()
                                syncTracker.onDockSelect(index)
                                dampedDragAnimation.animateToValue(index.toFloat())
                                latestOnSelect(item)
                            },
                    )
                }
            }

            val lensActive by remember(dampedDragAnimation) {
                derivedStateOf { dampedDragAnimation.pressProgress > 0.001f }
            }

            if (lensActive) {
                Row(
                    modifier = Modifier
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .graphicsLayer { translationX = panelOffset }
                        .drawBackdrop(
                            backdrop = pageBackdrop,
                            shape = { CapsuleShape },
                            effects = {
                                if (hasPageBackdrop) {
                                    val progress = dampedDragAnimation.pressProgress
                                    vibrancy()
                                    blur(3.5f.dp.toPx())
                                    lens(
                                        20f.dp.toPx() * progress,
                                        22f.dp.toPx() * progress,
                                    )
                                }
                            },
                            highlight = {
                                val progress = dampedDragAnimation.pressProgress
                                Highlight.Default.copy(alpha = progress)
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                        .then(interactiveHighlight.modifier)
                        .height(54.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.forEach { item ->
                        DockTabCell(
                            item = item,
                            tint = Color.White,
                            bold = true,
                            scale = { lerp(1f, 1.16f, dampedDragAnimation.pressProgress) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .graphicsLayer {
                        translationX =
                            if (isLtr) dampedDragAnimation.value * tabWidthPx + panelOffset
                            else size.width - (dampedDragAnimation.value + 1f) * tabWidthPx + panelOffset
                    }
                    .then(interactiveHighlight.gestureModifier)
                    .then(dampedDragAnimation.modifier)
                    .height(54.dp)
                    .fillMaxWidth(1f / tabsCount),
            ) {
                if (lensActive) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .drawBackdrop(
                                backdrop = rememberCombinedBackdrop(pageBackdrop, tabsBackdrop),
                                shape = { CapsuleShape },
                                effects = {
                                    val progress = dampedDragAnimation.pressProgress
                                    lens(
                                        refractionHeight = 10f.dp.toPx() * progress,
                                        refractionAmount = 14f.dp.toPx() * progress,
                                        chromaticAberration = true,
                                    )
                                },
                                highlight = {
                                    val progress = dampedDragAnimation.pressProgress
                                    Highlight(
                                        width = 0.65.dp,
                                        blurRadius = 0.35.dp,
                                        alpha = lerp(if (isDark) 0.42f else 0.72f, 1f, progress),
                                        style = HighlightStyle.Default(
                                            color = highlightColor,
                                            angle = 45f,
                                        ),
                                    )
                                },
                                shadow = {
                                    val progress = dampedDragAnimation.pressProgress
                                    Shadow(
                                        radius = 14.dp,
                                        offset = DpOffset(0.dp, 4.dp),
                                        color = shadowColor,
                                        alpha = lerp(0.30f, 1f, progress),
                                    )
                                },
                                innerShadow = {
                                    val progress = dampedDragAnimation.pressProgress
                                    InnerShadow(
                                        radius = 8f.dp * progress,
                                        alpha = progress * 0.85f,
                                    )
                                },
                                layerBlock = {
                                    scaleX = dampedDragAnimation.scaleX
                                    scaleY = dampedDragAnimation.scaleY
                                    val stretch = dockStretch(dampedDragAnimation.velocity, vivid)
                                    scaleX /= 1f - stretch
                                    scaleY *= 1f - stretch * 0.48f
                                },
                                onDrawSurface = {
                                    val progress = dampedDragAnimation.pressProgress
                                    drawRect(lensRestColor, alpha = 1f - progress)
                                    drawRect(Color.Black.copy(alpha = 0.03f * progress))
                                },
                            ),
                    )
                } else {
                    val restRimColor = highlightColor.copy(alpha = if (isDark) 0.26f else 0.58f)
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .graphicsLayer {
                                scaleX = dampedDragAnimation.scaleX
                                scaleY = dampedDragAnimation.scaleY
                                val stretch = dockStretch(dampedDragAnimation.velocity, vivid)
                                scaleX /= 1f - stretch
                                scaleY *= 1f - stretch * 0.48f
                            }
                            .drawWithCache {
                                val outline = CapsuleShape.createOutline(size, layoutDirection, this)
                                val stroke = Stroke(width = 0.65.dp.toPx())
                                onDrawBehind {
                                    drawOutline(outline, color = lensRestColor, style = Fill)
                                    drawOutline(outline, color = restRimColor, style = stroke)
                                }
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun DockTabCell(
    item: DockSpec,
    tint: Color,
    bold: Boolean,
    scale: () -> Float,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .graphicsLayer {
                val s = scale()
                scaleX = s
                scaleY = s
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        DyIcon(
            icon = item.icon,
            tint = tint,
            size = 21.dp,
        )
        Text(
            text = item.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            maxLines = 1,
        )
    }
}

internal fun dockStretch(velocity: Float, vivid: Boolean): Float =
    if (vivid) (abs(velocity) / 6.5f).coerceAtMost(0.26f) else 0f

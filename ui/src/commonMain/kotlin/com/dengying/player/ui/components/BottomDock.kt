/*
 * LiquidBottomDock adapted from Kyant0/AndroidLiquidGlass 2.0.2 LiquidBottomTabs (Apache License 2.0).
 */

package com.dengying.player.ui.components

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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

data class DockSpec(
    val key: String,
    val label: String,
    val icon: DyIcon,
)

/**
 * 底部液态玻璃悬浮 Dock（源自 `Kyant0/AndroidLiquidGlass 2.0.2` `LiquidBottomTabs`）：
 *
 * - 外壳采用真实 `drawBackdrop`（Vibrancy + 硬件模糊 + SDF 透镜折射 + 45° 菲涅耳高光），
 *   实时透射背后滚动的海报流；
 * - 活跃指示器采用双层 `CombinedBackdrop(pageBackdrop, tabsBackdrop)` 悬浮液态透镜：
 *   支持点击直达与手指横滑拖选，拖拽瞬间透镜微胀并开启色散折射（Chromatic Aberration）与
 *   速度形变（Velocity Squash/Stretch），把底部图标放大并染上「琥珀灯影」强调色；
 * - 平板端限宽 420dp 居中悬浮，避免被宽屏拉成扁横幅；
 * - 保留鸿蒙安全导航栏高度上限（≤56dp）。
 */
@Composable
fun BottomDock(
    items: List<DockSpec>,
    selectedKey: String,
    onSelect: (DockSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val density = LocalDensity.current
    val navBottom = WindowInsets.navigationBars.getBottom(density)
        .let { with(density) { it.toDp() } }
        .coerceAtMost(56.dp)

    val isDark = Palette.IsDark
    val accentColor = Palette.Brand
    val containerColor = Glass.RegularSurface
    val lensRestColor = Glass.LensRestSurface
    val highlightColor = Glass.HighlightColor
    val shadowColor = Glass.AmbientShadow
    val inactiveTint = Palette.TextSecondary
    val pageBackdrop = LocalBackdrop.current
    val hasPageBackdrop = pageBackdrop !== NoopBackdrop

    val tabsBackdrop = rememberLayerBackdrop()
    val tabsCount = items.size
    val selectedIndex = items.indexOfFirst { it.key == selectedKey }.coerceIn(0, tabsCount - 1)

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
            var currentIndex by remember { mutableIntStateOf(selectedIndex) }

            val dampedDragAnimation = remember(animationScope, tabsCount, tabWidthPx, isLtr) {
                DampedDragAnimation(
                    animationScope = animationScope,
                    initialValue = selectedIndex.toFloat(),
                    valueRange = 0f..(tabsCount - 1).toFloat(),
                    visibilityThreshold = 0.001f,
                    initialScale = 1f,
                    pressedScale = 1.18f,
                    onDragStarted = {},
                    onDragStopped = {
                        val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                        currentIndex = targetIndex
                        animateToValue(targetIndex.toFloat())
                        onSelect(items[targetIndex])
                        animationScope.launch {
                            offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                        }
                    },
                    onDrag = { _, dragAmount ->
                        val next = (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                        updateValue(next)
                        animationScope.launch {
                            offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                        }
                    },
                )
            }

            // 外部切页（如 Pager 横滑）同步驱动液态透镜位置
            LaunchedEffect(selectedIndex) {
                if (currentIndex != selectedIndex) {
                    currentIndex = selectedIndex
                    dampedDragAnimation.animateToValue(selectedIndex.toFloat())
                }
            }

            // 同步微调：若外部快速连续切页，确保透镜落回目标索引
            LaunchedEffect(dampedDragAnimation) {
                snapshotFlow { selectedIndex }.collectLatest { idx ->
                    if (abs(dampedDragAnimation.targetValue - idx.toFloat()) > 0.01f &&
                        dampedDragAnimation.pressProgress < 0.05f
                    ) {
                        dampedDragAnimation.animateToValue(idx.toFloat())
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

            // ---- 第 1 层：液态玻璃底座 + 常规图标/标签 ----
            Row(
                modifier = Modifier
                    .graphicsLayer { translationX = panelOffset }
                    .drawBackdrop(
                        backdrop = pageBackdrop,
                        shape = { CapsuleShape },
                        effects = {
                            if (hasPageBackdrop) {
                                vibrancy()
                                blur(8f.dp.toPx())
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
                    DockTabCell(
                        item = item,
                        tint = if (isSelected) accentColor else inactiveTint,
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
                                currentIndex = index
                                dampedDragAnimation.animateToValue(index.toFloat())
                                onSelect(item)
                            },
                    )
                }
            }

            // ---- 第 2 层：不可见的琥珀强调色采样源（供上方透镜实时折射放大） ----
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
                                blur(8f.dp.toPx())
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

            // ---- 第 3 层：可拖拽悬浮液态折射透镜（CombinedBackdrop + 色散 + 速度形变） ----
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
                            val velocity = dampedDragAnimation.velocity / 10f
                            scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                            scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                        },
                        onDrawSurface = {
                            val progress = dampedDragAnimation.pressProgress
                            drawRect(lensRestColor, alpha = 1f - progress)
                            drawRect(Color.Black.copy(alpha = 0.03f * progress))
                        },
                    )
                    .height(54.dp)
                    .fillMaxWidth(1f / tabsCount),
            )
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

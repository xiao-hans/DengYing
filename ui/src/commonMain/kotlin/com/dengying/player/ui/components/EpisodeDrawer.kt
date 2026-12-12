package com.dengying.player.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.pages.EpisodeCell
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.launch
import kotlin.math.tanh

/**
 * 全屏播放器右侧的深色液态玻璃选集抽屉。
 *
 * 由可中途打断的 `Animatable` 驱动开关动画，支持右滑跟手关闭、左拉橡皮筋阻尼以及基于位移与速度的弹簧吸附回位。
 */
@Composable
internal fun EpisodeDrawer(
    visible: Boolean,
    cells: List<EpisodeCell>,
    columns: Int,
    widthDp: Float,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var mounted by remember { mutableStateOf(visible) }
    val openProgress = remember { Animatable(if (visible) 1f else 0f) }
    var overscrollLeftPx by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            overscrollLeftPx = 0f
            openProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 400f),
            )
        } else if (mounted) {
            openProgress.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.92f, stiffness = 480f),
            )
            mounted = false
        }
    }

    if (!mounted && !visible) return

    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val widthPx = with(density) { widthDp.dp.toPx() }.coerceAtLeast(1f)
    val selectedRow = remember(cells, columns) {
        val selected = cells.indexOfFirst { it.selected }
        if (selected < 0 || columns <= 0) 0 else selected / columns
    }
    val rowOffset: Dp = with(density) { (56.dp + 8.dp) * selectedRow }
    val targetScrollPx = with(density) { (rowOffset - 8.dp - 12.dp).toPx().toInt() }
    LaunchedEffect(visible, targetScrollPx, cells.size) {
        if (visible && selectedRow > 0) scrollState.animateScrollTo(targetScrollPx.coerceAtLeast(0))
    }

    val drawerShape = RoundedCornerShape(
        topStart = 28.dp,
        bottomStart = 28.dp,
        topEnd = 0.dp,
        bottomEnd = 0.dp,
    )
    val rimBrush = remember {
        Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.08f)),
        )
    }
    val goldAccent = Palette.CinemaAccent
    val onGold = Palette.OnCinemaAccent
    val p = openProgress.value.coerceIn(0f, 1f)

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = p }
                .background(Color.Black.copy(alpha = 0.50f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = visible && !isDragging,
                    onClick = latestOnDismiss,
                ),
        )

        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(widthDp.dp)
                .graphicsLayer {
                    val baseOffsetX = (1f - p) * widthPx
                    val rubberX = if (overscrollLeftPx < 0f) {
                        -22f * tanh(-overscrollLeftPx / 120f)
                    } else {
                        0f
                    }
                    translationX = baseOffsetX + rubberX
                    alpha = (0.18f + 0.82f * p).coerceIn(0f, 1f)
                }
                .pointerInput(widthPx) {
                    val velocityTracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            isDragging = true
                            overscrollLeftPx = 0f
                            velocityTracker.resetTracking()
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val curClosedPx = (1f - openProgress.value) * widthPx
                            val nextClosedPx = curClosedPx + dragAmount
                            if (nextClosedPx < 0f) {
                                overscrollLeftPx = nextClosedPx
                                scope.launch { openProgress.snapTo(1f) }
                            } else {
                                overscrollLeftPx = 0f
                                val nextProgress = (1f - nextClosedPx / widthPx).coerceIn(0f, 1f)
                                scope.launch { openProgress.snapTo(nextProgress) }
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                            overscrollLeftPx = 0f
                            scope.launch {
                                openProgress.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 420f))
                            }
                        },
                        onDragEnd = {
                            isDragging = false
                            overscrollLeftPx = 0f
                            val velX = velocityTracker.calculateVelocity().x
                            val draggedClosedPx = (1f - openProgress.value) * widthPx
                            if (shouldDismissSwipe(
                                    dragOffsetPx = draggedClosedPx,
                                    velocityPxPerSec = velX,
                                    containerSizePx = widthPx,
                                )
                            ) {
                                scope.launch {
                                    openProgress.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(dampingRatio = 0.92f, stiffness = 460f),
                                        initialVelocity = (-velX / widthPx).coerceAtMost(0f),
                                    )
                                    mounted = false
                                    latestOnDismiss()
                                }
                            } else {
                                scope.launch {
                                    openProgress.animateTo(
                                        targetValue = 1f,
                                        animationSpec = spring(dampingRatio = 0.78f, stiffness = 400f),
                                        initialVelocity = (-velX / widthPx).coerceAtLeast(0f),
                                    )
                                }
                            }
                        },
                    )
                }
                .clip(drawerShape)
                .background(Color(0xE810131C))
                .border(0.75.dp, rimBrush, drawerShape),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp)
                    .size(width = 3.5.dp, height = 38.dp)
                    .clip(CapsuleShape)
                    .background(Color.White.copy(alpha = 0.24f)),
            )

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "选集 · 共 ${cells.size} 集",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .tactileClickable(pressedScale = 0.90f, haptic = true, onClick = latestOnDismiss)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        DyIcon(
                            icon = DyIcons.Close,
                            tint = Color.White,
                            size = 18.dp,
                            contentDescription = "关闭选集",
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val perRow = columns.coerceAtLeast(1)
                    val rows = (cells.size + perRow - 1) / perRow
                    for (row in 0 until rows) {
                        Row(
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (column in 0 until perRow) {
                                val index = row * perRow + column
                                val cell = cells.getOrNull(index)
                                if (cell == null) {
                                    Spacer(Modifier.weight(1f))
                                } else {
                                    val cellShape = RoundedCornerShape(10.dp)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .tactileClickable(pressedScale = 0.93f, haptic = true) { onPick(cell.realIndex) }
                                            .clip(cellShape)
                                            .background(
                                                if (cell.selected) goldAccent else Color.White.copy(alpha = 0.10f),
                                                cellShape,
                                            )
                                            .border(
                                                width = 0.5.dp,
                                                color = if (cell.selected) {
                                                    Color.White.copy(alpha = 0.35f)
                                                } else {
                                                    Color.White.copy(alpha = 0.12f)
                                                },
                                                shape = cellShape,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = cell.label,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (cell.selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (cell.selected) onGold else Color.White.copy(alpha = 0.90f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

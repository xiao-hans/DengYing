package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.pages.EpisodeCell
import com.dengying.player.ui.theme.Palette

/**
 * 全屏选集右侧液态暗霜抽屉（固定影院深色玻璃，彻底修复旧版深色模式下刺眼白底缺陷）。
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
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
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
    val goldAccent = Palette.CinemaAccent
    val onGold = Palette.OnCinemaAccent

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.48f))
                    .clickable { onDismiss() },
            )
        }
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(widthDp.dp),
            enter = slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(120)),
            exit = slideOutHorizontally(tween(180)) { it } + fadeOut(tween(120)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(drawerShape)
                    .background(Color(0xE610131C))
                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), drawerShape),
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp)) {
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
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.12f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .clickable { onDismiss() },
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
                                                )
                                                .clickable { onPick(cell.realIndex) },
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
}

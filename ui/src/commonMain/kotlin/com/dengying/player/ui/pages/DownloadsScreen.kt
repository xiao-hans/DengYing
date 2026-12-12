package com.dengying.player.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.data.download.DownloadGroup
import com.dengying.player.data.download.groupDownloads
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.DyMotion
import com.dengying.player.ui.components.EmptyView
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassChip
import com.dengying.player.ui.components.GlassClearButton
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.components.formatBytesText
import com.dengying.player.ui.components.formatSpeedText
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.theme.Palette

/** 我的下载：按影片聚合的离线任务列表。完成项可直接用本地文件起播。 */
@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenPlayer: (DownloadCenter.Item) -> Unit,
) {
    val items by DownloadCenter.itemsFlow.collectAsState()
    val groups = groupDownloads(items)
    val collapsed =
        rememberSaveable(saver = DownloadCollapsedSaver) { mutableStateListOf<String>() }
    val spec = LocalAdaptiveSpec.current
    val contentWidth = if (spec.contentMaxDp.isInfinite()) {
        Dp.Infinity
    } else {
        spec.contentMaxDp.dp
    }

    GlassPage(
        modifier = Modifier.fillMaxSize(),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(56.dp))
                if (groups.isEmpty()) {
                    EmptyView("还没有下载。进入影片详情，点「下载」后选集即可离线保存")
                } else {
                    val used = items.sumOf { maxOf(0L, it.bytes) }
                    val runningItems = items.filter { it.status == DownloadCenter.Status.RUNNING }
                    val totalSpeedText = formatSpeedText(runningItems.sumOf { maxOf(0L, it.bytesPerSec) })
                    val summaryText = buildString {
                        append("${items.size} 个任务")
                        if (runningItems.isNotEmpty()) append(" · 并发 ${runningItems.size} 个")
                        append(" · ${formatBytesText(used)}")
                        if (totalSpeedText.isNotEmpty()) append(" · $totalSpeedText")
                    }
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().widthIn(max = contentWidth),
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            end = 12.dp,
                            top = 6.dp,
                            bottom = 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(groups, key = { it.key.storageKey() }) { group ->
                            DownloadGroupCard(
                                group = group,
                                collapsed = group.key.storageKey() in collapsed,
                                onToggle = {
                                    val key = group.key.storageKey()
                                    if (key in collapsed) collapsed.remove(key)
                                    else collapsed.add(key)
                                },
                                onOpenPlayer = onOpenPlayer,
                                onRetry = { item -> DownloadCenter.retry(item.id) },
                                onRemove = { item -> DownloadCenter.remove(item.id) },
                                onRemoveGroup = {
                                    DownloadCenter.removeGroup(group.key.source, group.key.vodId)
                                },
                            )
                        }
                    }
                }
            }
        },
        overlay = {
            ScrollEdgeScrim(top = true, height = 84.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth)
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .height(56.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassBackButton(onClick = onBack, modifier = Modifier.padding(end = 10.dp))
                Text(
                    text = "我的下载",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                GlassClearButton(
                    text = "清空",
                    enabled = items.isNotEmpty(),
                    onClick = { DownloadCenter.clearAll() },
                )
            }
        },
    )
}

@Composable
private fun DownloadGroupCard(
    group: DownloadGroup,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onOpenPlayer: (DownloadCenter.Item) -> Unit,
    onRetry: (DownloadCenter.Item) -> Unit,
    onRemove: (DownloadCenter.Item) -> Unit,
    onRemoveGroup: () -> Unit,
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        elevation = 4.dp,
        liquid = false,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.tactileClickable(pressedScale = 0.98f, haptic = true, onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Poster(
                    url = group.vodPic,
                    title = group.vodName,
                    modifier = Modifier.width(66.dp).height(90.dp),
                    cornerRadius = 10,
                )
                Column(
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                ) {
                    Text(
                        text = group.vodName.ifEmpty { "未命名影片" },
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "已下载 ${group.doneCount}/${group.totalCount} · ${formatBytesText(group.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.TextSecondary,
                        maxLines = 1,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .height(4.dp)
                            .background(Palette.SearchBg, CapsuleShape),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(group.progress.coerceIn(0f, 1f))
                                .height(4.dp)
                                .background(Palette.Brand, CapsuleShape),
                        )
                    }
                    Text(
                        text = if (collapsed) "展开 ${group.totalCount} 个任务" else groupStatusText(group),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (group.failedCount > 0) Palette.Danger else Palette.TextSecondary,
                    )
                }
                Text(
                    text = if (collapsed) "▾" else "▴",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.TextSecondary,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            AnimatedVisibility(
                visible = !collapsed,
                enter = fadeIn(tween(180, easing = DyMotion.FluidEase)) +
                    expandVertically(spring(dampingRatio = 0.86f, stiffness = 420f)),
                exit = fadeOut(tween(140, easing = DyMotion.ExitEase)) +
                    shrinkVertically(spring(dampingRatio = 0.86f, stiffness = 420f)),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(8.dp))
                    group.items.forEach { item ->
                        DownloadItemRow(
                            item = item,
                            onPlay = { onOpenPlayer(item) },
                            onRetry = { onRetry(item) },
                            onRemove = { onRemove(item) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        GlassChip(
                            text = "删除本影片全部任务",
                            compact = true,
                            onClick = onRemoveGroup,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadItemRow(
    item: DownloadCenter.Item,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.episodeName.ifEmpty { "第 ${item.episodeIndex + 1} 集" },
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = itemStatusText(item),
                style = MaterialTheme.typography.labelSmall,
                color = if (item.status == DownloadCenter.Status.FAILED) {
                    Palette.Danger
                } else {
                    Palette.TextSecondary
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.status == DownloadCenter.Status.FAILED) {
            GlassChip(text = "重试", compact = true, onClick = onRetry)
        }
        if (item.canPlay) {
            GlassChip(text = "播放", compact = true, selected = true, onClick = onPlay)
        }
        Box(
            modifier = Modifier
                .height(40.dp)
                .tactileClickable(pressedScale = 0.92f, haptic = true, onClick = onRemove)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "删除",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.Danger,
            )
        }
    }
}

private fun groupStatusText(group: DownloadGroup): String = when (group.status) {
    DownloadCenter.Status.RUNNING -> {
        val speed = formatSpeedText(group.bytesPerSec)
        val base = "下载中 ${(group.progress * 100).toInt()}%"
        if (speed.isNotEmpty()) "$base · $speed" else base
    }
    DownloadCenter.Status.QUEUED -> "排队中"
    DownloadCenter.Status.FAILED -> "有 ${group.failedCount} 个任务失败"
    DownloadCenter.Status.DONE -> "全部完成"
}

private fun itemStatusText(item: DownloadCenter.Item): String = when (item.status) {
    DownloadCenter.Status.RUNNING -> {
        val speed = formatSpeedText(item.bytesPerSec)
        val base = "下载中 ${(item.progress * 100).toInt()}% · ${formatBytesText(item.bytes)}"
        if (speed.isNotEmpty()) "$base · $speed" else base
    }
    DownloadCenter.Status.QUEUED -> "排队中"
    DownloadCenter.Status.DONE -> "已下载 · ${formatBytesText(item.bytes)}"
    DownloadCenter.Status.FAILED ->
        item.error.ifEmpty { "下载失败，请重试" }
}

private val DownloadCollapsedSaver =
    androidx.compose.runtime.saveable.Saver<SnapshotStateList<String>, ArrayList<String>>(
        save = { ArrayList(it) },
        restore = { it.toMutableStateList() },
    )

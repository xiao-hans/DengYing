package com.dengying.player.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.domain.ui.ConfirmSpec
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.ConfirmDialog
import com.dengying.player.ui.components.EmptyView
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassClearButton
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.navigation.Routes
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.viewmodel.HistoryViewModel

/** 毫秒 → `m:ss`（与原工程同格式） */
private fun fmtTime(ms: Long): String {
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return "$m:${s.toString().padStart(2, '0')}"
}

@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    vm: HistoryViewModel = androidx.lifecycle.viewmodel.compose.viewModel {
        val deps = UiDepsHolder.get()
        HistoryViewModel(store = deps.store)
    },
) {
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.reload() }
    val s = vm.state
    val spec = LocalAdaptiveSpec.current
    val contentWidth = if (spec.contentMaxDp.isInfinite()) {
        Dp.Infinity
    } else {
        spec.contentMaxDp.dp
    }

    // 【透射源】顶栏是 overlay、历史列表是 content（兄弟层）：
    // 列表上滑时从顶栏背后穿过，玻璃返回环与「清空」透出真实封面。
    GlassPage(
        modifier = Modifier.fillMaxSize(),
        content = {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 让出顶栏高度（顶栏在 overlay 层，不参与内容排版）
        Spacer(Modifier.height(56.dp))

        if (s.tip.isNotEmpty()) {
            Text(
                text = s.tip,
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Danger,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (s.list.isEmpty()) {
            // FR-508：区分「读取中」「读失败」「确无记录」「数据由更高版本写入」
            EmptyView(
                when {
                    s.loading -> "读取中"
                    s.error.isNotEmpty() -> s.error
                    else -> s.newerNotice.ifEmpty { "暂无播放记录" }
                }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().widthIn(max = contentWidth),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(s.list, key = { "${it.vod_id}_${it.source}_${it.episodeIndex}_${it.updateTime}" }) { item ->
                    GlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        shape = RoundedCornerShape(18.dp),
                        elevation = 4.dp,
                        liquid = false,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onOpenDetail(
                                        Routes.detail(
                                            vodId = item.vod_id,
                                            source = item.source,
                                            name = item.vod_name,
                                            pic = item.vod_pic,
                                            vodUri = item.vod_uri ?: "",
                                            resumeEpisode = item.episodeIndex,
                                            autoPlay = true,
                                        )
                                    )
                                }
                                .padding(12.dp),
                        ) {
                            Poster(
                                url = item.vod_pic,
                                title = item.vod_name,
                                modifier = Modifier
                                    .width(72.dp)
                                    .height(98.dp),
                                cornerRadius = 10,
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(98.dp)
                                    .padding(start = 12.dp),
                            ) {
                                Text(
                                    text = item.vod_name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Palette.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.episodeName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Palette.TextSecondary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = "已看 ${fmtTime(item.position)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Palette.Brand,
                                    modifier = Modifier
                                        .background(Palette.AccentSoft, CapsuleShape)
                                        .padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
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
                    text = "播放历史",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                GlassClearButton(text = "清空", onClick = { vm.requestClear() })
            }

            if (s.showClearConfirm) {
                ConfirmDialog(
                    spec = ConfirmSpec.historyClearSpec(),
                    onConfirm = { vm.doClear() },
                    onDismiss = { vm.dismissClear() },
                )
            }
        },
    )
}

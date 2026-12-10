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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dengying.player.domain.source.SourceHealthRules
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.DyIcon
import com.dengying.player.ui.components.DyIcons
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.LiquidGlassButton
import com.dengying.player.ui.components.LiquidToggle
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.viewmodel.SourceStatusViewModel

@Composable
fun SourceStatusScreen(
    onBack: () -> Unit,
    vm: SourceStatusViewModel = androidx.lifecycle.viewmodel.compose.viewModel {
        val deps = UiDepsHolder.get()
        SourceStatusViewModel(repo = deps.sources, store = deps.store)
    },
) {
    LaunchedEffect(Unit) { vm.reload() }
    val s = vm.state

    GlassPage(
        modifier = Modifier.fillMaxSize(),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars),
            ) {
                Spacer(Modifier.height(60.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (s.overridden > 0) "已修改 ${s.overridden} 项源" else "源清单为默认状态",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    if (s.overridden > 0) {
                        Text(
                            text = "恢复默认",
                            style = MaterialTheme.typography.labelLarge,
                            color = Palette.Brand,
                            modifier = Modifier
                                .height(40.dp)
                                .clickable { vm.restoreDefaults() }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }

                if (s.fallbackAll) {
                    Text(
                        text = "所有源本次都出现过失败，仍会全部尝试；若持续如此，请检查网络",
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Danger,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .background(Palette.DangerSoft, RoundedCornerShape(12.dp))
                            .padding(14.dp),
                    )
                }

                Text(
                    text = "健康统计只在本次使用中累计；启用开关的设置会保留，重新打开应用后不会自动改回。来源分级（tier）为人工实测快照。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextSecondary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                )

                if (s.tip.isNotEmpty()) {
                    Text(
                        text = s.tip,
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Danger,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(s.rows, key = { it.key }) { row ->
                        val suspicious = row.health.state == SourceHealthRules.State.Suspicious
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            elevation = 4.dp,
                            liquid = false,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = row.displayName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = Palette.TextPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = if (suspicious) "可疑" else "正常",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (suspicious) Palette.Danger else Palette.Brand,
                                        modifier = Modifier
                                            .background(
                                                if (suspicious) Palette.DangerSoft else Palette.AccentSoft,
                                                CapsuleShape,
                                            )
                                            .padding(horizontal = 9.dp, vertical = 3.dp),
                                    )
                                    if (row.changed) {
                                        Text(
                                            text = "已改",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Palette.Danger,
                                            modifier = Modifier.padding(start = 6.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    LiquidToggle(
                                        checked = row.enabled,
                                        onCheckedChange = { vm.toggle(row.key) },
                                    )
                                }

                                Row(modifier = Modifier.padding(top = 6.dp)) {
                                    Text(
                                        text = "分数 ${row.health.score}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Palette.TextSecondary,
                                        modifier = Modifier.padding(end = 12.dp),
                                    )
                                    Text(
                                        text = "样本 ${row.health.samples}/${SourceHealthRules.HEALTH_WINDOW}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Palette.TextSecondary,
                                        modifier = Modifier.padding(end = 12.dp),
                                    )
                                    Text(
                                        text = "最近 ${outcomeText(row.health)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Palette.TextSecondary,
                                    )
                                }

                                Text(
                                    text = row.health.note,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Palette.TextSecondary,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                                Text(
                                    text = row.key,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Palette.TextSecondary.copy(alpha = 0.72f),
                                    modifier = Modifier.padding(top = 2.dp),
                                )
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
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .height(56.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassBackButton(onClick = onBack, modifier = Modifier.padding(end = 10.dp))
                Text(
                    text = "源状态",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                LiquidGlassButton(
                    onClick = { vm.reload() },
                    modifier = Modifier.height(40.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp),
                    ) {
                        DyIcon(icon = DyIcons.Refresh, tint = Palette.Brand, size = 15.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "刷新",
                            style = MaterialTheme.typography.labelLarge,
                            color = Palette.Brand,
                        )
                    }
                }
            }
        },
    )
}

private fun outcomeText(r: SourceHealthRules.Row): String = when (r.lastOutcome) {
    SourceHealthRules.Outcome.Ok -> "成功"
    SourceHealthRules.Outcome.SuccessNoData -> "无数据"
    SourceHealthRules.Outcome.Failed -> "失败"
}

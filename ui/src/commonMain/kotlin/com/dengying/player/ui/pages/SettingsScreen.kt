package com.dengying.player.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassClearButton
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.LiquidSegmentedControl
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.components.ThemeAccentOrb
import com.dengying.player.ui.components.formatBytesText
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.prefs.PlaybackPrefs
import com.dengying.player.ui.theme.MotionStyle
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.theme.ThemeAccent
import com.dengying.player.ui.theme.ThemeMode
import com.dengying.player.ui.theme.ThemePrefs

/** 应用设置：外观与主题色选择、长按加速液态分段控制器与下载存储管理。 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    var downloadCount by remember { mutableStateOf(0) }
    var downloadBytes by remember { mutableStateOf(0L) }

    fun refreshStorage() {
        val list = DownloadCenter.snapshot()
        downloadCount = list.size
        downloadBytes = list.sumOf { it.bytes }
    }

    LaunchedEffect(Unit) { refreshStorage() }

    GlassPage(
        modifier = Modifier.fillMaxSize(),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .verticalScroll(rememberScrollState()),
            ) {
                Spacer(Modifier.height(64.dp))

                ThemeAppearanceCard()

                Spacer(Modifier.height(12.dp))

                GlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(22.dp),
                    liquid = false,
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                        Text(
                            text = "播放手势",
                            style = MaterialTheme.typography.titleSmall,
                            color = Palette.TextPrimary,
                        )
                        Text(
                            text = "长按画面任意位置临时加速，松手恢复原速",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextSecondary,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        val speeds = PlaybackPrefs.boostSpeeds
                        LiquidSegmentedControl(
                            items = speeds.map { PlaybackPrefs.labelOf(it) },
                            selectedIndex = speeds.indexOf(PlaybackPrefs.boostSpeed).coerceAtLeast(0),
                            onSelect = { idx -> PlaybackPrefs.selectBoostSpeed(speeds[idx]) },
                            height = 40.dp,
                        )
                    }
                }

                GlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(22.dp),
                    liquid = false,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "下载与存储",
                                style = MaterialTheme.typography.titleSmall,
                                color = Palette.TextPrimary,
                            )
                            Text(
                                text = if (downloadCount == 0) {
                                    "还没有离线下载"
                                } else {
                                    "$downloadCount 个任务 · 已用 ${formatBytesText(downloadBytes)}"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = Palette.TextSecondary,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                        GlassClearButton(
                            text = "清空",
                            enabled = downloadCount > 0,
                            onClick = {
                                DownloadCenter.clearAll()
                                refreshStorage()
                            },
                        )
                    }
                }

                Spacer(Modifier.height(24.dp))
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
                    text = "设置",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.TextPrimary,
                )
            }
        },
    )
}

@Composable
private fun ThemeAppearanceCard() {
    val currentAccent = ThemePrefs.accent
    val rows = remember { ThemeAccent.entries.chunked(3) }

    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(22.dp),
        liquid = false,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "主题色",
                    style = MaterialTheme.typography.titleSmall,
                    color = Palette.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .background(Palette.AccentSoft, CapsuleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = currentAccent.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.Brand,
                    )
                }
            }
            Text(
                text = "实时应用于导航透镜、开关、按钮与播放器控件，深浅主题自动适配",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextSecondary,
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.height(14.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowItems.forEach { accent ->
                            val selected = accent == currentAccent
                            val tileBg by animateColorAsState(
                                targetValue = if (selected) {
                                    Palette.AccentSoft
                                } else {
                                    Palette.SearchBg.copy(alpha = 0.58f)
                                },
                                animationSpec = tween(180),
                                label = "accentTileBg",
                            )
                            val tileBorder by animateColorAsState(
                                targetValue = if (selected) {
                                    Palette.Brand.copy(alpha = 0.55f)
                                } else {
                                    Color.Transparent
                                },
                                animationSpec = tween(180),
                                label = "accentTileBorder",
                            )
                            val tileShape = RoundedCornerShape(16.dp)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable(
                                        pressedScale = 0.94f,
                                        haptic = !selected,
                                        onClick = { ThemePrefs.selectAccent(accent) },
                                    )
                                    .clip(tileShape)
                                    .background(tileBg, tileShape)
                                    .border(1.dp, tileBorder, tileShape)
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                ThemeAccentOrb(
                                    accent = accent,
                                    selected = selected,
                                    size = 30.dp,
                                    onClick = { ThemePrefs.selectAccent(accent) },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = accent.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) Palette.Brand else Palette.TextPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 14.dp),
                thickness = 0.5.dp,
                color = Palette.Divider,
            )

            Text(
                text = "深浅外观",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = Palette.TextPrimary,
            )
            Spacer(Modifier.height(10.dp))
            val modes = ThemeMode.entries
            LiquidSegmentedControl(
                items = modes.map { it.label },
                selectedIndex = modes.indexOf(ThemePrefs.mode).coerceAtLeast(0),
                onSelect = { idx -> ThemePrefs.set(modes[idx]) },
                height = 40.dp,
            )

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 14.dp),
                thickness = 0.5.dp,
                color = Palette.Divider,
            )

            Text(
                text = "灵动光影",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = Palette.TextPrimary,
            )
            Text(
                text = ThemePrefs.motionStyle.description,
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextSecondary,
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.height(10.dp))
            val motionStyles = MotionStyle.entries
            LiquidSegmentedControl(
                items = motionStyles.map { it.label },
                selectedIndex = motionStyles.indexOf(ThemePrefs.motionStyle).coerceAtLeast(0),
                onSelect = { idx -> ThemePrefs.selectMotionStyle(motionStyles[idx]) },
                height = 40.dp,
            )
        }
    }
}

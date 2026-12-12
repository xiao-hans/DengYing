package com.dengying.player.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.data.download.groupDownloads
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.ui.account.AhAuth
import com.dengying.player.ui.components.DyIcon
import com.dengying.player.ui.components.DyIcons
import com.dengying.player.ui.components.GlassChip
import com.dengying.player.ui.components.GlassCircleButton
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.LiquidSegmentedControl
import com.dengying.player.ui.components.PosterDecoder
import com.dengying.player.ui.components.PosterFetch
import com.dengying.player.ui.components.formatBytesText
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.theme.ThemeMode
import com.dengying.player.ui.theme.ThemePrefs
import com.dengying.player.ui.update.UpdateCheckState
import com.dengying.player.ui.update.UpdateNoticeController
import kotlinx.coroutines.launch

/**
 * 「我的」窗格：Apple HIG 分组卡片 + 液态主题分段控制器。
 */
@Composable
fun MineScreen(
    onOpenFavorites: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSourceStatus: () -> Unit,
    onOpenLiveChannels: () -> Unit,
    onOpenLogin: () -> Unit,
    topPadding: Dp,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val deps = remember { UiDepsHolder.get() }
    var loggedIn by remember { mutableStateOf(AhAuth.isLoggedIn()) }
    var userName by remember { mutableStateOf(AhAuth.nickname()) }
    var avatarUrl by remember { mutableStateOf(AhAuth.avatarUrl()) }
    var favCount by remember { mutableStateOf(0) }
    var histCount by remember { mutableStateOf(0) }
    var downloadCount by remember { mutableStateOf(0) }
    var downloadBytes by remember { mutableStateOf(0L) }
    val backStackEntry = androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current
        as? androidx.navigation.NavBackStackEntry

    fun refreshCounts() {
        scope.launch {
            val d = UiDepsHolder.get()
            favCount = d.store.getFavorites().size
            histCount = d.store.getHistory().size
        }
    }

    fun refreshDownloads() {
        val list = DownloadCenter.snapshot()
        downloadCount = list.size
        downloadBytes = list.sumOf { it.bytes }
    }

    LaunchedEffect(Unit) {
        refreshCounts()
        refreshDownloads()
    }
    LaunchedEffect(Unit) { UpdateNoticeController.refresh(deps) }

    DisposableEffect(backStackEntry) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                loggedIn = AhAuth.isLoggedIn()
                userName = AhAuth.nickname()
                avatarUrl = AhAuth.avatarUrl()
                refreshCounts()
                refreshDownloads()
                if (AhAuth.needsProfile()) {
                    scope.launch {
                        if (AhAuth.refreshProfile()) {
                            loggedIn = AhAuth.isLoggedIn()
                            userName = AhAuth.nickname()
                            avatarUrl = AhAuth.avatarUrl()
                        }
                    }
                }
            }
        }
        backStackEntry?.lifecycle?.addObserver(observer)
        onDispose { backStackEntry?.lifecycle?.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = topPadding, bottom = bottomPadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "我的",
                style = MaterialTheme.typography.headlineSmall,
                color = Palette.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            GlassCircleButton(
                icon = DyIcons.Settings,
                contentDescription = "设置",
                onClick = onOpenSettings,
                iconSize = 20.dp,
            )
        }
        Spacer(Modifier.height(10.dp))

        GlassSurface(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .then(
                    if (!loggedIn) {
                        Modifier.tactileClickable(pressedScale = 0.975f, onClick = onOpenLogin)
                    } else {
                        Modifier
                    },
                ),
            shape = RoundedCornerShape(24.dp),
            liquid = false,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(if (loggedIn) Palette.Brand else Palette.AccentSoft)
                        .border(1.5.dp, Palette.Brand.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (avatarUrl.isNotBlank()) {
                        RemoteAvatar(url = avatarUrl, modifier = Modifier.fillMaxSize())
                    }
                    if (avatarUrl.isBlank() && loggedIn && userName.isNotBlank()) {
                        Text(
                            text = userName.trim().firstOrNull()?.uppercase() ?: "",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Palette.OnBrand,
                        )
                    }
                    if (avatarUrl.isBlank() && !(loggedIn && userName.isNotBlank())) {
                        DyIcon(icon = DyIcons.Person, tint = Palette.Brand, size = 26.dp)
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (loggedIn) userName else "灯影观众",
                        style = MaterialTheme.typography.titleMedium,
                        color = Palette.TextPrimary,
                    )
                    Text(
                        text = if (loggedIn) "已登录" else "无广告 · 本地观影（可选登录同步）",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextSecondary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (loggedIn) {
                    GlassChip(
                        text = "退出",
                        quiet = true,
                        onClick = {
                            AhAuth.logout()
                            loggedIn = false
                            userName = ""
                            avatarUrl = ""
                        },
                    )
                } else {
                    GlassChip(text = "登录", selected = true, accentSelected = true, onClick = onOpenLogin)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MineMetricCard(
                count = favCount,
                label = "收藏",
                icon = DyIcons.Star,
                onClick = onOpenFavorites,
                modifier = Modifier.weight(1f),
            )
            MineMetricCard(
                count = histCount,
                label = "观看历史",
                icon = DyIcons.History,
                onClick = onOpenHistory,
                modifier = Modifier.weight(1f),
            )
        }

        GlassSurface(
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            liquid = false,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text(
                    text = "外观主题",
                    style = MaterialTheme.typography.bodyLarge,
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
            }
        }

        val updateChecking = UpdateNoticeController.state == UpdateCheckState.Checking
        val downloadSubtitle = run {
            val items = DownloadCenter.snapshot()
            val groupCount = groupDownloads(items).size
            if (downloadCount == 0) {
                "离线保存的剧集会出现在这里"
            } else {
                "$groupCount 部影片 · $downloadCount 个任务 · ${formatBytesText(downloadBytes)}"
            }
        }
        GlassSurface(
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            liquid = false,
        ) {
            Column(Modifier.fillMaxWidth()) {
                MineGroupRow(
                    icon = DyIcons.Download,
                    title = "我的下载",
                    subtitle = downloadSubtitle,
                    onClick = onOpenDownloads,
                )
                MineGroupDivider()
                MineGroupRow(
                    icon = DyIcons.Play,
                    title = "直播频道",
                    subtitle = "电视台与公开直播",
                    onClick = onOpenLiveChannels,
                )
                MineGroupDivider()
                MineGroupRow(
                    icon = DyIcons.Grid,
                    title = "源状态",
                    subtitle = "影片源启用开关与健康探测",
                    onClick = onOpenSourceStatus,
                )
                MineGroupDivider()
                MineGroupRow(
                    icon = DyIcons.Refresh,
                    title = "检查更新",
                    subtitle = UpdateNoticeController.statusText(deps),
                    enabled = !updateChecking,
                    onClick = { scope.launch { UpdateNoticeController.manualCheck(deps) } },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun MineMetricCard(
    count: Int,
    label: String,
    icon: DyIcon,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        modifier = modifier
            .height(82.dp)
            .tactileClickable(pressedScale = 0.96f, haptic = true, onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        liquid = false,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.AccentSoft),
                contentAlignment = Alignment.Center,
            ) {
                DyIcon(icon = icon, tint = Palette.Brand, size = 19.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = "$count",
                    style = MaterialTheme.typography.titleLarge,
                    color = Palette.TextPrimary,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun MineGroupRow(
    icon: DyIcon,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .tactileClickable(enabled = enabled, pressedScale = 0.98f, haptic = true, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(Palette.AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            DyIcon(icon = icon, tint = Palette.Brand, size = 18.dp, contentDescription = title)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = Palette.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextSecondary,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        DyIcon(
            icon = DyIcons.ArrowForward,
            tint = Palette.TextSecondary.copy(alpha = 0.7f),
            size = 18.dp,
        )
    }
}

@Composable
private fun MineGroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 64.dp, end = 16.dp),
        thickness = 0.5.dp,
        color = Palette.Divider,
    )
}

@Composable
private fun RemoteAvatar(url: String, modifier: Modifier = Modifier) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url) {
        bitmap = try {
            val bytes = PosterFetch.fetch(url)
            if (bytes == null || bytes.isEmpty()) null else PosterDecoder.decode(bytes)
        } catch (_: Exception) {
            null
        }
    }
    val b = bitmap ?: return
    Image(
        bitmap = b,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier,
    )
}

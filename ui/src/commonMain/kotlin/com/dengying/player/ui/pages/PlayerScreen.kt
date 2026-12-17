package com.dengying.player.ui.pages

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dengying.player.playback.cast.CastDevice
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.InlinePlayer
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.platform.VideoSurface
import com.dengying.player.ui.platform.shouldRevealVideoSurface
import com.dengying.player.ui.platform.videoSurfaceIsBelowCompose
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.viewmodel.PlayerViewModel

@Composable
fun PlayerScreen(
    params: PlayerViewModel.PlayerParams,
    onBack: () -> Unit,
    fullscreen: com.dengying.player.ui.platform.FullscreenState,
) {
    val vm: PlayerViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        key = "player_${params.source}_${params.vodId}_${params.episodeIndex}",
    ) {
        val deps = com.dengying.player.ui.UiDepsHolder.get()
        PlayerViewModel(
            params = params,
            repo = deps.sources,
            store = deps.store,
            engineHost = deps.engineHost,
            isDebug = deps.isDebug,
            castController = deps.castController,
        )
    }
    val s = vm.state

    PlatformBackHandler {
        if (s.showCastSheet) {
            vm.dismissCastSheet()
        } else {
            onBack()
        }
    }

    DisposableEffect(Unit) {
        val host = com.dengying.player.ui.UiDepsHolder.get().engineHost
        host.surfaceActive()
        host.setHandoffInProgress(false)
        com.dengying.player.ui.viewmodel.PlayerRouteHandoff.confirm()
        fullscreen.enter(landscape = true)
        onDispose {
            host.surfaceInactive()
            host.setHandoffInProgress(false)
        }
    }

    var surfaceBound by remember { mutableStateOf(false) }
    val revealVideoSurface = shouldRevealVideoSurface(
        videoBelowCompose = videoSurfaceIsBelowCompose,
        surfaceBound = surfaceBound,
        prepared = s.prepared,
        buffering = s.buffering,
        hasError = s.errMsg.isNotEmpty(),
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (revealVideoSurface) Color.Transparent else Color.Black),
    ) {
        key(s.curEpIndex) {
            VideoSurface(
                engine = vm.engine,
                modifier = Modifier.fillMaxSize(),
                zoomMode = vm.zoomMode,
                onBind = { bound ->
                    com.dengying.player.player.PlaybackProbe.note(
                        "view-bind",
                        "engine=${vm.engine != null} boundPlayer=$bound",
                    )
                    surfaceBound = bound
                },
            )
        }

        when {
            s.errMsg.isNotEmpty() -> {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = s.errMsg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                        Row(modifier = Modifier.padding(top = 16.dp)) {
                            ActionChip("重试") { vm.retry() }
                            Spacer(Modifier.width(12.dp))
                            ActionChip("返回") { onBack() }
                        }
                    }
                }
            }

            s.buffering || !s.prepared -> {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp)
                        if (s.status.isNotEmpty()) {
                            Text(
                                text = s.status,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        if (s.errMsg.isEmpty()) {
            InlinePlayer(
                engine = vm.engine,
                title = s.title,
                episodeName = params.episodeName,
                episodeIndex = s.curEpIndex,
                episodeCount = params.epNames.size,
                isPlaying = s.isPlaying,
                curTime = if (s.dragging) s.dragValue else s.curTime,
                totalTime = s.totalTime,
                buffering = s.buffering,
                errMsg = s.errMsg,
                status = s.status,
                active = true,
                canPrev = vm.hasEp(-1),
                canNext = vm.hasEp(1),
                onTogglePlay = { vm.togglePlay() },
                onSeek = { pos -> vm.onDrag(pos); vm.onDragEnd() },
                onPrev = { vm.switchEpisode(-1) },
                onNext = { vm.switchEpisode(1) },
                fullscreen = true,
                onEnterFullscreen = {
                    val portraitVideo = s.videoW > 0 && s.videoH > 0 && s.videoW < s.videoH
                    fullscreen.enter(landscape = !portraitVideo)
                    vm.scheduleHide()
                },
                onExitFullscreen = { onBack() },
                speed = s.speed,
                onSpeedChange = { vm.setSpeed(it) },
                onBoostStart = { vm.beginBoost() },
                onBoostEnd = { vm.endBoost() },
                onCast = { vm.onCastClick() },
                live = params.live,
                zoomMode = vm.zoomMode,
                onZoomModeChange = { vm.cycleZoomMode() },
                controlSizeDp = LocalAdaptiveSpec.current.fullscreenPrimaryDp,
                progressHeightDp = 20f,
                progressThumbDp = 9f,
                fillContainer = true,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (s.noticeMsg.isNotEmpty() && s.errMsg.isEmpty()) {
            Text(
                text = s.noticeMsg,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .background(Color(0xB80B0E16), CapsuleShape)
                    .border(0.6.dp, Color.White.copy(alpha = 0.24f), CapsuleShape)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else if (s.castMsg.isNotEmpty() && s.errMsg.isEmpty() && !s.showCastSheet) {
            Text(
                text = s.castMsg,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .background(Color(0xB80B0E16), CapsuleShape)
                    .border(0.6.dp, Color.White.copy(alpha = 0.24f), CapsuleShape)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        if (s.showCastSheet) {
            CastDeviceSheet(
                devices = s.castDevices,
                message = s.castMsg,
                discoveryTimedOut = s.castDiscoveryTimedOut,
                onSelect = { vm.onCastDeviceSelected(it) },
                onRetry = { vm.onCastClick() },
                onDismiss = { vm.dismissCastSheet() },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ActionChip(text: String, primary: Boolean = false, onClick: () -> Unit) {
    val bg = if (primary) Palette.CinemaAccent else Color.White.copy(alpha = 0.14f)
    val fg = if (primary) Palette.OnCinemaAccent else Color.White
    Box(
        modifier = Modifier
            .tactileClickable(pressedScale = 0.94f, haptic = true, onClick = onClick)
            .clip(CapsuleShape)
            .background(bg, CapsuleShape)
            .border(
                width = 0.6.dp,
                color = if (primary) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.26f),
                shape = CapsuleShape,
            )
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = fg)
    }
}

/**
 * 投屏设备选择面板，支持设备发现状态展示与设备切换。
 *
 * 列表为空时显示搜索中提示，若 [discoveryTimedOut] 为真则展示未找到提示与重试引导；点击设备行触发 `onCastDeviceSelected`，右上角操作用于重新搜索，关闭面板不会中断已有投屏会话。
 */
@Composable
private fun CastDeviceSheet(
    devices: List<CastDevice>,
    message: String,
    discoveryTimedOut: Boolean,
    onSelect: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetShape = RoundedCornerShape(28.dp)
    val sheetRim = Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.10f)),
    )
    Box(
        modifier = modifier.background(Color.Black.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 420.dp)
                .clip(sheetShape)
                .background(Color(0xE812151F), sheetShape)
                .border(0.75.dp, sheetRim, sheetShape)
                .padding(horizontal = 22.dp, vertical = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "选择投屏设备",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "关闭",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            if (devices.isEmpty()) {
                Text(
                    text = if (discoveryTimedOut) "未找到投屏设备" else "正在搜索设备…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    text = "请确保手机与电视连接在同一个 Wi-Fi",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (discoveryTimedOut) {
                    Text(
                        text = "确认电视已开启投屏/多屏互动功能后点『重新搜索』",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    devices.forEach { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(device.id) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (message.isNotEmpty()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            Row(modifier = Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionChip("重新搜索", primary = true) { onRetry() }
                ActionChip("关闭") { onDismiss() }
            }
        }
    }
}

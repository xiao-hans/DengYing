package com.dengying.player.ui.pages

import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.components.InlinePlayer
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.platform.VideoSurface
import com.dengying.player.ui.platform.rememberIsLandscape
import com.dengying.player.ui.platform.shouldRevealVideoSurface
import com.dengying.player.ui.platform.videoSurfaceIsBelowCompose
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

    PlatformBackHandler { onBack() }

    DisposableEffect(Unit) {
        com.dengying.player.ui.UiDepsHolder.get().engineHost.surfaceActive()
        fullscreen.enter(landscape = true)
        onDispose {
            com.dengying.player.ui.UiDepsHolder.get().engineHost.surfaceInactive()
        }
    }

    val isLandscape = rememberIsLandscape()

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

        if (s.noticeMsg.isNotEmpty() && s.errMsg.isEmpty()) {
            Text(
                text = s.noticeMsg,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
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
                fullscreen = isLandscape,
                onEnterFullscreen = {
                    val portraitVideo = s.videoW > 0 && s.videoH > 0 && s.videoW < s.videoH
                    fullscreen.enter(landscape = !portraitVideo)
                    vm.scheduleHide()
                },
                onExitFullscreen = {
                    fullscreen.exit()
                    vm.scheduleHide()
                },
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
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ActionChip(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = Color.White)
    }
}

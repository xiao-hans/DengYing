package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import com.dengying.player.ui.platform.VideoSurface
import com.dengying.player.ui.platform.VideoZoomMode
import com.dengying.player.ui.theme.Glass
import com.dengying.player.domain.playback.GestureRules
import com.dengying.player.domain.playback.SeekPreview
import com.dengying.player.player.PlayerEngine
import com.dengying.player.ui.platform.rememberBrightnessController
import com.dengying.player.ui.platform.rememberVolumeController
import com.dengying.player.ui.prefs.PlaybackPrefs
import com.dengying.player.ui.layout.AdaptiveSpec
import com.dengying.player.ui.theme.Palette

/**
 * 详情页内嵌播放器组件，兼作全屏形态的统一视图宿主。
 *
 * 未选剧集时常驻占位提示，内嵌态控制栏仅保留进度条、上下集、暂停与全屏键，且手机与平板采用同一版式；组件本身不创建或释放引擎，而是与全屏页共享 `PlaybackEngineHolder` 中的同一引擎实例并由 `PlaybackSession` 管理生命周期。
 */
@Composable
fun InlinePlayer(
    engine: PlayerEngine?,
    title: String,
    isPlaying: Boolean,
    curTime: Long,
    totalTime: Long,
    buffering: Boolean,
    errMsg: String,
    /** 进行中的状态文案（如"正在换源…"）。有它就必须让用户看见，不能静默等待。 */
    status: String = "",
    /** 播放会话是否已激活；为 true 且引擎尚在解析或未挂接时直接显示缓冲态，避免闪现空态占位。 */
    active: Boolean = false,
    /** 页面退出过渡期间置为 true，仅保留黑底并抑制占位图形绘制以防止转场闪烁。 */
    hidden: Boolean = false,
    /** 上/下一集是否可切；false 时按钮置灰（首集/末集）。 */
    canPrev: Boolean = false,
    canNext: Boolean = false,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onPrev: () -> Unit = {},
    onNext: () -> Unit = {},
    onEnterFullscreen: () -> Unit,
    /** 是否处于全屏形态；仅切换宿主铺满布局与退出全屏按钮语义，不重建 `VideoSurface` 渲染面或触碰引擎。 */
    fullscreen: Boolean = false,
    /** 全屏形态下「退出全屏」键的回调；由调用方与平台方向/系统栏成对处理。 */
    onExitFullscreen: () -> Unit = {},
    /** 当前播放倍速，仅作用于全屏形态控制面板，不影响精简内嵌态控制栏。 */
    speed: Float = 1.0f,
    /** 倍速选择回调；调用方负责写会话速度并回填状态（`DetailViewModel.setInlineSpeed`）。 */
    onSpeedChange: (Float) -> Unit = {},
    /**
     * 全屏形态「选集」文字键回调；null = 不显示。
     *
     * 只由详情页内嵌全屏提供：内嵌播放器的其它调用方（首页/发现页预览）没有集数抽屉。
     */
    onOpenEpisodes: (() -> Unit)? = null,
    /** 长按画面任意位置开始临时加速；由调用方保存原倍速。 */
    onBoostStart: () -> Unit = {},
    /** 松手 / 手势取消 / 离开页面时恢复原倍速。 */
    onBoostEnd: () -> Unit = {},
    /** 全屏形态右上角投屏按钮回调，为 null 时隐藏；调用方通过升级跳转至播放页复用投屏状态机。 */
    onCast: (() -> Unit)? = null,
    /** 直播会话：隐藏暂停/上下集/时间，左下显示 LIVE，点击画面不切换播放态。 */
    live: Boolean = false,
    /** 正在解析新集/切流中：卸载旧视频渲染面，防止上一集继续显示在加载动画下方。 */
    resolving: Boolean = false,
    /** 影视名与集名分开传入；旧调用未传时回退到 title。 */
    episodeName: String = "",
    /** 当前剧集下标，与片名、集名共同作为渲染面重组 key，确保切集重建表面而换链不误重建。 */
    episodeIndex: Int = 0,
    episodeCount: Int = 0,
    /** 当前画面缩放；默认 FIT 不影响既有调用。 */
    zoomMode: VideoZoomMode = VideoZoomMode.FIT,
    onZoomModeChange: (VideoZoomMode) -> Unit = {},
    /** 控件尺寸由外层按宽度档传入；InlinePlayer 自身不读取断点。 */
    controlSizeDp: Float = 34f,
    progressHeightDp: Float = 20f,
    progressThumbDp: Float = 9f,
    /** 可选：影片海报地址（内存 PosterCache 命中时供拖动进度预览浮卡呈现剧照画框）。 */
    posterUrl: String = "",
    /** 由外层容器显式驱动尺寸（单实例内嵌↔全屏连续变形时置 true，避免 16:9 强约束抢布局）。 */
    fillContainer: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var dragValue by remember { mutableLongStateOf(0L) }
    var dragStartMs by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var scrubTiltDeg by remember { mutableFloatStateOf(0f) }
    var speedSheet by remember { mutableStateOf(false) }
    var zoomSheet by remember { mutableStateOf(false) }
    var boosting by remember { mutableStateOf(false) }

    var doubleTapZone by remember { mutableStateOf<DoubleTapZone?>(null) }
    var doubleTapAccumSec by remember { mutableIntStateOf(0) }
    var doubleTapTick by remember { mutableIntStateOf(0) }
    var playPausePulseVisible by remember { mutableStateOf(false) }
    var playPausePulsePlaying by remember { mutableStateOf(true) }
    var playPausePulseTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(doubleTapTick) {
        if (doubleTapTick > 0) {
            delay(720)
            doubleTapZone = null
            doubleTapAccumSec = 0
        }
    }
    LaunchedEffect(playPausePulseTick) {
        if (playPausePulseTick > 0) {
            playPausePulseVisible = true
            delay(460)
            playPausePulseVisible = false
        }
    }

    var viewWidthPx by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    var seeking by remember { mutableStateOf(false) }
    var seekStartMs by remember { mutableLongStateOf(0L) }
    var seekTargetMs by remember { mutableLongStateOf(0L) }

    val brightnessCtl = rememberBrightnessController()
    val volumeCtl = rememberVolumeController()
    var viewHeightPx by androidx.compose.runtime.mutableFloatStateOf(1f)
    val liveFullscreen by androidx.compose.runtime.rememberUpdatedState(fullscreen)

    var adjustInfo by remember { mutableStateOf<GestureAdjust?>(null) }
    var adjustVisible by remember { mutableStateOf(false) }
    var adjustActive by remember { mutableStateOf(false) }
    var adjustHideTick by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(adjustHideTick) {
        if (adjustHideTick > 0) {
            kotlinx.coroutines.delay(800)
            if (!adjustActive) adjustVisible = false
        }
    }

    DisposableEffect(Unit) {
        onDispose { if (boosting) onBoostEnd() }
    }

    androidx.compose.runtime.DisposableEffect(fullscreen, brightnessCtl) {
        onDispose { if (fullscreen) brightnessCtl?.restore() }
    }

    var pendingSeekMs by remember { mutableLongStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(pendingSeekMs) {
        if (pendingSeekMs > 0L) {
            kotlinx.coroutines.delay(4000)
            pendingSeekMs = 0L
        }
    }

    val liveCurTime by rememberUpdatedState(curTime)
    val liveTotalTime by rememberUpdatedState(totalTime)
    val liveLive by rememberUpdatedState(live)
    val liveIsPlaying by rememberUpdatedState(isPlaying)
    val liveOnSeek by rememberUpdatedState(onSeek)
    val liveOnTogglePlay by rememberUpdatedState(onTogglePlay)
    val liveOnBoostStart by rememberUpdatedState(onBoostStart)
    val liveOnBoostEnd by rememberUpdatedState(onBoostEnd)
    val gestureHaptics = LocalHapticFeedback.current

    var controlsVisible by remember { mutableStateOf(true) }
    var userHiddenControls by remember { mutableStateOf(false) }
    LaunchedEffect(
        controlsVisible,
        isPlaying,
        buffering,
        dragging,
        seeking,
        errMsg,
        speedSheet,
        zoomSheet,
        userHiddenControls,
    ) {
        if (!shouldAutoHideControls(
                playing = isPlaying,
                buffering = buffering,
                dragging = dragging,
                seeking = seeking,
                hasError = errMsg.isNotEmpty(),
                dropdownOpen = speedSheet || zoomSheet,
            )
        ) {
            if (!userHiddenControls) controlsVisible = true
            return@LaunchedEffect
        }
        if (!controlsVisible) return@LaunchedEffect
        delay(3000)
        controlsVisible = false
    }

    androidx.compose.runtime.LaunchedEffect(seeking) {
        if (seeking) controlsVisible = true
    }

    Box(
        modifier = modifier
            .then(
                if (fullscreen || fillContainer) Modifier.fillMaxSize()
                else Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            )
            .background(Color.Black)
            .onSizeChanged {
                viewWidthPx = it.width.toFloat().coerceAtLeast(1f)
                viewHeightPx = it.height.toFloat().coerceAtLeast(1f)
            }
            .pointerInput(Unit) {
                var totalX = 0f
                var totalY = 0f
                var startX = 0f
                var mode = 0
                var brightBase = 0f
                var volBase = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        totalX = 0f
                        totalY = 0f
                        startX = offset.x
                        mode = 0
                    },
                    onDrag = { change, dragAmount ->
                        totalX += dragAmount.x
                        totalY += dragAmount.y
                        if (mode == 0) {
                            when (GestureRules.decide(
                                totalX = totalX,
                                totalY = totalY,
                                startX = startX,
                                viewWidth = viewWidthPx,
                                brightnessAvailable = brightnessCtl != null,
                            )) {
                                GestureRules.Action.Undecided -> Unit
                                GestureRules.Action.Seek -> {
                                    if (liveLive) {
                                        change.consume()
                                        mode = -1
                                    } else {
                                        change.consume()
                                        mode = 1
                                        seekStartMs = liveCurTime
                                        seekTargetMs = liveCurTime
                                        seeking = true
                                    }
                                }
                                GestureRules.Action.Brightness -> {
                                    if (liveFullscreen && brightnessCtl != null) {
                                        change.consume()
                                        mode = 2
                                        brightBase = brightnessCtl.current()
                                        adjustInfo = GestureAdjust(2, brightBase)
                                        adjustVisible = true
                                        adjustActive = true
                                    } else {
                                        mode = -1
                                    }
                                }
                                GestureRules.Action.Volume -> {
                                    if (liveFullscreen && volumeCtl != null) {
                                        change.consume()
                                        mode = 3
                                        volBase = volumeCtl.currentFraction()
                                        adjustInfo = GestureAdjust(3, volBase)
                                        adjustVisible = true
                                        adjustActive = true
                                    } else {
                                        mode = -1
                                    }
                                }
                                GestureRules.Action.Discard -> {
                                    mode = -1
                                }
                            }
                        }
                        when (mode) {
                            1 -> {
                                change.consume()
                                seekTargetMs = SeekPreview.targetOf(
                                    fromMs = seekStartMs,
                                    deltaX = totalX,
                                    viewWidth = viewWidthPx,
                                    totalMs = liveTotalTime,
                                )
                            }
                            2 -> adjustInfo = GestureAdjust(
                                2,
                                brightnessCtl!!.adjust(brightBase, -totalY / viewHeightPx),
                            )
                            3 -> adjustInfo = GestureAdjust(
                                3,
                                volumeCtl?.adjust(volBase, -totalY / viewHeightPx) ?: volBase,
                            )
                        }
                    },
                    onDragEnd = {
                        when (mode) {
                            1 -> {
                                pendingSeekMs = seekTargetMs
                                liveOnSeek(seekTargetMs)
                                seeking = false
                            }
                            2, 3 -> {
                                adjustActive = false
                                adjustHideTick++
                            }
                        }
                    },
                    onDragCancel = {
                        if (mode == 1) {
                            seeking = false
                            seekTargetMs = seekStartMs
                        } else if (mode == 2 || mode == 3) {
                            adjustActive = false
                            adjustHideTick++
                        }
                    },                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        val t = resolveSurfaceTap(zoomOpen = zoomSheet, speedOpen = speedSheet)
                        zoomSheet = t.zoomOpen
                        speedSheet = t.speedOpen
                        when (t.controls) {
                            ControlsAction.Hide -> {
                                userHiddenControls = true
                                controlsVisible = false
                            }
                            ControlsAction.Toggle -> {
                                val next = !controlsVisible
                                controlsVisible = next
                                userHiddenControls = !next
                            }
                        }
                    },
                    onDoubleTap = { offset ->
                        if (liveLive) return@detectTapGestures
                        when (val zone = resolveDoubleTapZone(offset.x, viewWidthPx)) {
                            DoubleTapZone.TogglePlay -> {
                                playPausePulsePlaying = !liveIsPlaying
                                playPausePulseTick++
                                gestureHaptics.tick()
                                liveOnTogglePlay()
                            }
                            DoubleTapZone.Rewind, DoubleTapZone.Forward -> {
                                val stepMs = if (zone == DoubleTapZone.Forward) {
                                    DOUBLE_TAP_SEEK_STEP_MS
                                } else {
                                    -DOUBLE_TAP_SEEK_STEP_MS
                                }
                                val baseMs = if (pendingSeekMs > 0L) pendingSeekMs else liveCurTime
                                val targetMs = computeDoubleTapSeekTarget(
                                    baseMs = baseMs,
                                    deltaMs = stepMs,
                                    totalMs = liveTotalTime,
                                )
                                doubleTapAccumSec = if (doubleTapZone == zone) doubleTapAccumSec + 10 else 10
                                doubleTapZone = zone
                                doubleTapTick++
                                pendingSeekMs = targetMs
                                gestureHaptics.tick()
                                liveOnSeek(targetMs)
                            }
                        }
                    },
                    onLongPress = {
                        if (!boosting) {
                            boosting = true
                            liveOnBoostStart()
                        }
                    },
                    onPress = {
                        tryAwaitRelease()
                        if (boosting) {
                            boosting = false
                            liveOnBoostEnd()
                        }
                    },
                )
            },
    ) {
        if (shouldMountVideoSurface(hidden = hidden, hasEngine = engine != null, resolving = resolving)) {
            key(engine, title, episodeName, episodeIndex) {
                VideoSurface(
                    engine = engine,
                    modifier = Modifier.fillMaxSize(),
                    zoomMode = zoomMode,
                )
            }
        }

        if (hidden) {
            return@Box
        }

        if (errMsg.isNotEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    text = errMsg,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            return@Box
        }

        if (engine == null && !active) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                DyIcon(
                    icon = DyIcons.Play,
                    tint = Color.White.copy(alpha = 0.5f),
                    size = 32.dp,
                )
                Text(
                    text = "选择下方剧集开始播放",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            return@Box
        }

        if (shouldShowLoadingOverlay(
                buffering = buffering,
                totalTime = totalTime,
                isPlaying = isPlaying,
                live = live,
                status = status,
            )
        ) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    if (status.isNotEmpty()) {
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }

        DoubleTapSeekOverlay(
            zone = doubleTapZone,
            accumSeconds = doubleTapAccumSec,
            modifier = Modifier.fillMaxSize(),
        )
        CenterPlayPausePulse(
            visible = playPausePulseVisible,
            playing = playPausePulsePlaying,
            modifier = Modifier.align(Alignment.Center),
        )

        val previewActive = (seeking || dragging) && !live
        val previewFromMs = if (dragging) dragStartMs else seekStartMs
        val previewTargetMs = if (dragging) dragValue else seekTargetMs
        val previewFraction = if (totalTime > 0L) {
            (previewTargetMs.toFloat() / totalTime.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        if (dragging) {
            val density = LocalDensity.current
            val cardWidthPx = with(density) { 152.dp.toPx() }
            val padPx = with(density) { 12.dp.toPx() }
            val usableW = (viewWidthPx - cardWidthPx - padPx * 2f).coerceAtLeast(0f)
            val offsetX = (padPx + usableW * previewFraction).roundToInt()
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = if (fullscreen) 56.dp else 48.dp)
                    .offset { IntOffset(offsetX, 0) },
            ) {
                SeekPreviewBubble(
                    visible = true,
                    fromMs = previewFromMs,
                    targetMs = previewTargetMs,
                    totalMs = totalTime,
                    posterUrl = posterUrl,
                    title = title,
                    tiltDeg = scrubTiltDeg,
                    compact = !fullscreen && viewHeightPx < 360f,
                )
            }
        } else {
            SeekPreviewBubble(
                visible = previewActive,
                fromMs = previewFromMs,
                targetMs = previewTargetMs,
                totalMs = totalTime,
                posterUrl = posterUrl,
                title = title,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        val boostHaptics = LocalHapticFeedback.current
        LaunchedEffect(boosting) {
            if (boosting) boostHaptics.confirm()
        }
        AnimatedVisibility(
            visible = boosting,
            enter = fadeIn(tween(150, easing = DyMotion.FluidEase)) +
                scaleIn(spring(dampingRatio = 0.78f, stiffness = 460f), initialScale = 0.88f),
            exit = fadeOut(tween(140, easing = DyMotion.ExitEase)) +
                scaleOut(tween(140), targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp),
        ) {
            val cinemaAccent = Palette.CinemaAccent
            Text(
                text = "${PlaybackPrefs.labelOf(PlaybackPrefs.boostSpeed)} 加速中",
                style = MaterialTheme.typography.labelMedium,
                color = cinemaAccent,
                modifier = Modifier
                    .background(Color(0xB80B0E16), CapsuleShape)
                    .border(0.6.dp, cinemaAccent.copy(alpha = 0.42f), CapsuleShape)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }

        AnimatedVisibility(
            visible = adjustVisible && adjustInfo != null,
            enter = fadeIn(tween(120, easing = DyMotion.FluidEase)) +
                scaleIn(tween(140, easing = DyMotion.FluidEase), initialScale = 0.92f),
            exit = fadeOut(tween(160, easing = DyMotion.ExitEase)) +
                scaleOut(tween(160), targetScale = 0.95f),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val info = adjustInfo ?: return@AnimatedVisibility
            GlassSurface(
                shape = RoundedCornerShape(24.dp),
                fill = Glass.DarkFill,
                elevation = 0.dp,
            ) {
                Text(
                    text = "${if (info.kind == 2) "亮度" else "音量"} " +
                        "${(info.value * 100).toInt().coerceIn(0, 100)}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }

        val duration = if (totalTime > 0) totalTime else 1L
        val adopt = pendingSeekMs <= 0L ||
            SeekPreview.shouldAdoptEnginePosition(curTime, pendingSeekMs)
        val shown = when {
            dragging -> dragValue
            seeking -> seekTargetMs
            adopt -> curTime
            else -> pendingSeekMs
        }
        androidx.compose.runtime.LaunchedEffect(adopt) {
            if (adopt && pendingSeekMs > 0L) pendingSeekMs = 0L
        }
        val fraction = (shown.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(tween(200, easing = DyMotion.FluidEase)) +
                slideInVertically(tween(220, easing = DyMotion.FluidEase)) { it / 3 },
            exit = fadeOut(tween(170, easing = DyMotion.ExitEase)) +
                slideOutVertically(tween(170, easing = DyMotion.ExitEase)) { it / 3 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                        ),
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!live) {
                    InlineIconButton(
                        icon = DyIcons.SkipPrevious,
                        label = "上一集",
                        enabled = canPrev,
                        onClick = onPrev,
                        sizeDp = controlSizeDp,
                    )
                    Spacer(Modifier.width(4.dp))
                    InlineIconButton(
                        icon = if (isPlaying) DyIcons.Pause else DyIcons.Play,
                        label = if (isPlaying) "暂停" else "播放",
                        onClick = onTogglePlay,
                        sizeDp = controlSizeDp,
                    )
                    Spacer(Modifier.width(4.dp))
                    InlineIconButton(
                        icon = DyIcons.SkipNext,
                        label = "下一集",
                        enabled = canNext,
                        onClick = onNext,
                        sizeDp = controlSizeDp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                if (live) {
                    Text(
                        text = "LIVE",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.Danger,
                        modifier = Modifier.width(44.dp),
                    )
                } else {
                    Text(
                        text = fmtTime(shown),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.width(44.dp),
                    )
                }
                LiquidProgressSlider(
                    fraction = fraction,
                    enabled = !live,
                    isPlaying = isPlaying && !buffering && !live,
                    onSeekCommit = { ratio ->
                        val target = (duration * ratio).toLong()
                        pendingSeekMs = target
                        onSeek(target)
                    },
                    onScrubbing = { isDragging, ratio ->
                        if (isDragging && !dragging) {
                            dragStartMs = shown
                        }
                        dragging = isDragging
                        if (isDragging) {
                            dragValue = (duration * ratio).toLong()
                        } else {
                            scrubTiltDeg = 0f
                        }
                    },
                    onScrubTilt = { scrubTiltDeg = it },
                    height = progressHeightDp.coerceAtLeast(24f).dp,
                    accentColor = Palette.CinemaAccent,
                    modifier = Modifier.weight(1f),
                )

                Spacer(Modifier.width(6.dp))
                if (!live) {
                    Text(
                        text = if (totalTime > 0) fmtTime(totalTime) else "--:--",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.width(44.dp),
                    )
                }

                if (!live) Spacer(Modifier.width(6.dp))
                if (fullscreen && !live) {
                    Text(
                        text = if (speed == 1.0f) "倍速" else if (speed == 2.0f) "2x" else "${speed}x",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (speed == 1.0f) Color.White else Palette.CinemaAccent,
                        modifier = Modifier
                            .clip(CapsuleShape)
                            .background(Color.White.copy(alpha = 0.12f), CapsuleShape)
                            .border(0.5.dp, Color.White.copy(alpha = 0.22f), CapsuleShape)
                            .clickable {
                                val (nextZoom, nextSpeed) = toggleSpeedSheet(speedSheet, zoomSheet)
                                zoomSheet = nextZoom
                                speedSheet = nextSpeed
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (fullscreen && !live && episodeCount > 1 && onOpenEpisodes != null) {
                    Text(
                        text = "选集",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(CapsuleShape)
                            .background(Color.White.copy(alpha = 0.12f), CapsuleShape)
                            .border(0.5.dp, Color.White.copy(alpha = 0.22f), CapsuleShape)
                            .clickable { onOpenEpisodes!!() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                InlineIconButton(
                    icon = if (fullscreen) DyIcons.FullscreenExit else DyIcons.Fullscreen,
                    label = if (fullscreen) "退出全屏" else "全屏",
                    onClick = if (fullscreen) onExitFullscreen else onEnterFullscreen,
                    sizeDp = controlSizeDp,
                )
            }
        }

        if (fullscreen) {
            FullscreenTopBar(
                controlsVisible = controlsVisible,
                titleText = fullscreenTitleText(title, episodeName, episodeCount, live),
                onExitFullscreen = onExitFullscreen,
                onCast = onCast,
                zoomMode = zoomMode,
                onZoomClick = {
                    val (nextZoom, nextSpeed) = toggleZoomSheet(zoomSheet, speedSheet)
                    zoomSheet = nextZoom
                    speedSheet = nextSpeed
                },
                controlSizeDp = controlSizeDp,
            )

            ZoomSheetPanel(
                visible = zoomSheet && controlsVisible,
                zoomMode = zoomMode,
                onZoomChange = { mode ->
                    onZoomModeChange(mode)
                    zoomSheet = false
                },
                onDismiss = { zoomSheet = false },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 16.dp, top = 56.dp),
            )
            SpeedSheetPanel(
                visible = speedSheet && controlsVisible && !live,
                speed = speed,
                onSpeedChange = onSpeedChange,
                onDismiss = { speedSheet = false },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 64.dp),
            )
        }
    }
}

/** 全屏形态顶部控制栏，包含返回退出全屏与右上角投屏入口；拆分为独立组合函数以控制主 [InlinePlayer] 体积与嵌套深度。 */
@Composable
private fun FullscreenTopBar(
    controlsVisible: Boolean,
    titleText: String,
    onExitFullscreen: () -> Unit,
    onCast: (() -> Unit)?,
    zoomMode: VideoZoomMode,
    onZoomClick: () -> Unit,
    controlSizeDp: Float,
) {
    AnimatedVisibility(
        visible = controlsVisible,
        enter = fadeIn(tween(200, easing = DyMotion.FluidEase)) +
            slideInVertically(tween(220, easing = DyMotion.FluidEase)) { -it / 3 },
        exit = fadeOut(tween(170, easing = DyMotion.ExitEase)) +
            slideOutVertically(tween(170, easing = DyMotion.ExitEase)) { -it / 3 },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                    ),
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InlineIconButton(
                icon = DyIcons.ArrowBack,
                label = "返回",
                onClick = onExitFullscreen,
                sizeDp = controlSizeDp,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = titleText,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${zoomLabel(zoomMode)} ▾",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(Color.White.copy(alpha = 0.14f), CapsuleShape)
                    .border(0.5.dp, Color.White.copy(alpha = 0.24f), CapsuleShape)
                    .clickable(onClick = onZoomClick)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
            if (onCast != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "投屏",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier
                        .clip(CapsuleShape)
                        .background(Color.White.copy(alpha = 0.14f), CapsuleShape)
                        .border(0.5.dp, Color.White.copy(alpha = 0.24f), CapsuleShape)
                        .clickable(onClick = onCast)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** 全屏画面缩放面板：与倍速面板互斥（由调用点的两个布尔状态保证）。 */
@Composable
private fun ZoomSheetPanel(
    visible: Boolean,
    zoomMode: VideoZoomMode,
    onZoomChange: (VideoZoomMode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(160, easing = DyMotion.FluidEase)) +
            scaleIn(
                animationSpec = spring(dampingRatio = 0.80f, stiffness = 480f),
                initialScale = 0.90f,
                transformOrigin = TransformOrigin(0.85f, 0f),
            ),
        exit = fadeOut(tween(130, easing = DyMotion.ExitEase)) +
            scaleOut(
                animationSpec = tween(130),
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(0.85f, 0f),
            ),
        modifier = modifier,
    ) {
        val rim = remember {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.12f)),
            )
        }
        Box(
            modifier = Modifier
                .clip(shape)
                .background(Color(0xDC10131C), shape)
                .border(0.75.dp, rim, shape),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                for (mode in VideoZoomMode.entries) {
                    val active = zoomMode == mode
                    Text(
                        text = zoomLabel(mode),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (active) Palette.CinemaAccent else Color.White,
                        modifier = Modifier
                            .tactileClickable(pressedScale = 0.94f, haptic = true) {
                                onZoomChange(mode)
                                onDismiss()
                            }
                            .padding(horizontal = 22.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedSheetPanel(
    visible: Boolean,
    speed: Float,
    onSpeedChange: (Float) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(160, easing = DyMotion.FluidEase)) +
            scaleIn(
                animationSpec = spring(dampingRatio = 0.80f, stiffness = 480f),
                initialScale = 0.90f,
                transformOrigin = TransformOrigin(0.85f, 1f),
            ),
        exit = fadeOut(tween(130, easing = DyMotion.ExitEase)) +
            scaleOut(
                animationSpec = tween(130),
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(0.85f, 1f),
            ),
        modifier = modifier,
    ) {
        val rim = remember {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.12f)),
            )
        }
        Box(
            modifier = Modifier
                .clip(shape)
                .background(Color(0xDC10131C), shape)
                .border(0.75.dp, rim, shape),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                for (v in SPEED_OPTIONS) {
                    val active = speed == v
                    Text(
                        text = "${if (v == 1.0f) "1.0" else if (v == 2.0f) "2.0" else v.toString()}x",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (active) Palette.CinemaAccent else Color.White,
                        modifier = Modifier
                            .tactileClickable(pressedScale = 0.94f, haptic = true) {
                                onSpeedChange(v)
                                onDismiss()
                            }
                            .padding(horizontal = 22.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

/** 全屏内嵌形态支持的倍速选项列表，与播放页倍速面板保持一致。 */
private val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/** 左右分区双击快进与快退的液态涟漪提示浮层，分别在左右侧显示方向光晕与累加秒数，避免遮挡主画面。 */
@Composable
private fun DoubleTapSeekOverlay(
    zone: DoubleTapZone?,
    accumSeconds: Int,
    modifier: Modifier = Modifier,
) {
    val accent = Palette.CinemaAccent
    Box(modifier = modifier) {
        AnimatedVisibility(
            visible = zone == DoubleTapZone.Rewind && accumSeconds > 0,
            enter = fadeIn(tween(110, easing = DyMotion.FluidEase)) +
                scaleIn(spring(dampingRatio = 0.78f, stiffness = 460f), initialScale = 0.86f),
            exit = fadeOut(tween(190, easing = DyMotion.ExitEase)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 24.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(Color(0xB80B0E16), CapsuleShape)
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CapsuleShape)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DyIcon(icon = DyIcons.FastRewind, tint = accent, size = 20.dp, contentDescription = "快退")
                Text(
                    text = "-${accumSeconds}s",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
        AnimatedVisibility(
            visible = zone == DoubleTapZone.Forward && accumSeconds > 0,
            enter = fadeIn(tween(110, easing = DyMotion.FluidEase)) +
                scaleIn(spring(dampingRatio = 0.78f, stiffness = 460f), initialScale = 0.86f),
            exit = fadeOut(tween(190, easing = DyMotion.ExitEase)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 24.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(Color(0xB80B0E16), CapsuleShape)
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CapsuleShape)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "+${accumSeconds}s",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                DyIcon(icon = DyIcons.FastForward, tint = accent, size = 20.dp, contentDescription = "快进")
            }
        }
    }
}

/** 居中双击切换播放/暂停的瞬态液态徽标。 */
@Composable
private fun CenterPlayPausePulse(
    visible: Boolean,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(100, easing = DyMotion.FluidEase)) +
            scaleIn(spring(dampingRatio = 0.74f, stiffness = 480f), initialScale = 0.78f),
        exit = fadeOut(tween(180, easing = DyMotion.ExitEase)) +
            scaleOut(tween(180), targetScale = 1.12f),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(Color(0xB80B0E16), CircleShape)
                .border(0.8.dp, Color.White.copy(alpha = 0.32f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            DyIcon(
                icon = if (playing) DyIcons.Play else DyIcons.Pause,
                tint = Color.White,
                size = 26.dp,
                contentDescription = if (playing) "播放" else "暂停",
            )
        }
    }
}

/** 全屏形态手势反馈浮层数据（kind 2=亮度、3=音量），口径同全屏播放页的同名类。 */
private data class GestureAdjust(val kind: Int, val value: Float)

/** 毫秒 → `m:ss` 或 `h:mm:ss` */
private fun fmtTime(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    } else {
        "$m:${s.toString().padStart(2, '0')}"
    }
}

/**
 * 内嵌播放控制栏的圆形图标按钮。
 *
 * 热区为 34dp 见方并保留半透明圆形底框，内置 19dp 矢量 [DyIcon]。
 */
@Composable
private fun InlineIconButton(
    icon: DyIcon,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    sizeDp: Float = 34f,
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .tactileClickable(enabled = enabled, pressedScale = 0.88f, haptic = true, onClick = onClick)
            .clip(CircleShape)
            .background(
                Color.White.copy(alpha = if (enabled) 0.14f else 0.06f),
                CircleShape,
            )
            .border(
                width = 0.6.dp,
                color = Color.White.copy(alpha = if (enabled) 0.26f else 0.10f),
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        DyIcon(
            icon = icon,
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f),
            size = (sizeDp * 0.56f).dp,
            contentDescription = label,
        )
    }
}

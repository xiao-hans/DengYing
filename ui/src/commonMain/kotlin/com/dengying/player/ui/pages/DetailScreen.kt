package com.dengying.player.ui.pages

import com.dengying.player.ui.components.flightDestination
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.core.CmsSources
import com.dengying.player.core.VideoItem
import com.dengying.player.core.Episode
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.DyIcon
import com.dengying.player.ui.components.DyIcons
import com.dengying.player.ui.components.DyMotion
import com.dengying.player.ui.components.PlayingEqualizerBars
import com.dengying.player.ui.components.SlidingNumber
import com.dengying.player.ui.components.StarBurstOverlay
import com.dengying.player.ui.components.confirm
import com.dengying.player.ui.components.rememberPosterAmbient
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.components.tactileCombinedClickable
import com.dengying.player.ui.components.EpisodeDrawer
import com.dengying.player.ui.components.GlassAtmospherePage
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassChip
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.InlineNotice
import com.dengying.player.ui.components.InlinePlayer
import com.dengying.player.ui.components.LiquidDialogContainer
import com.dengying.player.ui.components.LiquidGlassButton
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.rememberSkeletonTextColor
import com.dengying.player.ui.platform.ConsumePortraitOrientation
import com.dengying.player.ui.platform.FullscreenState
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.platform.rememberDownloadPermissionGate
import com.dengying.player.ui.platform.rememberFullscreenState
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.viewmodel.AltItem
import com.dengying.player.ui.layout.AdaptiveSpec
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.viewmodel.DetailViewModel
import com.dengying.player.data.download.DownloadCenter

/** 计算固定宽度按钮内的单行标签样式；若测量宽度超出 [maxWidth]，则以 0.5sp 步进缩小字号直至适配。 */
@Composable
private fun fittedLabelStyle(text: String, maxWidth: Dp): TextStyle {
    val measurer = rememberTextMeasurer()
    val base = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    val maxPx = with(density) { maxWidth.toPx() }
    return remember(text, base, maxPx, density.fontScale) {
        var style = base
        var guard = 0
        while (guard++ < 24 && style.fontSize.value > 8f &&
            measurer.measure(text, style).size.width > maxPx
        ) {
            style = style.copy(fontSize = (style.fontSize.value - 0.5f).sp)
        }
        style
    }
}

@Composable
fun DetailScreen(
    vodId: Long,
    source: String,
    name: String,
    pic: String,
    vodUri: String,
    resumeEpisode: Int,
    autoPlay: Boolean,
    /** 发现页平滑交接：已播位置（ms）。-1 = 无交接。 */
    startAtMs: Long = -1L,
    /** 豆瓣首页卡年份；0 = 未提供。只参与桥接匹配，不进 VM key。 */
    year: Int = 0,
    onBack: () -> Unit,
    onOpenPlayer: (String) -> Unit,
    /** 标识本页当前是否处于导航栈顶；为 `false` 时内嵌播放位立即仅保留黑底以防退出转场期间画面或控制栏残留，默认为 `true`。 */
    pageActive: Boolean = true,
    /** 直播直达：跳过详情加载，进入后即全屏，返回直接回频道列表。 */
    liveMode: Boolean = false,
    liveUrl: String = "",
    liveHeaders: String = "",
) {
    val vm: DetailViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        key = "detail_${source}_${vodId}_$startAtMs",
    ) {
        val deps = UiDepsHolder.get()
        DetailViewModel(
            vodId = vodId,
            source = source,
            name = name,
            pic = pic,
            vodUri = vodUri,
            resumeEpisode = resumeEpisode,
            autoPlayRequested = autoPlay,
            handoffStartAtMs = startAtMs,
            bridgeYear = year,
            repo = deps.sources,
            store = deps.store,
            engineHost = deps.engineHost,
            deps = deps,
            live = liveMode,
            liveUrl = liveUrl,
            liveHeaders = liveHeaders,
        )
    }
    val s = vm.state

    val downloadGate = rememberDownloadPermissionGate()

    val adaptiveSpec = LocalAdaptiveSpec.current
    if (pageActive && !vm.screenOnlyFullscreen && !adaptiveSpec.isLargeScreen) ConsumePortraitOrientation()

    val fullscreen = rememberFullscreenState()

    androidx.compose.runtime.LaunchedEffect(pageActive, vm.screenOnlyFullscreen) {
        if (pageActive && vm.screenOnlyFullscreen) fullscreen.enter(landscape = true)
    }

    val route = vm.pendingPlayerRoute
    androidx.compose.runtime.LaunchedEffect(route) {
        if (route != null) {
            vm.consumePlayerRoute()
            onOpenPlayer(route)
        }
    }

    val backStackEntry = androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current
        as? androidx.navigation.NavBackStackEntry
    androidx.compose.runtime.DisposableEffect(backStackEntry) {
        val lc = backStackEntry?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    vm.clearInlineUi()
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    vm.resumeInlineIfPlaying()
                }
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    if (vm.pendingPlayerRoute == null) vm.consumeDeferredFullscreenExit()
                }
                else -> Unit
            }
        }
        lc?.addObserver(observer)
        if (vm.pendingPlayerRoute == null &&
            lc != null &&
            lc.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
            vm.canResumeInlineFromPlayer()
        ) {
            vm.resumeInlineIfPlaying()
        }
        onDispose {
            lc?.removeObserver(observer)
            vm.releaseInline()
        }
    }

    val fsProgress = remember { Animatable(if (vm.screenOnlyFullscreen) 1f else 0f) }
    androidx.compose.runtime.LaunchedEffect(vm.screenOnlyFullscreen) {
        fsProgress.animateTo(
            targetValue = if (vm.screenOnlyFullscreen) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 400f),
        )
    }

    var rootPosInWindow by remember { mutableStateOf(Offset.Zero) }
    var slotPosInWindow by remember { mutableStateOf(Offset.Zero) }
    var slotSizePx by remember { mutableStateOf(IntSize.Zero) }
    val inlineSlotRect = if (slotSizePx.width > 0 && slotSizePx.height > 0) {
        val relLeft = slotPosInWindow.x - rootPosInWindow.x
        val relTop = slotPosInWindow.y - rootPosInWindow.y
        Rect(
            left = relLeft,
            top = relTop,
            right = relLeft + slotSizePx.width,
            bottom = relTop + slotSizePx.height,
        )
    } else {
        null
    }

    val detailAmbient = rememberPosterAmbient(
        url = s.item?.vod_pic ?: pic,
        title = s.item?.vod_name ?: name,
    )
    GlassAtmospherePage(
        modifier = Modifier.fillMaxSize(),
        ambientPrimary = detailAmbient?.primary,
        ambientSecondary = detailAmbient?.secondary,
        ambientActive = pageActive && !vm.screenOnlyFullscreen,
    ) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootPosInWindow = it.positionInWindow() },
    ) {
        val density = LocalDensity.current
        val rootWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val rootHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val detailLayerAlpha = (1f - fsProgress.value).coerceIn(0f, 1f)

        if (!liveMode) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = detailLayerAlpha
                        val s = lerp(1f, 0.965f, fsProgress.value.coerceIn(0f, 1f))
                        scaleX = s
                        scaleY = s
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassBackButton(onClick = onBack, modifier = Modifier.padding(end = 10.dp))
                    Text(
                        text = s.item?.vod_name ?: name,
                        style = MaterialTheme.typography.titleSmall,
                        color = Palette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    val haptics = LocalHapticFeedback.current
                    var prevFaved by remember { mutableStateOf<Boolean?>(null) }
                    var favBurstKey by remember { mutableIntStateOf(0) }
                    val starScale = remember { Animatable(1f) }
                    LaunchedEffect(s.faved) {
                        val before = prevFaved
                        prevFaved = s.faved
                        if (before == false && s.faved) {
                            favBurstKey++
                            haptics.confirm()
                            starScale.snapTo(1.34f)
                            starScale.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 420f))
                        }
                    }
                    Box {
                        LiquidGlassButton(
                            onClick = { vm.onToggleFav() },
                            shape = CapsuleShape,
                            modifier = Modifier.height(40.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    DyIcon(
                                        icon = if (s.faved) DyIcons.Star else DyIcons.StarOutline,
                                        tint = if (s.faved) Palette.Brand else Palette.TextPrimary,
                                        size = 17.dp,
                                        contentDescription = if (s.faved) "取消收藏" else "收藏",
                                        modifier = Modifier.graphicsLayer {
                                            scaleX = starScale.value
                                            scaleY = starScale.value
                                        },
                                    )
                                }
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (s.faved) "已收藏" else "收藏",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (s.faved) Palette.Brand else Palette.TextPrimary,
                                )
                            }
                        }
                        StarBurstOverlay(
                            burstKey = favBurstKey,
                            color = Palette.Brand,
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(34.dp),
                        )
                    }
                }

                when {
                    s.item != null -> {
                        val spec = adaptiveSpec
                        val largeDetail = spec.detailTwoPane
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = AdaptiveSpec.DETAIL_TWO_PANE_MAX_DP.dp)
                                .align(Alignment.CenterHorizontally)
                                .padding(if (largeDetail) AdaptiveSpec.DETAIL_OUTER_MARGIN_DP.dp else 0.dp),
                        ) {
                            Row(modifier = Modifier.fillMaxSize()) {
                                Column(
                                    modifier = Modifier
                                        .weight(if (largeDetail) AdaptiveSpec.DETAIL_LEFT_WEIGHT else 1f)
                                        .fillMaxHeight(),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (largeDetail) {
                                                    Modifier.heightIn(max = AdaptiveSpec.DETAIL_PLAYER_MAX_HEIGHT_DP.dp)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .aspectRatio(16f / 9f)
                                            .onGloballyPositioned { coords ->
                                                slotPosInWindow = coords.positionInWindow()
                                                slotSizePx = coords.size
                                            },
                                    )

                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(if (largeDetail) Modifier.padding(end = AdaptiveSpec.DETAIL_GAP_DP.dp / 2f) else Modifier)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        InfoBlock(s.item!!)
                                        if (!largeDetail) {
                                            DetailSecondaryBlock(vm = vm, s = s, columns = 4, cellHeight = 48.dp)
                                        }
                                    }
                                }
                                if (largeDetail) {
                                    Column(
                                        modifier = Modifier
                                            .weight(AdaptiveSpec.DETAIL_RIGHT_WEIGHT)
                                            .fillMaxHeight()
                                            .padding(start = AdaptiveSpec.DETAIL_GAP_DP.dp / 2f)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        var paneWidthDp by remember { mutableStateOf(spec.widthDp * AdaptiveSpec.DETAIL_RIGHT_WEIGHT) }
                                        val paneDensity = LocalDensity.current
                                        BoxWithConstraints(
                                            modifier = Modifier.fillMaxWidth().onSizeChanged {
                                                paneWidthDp = with(paneDensity) { it.width.toDp().value }
                                            },
                                        ) {
                                            Box(Modifier.fillMaxSize())
                                        }
                                        DetailSecondaryBlock(
                                            vm = vm,
                                            s = s,
                                            columns = AdaptiveSpec.episodeColumns(paneWidthDp),
                                            cellHeight = 52.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    s.loading -> Column(modifier = Modifier.fillMaxSize()) {
                        val largeDetail = adaptiveSpec.detailTwoPane
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = AdaptiveSpec.DETAIL_TWO_PANE_MAX_DP.dp)
                                .align(Alignment.CenterHorizontally)
                                .padding(if (largeDetail) AdaptiveSpec.DETAIL_OUTER_MARGIN_DP.dp else 0.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth(if (largeDetail) AdaptiveSpec.DETAIL_LEFT_WEIGHT else 1f)
                                    .fillMaxHeight(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (largeDetail) {
                                                Modifier.heightIn(max = AdaptiveSpec.DETAIL_PLAYER_MAX_HEIGHT_DP.dp)
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .aspectRatio(16f / 9f)
                                        .background(Color(0xFF0A0C12)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    DyIcon(
                                        icon = DyIcons.Lantern,
                                        tint = Palette.Brand.copy(alpha = 0.35f),
                                        size = 30.dp,
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                SkeletonInfoBlock(name = name, pic = pic)
                            }
                        }
                    }

                    else -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Text(
                            text = s.errMsg.ifEmpty { "无数据" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextSecondary,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                }
            }
        }

        if (s.item != null || vm.screenOnlyFullscreen) {
            DetailPlayerStage(
                vm = vm,
                fullscreen = fullscreen,
                pageActive = pageActive,
                onBack = onBack,
                liveMode = liveMode,
                posterUrl = s.item?.vod_pic ?: pic,
                fsProgress = fsProgress.value,
                inlineSlotRect = inlineSlotRect,
                rootPosInWindow = rootPosInWindow,
                rootWidthPx = rootWidthPx,
                rootHeightPx = rootHeightPx,
            )
        }
    }
    }
}

/**
 * 详情未到手时的信息块占位：结构与 [InfoBlock] 一致（110x150 封面 + 右侧文字列），
 * 用路由参数先把片名占上，避免冷启整屏空白。
 */
@Composable
private fun SkeletonInfoBlock(name: String, pic: String) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
        liquid = false,
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
    ) {
        Row {
            Poster(
                url = pic,
                title = name,
                modifier = Modifier
                    .width(110.dp)
                    .height(150.dp).flightDestination(),
                cornerRadius = 8,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                if (name.isNotEmpty()) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleSmall,
                        color = Palette.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "正在获取详情…",
                    style = MaterialTheme.typography.labelMedium,
                    color = rememberSkeletonTextColor(),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
    }
}

@Composable
private fun InfoBlock(item: VideoItem) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 10.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
        liquid = false,
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
    ) {
        val large = LocalAdaptiveSpec.current.isLargeScreen
        val posterWidth = if (large) 132.dp else 110.dp
        val posterHeight = if (large) 180.dp else 150.dp
        Row {
            Poster(
                url = item.vod_pic,
                title = item.vod_name,
                modifier = Modifier
                    .width(posterWidth)
                    .height(posterHeight).flightDestination(),
                cornerRadius = 8,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(posterHeight)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = item.vod_name,
                    style = MaterialTheme.typography.titleSmall,
                    color = Palette.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val remarks = item.vod_remarks
                if (!remarks.isNullOrEmpty()) {
                    Text(
                        text = remarks,
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Brand,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                val yearArea = "${item.vod_year ?: ""} ${item.vod_area ?: ""}".trim()
                if (yearArea.isNotEmpty()) {
                    Text(
                        text = yearArea,
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                val type = item.type_name
                if (!type.isNullOrEmpty()) {
                    Text(
                        text = type,
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                val actor = item.vod_actor
                if (!actor.isNullOrEmpty()) {
                    Text(
                        text = "主演：$actor",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val content = item.vod_content
        if (!content.isNullOrEmpty()) {
            Text(
                text = content,
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextSecondary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth(),
            )
        }
    }
    }
}

/** 展示同一影视条目的跨源候选线路列表组件。 */
@Composable
private fun AltSourceBlock(
    alts: List<AltItem>,
    complete: Boolean,
    currentSourceKey: String,
    switchingTo: String,
    onSwitch: (AltItem) -> Unit,
) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 10.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
        liquid = false,
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "播放源",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextPrimary,
            )
            Text(
                text =
                    if (switchingTo.isNotEmpty()) {
                        "切换到 ${CmsSources.byKey(switchingTo)?.name ?: switchingTo}…"
                    } else {
                        altStatusText(alts, currentSourceKey, complete)
                    },
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextSecondary,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        var showAll by remember { mutableStateOf(false) }
        val (chips, hidden) = sourceChips(alts, currentSourceKey)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (c in chips) {
                GlassChip(
                    text = c.label,
                    selected = c.selected,
                    accentSelected = true,
                    onClick = if (c.selected) ({}) else ({ onSwitch(c.item) }),
                )
            }
            if (hidden > 0) {
                GlassChip(
                    text = "更多 $hidden 个 ›",
                    onClick = { showAll = true },
                )
            }
        }
        if (showAll) {
            AllSourcesDialog(
                alts = alts,
                currentSourceKey = currentSourceKey,
                onSwitch = { showAll = false; onSwitch(it) },
                onDismiss = { showAll = false },
            )
        }
    }
    }
}

/** 「更多」液态玻璃弹窗：列出全部跨源候选，点条目直接换源。 */
@Composable
private fun AllSourcesDialog(
    alts: List<AltItem>,
    currentSourceKey: String,
    onSwitch: (AltItem) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LiquidDialogContainer(onDismiss = onDismiss) {
            Text(
                text = "全部播放源 · ${alts.size}",
                style = MaterialTheme.typography.titleMedium,
                color = Palette.TextPrimary,
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(alts) { a ->
                    val isCurrent = a.sourceKey == currentSourceKey
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isCurrent) Palette.AccentSoft else Palette.SearchBg.copy(alpha = 0.65f))
                            .clickable(enabled = !isCurrent) { onSwitch(a) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = altLabel(a),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isCurrent) Palette.Brand else Palette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (isCurrent) "当前" else "切换",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isCurrent) Palette.Brand else Palette.TextSecondary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            LiquidGlassButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) {
                Text(
                    text = "关闭",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextPrimary,
                )
            }
        }
    }
}

/**
 * 详情页「线路 + 剧集」段：窄屏跟在 [InfoBlock] 之后，大屏整体搬到右栏。
 * 两处共用同一实现，避免列数、点击回调、底部留白各写一套后漂移。
 */
@Composable
private fun DetailSecondaryBlock(
    vm: DetailViewModel,
    s: DetailViewModel.UiState,
    columns: Int,
    cellHeight: Dp,
) {
    val downloadGate = rememberDownloadPermissionGate()
    if (s.altLoading || s.altSources.isNotEmpty()) {
        AltSourceBlock(
            alts = s.altSources,
            complete = s.altComplete,
            currentSourceKey = s.sourceKey,
            switchingTo = s.switchingTo,
            onSwitch = { vm.switchToSource(it) },
        )
    }
    EpisodeBlock(
        s = s,
        onSelectLine = { vm.selectLine(it) },
        onToggleOrder = { vm.toggleOrder() },
        displayEps = vm.displayEps(),
        realIndexOf = { vm.epRealIndex(it) },
        isResumeEp = { vm.isResumeEp(it) },
        playingEp = s.playingEp,
        onPlayEpisode = { vm.playInline(it) },
        downloadOf = { s.downloads[it] },
        onDownloadEpisode = { real -> downloadGate { vm.downloadEpisode(real) } },
        columns = columns,
        cellHeight = cellHeight,
    )
    Spacer(Modifier.height(96.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeBlock(
    s: DetailViewModel.UiState,
    onSelectLine: (Int) -> Unit,
    onToggleOrder: () -> Unit,
    displayEps: List<Episode>,
    realIndexOf: (Int) -> Int,
    isResumeEp: (Int) -> Boolean,
    /** 会话正在播的真实集序号（-1 = 无）。优先于历史续播点显示选中态。 */
    playingEp: Int,
    onPlayEpisode: (Int) -> Unit,
    downloadOf: (Int) -> DownloadCenter.Item?,
    onDownloadEpisode: (Int) -> Unit,
    /** 每行列数：手机 4，大屏按右栏宽度 5-8。 */
    columns: Int = 4,
    /** 剧集格高度：大屏放大到 52dp，仍是 ≥48dp 的触控目标。 */
    cellHeight: Dp = 48.dp,
) {
    var downloadMode by remember { mutableStateOf(false) }
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 10.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
        liquid = false,
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
    ) {
        if (!s.epShowGrid) {
            InlineNotice("⚠ ${s.epNotice}", Modifier.fillMaxWidth().padding(bottom = 12.dp))
        }
        if (s.resumeNotice.isNotEmpty()) {
            InlineNotice("⚠ ${s.resumeNotice}", Modifier.fillMaxWidth().padding(bottom = 12.dp))
        }
        if (s.playGap.isNotEmpty()) {
            InlineNotice("⚠ ${com.dengying.player.ui.viewmodel.PLAYBACK_UNAVAILABLE_TEXT}", Modifier.fillMaxWidth().padding(bottom = 12.dp))
        }
        if (s.downloadMsg.isNotEmpty()) {
            Text(
                text = s.downloadMsg,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.Brand,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }

        if (s.lines.size > 1) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(s.lines) { idx, line ->
                    val selected = s.lineIdx == idx
                    GlassChip(
                        text = line.name,
                        selected = selected,
                        accentSelected = true,
                        onClick = { onSelectLine(idx) },
                    )
                }
            }
        }

        if (s.epShowGrid) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "选集（共 ",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextPrimary,
                        )
                        SlidingNumber(
                            value = displayEps.size,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextPrimary,
                        )
                        Text(
                            text = " 集）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextPrimary,
                        )
                    }
                    Text(
                        text = if (downloadMode) "点击剧集下载到本机" else "点「下载」后选集即可离线保存",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (downloadMode) Palette.Brand else Palette.TextSecondary,
                    )
                }
                val downloadBg by animateColorAsState(
                    targetValue = if (downloadMode) Palette.Brand else Palette.SearchBg,
                    animationSpec = DyMotion.ColorTween,
                    label = "dlModeBg",
                )
                val downloadFg by animateColorAsState(
                    targetValue = if (downloadMode) Palette.OnBrand else Palette.TextSecondary,
                    animationSpec = DyMotion.ColorTween,
                    label = "dlModeFg",
                )
                Box(
                    modifier = Modifier
                        .width(76.dp)
                        .height(36.dp)
                        .tactileClickable(pressedScale = 0.92f, haptic = true) {
                            downloadMode = !downloadMode
                            PlaybackProbe.note(
                                "ui-download-mode", "on=$downloadMode",
                            )
                        }
                        .background(downloadBg, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val downloadLabel = if (downloadMode) "完成" else "下载"
                    Text(
                        text = downloadLabel,
                        style = fittedLabelStyle(downloadLabel, 74.dp),
                        color = downloadFg,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (displayEps.size > 1) {
                    val orderBg by animateColorAsState(
                        targetValue = if (s.descOrder) Palette.Brand else Palette.SearchBg,
                        animationSpec = DyMotion.ColorTween,
                        label = "orderBg",
                    )
                    val orderFg by animateColorAsState(
                        targetValue = if (s.descOrder) Palette.OnBrand else Palette.TextSecondary,
                        animationSpec = DyMotion.ColorTween,
                        label = "orderFg",
                    )
                    val arrowRot by animateFloatAsState(
                        targetValue = if (s.descOrder) 180f else 0f,
                        animationSpec = tween(durationMillis = 260, easing = DyMotion.FluidEase),
                        label = "orderArrowRot",
                    )
                    Box(
                        modifier = Modifier
                            .width(76.dp)
                            .height(36.dp)
                            .tactileClickable(pressedScale = 0.92f, haptic = true, onClick = onToggleOrder)
                            .background(orderBg, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val orderLabel = if (s.descOrder) "倒序" else "正序"
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = orderLabel,
                                style = fittedLabelStyle(orderLabel, 52.dp),
                                color = orderFg,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = "↑",
                                style = MaterialTheme.typography.labelMedium,
                                color = orderFg,
                                modifier = Modifier.graphicsLayer { rotationZ = arrowRot },
                            )
                        }
                    }
                }
            }

            val perRow = columns.coerceAtLeast(1)
            val rows = (displayEps.size + perRow - 1) / perRow
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (r in 0 until rows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (c in 0 until perRow) {
                            val displayIdx = r * perRow + c
                            if (displayIdx >= displayEps.size) {
                                Spacer(Modifier.weight(1f))
                                continue
                            }
                            val ep = displayEps[displayIdx]
                            val real = realIndexOf(displayIdx)
                            val current = playingEp == real
                            val resume = !current && isResumeEp(real)
                            val selected = current || resume
                            val download = downloadOf(real)
                            val cellShape = RoundedCornerShape(11.dp)
                            val cellBg by animateColorAsState(
                                targetValue = if (selected) Palette.Brand else Palette.SearchBg,
                                animationSpec = DyMotion.ColorTween,
                                label = "epCellBg",
                            )
                            val cellFg by animateColorAsState(
                                targetValue = if (selected) Palette.OnBrand else Palette.TextPrimary,
                                animationSpec = DyMotion.ColorTween,
                                label = "epCellFg",
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(cellHeight)
                                    .tactileCombinedClickable(
                                        pressedScale = 0.93f,
                                        hapticOnClick = true,
                                        onClick = {
                                            if (downloadMode) {
                                                PlaybackProbe.note(
                                                    "ui-episode-download",
                                                    "displayIdx=$displayIdx real=$real mode=tap",
                                                )
                                                onDownloadEpisode(real)
                                            } else {
                                                PlaybackProbe.note("ui-episode-click", "displayIdx=$displayIdx real=$real")
                                                onPlayEpisode(real)
                                            }
                                        },
                                        onLongClick = {
                                            PlaybackProbe.note("ui-episode-download", "displayIdx=$displayIdx real=$real mode=long")
                                            onDownloadEpisode(real)
                                        },
                                    )
                                    .clip(cellShape)
                                    .background(cellBg, cellShape)
                                    .border(
                                        width = 0.5.dp,
                                        color = if (selected) Color.White.copy(alpha = 0.25f) else Palette.CardBorder,
                                        shape = cellShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = ep.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cellFg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (selected) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .background(
                                                Color.Black.copy(alpha = 0.28f),
                                                RoundedCornerShape(topEnd = 11.dp, bottomStart = 7.dp),
                                            ),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        ) {
                                            if (current) {
                                                PlayingEqualizerBars(
                                                    color = Palette.OnBrand,
                                                    active = true,
                                                )
                                            }
                                            Text(
                                                text = if (current) "播" else "续",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Palette.OnBrand,
                                            )
                                        }
                                    }
                                }
                                if (download != null) {
                                    val mark = when (download.status) {
                                        DownloadCenter.Status.DONE -> "已下"
                                        DownloadCenter.Status.RUNNING ->
                                            "${(download.progress * 100).toInt()}%"
                                        DownloadCenter.Status.QUEUED -> "等待"
                                        DownloadCenter.Status.FAILED -> "重试"
                                    }
                                    Text(
                                        text = mark,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) Palette.OnBrand else Palette.Brand,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(horizontal = 3.dp),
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

/**
 * 详情页单实例连续变形播放器舞台，在内嵌槽与全屏态之间共享同一 [InlinePlayer] 与 [VideoSurface]。
 *
 * 通过 `fsProgress`（0f 为内嵌，1f 为全屏）平滑插值布局矩形而不销毁重建实例，并支持承接来自 [DiscoverHero] 的平滑展开过渡。
 */
@Composable
private fun DetailPlayerStage(
    vm: DetailViewModel,
    fullscreen: FullscreenState,
    pageActive: Boolean,
    onBack: () -> Unit,
    liveMode: Boolean,
    posterUrl: String,
    fsProgress: Float,
    inlineSlotRect: Rect?,
    rootPosInWindow: Offset,
    rootWidthPx: Float,
    rootHeightPx: Float,
) {
    SideEffect { vm.attachInlineSurface() }
    val pageState = vm.state
    val spec = LocalAdaptiveSpec.current
    val density = LocalDensity.current
    var showEpisodes by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(vm.screenOnlyFullscreen) {
        if (!vm.screenOnlyFullscreen) showEpisodes = false
    }

    var heroFromWindow by remember { mutableStateOf<Rect?>(null) }
    val heroAnim = remember { Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val r = DiscoverHero.take()
        if (r != null) {
            heroFromWindow = Rect(
                left = r[0].toFloat(),
                top = r[1].toFloat(),
                right = (r[0] + r[2]).toFloat(),
                bottom = (r[1] + r[3]).toFloat(),
            )
        }
    }
    androidx.compose.runtime.LaunchedEffect(heroFromWindow, inlineSlotRect != null) {
        val from = heroFromWindow
        val to = inlineSlotRect
        if (from != null && to != null && to.width > 0f && !vm.screenOnlyFullscreen) {
            heroAnim.snapTo(0f)
            heroAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
            )
            heroFromWindow = null
        }
    }

    val isFullSettled = fsProgress >= 0.998f
    if (!isFullSettled && inlineSlotRect == null && !vm.screenOnlyFullscreen) return

    val displayEps = pageState.lines.getOrNull(pageState.lineIdx)?.episodes.orEmpty()
    val episodeNames = if (pageState.descOrder) {
        displayEps.asReversed().map { it.name }
    } else {
        displayEps.map { it.name }
    }
    val episodeIndices = if (pageState.descOrder) {
        displayEps.indices.reversed().toList()
    } else {
        displayEps.indices.toList()
    }
    val cells = episodeCells(episodeNames, episodeIndices, pageState.playingEp)
    val exitFullscreen = {
        showEpisodes = false
        vm.exitScreenFullscreen()
        fullscreen.exit()
        if (liveMode) onBack()
    }

    val fullRect = Rect(0f, 0f, rootWidthPx, rootHeightPx)
    val baseSlot = inlineSlotRect ?: fullRect
    val t = fsProgress.coerceIn(0f, 1f)
    val morphedLeft = lerp(baseSlot.left, fullRect.left, t)
    val morphedTop = lerp(baseSlot.top, fullRect.top, t)
    val morphedW = lerp(baseSlot.width, fullRect.width, t).coerceAtLeast(1f)
    val morphedH = lerp(baseSlot.height, fullRect.height, t).coerceAtLeast(1f)

    val heroV = heroAnim.value.coerceIn(0f, 1f)
    val activeHero = heroFromWindow
    val (finalLeft, finalTop, finalW, finalH, cornerDp) = if (activeHero != null && heroV < 0.999f && t < 0.05f) {
        val relFromLeft = activeHero.left - rootPosInWindow.x
        val relFromTop = activeHero.top - rootPosInWindow.y
        val w = lerp(activeHero.width, morphedW, heroV).coerceAtLeast(1f)
        val h = lerp(activeHero.height, morphedH, heroV).coerceAtLeast(1f)
        val l = lerp(relFromLeft, morphedLeft, heroV)
        val top = lerp(relFromTop, morphedTop, heroV)
        PlayerStageRect(l, top, w, h, (16f * (1f - heroV)).dp)
    } else {
        PlayerStageRect(morphedLeft, morphedTop, morphedW, morphedH, 0.dp)
    }

    val stageModifier = if (isFullSettled) {
        Modifier.fillMaxSize()
    } else {
        with(density) {
            Modifier
                .offset { IntOffset(finalLeft.roundToInt(), finalTop.roundToInt()) }
                .size(finalW.toDp(), finalH.toDp())
                .then(if (cornerDp > 0.5.dp) Modifier.clip(RoundedCornerShape(cornerDp)) else Modifier)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(modifier = stageModifier.background(Color.Black)) {
            InlinePlayer(
                engine = vm.inlineEngine,
                title = vm.inlineState.title,
                episodeName = vm.inlineState.episodeName,
                episodeIndex = vm.inlineState.episodeIndex,
                episodeCount = vm.inlineEpisodeCount(),
                live = vm.inlineState.live,
                resolving = vm.inlineState.resolving,
                zoomMode = vm.inlineState.zoomMode,
                onZoomModeChange = { vm.setInlineZoomMode(it) },
                controlSizeDp = if (vm.screenOnlyFullscreen) spec.fullscreenPrimaryDp else spec.embeddedControlDp,
                progressHeightDp = if (vm.screenOnlyFullscreen) 28f else 24f,
                progressThumbDp = if (vm.screenOnlyFullscreen) 12f else 9f,
                posterUrl = posterUrl,
                fillContainer = true,
                isPlaying = vm.inlineState.isPlaying,
                curTime = vm.inlineState.curTime,
                totalTime = vm.inlineState.totalTime,
                buffering = vm.inlineState.buffering,
                errMsg = vm.inlineState.errMsg,
                status = vm.inlineState.status,
                active = vm.inlineState.active,
                hidden = vm.inlineState.hidden || !pageActive,
                canPrev = vm.inlineHasEp(-1),
                canNext = vm.inlineHasEp(1),
                onTogglePlay = { vm.toggleInlinePlay() },
                onSeek = { pos -> vm.seekInline(pos) },
                onPrev = { vm.inlineSwitchEpisode(-1) },
                onNext = { vm.inlineSwitchEpisode(1) },
                onBoostStart = { vm.beginInlineBoost() },
                onBoostEnd = { vm.endInlineBoost() },
                fullscreen = vm.screenOnlyFullscreen,
                onEnterFullscreen = {
                    vm.enterScreenFullscreen()
                    fullscreen.enter(landscape = true)
                },
                onExitFullscreen = exitFullscreen,
                speed = vm.inlineSpeed,
                onSpeedChange = { vm.applyInlineSpeed(it) },
                onOpenEpisodes = { showEpisodes = true },
                onCast = { vm.openPlayerForCast() },
                modifier = Modifier.fillMaxSize(),
            )
        }

        EpisodeDrawer(
            visible = vm.screenOnlyFullscreen && showEpisodes && !vm.inlineState.live && cells.size > 1,
            cells = cells,
            columns = 4,
            widthDp = episodeDrawerWidth(spec.widthDp),
            onPick = { real ->
                vm.playInline(real, restart = true)
                showEpisodes = false
            },
            onDismiss = { showEpisodes = false },
        )
    }

    PlatformBackHandler(enabled = vm.screenOnlyFullscreen) {
        if (showEpisodes) {
            showEpisodes = false
        } else {
            exitFullscreen()
        }
    }
}

private data class PlayerStageRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val cornerDp: Dp,
)

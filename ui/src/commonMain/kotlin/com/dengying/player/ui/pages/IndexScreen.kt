package com.dengying.player.ui.pages
import com.dengying.player.ui.components.rememberPosterAnchor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.layout.layout
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.core.CmsSources
import com.dengying.player.core.DiscoverItem
import com.dengying.player.core.VideoItem
import com.dengying.player.domain.search.TitleKey
import com.dengying.player.data.net.HlsUtil
import com.dengying.player.player.PlayerEngine
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.ui.components.BottomDock
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.DiscoverSkeleton
import com.dengying.player.ui.components.DockSpec
import com.dengying.player.ui.components.DyIcon
import com.dengying.player.ui.components.DyIcons
import com.dengying.player.ui.components.DyMotion
import com.dengying.player.ui.components.ErrorView
import com.dengying.player.ui.components.GlassChip
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassPullIndicator
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.HomeFeedSkeleton
import com.dengying.player.ui.components.LanternEasterEggOverlay
import com.dengying.player.ui.components.LiquidGlassButton
import com.dengying.player.ui.components.LiquidSegmentedControl
import com.dengying.player.ui.components.LocalShimmerActive
import com.dengying.player.ui.components.AmbientPair
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.PosterSpotlightOverlay
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.components.SkeletonGrid
import com.dengying.player.ui.components.rememberPosterAmbient
import com.dengying.player.ui.components.shouldAnimatePagerPage
import com.dengying.player.ui.components.staggeredCascadeEnter
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.components.tactileCombinedClickable
import com.dengying.player.ui.layout.AdaptiveSpec
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.navigation.Routes
import com.dengying.player.ui.platform.VideoSurface
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.viewmodel.IndexViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * `HashMap<分类下标, (firstVisibleItemIndex, firstVisibleItemScrollOffset)>` 的状态保存器。
 *
 * 将数据扁平化为每 3 个 `Int` 一组（分类下标、可见项索引、滚动偏移）的 `IntArray` 存储，避免额外装箱与序列化。
 */
private val ScrollPositionsSaver =
    androidx.compose.runtime.saveable.Saver<
        HashMap<Int, Pair<Int, Int>>,
        IntArray,
    >(
        save = { map ->
            val out = IntArray(map.size * 3)
            var i = 0
            for ((k, v) in map) {
                out[i++] = k
                out[i++] = v.first
                out[i++] = v.second
            }
            out
        },
        restore = { arr ->
            val map = HashMap<Int, Pair<Int, Int>>(arr.size / 3)
            var i = 0
            while (i + 2 < arr.size) {
                map[arr[i]] = arr[i + 1] to arr[i + 2]
                i += 3
            }
            map
        },
    )

/**
 * 应用首页，采用内容垫底、玻璃控件悬浮的 `Box` 分层布局。
 *
 * 全屏 Pager 承载内容区，顶栏与标签通过 [GlassSurface] 半透明浮层悬浮其上；首个标签页为 [RecommendPage] 推荐版块流，其余六个聚合分类由 [VideoGrid] 渲染。
 */
@Composable
fun IndexScreen(
    /** 参数是「带到搜索页的初始关键词」，空串 = 普通进搜索页 */
    onOpenSearch: (String) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSourceStatus: () -> Unit,
    onOpenLiveChannels: () -> Unit,
    /** 「我的」页点登录：进独立登录页，而不是就地展开表单 */
    onOpenLogin: () -> Unit,
    onOpenDetail: (String) -> Unit,
    vm: IndexViewModel =
        androidx.lifecycle.viewmodel.compose.viewModel {
            val deps = UiDepsHolder.get()
            IndexViewModel(repo = deps.sources, cache = deps.pageCache, detailCache = deps.detailCache)
        },
) {
    val s = vm.state
    val spec = LocalAdaptiveSpec.current
    val sideDp = spec.sidePaddingDp.dp
    val discoverCenterDp = (spec.widthDp - DISCOVER_MAX_WIDTH_DP).coerceAtLeast(0f) / 2f
    val discoverSideDp =
        (if (discoverCenterDp > 0f) discoverCenterDp else spec.sidePaddingDp).dp
    val feedSideDp = spec.feedSidePaddingDp.dp
    val contentMax = if (spec.contentMaxDp.isInfinite()) Dp.Infinity else spec.contentMaxDp.dp
    val heroMax = if (spec.heroMaxDp.isInfinite()) Dp.Infinity else spec.heroMaxDp.dp
    val gridCardWidthDp =
        (
            (spec.widthDp.coerceAtMost(spec.contentMaxDp) - 2f * spec.sidePaddingDp) -
                (spec.gridColumns - 1) * 10f
        ) / spec.gridColumns
    val posterDp = AdaptiveSpec.posterHeight(gridCardWidthDp).dp
    var catIdx by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf(1)
    }
    var easterEggOpen by remember { mutableStateOf(false) }
    var logoOriginPx by remember { mutableStateOf(Offset.Zero) }
    val heroItemState = remember { mutableStateOf<VideoItem?>(null) }
    val heroAmbientState = remember { mutableStateOf<AmbientPair?>(null) }
    var spotlightItem by remember { mutableStateOf<VideoItem?>(null) }
    HeroAmbientResolver(heroItemState = heroItemState, target = heroAmbientState)
    var discoSeed by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf(Random.Default.nextLong())
    }
    val discoverUi = vm.discoverUi
    val discoverResume = discoverUi.resume
    val savedScroll =
        androidx.compose.runtime.saveable.rememberSaveable(
            saver = ScrollPositionsSaver,
        ) { HashMap<Int, Pair<Int, Int>>() }
    val gridStates =
        androidx.compose.runtime.remember(s.categories.size) {
            HashMap<Int, androidx.compose.foundation.lazy.grid.LazyGridState>()
        }
    val listStates =
        androidx.compose.runtime.remember(s.categories.size) {
            HashMap<Int, androidx.compose.foundation.lazy.LazyListState>()
        }
    val pagerState =
        androidx.compose.foundation.pager
            .rememberPagerState { 4 }
    val pagerUserDraggingState = pagerState.interactionSource.collectIsDraggedAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun detailRoute(v: VideoItem) =
        Routes.detail(
            vodId = v.vod_id,
            source = v._source ?: "",
            name = v.vod_name,
            pic = v.vod_pic,
            vodUri = v.vod_uri ?: "",
            year = TitleKey.yearOf(v),
        )
    val homePullState =
        androidx.compose.material3.pulltorefresh
            .rememberPullToRefreshState()
    var homePullRefreshing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var chromeVisible by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    LaunchedEffect(pagerState.settledPage) {
        chromeVisible = true
        when (pagerState.settledPage) {
            0 -> vm.onShown(0)

            1 -> vm.onShown(catIdx)

            2 -> vm.warmAllCategories()
        }
    }
    val bottomReserve = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 86.dp

    val poolReady = (1..6).any { s.cat(it).items.isNotEmpty() }
    val catItemCount = (0..6).sumOf { s.cat(it).items.size }
    val homeHasContent = s.cat(0).items.isNotEmpty()
    LaunchedEffect(homeHasContent, poolReady) {
        if (homeHasContent || poolReady) {
            com.dengying.player.ui.AppStartupSignals
                .markFirstContent()
        }
    }
    val picks =
        remember(poolReady, discoSeed, catItemCount) {
            if (!poolReady) {
                emptyList()
            } else {
                val repo = UiDepsHolder.get().sources
                val cms =
                    (1..6)
                        .flatMap { s.cat(it).items }
                        .distinctBy { it.vod_name ?: it.vod_id.toString() }

                fun freeish(t: String) =
                    t.contains("动画") || t.contains("动漫") || t.contains("少儿") ||
                        t.contains("儿童") || t.contains("亲子")
                val tv =
                    run {
                        val head =
                            s
                                .cat(0)
                                .sections
                                .filter { freeish(it.title) }
                                .flatMap { it.items }
                        val tail =
                            s
                                .cat(0)
                                .sections
                                .filterNot { freeish(it.title) }
                                .flatMap { it.items }
                        (head.shuffled(Random(discoSeed)) + tail.shuffled(Random(discoSeed + 1)))
                            .distinctBy { it.vod_id }
                    }
                val tvLimit = (cms.size / 3).coerceAtLeast(20)
                (cms.shuffled(Random(discoSeed + 7)) + tv.take(tvLimit))
                    .distinctBy { it.vod_name ?: it.vod_id.toString() }
                    .filter { playableInDiscover(it, repo) }
            }
        }
    GlassPage(
        modifier = Modifier.fillMaxSize(),
        ambientState = heroAmbientState,
        ambientActive = pagerState.targetPage == 0,
        content = {
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 1,
            ) { page ->
                val pageVisible = shouldAnimatePagerPage(
                    page = page,
                    currentPage = pagerState.currentPage,
                    targetPage = pagerState.targetPage,
                    isScrollInProgress = pagerState.isScrollInProgress,
                )
                CompositionLocalProvider(LocalShimmerActive provides pageVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                            val absOffset = abs(pageOffset).coerceIn(0f, 1f)
                            val s = if (absOffset > 0.002f) lerp(1f, 0.975f, absOffset) else 1f
                            scaleX = s
                            scaleY = s
                        },
                ) {
                val topPad =
                    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
                        (if (page == 3) 2.dp else 56.dp)
                when (page) {
                    0 -> {
                        val cs = s.cat(0)
                        val listState =
                            listStates.getOrPut(0) {
                                val p = savedScroll[0]
                                androidx.compose.foundation.lazy
                                    .LazyListState(p?.first ?: 0, p?.second ?: 0)
                            }
                        LaunchedEffect(listState) {
                            androidx.compose.runtime
                                .snapshotFlow {
                                    listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                                }.collect {
                                    savedScroll[0] = it
                                }
                        }
                        ScrollDirWatcher(
                            pos = { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset },
                            onHide = { down -> chromeVisible = !down },
                        )
                        homePullRefreshing = cs.refining
                        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                            isRefreshing = cs.refining,
                            onRefresh = { vm.refresh(0) },
                            state = homePullState,
                            modifier = Modifier.fillMaxSize(),
                            indicator = {},
                        ) {
                            RecommendPage(
                                cs = cs,
                                topPadding = topPad,
                                bottomPadding = bottomReserve,
                                onOpen = { v -> onOpenDetail(detailRoute(v)) },
                                onRetry = { vm.loadData(0) },
                                state = listState,
                                columns = spec.feedColumns,
                                sidePadding = feedSideDp,
                                contentMax = contentMax,
                                heroMax = heroMax,
                                railCardWidth = spec.railCardDp.dp,
                                heroWithGrid = spec.homeSplitPanes,
                                onActiveHeroChanged = { heroItemState.value = it },
                                onPreview = { spotlightItem = it },
                            )
                        }
                    }

                    1 -> {
                        CategoryPane(
                            categories = s.categories,
                            selected = catIdx,
                            onSelect = { idx ->
                                catIdx = idx
                                vm.onShown(idx)
                            },
                            cs = s.cat(catIdx),
                            category = s.categories[catIdx],
                            topPadding = topPad,
                            bottomPadding = bottomReserve,
                            gridState =
                                gridStates.getOrPut(catIdx) {
                                    val p = savedScroll[catIdx]
                                    androidx.compose.foundation.lazy.grid
                                        .LazyGridState(p?.first ?: 0, p?.second ?: 0)
                                },
                            onScroll = { idx, off -> savedScroll[catIdx] = idx to off },
                            onOpenDetail = onOpenDetail,
                            onRetry = { vm.loadData(catIdx) },
                            onNearEnd = { vm.loadMore(catIdx) },
                            onRefresh = { vm.refresh(catIdx) },
                            // 首页滚动时，预加载的分类页不订阅顶栏状态，也不重建玻璃分类条。
                            chipsVisible = !pageVisible || chromeVisible,
                            onScrollDir = { down -> chromeVisible = !down },
                            columns = spec.gridColumns,
                            posterHeight = posterDp,
                            sidePadding = sideDp,
                            chipHeight = 48.dp,
                            chipsSidePadding = sideDp,
                            onPreview = { spotlightItem = it },
                        )
                    }

                    2 -> {
                        DiscoverPane(
                            pool = picks,
                            resume = discoverResume,
                            uiState = discoverUi,
                            topPadding = topPad,
                            bottomPadding = bottomReserve,
                            sidePadding = discoverSideDp,
                            onOpenDetail = onOpenDetail,
                            onShuffle = { discoSeed++ },
                            active = pagerState.targetPage == 2,
                            preparing = !poolReady,
                            onScrollDir = { down -> chromeVisible = !down },
                            feedKey = discoSeed,
                            onNeedMore = {
                                val more =
                                    (1..6)
                                        .filter { idx ->
                                            val c = s.cat(idx)
                                            c.hasMore && !c.loadingMore && !c.loading
                                        }.shuffled()
                                        .take(2)
                                more.forEach { vm.loadMore(it) }
                            },
                        )
                    }

                    3 -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            MineScreen(
                                onOpenFavorites = onOpenFavorites,
                                onOpenHistory = onOpenHistory,
                                onOpenDownloads = onOpenDownloads,
                                onOpenSettings = onOpenSettings,
                                onOpenSourceStatus = onOpenSourceStatus,
                                onOpenLiveChannels = onOpenLiveChannels,
                                onOpenLogin = onOpenLogin,
                                topPadding = topPad,
                                bottomPadding = bottomReserve,
                                modifier = Modifier.widthIn(max = 720.dp).fillMaxHeight(),
                            )
                        }
                    }
                }
                }
                }
            }
        },
        overlay = {
            androidx.compose.animation.AnimatedVisibility(
                visible = chromeVisible && pagerState.targetPage == 0,
                enter = fadeIn(tween(200, easing = DyMotion.FluidEase)),
                exit = fadeOut(tween(150, easing = DyMotion.ExitEase)),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Box(Modifier.fillMaxWidth()) {
                    ScrollEdgeScrim(top = true, height = 84.dp)
                }
            }
            if (chromeVisible) {
                ScrollEdgeScrim(top = false, height = 98.dp)
            }
            RetainedChrome(
                visible = chromeVisible && pagerState.targetPage != 3,
                modifier =
                    Modifier
                        .widthIn(max = AdaptiveSpec.MAX_FULLSCREEN_DP.dp)
                        .align(Alignment.TopCenter),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(start = sideDp, end = sideDp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiquidGlassButton(
                        onClick = { easterEggOpen = true },
                        modifier = Modifier
                            .height(44.dp)
                            .onGloballyPositioned { coords ->
                                val pos = coords.positionInRoot()
                                logoOriginPx = Offset(
                                    x = pos.x + coords.size.width * 0.5f,
                                    y = pos.y + coords.size.height * 0.5f,
                                )
                            },
                        shape = CapsuleShape,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DyIcon(
                                icon = DyIcons.Lantern,
                                tint = Palette.Brand,
                                size = 20.dp,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            Text(
                                text = "灯影",
                                style = MaterialTheme.typography.titleLarge,
                                color = Palette.TextPrimary,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    LiquidGlassButton(
                        onClick = { onOpenSearch("") },
                        modifier =
                            Modifier
                                .weight(1f)
                                .widthIn(max = 560.dp)
                                .height(44.dp),
                        shape = CapsuleShape,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DyIcon(
                                icon = DyIcons.Search,
                                tint = Palette.TextSecondary,
                                size = 18.dp,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Text(
                                text = "搜索片名、演员",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Palette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            RetainedChrome(
                visible = chromeVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                BottomDock(
                    items = DOCK_ITEMS,
                    selectedKey = DOCK_KEYS[pagerState.targetPage],
                    pagerPosition = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
                    isPagerScrolling = { pagerState.isScrollInProgress },
                    isPagerUserDragging = { pagerUserDraggingState.value },
                    onSelect = { item ->
                        scope.launch {
                            val targetPage = DOCK_KEYS.indexOf(item.key).coerceAtLeast(0)
                            val distance = abs(targetPage - pagerState.currentPage)
                            if (distance > 1) {
                                pagerState.scrollToPage(targetPage)
                            } else {
                                pagerState.animateScrollToPage(
                                    page = targetPage,
                                    animationSpec = DyMotion.SnappySpring,
                                )
                            }
                        }
                    },
                )
            }
            if (pagerState.targetPage == 0) {
                GlassPullIndicator(
                    state = homePullState,
                    isRefreshing = homePullRefreshing,
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(top = 56.dp + 8.dp),
                )
            }
            LanternEasterEggOverlay(
                visible = easterEggOpen,
                logoOriginPx = logoOriginPx,
                onDismiss = { easterEggOpen = false },
            )
            if (spotlightItem != null) {
                PosterSpotlightOverlay(
                    item = spotlightItem,
                    onDismiss = { spotlightItem = null },
                    onWatch = { v -> onOpenDetail(detailRoute(v)) },
                    onSearch = { kw -> onOpenSearch(kw) },
                )
            }
        },
    )
}

@Composable
private fun RetainedChrome(
    visible: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    // 反向滚动时复用玻璃控件。淡出后不放置子树，避免透明控件拦截点击。
    val opacity = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (visible) tween(220, easing = DyMotion.FluidEase)
            else tween(170, easing = DyMotion.ExitEase),
        label = "chromeOpacity",
    )
    val placed = remember(opacity) { derivedStateOf { opacity.value > 0f } }
    Box(modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        layout(child.width, child.height) {
            if (placed.value) child.placeWithLayer(0, 0) { alpha = opacity.value }
        }
    }) { content() }
}

/** 独立叶子节点：仅订阅当前 Hero 项并异步解析主色写入 [target]，避免触发 [IndexScreen] 整页重组。 */
@Composable
private fun HeroAmbientResolver(
    heroItemState: androidx.compose.runtime.State<VideoItem?>,
    target: androidx.compose.runtime.MutableState<AmbientPair?>,
) {
    val item = heroItemState.value
    val pair = rememberPosterAmbient(
        url = item?.let { it.vod_pic_land.ifBlank { it.vod_pic } } ?: "",
        title = item?.vod_name ?: "",
    )
    androidx.compose.runtime.SideEffect {
        if (target.value != pair) target.value = pair
    }
}

/** BottomDock 的四个入口；顺序与 [DOCK_KEYS] 一一对应。 */
private val DOCK_ITEMS =
    listOf(
        DockSpec(key = "home", label = "首页", icon = DyIcons.Lantern),
        DockSpec(key = "category", label = "分类", icon = DyIcons.Grid),
        DockSpec(key = "discover", label = "发现", icon = DyIcons.Compass),
        DockSpec(key = "mine", label = "我的", icon = DyIcons.Person),
    )

/** Dock 项 key，下标与 Pager 页一一对应。 */
private val DOCK_KEYS = listOf("home", "category", "discover", "mine")

/** 发现页 16:9 大图流的最大内容宽度（大屏居中留白）。 */
private const val DISCOVER_MAX_WIDTH_DP = 720f

/**
 * 推荐标签页，按首页版块流展示内容，布局由 [HomeFeedView] 负责。
 *
 * 数据源优先取自豆瓣，失败后依次回落到 AH 与 tv189；页面消费 [IndexViewModel.CatState.sections]，与聚合分类的平铺列表状态互不干扰。
 */
@Composable
private fun RecommendPage(
    cs: IndexViewModel.CatState,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpen: (VideoItem) -> Unit,
    onRetry: () -> Unit,
    state: androidx.compose.foundation.lazy.LazyListState,
    columns: Int,
    sidePadding: Dp,
    contentMax: Dp,
    heroMax: Dp,
    railCardWidth: Dp,
    heroWithGrid: Boolean,
    onActiveHeroChanged: (VideoItem?) -> Unit = {},
    onPreview: ((VideoItem) -> Unit)? = null,
) {
    when {
        cs.loading && cs.sections.isEmpty() -> {
            HomeFeedSkeleton(
                topPadding = topPadding,
                bottomPadding = bottomPadding,
                columns = columns,
                sidePadding = sidePadding,
                contentMax = contentMax,
                heroMax = heroMax,
                railCardWidth = railCardWidth,
                heroWithGrid = heroWithGrid,
            )
        }

        cs.sections.isEmpty() && cs.errMsg.isNotEmpty() -> {
            ErrorView(message = cs.errMsg, onRetry = onRetry)
        }

        cs.sections.isEmpty() -> {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(top = topPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("首页暂时没有内容", style = MaterialTheme.typography.bodyLarge, color = Palette.TextSecondary)
                Text(
                    "下拉刷新再试一次。还是没有，去“我的”里打开更多片源。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        else -> {
            HomeFeedView(
                sections = cs.sections,
                topPadding = topPadding,
                bottomPadding = bottomPadding,
                state = state,
                columns = columns,
                sidePadding = sidePadding,
                contentMax = contentMax,
                heroMax = heroMax,
                railCardWidth = railCardWidth,
                heroWithGrid = heroWithGrid,
                onOpen = onOpen,
                onActiveHeroChanged = onActiveHeroChanged,
                onPreview = onPreview,
            )
        }
    }
}

/**
 * 分类玻璃胶囊已提升为公共组件 [com.dengying.player.ui.components.GlassChip]，
 * 顶部分类条与天翼频道 tab 共用。
 */

/**
 * 聚合分类网格（原 `VideoGrid`，玻璃化后更名）：3 列海报网格 + 无限加载。
 * v4：豆瓣榜单头移入独立的「发现」窗格，此页只管分类内容。
 */
@Composable
private fun PageContent(
    cs: IndexViewModel.CatState,
    category: String,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpenDetail: (String) -> Unit,
    onRetry: () -> Unit,
    onNearEnd: () -> Unit,
    state: androidx.compose.foundation.lazy.grid.LazyGridState,
    columns: Int,
    posterHeight: Dp,
    sidePadding: Dp,
    onPreview: ((VideoItem) -> Unit)? = null,
) {
    val pageMode = when {
        cs.loading && cs.items.isEmpty() -> 0
        cs.errMsg != null && cs.items.isEmpty() -> 1
        cs.items.isEmpty() -> 2
        else -> 3
    }
    when (pageMode) {
            0 -> {
                SkeletonGrid(
                    topPadding = topPadding,
                    bottomPadding = bottomPadding,
                    columns = columns,
                    posterHeight = posterHeight,
                    sidePadding = sidePadding,
                )
            }

            1 -> {
                ErrorView(message = cs.errMsg ?: "", onRetry = onRetry)
            }

            2 -> {
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(top = topPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("暂无内容，下拉刷新试试", style = MaterialTheme.typography.bodyLarge, color = Palette.TextSecondary)
                }
            }

            else -> {
                LaunchedEffect(state, cs.items.size, cs.hasMore) {
                    if (!cs.hasMore) return@LaunchedEffect
                    androidx.compose.runtime
                        .snapshotFlow {
                            val last =
                                state.layoutInfo.visibleItemsInfo
                                    .lastOrNull()
                                    ?.index ?: -1
                            val scrolled = state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0
                            last to scrolled
                        }.collect { (last, scrolled) ->
                            if (scrolled && last >= cs.items.size - 6 && !cs.loading && !cs.loadingMore) onNearEnd()
                        }
                }
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    state = state,
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = bottomPadding, top = topPadding),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        count = cs.items.size,
                        key = { "$category-${cs.items[it].vod_id}" },
                        contentType = { "video-card" },
                    ) { i ->
                        val item = cs.items[i]
                        VideoCard(
                            v = item,
                            posterHeight = posterHeight,
                            modifier = if (i < 6) Modifier.staggeredCascadeEnter(
                                i, columns = columns, scrolling = { state.isScrollInProgress },
                            ) else Modifier,
                            onClick = {
                                onOpenDetail(
                                    Routes.detail(
                                        vodId = item.vod_id,
                                        source = item._source ?: "",
                                        name = item.vod_name ?: "",
                                        pic = item.vod_pic ?: "",
                                        vodUri = item.vod_uri ?: "",
                                        year = TitleKey.yearOf(item),
                                    ),
                                )
                            },
                            onLongClick = onPreview?.let { { it(item) } },
                        )
                    }
                    if (cs.hasMore) {
                        item(key = "load-more", span = { GridItemSpan(maxLineSpan) }, contentType = "load-more") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (cs.loadingMore) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = Palette.TextSecondary,
                                        )
                                        Text(
                                            text = "正在加载更多…",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Palette.TextSecondary,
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

/** 首页海报卡：玻璃底、圆角海报、集数/评分角标、单行标题。 */
@Composable
private fun VideoCard(
    v: VideoItem,
    posterHeight: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val anchor = rememberPosterAnchor(v.vod_pic)
    GlassSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .tactileCombinedClickable(
                    pressedScale = 0.96f,
                    hapticOnLongClick = true,
                    onLongClick = onLongClick,
                    onClick = { anchor.open(onClick) },
                ),
        shape = RoundedCornerShape(16.dp),
        elevation = 4.dp,
        liquid = false,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box {
                Poster(
                    url = v.vod_pic,
                    title = v.vod_name,
                    modifier =
                        Modifier.then(anchor.modifier)
                            .fillMaxWidth()
                            .height(posterHeight),
                    cornerRadius = 16,
                )
                if (!v.vod_remarks.isNullOrBlank()) {
                    Text(
                        text = v.vod_remarks ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(6.dp)
                                .background(Palette.BadgeScrim, CapsuleShape)
                                .border(0.5.dp, Color.White.copy(alpha = 0.22f), CapsuleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = v.vod_name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = Palette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 9.dp, vertical = 8.dp),
            )
        }
    }
}

/** 分类窗格，在页内组合 [GlassChip] 分类标签行与聚合分类视频网格。 */
@Composable
private fun CategoryPane(
    categories: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    cs: IndexViewModel.CatState,
    category: String,
    topPadding: Dp,
    bottomPadding: Dp,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    onScroll: (Int, Int) -> Unit,
    onOpenDetail: (String) -> Unit,
    onRetry: () -> Unit,
    onNearEnd: () -> Unit,
    onRefresh: () -> Unit,
    chipsVisible: Boolean = true,
    onScrollDir: (Boolean) -> Unit = {},
    columns: Int = 3,
    posterHeight: Dp = 140.dp,
    sidePadding: Dp = 12.dp,
    chipHeight: Dp = 44.dp,
    chipsSidePadding: Dp = 12.dp,
    onPreview: ((VideoItem) -> Unit)? = null,
) {
    ScrollDirWatcher(
        pos = { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset },
        onHide = onScrollDir,
    )
    Column(Modifier.fillMaxSize()) {
        val pullState =
            androidx.compose.material3.pulltorefresh
                .rememberPullToRefreshState()
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = cs.refining,
            onRefresh = onRefresh,
            state = pullState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                GlassPullIndicator(
                    state = pullState,
                    isRefreshing = cs.refining,
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = topPadding + 52.dp),
                )
            },
        ) {
            Box(Modifier.fillMaxSize()) {
                PageContent(
                    cs = cs,
                    category = category,
                    topPadding = topPadding + chipHeight + 12.dp,
                    bottomPadding = bottomPadding,
                    onOpenDetail = onOpenDetail,
                    onRetry = onRetry,
                    onNearEnd = onNearEnd,
                    state = gridState,
                    columns = columns,
                    posterHeight = posterHeight,
                    sidePadding = sidePadding,
                    onPreview = onPreview,
                )
                RetainedChrome(
                    visible = chipsVisible,
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    val catLabels = remember(categories) { categories.drop(1) }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = topPadding, start = chipsSidePadding, end = chipsSidePadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        LiquidSegmentedControl(
                            items = catLabels,
                            selectedIndex = (selected - 1).coerceIn(0, (catLabels.size - 1).coerceAtLeast(0)),
                            onSelect = { idx -> onSelect(idx + 1) },
                            height = chipHeight,
                            modifier = Modifier.widthIn(max = 840.dp),
                        )
                    }
                }
            }
        }
    }
    LaunchedEffect(gridState) {
        androidx.compose.runtime
            .snapshotFlow {
                gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            }.collect { (idx, off) -> onScroll(idx, off) }
    }
}

/** 发现页无限流：每批追加的条数（滚近尾部 +1 批）——常量与取片器见 [DiscoverFeed.kt] */

/**
 * 滚动方向监视器，通过 [androidx.compose.runtime.snapshotFlow] 订阅 `pos` 返回的首可见项位置与偏移以控制悬浮控件显隐。
 *
 * 采用累计位移超过 80px 阈值再切换的防抖策略，跨项移动时以项下标差乘以 `100000` 换算位移量级；累计下滑触发 `onHide(true)`，累计上滑触发 `onHide(false)`。
 */
@Composable
private fun ScrollDirWatcher(
    pos: () -> Pair<Int, Int>,
    onHide: (Boolean) -> Unit,
) {
    val cur by androidx.compose.runtime.rememberUpdatedState(pos)
    val report by androidx.compose.runtime.rememberUpdatedState(onHide)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        var prev = cur()
        var accum = 0
        androidx.compose.runtime.snapshotFlow { cur() }.collect { now ->
            if (now.first == 0 && now.second < 40) {
                accum = 0
                prev = now
                report(false)
                return@collect
            }
            val d =
                if (now.first == prev.first) {
                    now.second - prev.second
                } else {
                    (now.first - prev.first).coerceIn(-3, 3) * 140
                }
            prev = now
            if (d == 0) return@collect
            if ((accum > 0 && d < 0) || (accum < 0 && d > 0)) {
                accum = 0
            }
            accum += d
            if (accum > 110) {
                accum = 0
                report(true)
            } else if (accum < -110) {
                accum = 0
                report(false)
            }
        }
    }
}

/**
 * 发现窗格，提供随机推荐与内嵌自动播放的无限流列表。
 *
 * 从 [pool] 中按 [DISCOVER_BATCH] 分批追加内容并在取尽后经 [DiscoverFeedSource] 重洗轮播（支持 [onShuffle] 刷新）；滚动停止后自动解析并起播最接近视口中心且可见面积过半的条目，拖动期间不起播。
 */

/**
 * 发现页的内存态恢复状态持有者，用于在 Pager 跨页销毁并重建 [DiscoverPane] 时保留滚动位置、解析状态与续播进度。
 *
 * 由常驻组合的 [IndexScreen] 持有，仅保存在内存中，进程重启后重置。
 */
internal class DiscoverResume {
    /** 列表滚动位置（项下标 + 项内偏移）。 */
    val listIndex = androidx.compose.runtime.mutableIntStateOf(0)
    val listOffset = androidx.compose.runtime.mutableIntStateOf(0)

    /** 当前自动播放的项（-1 = 无）。 */
    val playingIdx = androidx.compose.runtime.mutableIntStateOf(-1)

    /** 引擎里装的是不是本窗格这一项（-1 = 没起播过）。 */
    val startedIdx = androidx.compose.runtime.mutableIntStateOf(-1)

    /** 各项断点（下标 → ms）。 */
    val paused = androidx.compose.runtime.mutableStateMapOf<Int, Long>()

    /** 解析结果缓存：下标 → (直链, headers, 是否试看链)。跨重建复用，免二次解析。 */
    val resolved = androidx.compose.runtime.mutableStateMapOf<Int, Triple<String, String, Boolean>>()

    /** 详情页返回要求保持暂停的卡片下标（-1 = 无）。滚离中心/新点击/换批时清除。 */
    val heldPausedIdx = androidx.compose.runtime.mutableIntStateOf(-1)

    /** 详情页返回因集数不匹配而禁止自动播放的卡片下标（-1 = 无）。 */
    val suppressPlayIdx = androidx.compose.runtime.mutableIntStateOf(-1)

    /** 详情页返回时确实保留了预览引擎继续播放的卡片下标（M2，-1 = 无）。 */
    val keptPlayingIdx = androidx.compose.runtime.mutableIntStateOf(-1)

    /** 各下标最近一次真正 setMedia 到引擎的 headers，用于判断同 URL 但 headers 变化必须重载。 */
    val loadedHeaders = androidx.compose.runtime.mutableStateMapOf<Int, String>()

    /** 每下标解析结果代际：apply/cancelPending 递增；与 resetGeneration 组合成解析快照代际。 */
    val resolvedGeneration = HashMap<Int, Int>()

    /** 换批重置纪元；旧 resolver 捕获的代际包含旧纪元，重置后自动失配。 */
    var resetGeneration: Int = 0

    /** 丢弃过期结果且仍然没有 resolved 时递增，用于重新触发解析 effects。 */
    val resolutionEpoch = androidx.compose.runtime.mutableIntStateOf(0)

    fun generationOf(idx: Int): Int = resetGeneration + (resolvedGeneration[idx] ?: 0)

    fun bumpGeneration(idx: Int) {
        resolvedGeneration[idx] = (resolvedGeneration[idx] ?: 0) + 1
    }

    fun resetResolutionGeneration() {
        resolvedGeneration.clear()
        resetGeneration++
        resolutionEpoch.intValue++
    }
}

/**
 * 发现页的跨导航状态持有者，由 `IndexViewModel` 随导航返回栈条目生命周期持有。
 *
 * 仅保存可重建的输入与已生成的列表状态（不持有 Composable 对象），确保从详情页返回时复用既有批次与状态。
 */
internal class DiscoverUiState {
    val resume = DiscoverResume()
    val returnController = DiscoverReturnController()

    private var feedKey: Long = Long.MIN_VALUE
    private var feedSource: DiscoverFeedSource? = null
    private var feed: MutableList<DiscoverEntry>? = null

    /** 取（必要时创建）本批的批次源与显示列表。换批 [key] 变才重置。 */
    fun feedFor(
        key: Long,
        pool: List<VideoItem>,
    ): Pair<DiscoverFeedSource, MutableList<DiscoverEntry>> {
        if (key != feedKey) {
            feedKey = key
            feedSource = null
            feed = null
            resume.resolved.clear()
            resume.paused.clear()
            resume.heldPausedIdx.intValue = -1
            resume.suppressPlayIdx.intValue = -1
            resume.keptPlayingIdx.intValue = -1
            resume.loadedHeaders.clear()
            resume.resetResolutionGeneration()
            resume.startedIdx.intValue = -1
            resume.playingIdx.intValue = -1
            returnController.cancelPending(resume)
            DiscoverReturnHandoff.clear()
        }
        val src = feedSource ?: DiscoverFeedSource().also { feedSource = it }
        val list =
            feed ?: androidx.compose.runtime.mutableStateListOf<DiscoverEntry>().also {
                if (pool.isNotEmpty()) it.addAll(src.nextBatch(pool))
                feed = it
            }
        return src to list
    }
}

@Composable
private fun DiscoverPane(
    pool: List<VideoItem>,
    resume: DiscoverResume,
    uiState: DiscoverUiState,
    topPadding: Dp,
    bottomPadding: Dp,
    /** 超宽屏把 16:9 卡片夹到约 900dp 并居中（手机为 12dp）。 */
    sidePadding: Dp = 12.dp,
    onOpenDetail: (String) -> Unit,
    onShuffle: () -> Unit,
    active: Boolean,
    preparing: Boolean,
    onScrollDir: (Boolean) -> Unit = {},
    feedKey: Long = 0L,
    onNeedMore: () -> Unit = {},
) {
    val listState =
        androidx.compose.foundation.lazy.rememberLazyListState(
            initialFirstVisibleItemIndex = resume.listIndex.intValue,
            initialFirstVisibleItemScrollOffset = resume.listOffset.intValue,
        )
    ScrollDirWatcher(
        pos = { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset },
        onHide = onScrollDir,
    )
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (i, o) ->
                resume.listIndex.intValue = i
                resume.listOffset.intValue = o
            }
    }
    val deps = UiDepsHolder.get()
    val pendingReturn = uiState.returnController.pending
    val returnPayload by DiscoverReturnHandoff.payload.collectAsState()
    val engine =
        remember {
            runCatching { deps.engineHost.previewEngine() }
                .getOrElse { runCatching { deps.engineHost.engine() }.getOrElse { com.dengying.player.player.NullPlayerEngine } }
        }
    val (feedSource, feed) = remember(feedKey, uiState) { uiState.feedFor(feedKey, pool) }
    val currentPool by androidx.compose.runtime.rememberUpdatedState(pool)
    val activeLatest by androidx.compose.runtime.rememberUpdatedState(active)

    fun appendBatch() {
        val more = feedSource.nextBatch(currentPool)
        if (more.isNotEmpty()) feed.addAll(more)
    }
    LaunchedEffect(pool) {
        if (feed.isEmpty() && pool.isNotEmpty()) feed.addAll(feedSource.nextBatch(pool))
    }
    val resolved = resume.resolved
    val inFlight = remember(feedKey) { mutableStateListOf<Int>() }
    val resolveSlots = remember(feedKey) { kotlinx.coroutines.sync.Semaphore(2) }
    var seenFeedKey by remember { mutableStateOf(feedKey) }
    LaunchedEffect(feedKey) {
        if (seenFeedKey != feedKey) {
            seenFeedKey = feedKey
            resume.resolved.clear()
            resume.paused.clear()
            resume.heldPausedIdx.intValue = -1
            resume.suppressPlayIdx.intValue = -1
            resume.keptPlayingIdx.intValue = -1
            resume.loadedHeaders.clear()
            resume.resetResolutionGeneration()
            resume.startedIdx.intValue = -1
            resume.playingIdx.intValue = -1
            uiState.returnController.cancelPending(resume)
            DiscoverReturnHandoff.clear()
            listState.scrollToItem(0)
        }
    }

    var playingIdx by resume.playingIdx
    var surfaceOn by remember { mutableStateOf(false) }

    fun setSurface(on: Boolean) {
        if (on != surfaceOn) {
            surfaceOn = on
            if (on) deps.engineHost.surfaceActive() else deps.engineHost.surfaceInactive()
        }
    }

    suspend fun resolveChainOf(
        idx: Int,
        altLimit: Int = 3,
        forceNet: Boolean = false,
        waitForFullSource: Boolean = false,
    ): Triple<String, String, Boolean>? {
        val vod = feed[idx].vod
        val cacheKey = DiscoverUrlCache.key(vod._source ?: "", vod.vod_id, 0)
        if (!forceNet) {
            DiscoverUrlCache.get(cacheKey)?.let {
                return Triple(it.url, it.headers, it.previewOnly)
            }
        }
        val result =
            runCatching {
                com.dengying.player.playback.resolvePlayChain(
                    repo = deps.sources,
                    raw = discoverRawUrl(deps, vod, forceNet = forceNet),
                    source = vod._source ?: "",
                    vodId = vod.vod_id,
                    vodName = vod.vod_name ?: "",
                    episodeIndex = 0,
                    year = TitleKey.yearOf(vod),
                    ioDispatcher = com.dengying.player.platform.ioDispatcher,
                    altLimit = altLimit,
                    waitForFullSource = waitForFullSource,
                )
            }.getOrNull()?.let { Triple(it.url, it.headers, it.previewOnly) }
        if (result != null && result.first.isNotEmpty()) {
            DiscoverUrlCache.put(cacheKey, result.first, result.second, result.third)
            com.dengying.player.ui.AppStartupSignals
                .markFirstPlayableUrl()
        }
        return result
    }

    LaunchedEffect(feedKey, feed.size >= 3, active, pendingReturn, resume.resolutionEpoch.intValue) {
        if (!active || feed.size < 3) return@LaunchedEffect
        val center = snapshotFlow { playingIdx }.first { it >= 0 }
        (0 until feed.size)
            .filter { it != center }
            .sortedBy { kotlin.math.abs(it - center) }
            .take(3)
            .forEach { idx ->
                val vod = feed[idx].vod
                val vodId = vod.vod_id
                val vodSrc = vod._source ?: ""
                if (resolved[idx] == null && idx !in inFlight &&
                    !uiState.returnController.isAwaiting(vodId, vodSrc)
                ) {
                    val gen = resume.generationOf(idx)
                    inFlight.add(idx)
                    launch(com.dengying.player.data.net.NetPriority.Background) {
                        var retryNeeded = false
                        try {
                            resolveSlots.withPermit {
                                val r = resolveChainOf(idx) ?: Triple("", "", false)
                                val canWrite = DiscoverPlaybackRules.canWriteResolution(
                                    currentGeneration = resume.generationOf(idx),
                                    capturedGeneration = gen,
                                    resolvedPresent = resolved[idx] != null,
                                    awaitingReturn = uiState.returnController.isAwaiting(vodId, vodSrc),
                                )
                                if (canWrite) {
                                    resolved[idx] = r
                                } else if (resolved[idx] == null &&
                                    !uiState.returnController.isAwaiting(vodId, vodSrc)
                                ) {
                                    retryNeeded = true
                                }
                            }
                        } finally {
                            inFlight.remove(idx)
                            if (retryNeeded) resume.resolutionEpoch.intValue++
                        }
                    }
                }
            }
    }

    LaunchedEffect(feedKey, feed.isNotEmpty(), active, pendingReturn, resume.resolutionEpoch.intValue) {
        if (!active || feed.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo
                .map { it.index }
                .sorted()
        }.collect { visible ->
            val li = listState.layoutInfo
            val center = li.viewportStartOffset + li.viewportSize.height / 2
            visible
                .map { idx ->
                    idx to
                        (
                            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }?.let {
                                kotlin.math.abs(it.offset + it.size / 2 - center)
                            }
                                ?: Int.MAX_VALUE
                        )
                }.sortedBy { it.second }
                .forEach { (idx, _) ->
                    if (idx >= feed.size) return@forEach
                    val vod = feed[idx].vod
                    val vodId = vod.vod_id
                    val vodSrc = vod._source ?: ""
                    if (resolved[idx] == null && idx !in inFlight &&
                        !uiState.returnController.isAwaiting(vodId, vodSrc)
                    ) {
                        val gen = resume.generationOf(idx)
                        inFlight.add(idx)
                        launch {
                            var retryNeeded = false
                            try {
                                resolveSlots.withPermit {
                                    val r = resolveChainOf(idx)
                                    val canWrite = DiscoverPlaybackRules.canWriteResolution(
                                        currentGeneration = resume.generationOf(idx),
                                        capturedGeneration = gen,
                                        resolvedPresent = resolved[idx] != null,
                                        awaitingReturn = uiState.returnController.isAwaiting(vodId, vodSrc),
                                    )
                                    if (canWrite) {
                                        resolved[idx] = r ?: Triple("", "", false)
                                    } else if (resolved[idx] == null &&
                                        !uiState.returnController.isAwaiting(vodId, vodSrc)
                                    ) {
                                        retryNeeded = true
                                    }
                                }
                            } finally {
                                inFlight.remove(idx)
                                if (retryNeeded) resume.resolutionEpoch.intValue++
                            }
                        }
                    }
                }
        }
    }

    LaunchedEffect(active) {
        setSurface(active)
    }

    val pausedPositions = resume.paused
    var startedIdx by resume.startedIdx

    LaunchedEffect(
        playingIdx,
        active,
        resolved[playingIdx]?.first,
        resolved[playingIdx]?.second,
        resolved[playingIdx]?.third,
        pendingReturn,
        resume.heldPausedIdx.intValue,
        resume.suppressPlayIdx.intValue,
        resume.keptPlayingIdx.intValue,
    ) {
        val idx = playingIdx
        if (startedIdx >= 0 && (startedIdx != idx || !active)) {
            // 只有引擎仍装着该卡的媒体，才允许把当前位置记成该卡的断点；
            // 否则会把「刚被详情页接管的 B 的位置」错写进 A 的断点。
            val startedUrl = resolved[startedIdx]?.first
            if (startedUrl != null && engine.currentUrl == startedUrl) {
                pausedPositions[startedIdx] = engine.currentPosition
            }
        }
        val willSwap = !active || idx < 0 || startedIdx != idx
        val engineOwnedBySession = com.dengying.player.playback.PlaybackSession.engineOrNull() === engine
        if (willSwap && !DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(
                handoffInProgress = deps.engineHost.isHandoffInProgress(),
                adoptedBySession = engineOwnedBySession,
                // 只在「返回发现页、等待载荷落地」这个窗口内保活；离开发现页（!active）必须照常静音
                pendingReturn = active && uiState.returnController.pending != null,
            )
        ) {
            engine.pause()
        }
        if (!active || idx < 0 || idx >= feed.size) return@LaunchedEffect
        val vod = feed[idx].vod
        val vodId = vod.vod_id
        val vodSrc = vod._source ?: ""
        if (uiState.returnController.pending != null) return@LaunchedEffect
        val hit = snapshotFlow { resolved[idx] }.filterNotNull().first()
        if (hit.first.isEmpty()) return@LaunchedEffect
        if (resume.suppressPlayIdx.intValue == idx) {
            engine.pause()
            return@LaunchedEffect
        }
        val target = (pausedPositions[idx] ?: 0L).coerceAtLeast(0L)
        val sameUrl = startedIdx == idx && engine.currentUrl == hit.first
        val headersMatch = sameUrl && (resume.loadedHeaders[idx] ?: "") == hit.second
        val keptPlaying = resume.keptPlayingIdx.intValue == idx
        val holdPaused = resume.heldPausedIdx.intValue == idx
        val action = DiscoverPlaybackRules.decideDiscoverResume(
            sameUrlAndHeaders = sameUrl && headersMatch,
            keptPlaying = keptPlaying,
            holdPaused = holdPaused,
            targetMs = target,
            currentPosMs = engine.currentPosition,
            engineReadyForSeek = engine.isPlaying || engine.duration > 0L,
        )
        when (action) {
            DiscoverResumeAction.SET_MEDIA_PLAY,
            DiscoverResumeAction.SET_MEDIA_PAUSED -> {
                deps.engineHost.pauseEnginesExcept(engine)
                engine.setMedia(hit.first, hit.second, target)
                resume.loadedHeaders[idx] = hit.second
                startedIdx = idx
            }
            DiscoverResumeAction.SEEK_PLAY,
            DiscoverResumeAction.SEEK_PAUSED -> engine.seekTo(target)
            DiscoverResumeAction.PLAY_ONLY,
            DiscoverResumeAction.PAUSE_ONLY -> Unit
        }
        if (action.paused) {
            engine.pause()
            return@LaunchedEffect
        }
        deps.engineHost.pauseEnginesExcept(engine)
        if (action == DiscoverResumeAction.SET_MEDIA_PLAY) {
            startedIdx = idx
        }
        engine.play()
        if (hit.third && idx < feed.size) {
            val previewVod = feed[idx].vod
            val upgradeGen = resume.generationOf(idx)
            val previewVodId = previewVod.vod_id
            val previewVodSrc = previewVod._source ?: ""
            launch {
                val full =
                    withTimeoutOrNull(20_000) {
                        com.dengying.player.playback.findFullSource(
                            repo = deps.sources,
                            source = previewVodSrc,
                            vodName = previewVod.vod_name ?: "",
                            episodeIndex = 0,
                            ioDispatcher = com.dengying.player.platform.ioDispatcher,
                            year = TitleKey.yearOf(previewVod),
                        )
                    } ?: return@launch
                val canUpgrade = DiscoverPlaybackRules.canApplyDiscoverTrialUpgrade(
                    active = activeLatest,
                    sameCenterIndex = playingIdx == idx,
                    sameMediaUrl = engine.currentUrl == hit.first,
                    sameGeneration = resume.generationOf(idx) == upgradeGen,
                    pendingReturn = uiState.returnController.pending != null,
                    awaitingReturn = uiState.returnController.isAwaiting(previewVodId, previewVodSrc),
                    handoffInProgress = deps.engineHost.isHandoffInProgress(),
                    engineAdoptedBySession =
                        com.dengying.player.playback.PlaybackSession.engineOrNull() === engine,
                    heldPaused = resume.heldPausedIdx.intValue == idx,
                    suppressed = resume.suppressPlayIdx.intValue == idx,
                )
                if (!canUpgrade) return@launch
                val pos = engine.currentPosition
                DiscoverUrlCache.put(
                    DiscoverUrlCache.key(previewVodSrc, previewVodId, 0),
                    full.first,
                    full.second,
                    false,
                )
                resume.loadedHeaders[idx] = full.second
                resolved[idx] = Triple(full.first, full.second, false)
                deps.engineHost.pauseEnginesExcept(engine)
                engine.setMedia(full.first, full.second, pos)
                engine.play()
            }
        }
    }

    val retryCount = remember(feedKey) { mutableStateMapOf<Int, Int>() }
    val finalVerdict = remember(feedKey) { mutableStateMapOf<Int, Boolean>() }
    LaunchedEffect(playingIdx, active, resolved[playingIdx]?.first, pendingReturn, resume.resolutionEpoch.intValue) {
        val idx = playingIdx
        if (!active || idx < 0 || idx >= feed.size) return@LaunchedEffect
        val vod = feed[idx].vod
        val vodId = vod.vod_id
        val vodSrc = vod._source ?: ""
        if (uiState.returnController.isAwaiting(vodId, vodSrc)) return@LaunchedEffect
        val cur = resolved[idx]
        if (cur != null && cur.first.isNotEmpty()) return@LaunchedEffect
        val failed = cur?.first?.isEmpty() == true
        val attempts = retryCount[idx] ?: 0
        if (!DiscoverPlaybackRules.shouldRetry(
                isCenter = true,
                failed = failed,
                attempts = attempts,
            )
        ) {
            return@LaunchedEffect
        }
        val gen = resume.generationOf(idx)
        retryCount[idx] = attempts + 1
        if (attempts > 0) kotlinx.coroutines.delay(1200L * attempts)
        if (resume.generationOf(idx) != gen || uiState.returnController.isAwaiting(vodId, vodSrc)) {
            return@LaunchedEffect
        }
        val lastChance = attempts + 1 >= DiscoverPlaybackRules.MAX_CENTER_RETRY
        if (lastChance) {
            withTimeoutOrNull(20_000L) {
                deps.sources.awaitCompleteAltSources(vod.vod_name ?: "", year = TitleKey.yearOf(vod))
            }
        }
        if (resume.generationOf(idx) != gen || uiState.returnController.isAwaiting(vodId, vodSrc)) {
            return@LaunchedEffect
        }
        val r =
            resolveSlots.withPermit {
                resolveChainOf(idx, altLimit = Int.MAX_VALUE, forceNet = true)
            }
        val current = resolved[idx]
        val canWrite =
            resume.generationOf(idx) == gen &&
                !uiState.returnController.isAwaiting(vodId, vodSrc) &&
                (current == null || current.first.isEmpty())
        if (canWrite && r != null && r.first.isNotEmpty()) {
            finalVerdict[idx] = false
            resolved[idx] = r
        } else if (canWrite && lastChance) {
            finalVerdict[idx] = true
            com.dengying.player.player.PlaybackProbe
                .note("discover-give-up", "idx=$idx")
        }
    }

    LaunchedEffect(active, feedKey, uiState, returnPayload) {
        if (!active) return@LaunchedEffect
        val payload = returnPayload ?: return@LaunchedEffect
        val applied = uiState.returnController.apply(
            payload = payload,
            feed = feed,
            feedKey = feedKey,
            resume = resume,
            engineHoldsMedia = engine.currentUrl == payload.resolvedUrl,
        )
        if (applied != null) {
            com.dengying.player.player.PlaybackProbe.note(
                "discover-return-handoff-applied",
                "idx=${applied.idx} action=${applied.action} kept=${applied.keptPlaying} " +
                    "len=${payload.resolvedUrl.length} pos=${payload.positionMs} " +
                    "ep=${payload.episodeIndex} playing=${payload.wasPlaying}",
            )
            if (applied.action == DiscoverReturnAction.IGNORE_OTHER_EPISODE) {
                com.dengying.player.player.PlaybackProbe.note(
                    "discover-return-handoff-ignored",
                    "reason=ep idx=${applied.idx}",
                )
                engine.pause()
            }
        }
        if (applied == null) {
            // 载荷无处落地（pending 已超时取消 / 下标定位失败 / 来源不符）：
            // detach 过的引擎仍在出声，必须在这里收掉，否则形成无主音频。
            if (payload.keptPlaying) engine.pause()
            return@LaunchedEffect
        }
    }

    LaunchedEffect(pendingReturn, active) {
        val p = pendingReturn
        if (!active || p == null) return@LaunchedEffect
        kotlinx.coroutines.delay(1_500L)
        if (uiState.returnController.pending?.token == p.token) {
            com.dengying.player.player.PlaybackProbe.note(
                "discover-return-handoff-timeout",
                "idx=${p.idx} token=${p.token}",
            )
            uiState.returnController.cancelPending(resume)
        }
    }

    LaunchedEffect(playingIdx) {
        if (resume.heldPausedIdx.intValue != -1 && resume.heldPausedIdx.intValue != playingIdx) {
            resume.heldPausedIdx.intValue = -1
        }
        if (resume.suppressPlayIdx.intValue != -1 && resume.suppressPlayIdx.intValue != playingIdx) {
            resume.suppressPlayIdx.intValue = -1
        }
        if (resume.keptPlayingIdx.intValue != -1 && resume.keptPlayingIdx.intValue != playingIdx) {
            resume.keptPlayingIdx.intValue = -1
        }
    }

    var engineBuffering by remember { mutableStateOf(false) }
    DisposableEffect(engine) {
        val listener =
            object : com.dengying.player.player.PlayerListener {
                override fun onReady(durationMs: Long) {
                    engineBuffering = false
                }

                override fun onPlaying() {
                    engineBuffering = false
                }

                override fun onPaused() {
                    engineBuffering = false
                }

                override fun onBuffering(active: Boolean) {
                    engineBuffering = active
                    com.dengying.player.player.PlaybackProbe.note(
                        "discover-buffering",
                        "idx=$playingIdx on=$active",
                    )
                }

                override fun onCompleted() {
                    engineBuffering = false
                }

                override fun onError(
                    kind: com.dengying.player.player.PlaybackErrorKind,
                    code: Int,
                    message: String,
                ) {
                    engineBuffering = false
                }

                override fun onVideoSize(
                    width: Int,
                    height: Int,
                ) {}
            }
        engine.addListener(listener)
        onDispose { engine.removeListener(listener) }
    }
    LaunchedEffect(playingIdx) { engineBuffering = false }

    LaunchedEffect(feedKey, feed.isNotEmpty()) {
        if (feed.isEmpty()) return@LaunchedEffect

        fun visibleFraction(info: androidx.compose.foundation.lazy.LazyListItemInfo): Float {
            val li = listState.layoutInfo
            val top = maxOf(info.offset, li.viewportStartOffset)
            val bottom = minOf(info.offset + info.size, li.viewportStartOffset + li.viewportSize.height)
            return ((bottom - top).coerceAtLeast(0)).toFloat() / info.size
        }
        snapshotFlow {
            Triple(
                listState.isScrollInProgress,
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
            )
        }.collect { (scrolling, _, _) ->
            val info = listState.layoutInfo
            if (scrolling) {
                if (playingIdx >= 0) {
                    val cur = info.visibleItemsInfo.firstOrNull { it.index == playingIdx }
                    if (cur == null || visibleFraction(cur) < 0.55f) playingIdx = -1
                }
                return@collect
            }
            val center = info.viewportStartOffset + info.viewportSize.height / 2
            val best = info.visibleItemsInfo.minByOrNull { kotlin.math.abs(it.offset + it.size / 2 - center) }
            playingIdx = if (best != null && visibleFraction(best) >= 0.55f) best.index else -1
        }
    }
    LaunchedEffect(feedKey, feed.isNotEmpty()) {
        if (feed.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index ?: 0
        }.collect { last ->
            if (last >= feed.size - 4) {
                appendBatch()
                onNeedMore()
            }
        }
    }
    DisposableEffect(feedKey) {
        onDispose {
            if (startedIdx >= 0) pausedPositions[startedIdx] = engine.currentPosition
            val engineOwnedBySession = com.dengying.player.playback.PlaybackSession.engineOrNull() === engine
            if (!DiscoverPlaybackRules.shouldKeepPreviewAliveOnLeave(
                    handoffInProgress = deps.engineHost.isHandoffInProgress(),
                    adoptedBySession = engineOwnedBySession,
                )
            ) {
                engine.pause()
            }
            setSurface(false)
        }
    }
    if (pool.isEmpty()) {
        if (preparing) {
            DiscoverSkeleton(topPadding, bottomPadding, sidePadding = sidePadding)
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(top = topPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("先去首页逛一圈，再来发现好片", style = MaterialTheme.typography.bodyLarge, color = Palette.TextSecondary)
                Text(
                    "发现页从首页内容里随机抽选",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        return
    }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = false,
        onRefresh = onShuffle,
        modifier = Modifier.fillMaxSize(),
    ) {
        androidx.compose.foundation.lazy.LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = sidePadding, top = topPadding, end = sidePadding, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(count = feed.size, key = { feed[it].key }) { idx ->
                val item = feed[idx].vod
                val hit = resolved[idx]
                val suppressed = resume.suppressPlayIdx.intValue == idx
                val mediaReady = DiscoverPlaybackRules.cardMediaReady(
                    isCenter = playingIdx == idx,
                    loadedByCard = startedIdx == idx,
                    hitUrl = hit?.first,
                    engineUrl = engine.currentUrl,
                    suppressed = suppressed,
                )
                val failedNow =
                    DiscoverPlaybackRules.finalFailure(
                        emptyUrl = playingIdx == idx && hit != null && hit.first.isEmpty(),
                        attempts = retryCount[idx] ?: 0,
                        allSourcesDone = finalVerdict[idx] == true,
                    )
                DiscoverVideoCard(
                    item = item,
                    isCenter = playingIdx == idx,
                    resolving = playingIdx == idx && hit == null,
                    failed = failedNow,
                    preview = playingIdx == idx && hit != null && hit.third,
                    engine = engine,
                    onOpenDetail = onOpenDetail,
                    mediaReady = mediaReady,
                    buffering =
                        playingIdx == idx && mediaReady && engineBuffering ||
                            (playingIdx == idx && hit != null && hit.first.isEmpty() && !failedNow),
                    suppressed = suppressed,
                    cardMediaProvider = { resume.resolved[idx]?.let { it.first to it.second } },
                    onPrepareNavigate = { startAtMs ->
                        val source = item._source ?: ""
                        uiState.returnController.begin(
                            originVodId = item.vod_id,
                            originSource = source,
                            idx = idx,
                            feedKey = feedKey,
                        )
                        resume.heldPausedIdx.intValue = -1
                        resume.suppressPlayIdx.intValue = -1
                        resume.keptPlayingIdx.intValue = -1
                        if (startAtMs < 0L) {
                            if (startedIdx >= 0) {
                                val startedUrl = resume.resolved[startedIdx]?.first
                                if (startedUrl != null && engine.currentUrl == startedUrl) {
                                    pausedPositions[startedIdx] = engine.currentPosition
                                }
                                // 引擎即将被详情页会话重新装填（或已停在本卡之外），不再属于任何发现卡
                                resume.startedIdx.intValue = -1
                            }
                            deps.engineHost.pauseEnginesExcept(null)
                            engine.pause()
                        }
                    },
                )
            }
        }
    }
}

/** 发现页单片卡片，采用 16:9 内嵌播放窗与窗下信息条布局（信息条不遮挡画面），点击卡片进入详情页。 */
@Composable
private fun DiscoverVideoCard(
    item: VideoItem,
    /** 是否视口中心卡：只有中心卡会挂 VideoSurface。 */
    isCenter: Boolean,
    resolving: Boolean,
    failed: Boolean,
    preview: Boolean,
    engine: PlayerEngine,
    onOpenDetail: (String) -> Unit,
    /** 本卡媒体已装进引擎。false = 还在解析/卡住，此时不挂视图，避免上一集残帧。 */
    mediaReady: Boolean = false,
    /** 引擎正在缓冲（发现页自己订阅 onBuffering）。 */
    buffering: Boolean = false,
    /** 本卡是否处于返回后禁止自动播放状态。 */
    suppressed: Boolean = false,
    /** 点击瞬间本卡自己的直链与请求头（来自该卡的解析结果，不读取引擎地址兜底）。 */
    cardMediaProvider: () -> Pair<String, String>? = { null },
    /** 点击导航前回调：登记等待返回来源，并在无预览交接时先暂停引擎（M1）。 */
    onPrepareNavigate: (Long) -> Unit = {},
) {
    var playerBounds by remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            elevation = 10.dp,
            liquid = false,
        ) {
            Column {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .onGloballyPositioned { playerBounds = it.boundsInWindow() }
                            .clickable {
                                val source = item._source ?: ""
                                val deps =
                                    com.dengying.player.ui.UiDepsHolder
                                        .get()
                                val cacheKey =
                                    com.dengying.player.ui.UiDeps
                                        .detailCacheKey(source, item.vod_id)
                                val cachedDetail = deps.detailCache.get(cacheKey)
                                if (cachedDetail == null) deps.detailCache.put(cacheKey, item)
                                val media = cardMediaProvider()
                                val cardUrl = media?.first.orEmpty()
                                val startAtMs = DiscoverPlaybackRules.cardHandoffStartAtMs(
                                    isCenter = isCenter,
                                    cardUrl = cardUrl,
                                    engineUrl = engine.currentUrl,
                                    positionMs = engine.currentPosition,
                                )
                                onPrepareNavigate(startAtMs)
                                if (startAtMs < 0L) DiscoverHero.clear()
                                com.dengying.player.player.PlaybackProbe.note(
                                    "handoff-gate",
                                    "center=$isCenter cardLen=${cardUrl.length} urlLen=${engine.currentUrl?.length ?: -1} pos=${engine.currentPosition} start=$startAtMs suppressed=$suppressed",
                                )
                                playerBounds?.let { r ->
                                    if (startAtMs >= 0L) {
                                        DiscoverHero.record(
                                            left = r.left.toInt(),
                                            top = r.top.toInt(),
                                            width = r.width.toInt(),
                                            height = r.height.toInt(),
                                        )
                                    }
                                }
                                if (startAtMs >= 0L) {
                                    DiscoverHandoff.record(
                                        DiscoverHandoff.Payload(
                                            url = cardUrl,
                                            headers = media?.second.orEmpty(),
                                            positionMs = startAtMs,
                                            vodId = item.vod_id,
                                            source = source,
                                            originResolvedUrl = cardUrl,
                                        ),
                                    )
                                }
                                if (startAtMs >= 0L) {
                                    deps.engineHost.setHandoffInProgress(true)
                                }
                                onOpenDetail(
                                    com.dengying.player.ui.navigation.Routes.detail(
                                        vodId = item.vod_id,
                                        source = source,
                                        name = item.vod_name ?: "",
                                        pic = item.vod_pic ?: "",
                                        vodUri = item.vod_uri ?: cachedDetail?.vod_uri ?: "",
                                        resumeEpisode = 0,
                                        autoPlay = true,
                                        startAtMs = startAtMs,
                                        year = TitleKey.yearOf(item),
                                    ),
                                )
                            },
                ) {
                    if (DiscoverPlaybackRules.showPoster(isCenter, mediaReady)) {
                        com.dengying.player.ui.components.Poster(
                            url = item.vod_pic ?: "",
                            title = item.vod_name ?: "",
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 0,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                    } else {
                        Box(Modifier.fillMaxSize().background(Color.Black))
                    }
                    if (mediaReady) {
                        VideoSurface(
                            engine = engine,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (DiscoverPlaybackRules.showSpinner(resolving, buffering, failed)) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.Center)
                                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                    .padding(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        }
                    }
                    if (failed) {
                        Text(
                            text = "这部暂时看不了 · 下拉换一批",
                            style = MaterialTheme.typography.labelMedium,
                            color = androidx.compose.ui.graphics.Color.White,
                            modifier =
                                Modifier
                                    .align(Alignment.Center)
                                    .background(
                                        androidx.compose.ui.graphics.Color.Black
                                            .copy(alpha = 0.55f),
                                        RoundedCornerShape(14.dp),
                                    ).padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    if (preview) {
                        Text(
                            text = "试看 · 详情页可看全片",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier =
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(10.dp)
                                    .background(Glass.ClearSurface, CapsuleShape)
                                    .border(0.5.dp, Color.White.copy(alpha = 0.25f), CapsuleShape)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = item.vod_name ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        color = Palette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val meta = listOfNotNull(item.vod_year, item.type_name).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelMedium,
                                color = Palette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = "轻触观看完整影片 ›",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = Palette.Brand,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 发现页取原始集地址：详情 → 默认线路的第一集。
 */
private suspend fun discoverRawUrl(
    deps: com.dengying.player.ui.UiDeps,
    item: VideoItem,
    forceNet: Boolean = false,
): String {
    val key = item._source ?: return ""
    val src = CmsSources.byKey(key) ?: return ""
    val detail =
        runCatching {
            val key2 =
                com.dengying.player.ui.UiDeps
                    .detailCacheKey(key, item.vod_id)
            (if (forceNet) null else deps.detailCache.get(key2)) ?: runCatching {
                deps.sources.fetchDetail(src, item.vod_id, item.vod_uri ?: "")
            }.getOrNull()?.also { deps.detailCache.put(key2, it) }
        }.getOrNull() ?: return ""
    val lines =
        runCatching {
            com.dengying.player.core
                .parsePlayLines(detail.vod_play_from, detail.vod_play_url)
        }.getOrElse { emptyList() }
    val picked =
        lines
            .getOrNull(
                com.dengying.player.core
                    .chooseDefaultLineIndex(lines),
            )?.episodes
            ?.firstOrNull()
            ?.url
            ?.takeIf { it.isNotBlank() && it.contains("://") }
    if (picked != null) return picked
    val fallback =
        detail.vod_play_url
            ?.split("$$$")
            ?.firstOrNull()
            ?.split("#")
            ?.firstOrNull()
            ?.substringAfter('$')
            ?.takeIf { it.isNotBlank() && it.contains("://") }
            ?: ""
    if (fallback.isNotEmpty()) {
        com.dengying.player.player.PlaybackProbe.note(
            "line-fallback",
            "vod=${item.vod_id} source=$key",
        )
    }
    return fallback
}

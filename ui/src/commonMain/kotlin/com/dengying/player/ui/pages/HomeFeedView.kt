package com.dengying.player.ui.pages

import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.dengying.player.ui.components.rememberPosterAnchor
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.unit.LayoutDirection
import com.dengying.player.ui.components.LocalShimmerActive
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.dengying.player.core.HOME_HOT_TITLE
import com.dengying.player.core.HomeSection
import com.dengying.player.core.VideoItem
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.DyMotion
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.HomeFeedSkeleton
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.loadPosterBitmap
import com.dengying.player.ui.components.tactileCombinedClickable
import com.dengying.player.ui.layout.AdaptiveSpec
import com.dengying.player.ui.theme.DyVisual
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val SPLIT_GRID_COLUMNS = 2
private const val HERO_LIMIT = 6
private const val HERO_AUTO_SCROLL_MS = 5_000

/**
 * 首页版块到首屏结构的纯数据映射。
 *
 * 将热播版块拆分为 Banner 轮播与双列宫格，其余版块保持为横滑列表。
 */
internal data class HomeFeedLayout(
    val hero: List<VideoItem>,
    val grid: List<VideoItem>,
    val rails: List<HomeSection>,
)

internal fun buildHomeFeedLayout(sections: List<HomeSection>): HomeFeedLayout {
    if (sections.isEmpty()) return HomeFeedLayout(emptyList(), emptyList(), emptyList())
    val hotIndex = sections.indexOfFirst { it.title == HOME_HOT_TITLE }.let { if (it >= 0) it else 0 }
    val hot = sections[hotIndex].items
    val hero = hot.take(HERO_LIMIT)
    val grid = hot.drop(hero.size)
    val rails = sections.filterIndexed { i, s -> i != hotIndex && s.items.isNotEmpty() }
    return HomeFeedLayout(hero = hero, grid = grid, rails = rails)
}

/** 宽屏并排只在 Banner 与宫格都非空时成立；否则退回竖排，避免半栏空白。 */
internal fun canSplitHeroGrid(
    heroWithGrid: Boolean,
    heroCount: Int,
    gridCount: Int,
): Boolean = heroWithGrid && heroCount > 0 && gridCount > 0

/**
 * 推荐页内容区布局，依次渲染 Banner 轮播、热播双列宫格与分类横滑列表。
 *
 * 顶栏与底部 Dock 由 [IndexScreen] 的悬浮层承担。
 */
@Composable
internal fun HomeFeedView(
    sections: List<HomeSection>,
    topPadding: Dp,
    bottomPadding: Dp,
    state: LazyListState,
    onOpen: (VideoItem) -> Unit,
    columns: Int = 2,
    sidePadding: Dp = 0.dp,
    contentMax: Dp = Dp.Infinity,
    heroMax: Dp = Dp.Infinity,
    railCardWidth: Dp = 112.dp,
    heroWithGrid: Boolean = false,
    onActiveHeroChanged: (VideoItem?) -> Unit = {},
    onPreview: ((VideoItem) -> Unit)? = null,
) {
    val layout = remember(sections) { buildHomeFeedLayout(sections) }
    val splitHeroGrid = canSplitHeroGrid(heroWithGrid, layout.hero.size, layout.grid.size)
    LaunchedEffect(layout.hero.isEmpty()) {
        if (layout.hero.isEmpty()) onActiveHeroChanged(null)
    }
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().widthIn(max = contentMax),
        contentPadding = PaddingValues(start = sidePadding, end = sidePadding, top = topPadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (splitHeroGrid) {
            item(key = "hero-grid") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(Modifier.weight(0.58f), contentAlignment = Alignment.Center) {
                        HeroCarousel(
                            feedState = state,
                            items = layout.hero,
                            onOpen = onOpen,
                            onPreview = onPreview,
                            onActiveHeroChanged = onActiveHeroChanged,
                            modifier = Modifier.fillMaxWidth().widthIn(max = heroMax),
                            cardPadding = 0.dp,
                        )
                    }
                    Column(Modifier.weight(0.42f)) {
                        SectionHeader(
                            title = HOME_HOT_TITLE,
                            count = layout.hero.size + layout.grid.size,
                            horizontalPadding = 0.dp,
                        )
                        Spacer(Modifier.height(8.dp))
                        HotGridRows(
                            items = layout.grid,
                            columns = SPLIT_GRID_COLUMNS,
                            onOpen = onOpen,
                            onPreview = onPreview,
                        )
                    }
                }
            }
        } else if (layout.hero.isNotEmpty()) {
            item(key = "hero") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    HeroCarousel(
                        feedState = state,
                        items = layout.hero,
                        onOpen = onOpen,
                        onPreview = onPreview,
                        onActiveHeroChanged = onActiveHeroChanged,
                        modifier = Modifier.widthIn(max = heroMax).fillMaxWidth(),
                    )
                }
            }
        }
        if (!splitHeroGrid && layout.grid.isNotEmpty()) {
            item(key = "hot-header", contentType = "header") {
                SectionHeader(title = HOME_HOT_TITLE, count = layout.hero.size + layout.grid.size)
            }
            val safeCols = columns.coerceAtLeast(1)
            val gridRows = layout.grid.chunked(safeCols)
            itemsIndexed(gridRows, key = { _, row -> "hot-${row.first().vod_id}" }, contentType = { _, _ -> "grid" }) { _, row ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { v ->
                        HotGridCard(
                            v = v,
                            modifier = Modifier.weight(1f),
                            onClick = { onOpen(v) },
                            onLongClick = onPreview?.let { { it(v) } },
                        )
                    }
                    repeat(safeCols - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        for (rail in layout.rails) {
            item(key = "rail-header-${rail.title}", contentType = "header") {
                SectionHeader(title = rail.title)
            }
            item(key = "rail-${rail.title}", contentType = "rail") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(
                        count = Int.MAX_VALUE,
                        key = { i -> "loop-${rail.title}-$i" },
                        contentType = { "rail-card" },
                    ) { i ->
                        val v = rail.items[i % rail.items.size]
                        RailCard(
                            v = v,
                            cardWidth = railCardWidth,
                            onClick = { onOpen(v) },
                            onLongClick = onPreview?.let { { it(v) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroCarousel(
    feedState: LazyListState,
    items: List<VideoItem>,
    onOpen: (VideoItem) -> Unit,
    onPreview: ((VideoItem) -> Unit)? = null,
    onActiveHeroChanged: (VideoItem?) -> Unit = {},
    modifier: Modifier = Modifier,
    cardPadding: Dp = 18.dp,
) {
    val pager = rememberPagerState { items.size }
    val vivid = DyVisual.isVivid
    val density = LocalDensity.current
    val userDragging by pager.interactionSource.collectIsDraggedAsState()

    LaunchedEffect(pager.settledPage, items) {
        onActiveHeroChanged(items.getOrNull(pager.settledPage))
        if (items.size <= 1) return@LaunchedEffect
        val nextIdx = (pager.settledPage + 1) % items.size
        val prevIdx = (pager.settledPage - 1 + items.size) % items.size
        launch { loadPosterBitmap(landPic(items[nextIdx])) }
        if (prevIdx != nextIdx) launch { loadPosterBitmap(landPic(items[prevIdx])) }
    }

    val pageActive = LocalShimmerActive.current
    LaunchedEffect(items.size, pageActive) {
        if (items.size <= 1 || !pageActive) return@LaunchedEffect
        while (true) {
            snapshotFlow { !userDragging && !pager.isScrollInProgress && !feedState.isScrollInProgress }.first { it }
            val startPage = pager.currentPage
            var interrupted = false
            coroutineScope {
                val waitJob = launch { delay(HERO_AUTO_SCROLL_MS.toLong()) }
                val watchJob = launch {
                    snapshotFlow { userDragging || feedState.isScrollInProgress || pager.currentPage != startPage }.first { it }
                    interrupted = true
                    waitJob.cancel()
                }
                waitJob.join()
                watchJob.cancel()
            }
            if (!interrupted && !userDragging && !pager.isScrollInProgress && !feedState.isScrollInProgress) {
                pager.animateScrollToPage(
                    page = (pager.currentPage + 1) % items.size,
                    animationSpec = tween(durationMillis = 560, easing = DyMotion.FluidEase),
                )
            }
        }
    }

    var opened by rememberSaveable { mutableStateOf(false) }
    var curtainDone by rememberSaveable { mutableStateOf(!vivid) }
    val curtain = remember { Animatable(if (opened || !vivid) 1f else 0f) }
    LaunchedEffect(pageActive, vivid) {
        if (!opened && vivid && pageActive) {
            opened = true
            curtain.animateTo(1f, tween(620, easing = DyMotion.FluidEase))
            curtainDone = true
        } else if (opened || !vivid) {
            curtain.snapTo(1f)
            curtainDone = true
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalPager(
            modifier = if (curtainDone) {
                Modifier
            } else {
                Modifier.drawWithContent {
                    val p = if (curtain.value < 1f && (feedState.isScrollInProgress || pager.isScrollInProgress)) 1f else curtain.value
                    if (p >= 1f) drawContent() else {
                        val inset = size.height * 0.48f * (1f - p)
                        clipRect(top = inset, bottom = size.height - inset) { this@drawWithContent.drawContent() }
                    }
                }
            },
            state = pager,
            contentPadding = PaddingValues(0.dp),
            pageSpacing = 0.dp,
            beyondViewportPageCount = 0,
        ) { page ->
            val offsetProvider = {
                ((pager.currentPage - page) + pager.currentPageOffsetFraction).coerceIn(-1f, 1f)
            }
            HeroCard(
                v = items[page],
                pageOffsetProvider = offsetProvider,
                modifier = Modifier
                    .padding(horizontal = cardPadding)
                    .graphicsLayer {
                        val signedOffset = offsetProvider()
                        val absOffset = abs(signedOffset).coerceIn(0f, 1f)
                        if (absOffset > 0.002f) {
                            val s = lerp(1f, 0.91f, absOffset)
                            scaleX = s
                            scaleY = s
                            if (vivid) {
                                cameraDistance = 14f * density.density
                                rotationY = (signedOffset * -15f).coerceIn(-22f, 22f)
                            } else {
                                rotationY = 0f
                            }
                        } else {
                            scaleX = 1f
                            scaleY = 1f
                            rotationY = 0f
                        }
                    },
                onClick = { onOpen(items[page]) },
                onLongClick = onPreview?.let { { it(items[page]) } },
            )
        }
        if (items.size > 1) {
            // 整行宽度固定，滑动时只把 16dp 的额外宽度在相邻两个点之间转移。
            val active = Palette.Brand
            val inactive = Palette.TextSecondary.copy(alpha = 0.28f)
            Canvas(
                Modifier.align(Alignment.CenterHorizontally)
                    .padding(top = 10.dp)
                    .size(width = (22 + 12 * (items.size - 1)).dp, height = 6.dp),
            ) {
                val position = pager.currentPage + pager.currentPageOffsetFraction
                val unit = size.width / (22 + 12 * (items.size - 1))
                val radius = CornerRadius(size.height / 2f)
                var x = 0f
                for (i in items.indices) {
                    val weight = (1f - abs(position - i)).coerceIn(0f, 1f)
                    val width = (6 + 16 * weight) * unit
                    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - width else x
                    drawRoundRect(
                        color = if (weight == 0f) inactive else lerpColor(inactive, active, weight),
                        topLeft = Offset(left, 0f),
                        size = Size(width, size.height),
                        cornerRadius = radius,
                    )
                    x += width + 6 * unit
                }
            }
        }
    }
}

@Composable
private fun HeroCard(
    v: VideoItem,
    pageOffsetProvider: () -> Float,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val anchor = rememberPosterAnchor(landPic(v))
    val isDark = Palette.IsDark
    val vivid = DyVisual.isVivid
    val heroShape = RoundedCornerShape(24.dp)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .then(
                    if (!isDark) {
                        Modifier.shadow(
                            elevation = 6.dp,
                            shape = heroShape,
                            ambientColor = Palette.CardShadow,
                            spotColor = Palette.CardShadow,
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(heroShape)
                .border(
                    width = 0.75.dp,
                    color = Color.White.copy(alpha = if (isDark) 0.16f else 0.45f),
                    shape = heroShape,
                )
                .tactileCombinedClickable(
                    pressedScale = 0.975f,
                    hapticOnLongClick = true,
                    onLongClick = onLongClick,
                    onClick = { anchor.open(onClick) },
                ),
    ) {
        Poster(
            url = landPic(v),
            title = v.vod_name,
            modifier = Modifier.then(anchor.modifier)
                .fillMaxSize()
                .graphicsLayer {
                    if (vivid) {
                        val pageOffset = pageOffsetProvider()
                        val absOff = abs(pageOffset).coerceIn(0f, 1f)
                        if (absOff > 0.002f) {
                            val s = lerp(1f, 1.06f, absOff)
                            scaleX = s
                            scaleY = s
                            translationX = pageOffset * 26.dp.toPx()
                        } else {
                            scaleX = 1f
                            scaleY = 1f
                            translationX = 0f
                        }
                    } else {
                        scaleX = 1f
                        scaleY = 1f
                        translationX = 0f
                    }
                },
            cornerRadius = 24,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.08f),
                            0.42f to Color.Transparent,
                            0.72f to Color.Black.copy(alpha = 0.42f),
                            1f to Color.Black.copy(alpha = 0.88f),
                        ),
                    )
                    .drawWithContent {
                        drawContent()
                        if (vivid) {
                            val pageOffset = pageOffsetProvider()
                            val absOff = abs(pageOffset).coerceIn(0f, 1f)
                            if (absOff > 0.01f) {
                                val glareAlpha = (absOff * 0.28f).coerceIn(0f, 0.24f)
                                drawRect(
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.White.copy(alpha = glareAlpha),
                                            Color.Transparent,
                                        ),
                                        start = Offset(x = (0.5f - pageOffset * 0.65f) * size.width, y = 0f),
                                        end = Offset(x = (0.85f - pageOffset * 0.65f) * size.width, y = size.height),
                                    ),
                                )
                            }
                        }
                    },
        )
        val genre = posterTypeBadge(v)
        if (genre.isNotEmpty()) {
            Badge(
                text = genre,
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
            )
        }
        PosterStatusBadges(
            v = v,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
        )
        Column(
            modifier =
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .graphicsLayer {
                        if (vivid) {
                            val pageOffset = pageOffsetProvider()
                            translationX = if (abs(pageOffset) > 0.002f) -pageOffset * 32.dp.toPx() else 0f
                        } else {
                            translationX = 0f
                        }
                    },
        ) {
            Text(
                text = v.vod_name,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = heroMeta(v)
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

/** 16:9 双列卡：封面在上，片名 + 一句数据侧副标题在下。 */
@Composable
private fun HotGridCard(
    v: VideoItem,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val anchor = rememberPosterAnchor(landPic(v))
    GlassSurface(
        modifier = modifier.tactileCombinedClickable(
            pressedScale = 0.965f,
            hapticOnLongClick = true,
            onLongClick = onLongClick,
            onClick = { anchor.open(onClick) },
        ),
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
        liquid = false,
    ) {
        Column {
            Box(modifier = Modifier.fillMaxWidth()) {
                Poster(
                    url = landPic(v),
                    title = v.vod_name,
                    modifier =
                        Modifier.then(anchor.modifier)
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f),
                    cornerRadius = 16,
                )
                val genre = posterTypeBadge(v)
                if (genre.isNotEmpty()) {
                    Badge(
                        text = genre,
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(6.dp),
                        compact = true,
                    )
                }
                PosterStatusBadges(
                    v = v,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                    compact = true,
                )
            }
            Text(
                text = v.vod_name,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 9.dp, end = 9.dp, top = 7.dp),
            )
            Text(
                text = hotSubtitle(v),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 9.dp, end = 9.dp, top = 1.dp, bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun HotGridRows(
    items: List<VideoItem>,
    columns: Int,
    onOpen: (VideoItem) -> Unit,
    onPreview: ((VideoItem) -> Unit)? = null,
) {
    val cols = columns.coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(cols).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                row.forEach { v ->
                    HotGridCard(
                        v = v,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpen(v) },
                        onLongClick = onPreview?.let { { it(v) } },
                    )
                }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 分类 rail 的竖版小卡。 */
@Composable
private fun RailCard(
    v: VideoItem,
    cardWidth: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val anchor = rememberPosterAnchor(v.vod_pic)
    Column(
        modifier =
            modifier
                .width(cardWidth)
                .tactileCombinedClickable(
                    pressedScale = 0.96f,
                    hapticOnLongClick = true,
                    onLongClick = onLongClick,
                    onClick = { anchor.open(onClick) },
                ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Poster(
                url = v.vod_pic,
                title = v.vod_name,
                modifier =
                    Modifier.then(anchor.modifier)
                        .fillMaxWidth()
                        .height(AdaptiveSpec.posterHeight(cardWidth.value).dp),
                cornerRadius = 14,
            )
            val genre = posterTypeBadge(v)
            if (genre.isNotEmpty()) {
                Badge(
                    text = genre,
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                    compact = true,
                )
            }
            PosterStatusBadges(
                v = v,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
                compact = true,
            )
        }
        Text(
            text = v.vod_name,
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        val sub = railMeta(v)
        if (sub.isNotEmpty()) {
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    count: Int? = null,
    horizontalPadding: Dp = 14.dp,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(3.5.dp)
                    .height(16.dp)
                    .background(Palette.Brand, CapsuleShape),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Palette.TextPrimary,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (count != null) {
            Text(
                text = "$count 部",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextSecondary,
                modifier = Modifier
                    .background(Palette.SearchBg, CapsuleShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun Badge(
    text: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Box(
        modifier =
            modifier
                .clip(CapsuleShape)
                .background(Palette.BadgeScrim)
                .border(0.5.dp, Color.White.copy(alpha = 0.22f), CapsuleShape)
                .padding(
                    horizontal = if (compact) 7.dp else 9.dp,
                    vertical = if (compact) 2.dp else 3.dp,
                ),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = Color.White.copy(alpha = 0.94f),
            maxLines = 1,
        )
    }
}

/** 横版图优先；豆瓣 collection 的 cover_url 缺失时回落竖版。 */
private fun landPic(v: VideoItem): String = v.vod_pic_land.ifBlank { v.vod_pic }

/**
 * 海报右上角角标：来源集数/更新状态优先，其次豆瓣评分。
 * 豆瓣首页没有 CMS 的 `vod_remarks` 时，用评分补回原来的角标位。
 */
internal fun posterBadge(v: VideoItem): String =
    v.vod_remarks?.takeIf { it.isNotBlank() }
        ?: v.vod_rating.takeIf { it.isNotBlank() }?.let { "豆瓣 $it" }
        ?: ""

/** 类型角标放左上角；没有类型字段时不占位。 */
internal fun posterTypeBadge(v: VideoItem): String = v.vod_genre.trim()

/** 右上角状态角标：新上架在上，集数/热播/评分在下；去重避免同一句显示两次。 */
internal fun posterStatusBadges(v: VideoItem): List<String> =
    listOfNotNull(
        v.vod_badge.trim().takeIf { it.isNotEmpty() },
        posterBadge(v).takeIf { it.isNotEmpty() },
    ).distinct()

@Composable
private fun PosterStatusBadges(
    v: VideoItem,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val badges = posterStatusBadges(v)
    if (badges.isEmpty()) return
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        badges.forEach { Badge(text = it, compact = compact) }
    }
}

/** `card_subtitle` 的斜杠分段：`2026 / 美国 / 科幻 / 导演 / 演员`。 */
private fun segment(
    text: String,
    index: Int,
): String =
    text
        .split('/')
        .getOrNull(index)
        ?.trim()
        .orEmpty()

private fun firstTwoSegments(text: String): String =
    text
        .split('/')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(2)
        .joinToString(" / ")

/** 简介只取第一行第一句，避免 Banner 被长文撑成多行。 */
private fun brief(text: String?): String {
    val line = text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: return ""
    val end = line.indexOfFirst { it in "。！？!?" }
    return if (end > 0) line.substring(0, end) else line
}

/** Banner 用：类型 + 一句简介；没有简介时退回类型 · 年份 · 地区。 */
private fun heroMeta(v: VideoItem): String {
    val blurb = brief(v.vod_content)
    if (blurb.isEmpty()) {
        val detail =
            firstTwoSegments(v.vod_subtitle).ifEmpty {
                listOf(v.vod_year, primaryArea(v))
                    .mapNotNull { it?.takeIf(String::isNotBlank) }
                    .joinToString(" / ")
            }
        return listOf(v.type_name, detail)
            .mapNotNull { it?.takeIf(String::isNotBlank) }
            .joinToString(" · ")
    }
    return listOfNotNull(v.type_name?.takeIf(String::isNotBlank), blurb)
        .joinToString(" · ")
}

/** 宫格副标题：优先数据侧 `card_subtitle` 首段，缺失时回落类型 · 年份。 */
private fun hotSubtitle(v: VideoItem): String = segment(v.vod_subtitle, 0).ifEmpty { tagline(v) }

/** 宫格兜底副标题：类型 · 年份；更新状态已在封面徽章里，不重复。 */
private fun tagline(v: VideoItem): String =
    listOf(v.type_name, v.vod_year).mapNotNull { it?.takeIf(String::isNotBlank) }.joinToString(" · ")

/**
 * Rail 副标题：评分（有则前置）+ `card_subtitle` 首两段；分类名已由版块标题表达。
 * 没有集数角标时评分已进右上角，不再在这里重复。
 */
private fun railMeta(v: VideoItem): String {
    val detail =
        firstTwoSegments(v.vod_subtitle).ifEmpty {
            listOf(v.vod_year, primaryArea(v)).mapNotNull { it?.takeIf(String::isNotBlank) }.joinToString(" · ")
        }
    val ratingInMeta = if (!v.vod_remarks.isNullOrBlank()) v.vod_rating else ""
    return listOf(ratingInMeta, detail).mapNotNull { it.takeIf(String::isNotBlank) }.joinToString(" · ")
}

private fun primaryArea(v: VideoItem): String? =
    v.vod_area
        ?.split('/')
        ?.firstOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

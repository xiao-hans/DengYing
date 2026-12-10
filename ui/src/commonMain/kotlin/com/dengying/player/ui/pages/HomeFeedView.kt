package com.dengying.player.ui.pages

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.core.HOME_HOT_TITLE
import com.dengying.player.core.HomeSection
import com.dengying.player.core.VideoItem
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.HomeFeedSkeleton
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.layout.AdaptiveSpec
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.delay

private const val SPLIT_GRID_COLUMNS = 2
private const val HERO_LIMIT = 6

/**
 * 首页版块 → 首屏结构。
 *
 * 热播版块拆成「Banner 轮播」+「双列宫格」两段；其余版块原样作为横滑 rail。
 * 纯映射，单测直接跑（见 ui/src/commonTest/.../HomeFeedLayoutTest.kt）。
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
    // Banner 轮 6 张，其余进双列宫格；两者不重复。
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
 * 推荐页新布局（对齐 AH 首页的信息层级，保留灯影的深色玻璃质感）。
 *
 * AH 原版：顶部搜索、分类 tab、16:9 Banner、热播双列宫格、分类横滑 rail、底部 Dock。
 * 灯影 v5 已按用户要求去掉首页频道 chips，因此这里只迁移内容区：
 * Banner → 热播宫格 → 分类 rail；顶栏与 Dock 仍由 [IndexScreen] 的悬浮层负责。
 */
@Composable
internal fun HomeFeedView(
    sections: List<HomeSection>,
    topPadding: Dp,
    bottomPadding: Dp,
    state: LazyListState,
    onOpen: (VideoItem) -> Unit,
    // 大屏每行热点数（手机 2、中屏 3、平板 4）；默认值等于改前行为。
    columns: Int = 2,
    // 超宽屏居中留白：1280dp 以外不在一条长线上排卡。
    sidePadding: Dp = 0.dp,
    contentMax: Dp = Dp.Infinity,
    heroMax: Dp = Dp.Infinity,
    railCardWidth: Dp = 112.dp,
    // 宽屏：Banner 与热播宫格左右并排；默认竖排等于改前行为。
    heroWithGrid: Boolean = false,
) {
    val layout = buildHomeFeedLayout(sections)
    val splitHeroGrid = canSplitHeroGrid(heroWithGrid, layout.hero.size, layout.grid.size)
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
                            items = layout.hero,
                            onOpen = onOpen,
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
                        )
                    }
                }
            }
        } else if (layout.hero.isNotEmpty()) {
            item(key = "hero") {
                // 超宽屏把 Hero 夹到 900dp 并居中：1280dp 全宽会让 16:9 的 Banner
                // 高到 720dp，一屏只剩一张图。手机宽度不足 900dp，不受影响。
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    HeroCarousel(
                        items = layout.hero,
                        onOpen = onOpen,
                        modifier = Modifier.widthIn(max = heroMax).fillMaxWidth(),
                    )
                }
            }
        }
        if (!splitHeroGrid && layout.grid.isNotEmpty()) {
            item(key = "hot-header") {
                SectionHeader(title = HOME_HOT_TITLE, count = layout.hero.size + layout.grid.size)
            }
            items(layout.grid.chunked(columns.coerceAtLeast(1)), key = { row -> "hot-${row.first().vod_id}" }) { row ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for (v in row) {
                        HotGridCard(
                            v = v,
                            modifier = Modifier.weight(1f),
                            onClick = { onOpen(v) },
                        )
                    }
                    // 末行不留半空：按整行列数补齐不可点占位的同样卡片宽度。
                    repeat(columns.coerceAtLeast(1) - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        for (rail in layout.rails) {
            item(key = "rail-header-${rail.title}") {
                SectionHeader(title = rail.title)
            }
            item(key = "rail-${rail.title}") {
                // 无限横滑：与旧版一致取模循环，用户不会滑到尽头
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(count = Int.MAX_VALUE, key = { i -> "loop-${rail.title}-$i" }) { i ->
                        val v = rail.items[i % rail.items.size]
                        RailCard(v = v, cardWidth = railCardWidth, onClick = { onOpen(v) })
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroCarousel(
    items: List<VideoItem>,
    onOpen: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
    cardPadding: Dp = 18.dp,
) {
    val pager = rememberPagerState { items.size }
    LaunchedEffect(items.size) {
        if (items.size <= 1) return@LaunchedEffect
        while (true) {
            delay(5_000)
            pager.animateScrollToPage((pager.currentPage + 1) % items.size)
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(0.dp),
            pageSpacing = 0.dp,
        ) { page ->
            HeroCard(
                v = items[page],
                modifier = Modifier.padding(horizontal = cardPadding),
                onClick = { onOpen(items[page]) },
            )
        }
        if (items.size > 1) {
            Row(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (i in items.indices) {
                    val active = i == pager.currentPage
                    val dotW by animateDpAsState(
                        targetValue = if (active) 18.dp else 6.dp,
                        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
                        label = "heroDotW",
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(width = dotW, height = 6.dp)
                                .clip(CapsuleShape)
                                .background(
                                    if (active) {
                                        Palette.Brand
                                    } else {
                                        Palette.TextSecondary.copy(alpha = 0.28f)
                                    },
                                ),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroCard(
    v: VideoItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val isDark = Palette.IsDark
    val heroShape = RoundedCornerShape(24.dp)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .shadow(
                    elevation = if (isDark) 14.dp else 10.dp,
                    shape = heroShape,
                    ambientColor = Palette.CardShadow,
                    spotColor = Palette.CardShadow,
                )
                .clip(heroShape)
                .border(
                    width = 0.75.dp,
                    color = Color.White.copy(alpha = if (isDark) 0.16f else 0.45f),
                    shape = heroShape,
                )
                .clickable(onClick = onClick),
    ) {
        Poster(
            url = landPic(v),
            title = v.vod_name,
            modifier = Modifier.fillMaxSize(),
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
                    ),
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
                    .padding(horizontal = 16.dp, vertical = 14.dp),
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
) {
    GlassSurface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        elevation = 6.dp,
        liquid = false,
    ) {
        Column(modifier = Modifier.clickable(onClick = onClick)) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Poster(
                    url = landPic(v),
                    title = v.vod_name,
                    modifier =
                        Modifier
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
) {
    val cols = columns.coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in items.chunked(cols)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (v in row) {
                    HotGridCard(v = v, modifier = Modifier.weight(1f), onClick = { onOpen(v) })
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
    onClick: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .width(cardWidth)
                .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Poster(
                url = v.vod_pic,
                title = v.vod_name,
                modifier =
                    Modifier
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

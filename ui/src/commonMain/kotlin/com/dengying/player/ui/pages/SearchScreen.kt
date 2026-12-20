package com.dengying.player.ui.pages

import com.dengying.player.ui.components.rememberPosterAnchor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.core.CmsSources
import com.dengying.player.core.DiscoverItem
import com.dengying.player.core.VideoItem
import com.dengying.player.core.capsOf
import com.dengying.player.domain.ui.ConfirmSpec
import com.dengying.player.ui.components.CapsuleShape
import com.dengying.player.ui.components.ConfirmDialog
import com.dengying.player.ui.components.DyIcon
import com.dengying.player.ui.components.DyIcons
import com.dengying.player.ui.components.DyMotion
import com.dengying.player.ui.components.GlassActionButton
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassClearButton
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.GlassTextField
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.components.SkeletonResultRows
import com.dengying.player.ui.components.SlidingNumber
import com.dengying.player.ui.components.staggeredCascadeEnter
import com.dengying.player.ui.components.tactileClickable
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.navigation.Routes
import com.dengying.player.ui.theme.DyVisual
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.viewmodel.SearchViewModel

private val DEFAULT_SEARCH_HINTS = listOf(
    "输入片名搜索",
    "试试搜：星际穿越",
    "试试搜：漫长的季节",
    "试试搜：三体",
    "输入演员、导演或片名",
)

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    /** 从首页榜单点进来时预填的关键词（空串 = 普通进页） */
    initialKeyword: String = "",
    vm: SearchViewModel = androidx.lifecycle.viewmodel.compose.viewModel {
        val deps = UiDepsHolder.get()
        SearchViewModel(repo = deps.sources, store = deps.store)
    },
) {
    val s = vm.state
    val spec = LocalAdaptiveSpec.current
    val contentWidth = if (spec.contentMaxDp.isInfinite()) {
        Dp.Infinity
    } else {
        spec.contentMaxDp.dp
    }
    val focusRequester = androidx.compose.runtime.remember { FocusRequester() }
    val listState = rememberLazyListState()

    androidx.compose.runtime.LaunchedEffect(s.searchId) {
        if (s.searchId > 0) listState.requestScrollToItem(0)
    }

    var userScrolledAway by androidx.compose.runtime.remember(s.searchId) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    androidx.compose.runtime.LaunchedEffect(s.searchId) {
        androidx.compose.runtime.snapshotFlow {
            dragging && listState.firstVisibleItemIndex > 0
        }.collect { away ->
            if (away) userScrolledAway = true
        }
    }

    val topResultKey = s.results.firstOrNull()?.let {
        "${it._source}_${it.vod_id}_${it.vod_name}"
    }
    androidx.compose.runtime.LaunchedEffect(s.searchId, topResultKey) {
        if (
            SearchResultViewportRules.shouldFollowTopChange(
                topChanged = topResultKey != null,
                userScrolledAway = userScrolledAway,
            )
        ) {
            listState.requestScrollToItem(0)
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    androidx.compose.runtime.LaunchedEffect(initialKeyword) {
        if (initialKeyword.isNotBlank() && s.keyword.isBlank()) {
            vm.searchFromHistory(initialKeyword)
        }
    }

    val showRadar = s.searching || (s.searched && s.results.isNotEmpty())
    val contentTopPad by animateDpAsState(
        targetValue = if (showRadar) 108.dp else 60.dp,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.86f, stiffness = 440f),
        label = "searchListTopPad",
    )
    val animatedPlaceholders = remember(s.history) {
        val recent = s.history.take(3).map { "试试搜：$it" }
        (DEFAULT_SEARCH_HINTS.take(1) + recent + DEFAULT_SEARCH_HINTS.drop(1)).distinct()
    }

    GlassPage(
        modifier = Modifier.fillMaxSize(),
        content = {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (s.results.isEmpty()) Spacer(Modifier.height(contentTopPad))

        if (!s.searching && !s.searched && s.suggest.isNotEmpty()) {
            SuggestBlock(
                items = s.suggest,
                onClick = { kw ->
                    vm.onKeywordChange(kw)
                    vm.doSearch()
                },
            )
        }

        if (!s.searching && !s.searched && s.history.isNotEmpty()) {
            HistoryBlock(
                history = s.history,
                onClick = { vm.searchFromHistory(it) },
                onDelete = { vm.onDeleteHistory(it) },
                onClear = { vm.requestClearHistory() },
            )
        }

        if (s.tip.isNotEmpty() && !s.searching) {
            Text(
                text = s.tip,
                style = MaterialTheme.typography.bodySmall,
                color = Palette.TextSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 40.dp, start = 16.dp, end = 16.dp),
            )
        }

        when {
            s.searching && s.results.isEmpty() -> SkeletonResultRows(
                topPadding = contentTopPad,
            )

            s.results.isNotEmpty() -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().widthIn(max = contentWidth),
                    state = listState,
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = contentTopPad,
                        bottom = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(s.results, key = { _, it -> "${it._source}_${it.vod_id}_${it.vod_name}" }) { idx, item ->
                        ResultRow(
                            item = item,
                            modifier = if (idx in 0..5 && DyVisual.isVivid) {
                                Modifier.animateItem(fadeInSpec = null).staggeredCascadeEnter(
                                    idx, soften = idx < 3, scrolling = { listState.isScrollInProgress },
                                )
                            } else {
                                Modifier.animateItem()
                            },
                        ) {
                            onOpenDetail(
                                Routes.detail(
                                    vodId = item.vod_id,
                                    source = item._source ?: "",
                                    name = item.vod_name,
                                    pic = item.vod_pic,
                                    vodUri = item.vod_uri ?: "",
                                )
                            )
                        }
                    }
                }
            }
        }
    }
        },
        overlay = {
            ScrollEdgeScrim(top = true, height = if (showRadar) 118.dp else 84.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth)
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.statusBars),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassBackButton(onClick = onBack, modifier = Modifier.padding(end = 10.dp))

                    GlassTextField(
                        value = s.keyword,
                        onValueChange = {
                            vm.onKeywordChange(it)
                            vm.loadSuggest(it)
                        },
                        placeholder = "输入片名搜索",
                        animatedPlaceholders = animatedPlaceholders,
                        modifier = Modifier.weight(1f),
                        focusRequester = focusRequester,
                        imeAction = ImeAction.Search,
                        onSearch = { vm.doSearch() },
                        leadingIcon = DyIcons.Search,
                        trailingIcon = if (s.keyword.isNotEmpty()) DyIcons.Close else null,
                        onTrailingClick = if (s.keyword.isNotEmpty()) ({ vm.onKeywordChange("") }) else null,
                    )
                    Spacer(Modifier.width(8.dp))
                    GlassActionButton(
                        text = if (s.searching) "取消" else "搜索",
                        onClick = { if (s.searching) vm.cancelSearch() else vm.doSearch() },
                        prominent = !s.searching,
                        modifier = Modifier.width(76.dp),
                    )
                }

                AnimatedVisibility(
                    visible = showRadar,
                    enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.88f, animationSpec = DyMotion.BloomSpring),
                    exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.90f),
                ) {
                    SearchRadarIsland(
                        searching = s.searching,
                        totalSources = s.totalSources,
                        hitSources = s.hitSourceCount,
                        resultCount = s.results.size,
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                    )
                }
            }

            if (s.showClearConfirm) {
                ConfirmDialog(
                    spec = ConfirmSpec.searchHistoryClearSpec(),
                    onConfirm = { vm.doClearHistory() },
                    onDismiss = { vm.dismissClearHistory() },
                )
            }
        },
    )
}

/**
 * 搜索联想词区块，展示条目标题与副标题（评分或年份，均为空时不占位）。
 *
 * 由于条目外链无法直接站内播放，点击后将其作为关键词触发站内搜索。
 */
@Composable
private fun SuggestBlock(
    items: List<DiscoverItem>,
    onClick: (String) -> Unit,
) {
    Column {
        Text(
            text = "猜你想搜",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextSecondary,
            modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 6.dp),
        )
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (it in items) {
                GlassSurface(
                    shape = CapsuleShape,
                    elevation = 2.dp,
                    liquid = false,
                ) {
                    Row(
                        modifier = Modifier
                            .clickable { onClick(it.title) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = it.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = Palette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp),
                        )
                        val meta = it.subtitle.ifEmpty { it.year }
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = Palette.Brand,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryBlock(
    history: List<String>,
    onClick: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "搜索历史",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            GlassClearButton(text = "清空", onClick = onClear)
        }

        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (kw in history) {
                GlassSurface(
                    shape = CapsuleShape,
                    elevation = 2.dp,
                    liquid = false,
                ) {
                    Row(
                        modifier = Modifier
                            .clickable { onClick(kw) }
                            .padding(start = 14.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = kw,
                            style = MaterialTheme.typography.bodySmall,
                            color = Palette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp),
                        )
                        DyIcon(
                            icon = DyIcons.Close,
                            tint = Palette.TextSecondary,
                            size = 14.dp,
                            contentDescription = "删除",
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clickable { onDelete(kw) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchRadarIsland(
    searching: Boolean,
    totalSources: Int,
    hitSources: Int,
    resultCount: Int,
    modifier: Modifier = Modifier,
) {
    val vivid = DyVisual.isVivid
    val shape = RoundedCornerShape(percent = 50)
    val pulseState = if (searching && vivid) {
        val t = rememberInfiniteTransition(label = "radarPulse")
        t.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "radarPulseVal",
        )
    } else {
        null
    }

    Box(modifier = modifier) {
        GlassSurface(
            shape = shape,
            elevation = 8.dp,
            liquid = true,
        ) {
            Row(
                modifier = Modifier
                    .animateContentSize(animationSpec = springCompat())
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier.size(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (pulseState != null) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .graphicsLayer {
                                    val pulse = pulseState.value
                                    val s = 0.55f + pulse * 0.9f
                                    scaleX = s
                                    scaleY = s
                                    alpha = (1f - pulse).coerceIn(0f, 1f) * 0.7f
                                }
                                .clip(CircleShape)
                                .background(Palette.Brand),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (searching) Palette.Brand else Color(0xFF3DDC97)),
                    )
                }

                val labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
                if (searching) {
                    Text("探查", style = labelStyle, color = Palette.TextSecondary)
                    SlidingNumber(value = totalSources, style = labelStyle, color = Palette.TextPrimary)
                    Text("源 · 已命中", style = labelStyle, color = Palette.TextSecondary)
                    SlidingNumber(value = resultCount, style = labelStyle, color = Palette.Brand)
                    Text("条", style = labelStyle, color = Palette.TextSecondary)
                } else {
                    Text("命中", style = labelStyle, color = Palette.TextSecondary)
                    SlidingNumber(value = hitSources, style = labelStyle, color = Palette.TextPrimary)
                    Text("源 · 共", style = labelStyle, color = Palette.TextSecondary)
                    SlidingNumber(value = resultCount, style = labelStyle, color = Palette.Brand)
                    Text("条", style = labelStyle, color = Palette.TextSecondary)
                }
            }
        }
    }
}

private fun springCompat() = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntSize>(
    dampingRatio = 0.80f,
    stiffness = 420f,
)

@Composable
private fun ResultRow(
    item: VideoItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val anchor = rememberPosterAnchor(item.vod_pic)
    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .tactileClickable(pressedScale = 0.975f, onClick = { anchor.open(onClick) }),
        shape = RoundedCornerShape(16.dp),
        elevation = 4.dp,
        liquid = false,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
        Poster(
            url = item.vod_pic,
            title = item.vod_name,
            modifier = Modifier.then(anchor.modifier)
                .width(82.dp)
                .height(112.dp),
            cornerRadius = 10,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .height(112.dp)
                .padding(start = 12.dp),
        ) {
            Text(
                text = item.vod_name,
                style = MaterialTheme.typography.bodyLarge,
                color = Palette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val remarks = item.vod_remarks
            if (!remarks.isNullOrEmpty()) {
                Text(
                    text = remarks,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.Brand,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            val actor = item.vod_actor
            if (!actor.isNullOrEmpty()) {
                Text(
                    text = "主演：$actor",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val type = item.type_name
                if (!type.isNullOrEmpty()) {
                    Text(
                        text = type,
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.TextSecondary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                val srcText = sourceLabel(item._source)
                if (srcText.isNotEmpty()) {
                    Text(
                        text = srcText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.Brand,
                        modifier = Modifier
                            .background(Palette.AccentSoft, CapsuleShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        }
    }
}

/** 生成搜索结果行的来源标签，并区分「可直连」、「需解析」与「仅搜索」能力。 */
private fun sourceLabel(key: String?): String {
    val s = CmsSources.byKey(key) ?: return ""
    if (!capsOf(s).detail) return "${s.name}·仅搜索"
    return if (s.direct) "${s.name}·直链" else "${s.name}·需解析"
}

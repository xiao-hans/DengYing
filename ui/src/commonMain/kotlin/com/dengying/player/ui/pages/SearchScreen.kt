package com.dengying.player.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import com.dengying.player.ui.components.GlassActionButton
import com.dengying.player.ui.components.GlassBackButton
import com.dengying.player.ui.components.GlassClearButton
import com.dengying.player.ui.components.GlassPage
import com.dengying.player.ui.components.GlassSurface
import com.dengying.player.ui.components.GlassTextField
import com.dengying.player.ui.components.Poster
import com.dengying.player.ui.components.ScrollEdgeScrim
import com.dengying.player.ui.components.SkeletonResultRows
import com.dengying.player.ui.components.rememberSkeletonColor
import com.dengying.player.ui.layout.LocalAdaptiveSpec
import com.dengying.player.ui.navigation.Routes
import com.dengying.player.ui.theme.Palette
import com.dengying.player.ui.viewmodel.SearchViewModel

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

    // 【新一次搜索必须回到列表顶部】LazyColumn 会保留上一次的滚动位置，
    // 上一次搜完往下翻过之后，再搜新词就停在中部，看起来像"页面自己跳走了"。
    // 以每次实际搜索递增的 searchId 复位：连续换词时 searching 可能一直是 true，
    // 若监听布尔上升沿就漏掉复位。
    androidx.compose.runtime.LaunchedEffect(s.searchId) {
        if (s.searchId > 0) listState.requestScrollToItem(0)
    }

    // 【搜索进行中的重排也要让最匹配项留在顶部】上面只覆盖新一次搜索。
    // 同一次搜索的后到结果会按相关度插到列表前面，必须让视口跟着新的首条走。
    // 这里用 `requestScrollToItem` 而不是 `scrollToItem`：后者在列表按 key 锚定
    // 之后才生效，旧的第一个可见项会被留在原处，新首位反而被顶到视口上方
    // （真机表现就是"还在往上插内容"）。`requestScrollToItem` 在下次测量前
    // 落位并丢掉旧锚点，列表不会再把它拽回去。
    //
    // "用户是否已经下滑"只能靠真实拖动判定：按 key 锚定后旧首项可能已经在
    // 索引 5，用 firstVisibleItemIndex 判断会把停在顶部的用户误判成翻过很远。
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

    // 进页面就聚焦输入框，手机键盘随即弹出----用户是来打字的，
    // 不该再点一下才出键盘。只在首次进入时请求。
    androidx.compose.runtime.LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    // 预填关键词并直接搜（`LaunchedEffect(initialKeyword)` 保证只触发一次）
    androidx.compose.runtime.LaunchedEffect(initialKeyword) {
        if (initialKeyword.isNotBlank() && s.keyword.isBlank()) {
            vm.searchFromHistory(initialKeyword)
        }
    }

    // 【透射源】搜索栏是 overlay 层、结果列表是 content 层（兄弟关系）：
    // 列表上滑时从搜索栏背后穿过，玻璃框里透出真实封面与片名。
    // 搜索栏自身不能留在 content 里——玻璃件若被录进采样图层会自引用（栈溢出）。
    GlassPage(
        modifier = Modifier.fillMaxSize(),
        content = {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 让出搜索栏高度（栏在 overlay 层，不参与内容排版）。
        // 【只在没有结果时垫】有结果时列表要铺满整屏、从 y=0 开始画，
        // 由 LazyColumn 的 contentPadding.top 让出搜索栏高度——否则列表被
        // 这个 Spacer 顶到搜索栏下方，条目永远滑不到玻璃搜索栏背后，
        // 透射就只剩一片柔光（实测）。
        if (s.results.isEmpty()) Spacer(Modifier.height(60.dp))

        // ---- 联想词（正在输入、尚未搜索时）----
        // 放在历史之前：用户正在打字时，联想比历史更贴近当下意图
        if (!s.searching && !s.searched && s.suggest.isNotEmpty()) {
            SuggestBlock(
                items = s.suggest,
                onClick = { kw ->
                    vm.onKeywordChange(kw)
                    vm.doSearch()
                },
            )
        }

        // ---- 搜索历史（未搜索时显示）----
        if (!s.searching && !s.searched && s.history.isNotEmpty()) {
            HistoryBlock(
                history = s.history,
                onClick = { vm.searchFromHistory(it) },
                onDelete = { vm.onDeleteHistory(it) },
                onClear = { vm.requestClearHistory() },
            )
        }

        // ---- 状态提示 ----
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
            // 首搜骨架与结果行同版式，减少加载完成时的跳动；提示文案保留在搜索栏上方
            s.searching && s.results.isEmpty() -> SkeletonResultRows(rememberSkeletonColor())

            s.results.isNotEmpty() -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().widthIn(max = contentWidth),
                    state = listState,
                    // 顶部让出搜索栏（overlay 层）的高度：条目从 y=0 开始排，
                    // 上滑时穿过玻璃搜索栏背后，玻璃里透出真实封面与片名。
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = 60.dp,
                        bottom = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(s.results, key = { "${it._source}_${it.vod_id}_${it.vod_name}" }) { item ->
                        ResultRow(item) {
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
            ScrollEdgeScrim(top = true, height = 84.dp)
            // ---- 搜索栏（液态玻璃 overlay：实时采样下方结果列表）----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth)
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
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
                    modifier = Modifier.weight(1f),
                    focusRequester = focusRequester,
                    imeAction = ImeAction.Search,
                    onSearch = { vm.doSearch() },
                    leadingIcon = DyIcons.Search,
                    trailingIcon = if (s.keyword.isNotEmpty()) DyIcons.Close else null,
                    onTrailingClick = if (s.keyword.isNotEmpty()) ({ vm.onKeywordChange("") }) else null,
                )
                Spacer(Modifier.width(8.dp))
                // 搜索中显示「取消」（FR-207 的可取消入口），否则显示「搜索」
                GlassActionButton(
                    text = if (s.searching) "取消" else "搜索",
                    onClick = { if (s.searching) vm.cancelSearch() else vm.doSearch() },
                    prominent = !s.searching,
                    modifier = Modifier.width(76.dp),
                )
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
 * 爱奇艺联想词区块。
 *
 * 只列标题与评分：联想词条目的 `link` 指向站外，本应用无法播放，故**点了是把它
 * 当关键词去搜**，不是跳到站外。副标题用 `subtitle`（豆瓣评分）
 * 或 `year`，都为空时不占位。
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

        // 流式换行 chips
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
                        // 【原为 "×" 字形】字号只有 bodySmall 时十字很细，热区也小。
                        // 改矢量图标 + 显式 size，热区由 padding 补足。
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
private fun ResultRow(item: VideoItem, onClick: () -> Unit) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        shape = RoundedCornerShape(16.dp),
        elevation = 4.dp,
        liquid = false,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(12.dp),
        ) {
        Poster(
            url = item.vod_pic,
            title = item.vod_name,
            modifier = Modifier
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

/** FR-205：结果行标注来源，并区分「可直连」与「需解析」/「仅搜索」 */
private fun sourceLabel(key: String?): String {
    val s = CmsSources.byKey(key) ?: return ""
    // 能力位先于直链标记：search-only 源点进去必然拿不到详情，必须提前告知
    if (!capsOf(s).detail) return "${s.name}·仅搜索"
    return if (s.direct) "${s.name}·直链" else "${s.name}·需解析"
}

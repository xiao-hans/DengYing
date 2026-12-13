package com.dengying.player.ui.pages

import com.dengying.player.ui.viewmodel.AltItem

/** 详情页一次最多展示的播放源条数 */
internal const val MAX_VISIBLE_SOURCES = 20

/**
 * 播放源 chip 的展示模型。
 *
 * 当 [selected] 为 true 时表示当前正在使用的播放源，展示选中态样式且点击不触发切换请求。
 */
internal data class SourceChipModel(
    val item: AltItem,
    val label: String,
    val selected: Boolean,
)

/** 生成候选播放源 chip 的展示文案；[AltItem.epCount] 大于 0 时附带「全 N 集」，未探测到（`-1`）时仅显示源名称。 */
internal fun altLabel(a: AltItem): String =
    if (a.epCount > 0) "${a.sourceName} · 全${a.epCount}集" else a.sourceName

/**
 * 候选区状态文案四态：查找中（尚无其它源）/ 已找到 N 个仍在查找 / 暂无其它源 / 另有 N 个。
 */
internal fun altStatusText(
    alts: List<AltItem>,
    currentSourceKey: String,
    complete: Boolean,
): String {
    val others = alts.count { it.sourceKey != currentSourceKey }
    return when {
        !complete && others == 0 -> "查找中…"
        !complete -> "已找到 $others 个 · 继续查找…"
        others == 0 -> "暂无其他源"
        else -> "另有 $others 个"
    }
}

/**
 * 切分播放源 chip 展示数量，返回「直接铺出的候选数」与「折叠进更多的候选数」。
 *
 * 当候选总数不超过 [max] 时全部铺出，折叠数为 0。
 */
internal fun splitSourceChips(
    totalAlternatives: Int,
    max: Int = MAX_VISIBLE_SOURCES,
): Pair<Int, Int> {
    val room = max.coerceAtLeast(0)
    val visible = totalAlternatives.coerceIn(0, room)
    return visible to (totalAlternatives - visible)
}

/**
 * 将候选源列表拆分为直接展示的 chip 列表与收进更多弹窗的数量。
 *
 * 顺序沿用仓库返回的 tier 与速度排序，不将当前源置顶；若当前源位于前 [max] 项之外，可见区保持无选中状态。
 */
internal fun sourceChips(
    alts: List<AltItem>,
    currentKey: String,
    max: Int = MAX_VISIBLE_SOURCES,
): Pair<List<SourceChipModel>, Int> {
    val (visibleCount, hidden) = splitSourceChips(alts.size, max)
    val chips = alts.take(visibleCount).map { a ->
        val isCurrent = a.sourceKey == currentKey
        SourceChipModel(
            item = a,
            label = altLabel(a) + if (isCurrent) " · 当前" else "",
            selected = isCurrent,
        )
    }
    return chips to hidden
}

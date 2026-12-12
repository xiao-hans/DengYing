package com.dengying.player.core

/**
 * 详情页默认播放线路选择逻辑，在用户未手动选线时优先选中完整正片线路。
 *
 * 名称包含 [PREVIEW_MARKERS] 的非正片线路排在正片之后；同组按集数降序，集数相同时保留协议原始顺序。
 */

/** 非正片线路的名称标记 */
private val PREVIEW_MARKERS = listOf("预告", "花絮", "片段", "特辑", "抢先")

/** 线路名是否表示预告 / 花絮等非正片内容 */
fun isPreviewLine(name: String): Boolean =
    name.isNotEmpty() && PREVIEW_MARKERS.any { name.contains(it) }

/** 从线路列表中选出默认线路下标；[lines] 为空时返回 0，由调用方单独处理无线路场景。 */
fun chooseDefaultLineIndex(lines: List<PlayLine>): Int {
    if (lines.isEmpty()) return 0
    var best = 0
    for (i in 1 until lines.size) {
        if (isBetterLine(lines[i], lines[best])) best = i
    }
    return best
}

private fun isBetterLine(candidate: PlayLine, current: PlayLine): Boolean {
    val candPreview = isPreviewLine(candidate.name)
    val curPreview = isPreviewLine(current.name)
    if (candPreview != curPreview) return !candPreview
    return candidate.episodes.size > current.episodes.size
}

/**
 * 评估是否应将当前线路切换至剧集更完整的候选源。
 *
 * 仅当当前为非正片线路或集数少于 2，且候选源至少有 2 集并比当前多 2 集以上时返回候选集数，否则返回 `null`。
 */
fun chooseFullerSourceEpisodeCount(currentEpisodes: Int, currentLine: String, candidateEpisodes: Int): Int? {
    val currentPreview = isPreviewLine(currentLine)
    if (!currentPreview && currentEpisodes >= 2) return null
    if (candidateEpisodes < 2) return null
    return candidateEpisodes.takeIf { it >= currentEpisodes + 2 }
}

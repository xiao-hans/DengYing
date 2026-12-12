package com.dengying.player.domain.search

/** 搜索与详情页状态提示文案及剧集展示判定的纯函数集合，用于如实反馈实际参与聚合的源数量与空线路状态。 */
object SearchNotice {

    /** 参与聚合的源的最小形状（只需判断能否搜索） */
    data class SearchableSource(val enabled: Boolean, val capsSearch: Boolean)

    /**
     * 统计实际参与搜索的源数量，口径与聚合层一致（需同时满足已启用且支持搜索）。
     *
     * 传入的源状态须为应用用户覆盖配置后的有效状态。
     */
    fun countSearchable(sources: List<SearchableSource>): Int =
        sources.count { it.enabled && it.capsSearch }

    /** 搜索进行中的文案；源数为 0 时如实说明无法搜索 */
    fun searchingText(sourceCount: Int): String =
        if (sourceCount <= 0) "没有启用的资源站，无法搜索"
        else "正在搜索 $sourceCount 个资源站…"

    /** 流式阶段文案：已找到 N 个，仍在继续 */
    fun partialText(found: Int, sourceCount: Int): String =
        if (found <= 0) searchingText(sourceCount)
        else "已找到 $found 个，继续搜索中…"

    /** 搜索结束的文案；无结果时区分「搜到了但没有」与「源都没参与」 */
    fun doneText(found: Int, keyword: String, sourceCount: Int): String {
        if (sourceCount <= 0) return "没有启用的资源站，无法搜索"
        if (found <= 0) return "在 $sourceCount 个资源站都没有找到「$keyword」，换个词试试"
        return ""
    }

    /** 详情页的剧集状态 */
    enum class EpisodeKind { Ok, NoLines }

    data class EpisodeState(
        val kind: EpisodeKind,
        /** 需展示的提示；`Ok` 时为空串 */
        val notice: String,
        /** 是否应当渲染可选剧集网格（`NoLines` 时不得渲染，否则是死胡同） */
        val showGrid: Boolean,
    )

    /** 空线路提示 */
    const val NOTICE_NO_LINES = "本片未解析到可播剧集，可换源或稍后再试"

    /**
     * 在详情数据已成功获取的前提下，判定剧集网格是否应当渲染。
     *
     * 当线路数或剧集数不大于 `0` 时返回空线路提示状态并隐藏网格；请求失败态由外层错误分支处理，不在此判定。
     */
    fun decideEpisodeState(lineCount: Int, episodeCount: Int): EpisodeState =
        if (lineCount <= 0 || episodeCount <= 0) {
            EpisodeState(EpisodeKind.NoLines, NOTICE_NO_LINES, showGrid = false)
        } else {
            EpisodeState(EpisodeKind.Ok, "", showGrid = true)
        }
}

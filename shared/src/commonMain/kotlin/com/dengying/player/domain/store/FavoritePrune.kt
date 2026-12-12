package com.dengying.player.domain.store

/**
 * 收藏集合的容量裁剪与淘汰规则。
 *
 * 各收藏条目相互独立，超出容量上限时按 `addTime` 由旧到新确定性整条淘汰，并返回淘汰数量以供上层提示用户。
 */
object FavoritePrune {

    /** 参与淘汰的最小记录形状 */
    interface Entry {
        val vodId: Long
        val source: String
        val addTime: Long
    }

    /** 收藏容量上限 */
    const val MAX_FAVORITES = 100

    /** 唯一键：内容标识（`source + vod_id`） */
    fun favoriteKeyOf(e: Entry): String = "${e.vodId}@${e.source}"

    /** 裁剪结果 */
    data class Result<T>(
        /** 保留的收藏，按 `addTime` 降序（最近添加在前） */
        val kept: List<T>,
        /** 被淘汰的条数；为 0 表示未发生淘汰 */
        val dropped: Int,
    )

    /** 排序：addTime 降序；同值按唯一键升序，保证顺序确定 */
    private val byNewestFirst = Comparator<Entry> { a, b ->
        if (b.addTime != a.addTime) {
            b.addTime.compareTo(a.addTime)
        } else {
            favoriteKeyOf(a).compareTo(favoriteKeyOf(b))
        }
    }

    /**
     * 将收藏列表裁剪至指定容量上限。
     *
     * @param list 收藏列表
     * @param max 容量上限
     * @return 保留列表及被淘汰条数的结果对象（不修改入参）
     */
    fun <T : Entry> pruneFavorites(list: List<T>, max: Int = MAX_FAVORITES): Result<T> {
        if (max <= 0) return Result(emptyList(), list.size)

        val sorted = list.sortedWith(byNewestFirst)
        if (sorted.size <= max) return Result(sorted, 0)

        return Result(sorted.subList(0, max), sorted.size - max)
    }

    /** 生成收藏超限淘汰后的用户提示文案，无淘汰时返回空字符串。 */
    fun prunedNotice(dropped: Int): String {
        if (dropped <= 0) return ""
        return "收藏已达 $MAX_FAVORITES 条上限，已移除最旧的 $dropped 条"
    }
}

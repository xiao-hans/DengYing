package com.dengying.player.domain.page

/**
 * 首页分页数据的纯内存缓存判定与淘汰策略，不依赖平台存储层。
 *
 * 缓存键由分类与页码组成而不包含源集合版本；当源启用配置变更时由调用方整体执行 `invalidate()` 清空缓存。
 */
object PageCacheRules {

    /** 缓存条目上限（「不要过多保存」的落实）。 */
    const val MAX_ENTRIES = 30

    /**
     * 缓存陈旧阈值（30 分钟），用于实现先展示缓存再后台刷新（stale-while-revalidate）。
     *
     * 超过该时长后缓存仍可直接展示，仅触发后台异步更新。
     */
    const val STALE_MS = 30 * 60 * 1000L

    /** 缓存条目最大保留时长（24 小时），超时后条目不再命中并予以淘汰，与 [MAX_ENTRIES] 共同约束缓存规模。 */
    const val RETAIN_MS = 24 * 60 * 60 * 1000L

    /** 缓存键：分类名 + 页码 */
    fun keyOf(category: String, page: Int): String = "$category#$page"

    /** 从键里取页码；格式不符返回 -1 */
    fun pageOf(key: String): Int {
        val i = key.lastIndexOf('#')
        if (i < 0) return -1
        return key.substring(i + 1).toIntOrNull() ?: -1
    }

    /** 从键里取分类名；格式不符返回空串 */
    fun categoryOf(key: String): String {
        val i = key.lastIndexOf('#')
        return if (i < 0) "" else key.substring(0, i)
    }

    /** 一条缓存记录的最小形状（只需这几个字段，便于单测构造） */
    interface Entry {
        val key: String
        /** 写入时刻（毫秒） */
        val savedAt: Long
        /** 最后访问时刻（毫秒），供 LRU */
        val accessedAt: Long
    }

    /**
     * 判断缓存条目在当前时刻是否仍在保留期内并可直接用于展示。
     *
     * @param nowMs 当前时间戳（毫秒）
     * @return `true` 表示可立即命中展示，无需等待网络返回
     */
    fun shouldServe(entry: Entry, nowMs: Long): Boolean {
        if (entry.savedAt > nowMs) return false
        return nowMs - entry.savedAt < RETAIN_MS
    }

    /** 判断缓存条目是否已超过陈旧阈值并需要后台刷新；陈旧条目在保留期内仍可通过 [shouldServe] 命中展示。 */
    fun isStale(entry: Entry, nowMs: Long): Boolean {
        if (entry.savedAt > nowMs) return true
        return nowMs - entry.savedAt >= STALE_MS
    }

    /**
     * 计算写入或更新条目后需要按 LRU 顺序淘汰的键列表。
     *
     * @param entries 现有条目（不含即将写入的条目）
     * @param incomingKey 即将写入的键
     * @param nowMs 当前时刻
     * @param max 容量上限，默认为 [MAX_ENTRIES]（设为 `0` 时表示关闭缓存）
     * @return 按最旧优先排列的待淘汰键列表；无需淘汰时返回空列表
     */
    fun evictOrder(
        entries: List<PageCacheRules.Entry>,
        incomingKey: String,
        nowMs: Long,
        max: Int = MAX_ENTRIES,
    ): List<String> {
        val others = entries.filter { it.key != incomingKey }
        val total = others.size + 1
        if (total <= max) return emptyList()

        val need = total - max
        return others
            .sortedWith(
                compareBy<PageCacheRules.Entry> { it.accessedAt }
                    .thenBy { it.savedAt }
                    .thenBy { it.key }
            )
            .take(need)
            .map { it.key }
    }

    /**
     * 返回超过保留期、需要直接删除的缓存键列表。
     *
     * 与 [staleKeys]（仍可先展示、后台刷新）不同，此处返回的条目已完全不可用。
     */
    fun expiredKeys(entries: List<Entry>, nowMs: Long): List<String> =
        entries.filterNot { shouldServe(it, nowMs) }.map { it.key }

    /** 该后台刷新的条目（陈旧但仍可命中） */
    fun staleKeys(entries: List<Entry>, nowMs: Long): List<String> =
        entries.filter { shouldServe(it, nowMs) && isStale(it, nowMs) }.map { it.key }

    /**
     * 返回源启用状态变化时需失效的所有缓存键。
     *
     * 由于列表为多源聚合结果，任一源状态变化都会影响整体结果，因此返回全部键。
     */
    fun invalidateOnSourceChange(entries: List<Entry>): List<String> = entries.map { it.key }
}

package com.dengying.player.domain.store

/**
 * 观看记录的分组容量裁剪规则。
 *
 * 超限时优先淘汰各 `(vod_id, source)` 分组内非最新的最旧记录，确保每组至少保留最新一条续播定位；若仅剩各组最新记录仍超限，则按各组最新 `updateTime` 从最旧起整组淘汰（同时间戳按键值稳定排序）。
 */
object LedgerPrune {

    /** 参与淘汰的最小记录形状（只需这几个字段，便于单测构造） */
    interface Entry {
        val vodId: Long
        val source: String
        val episodeIndex: Int
        val updateTime: Long
    }

    /** 分组键：同一部片在同一来源下视为一组（即续播定位的粒度） */
    fun groupKeyOf(e: Entry): String = "${e.vodId}@${e.source}"

    /** 组内排序：updateTime 降序；同值按集号降序，保证顺序确定 */
    private val byRecencyDesc = Comparator<Entry> { a, b ->
        if (b.updateTime != a.updateTime) {
            b.updateTime.compareTo(a.updateTime)
        } else {
            b.episodeIndex.compareTo(a.episodeIndex)
        }
    }

    /** 组间淘汰序：updateTime 升序；同值按分组键升序，保证顺序确定 */
    private val byOldestFirst = Comparator<Entry> { a, b ->
        if (a.updateTime != b.updateTime) {
            a.updateTime.compareTo(b.updateTime)
        } else {
            groupKeyOf(a).compareTo(groupKeyOf(b))
        }
    }

    /**
     * 按分组淘汰规则将观看记录裁剪至指定容量上限。
     *
     * @param list 观看记录列表
     * @param max 容量上限
     * @return 按 `updateTime` 降序排列的新列表（不修改入参）
     */
    fun <T : Entry> pruneLedger(list: List<T>, max: Int): List<T> {
        if (max <= 0) return emptyList()

        if (list.size <= max) {
            return list.sortedWith(byRecencyDesc)
        }

        val groups = LinkedHashMap<String, MutableList<T>>()
        for (e in list) {
            groups.getOrPut(groupKeyOf(e)) { ArrayList() }.add(e)
        }

        val mustKeep = ArrayList<T>(groups.size)
        val spill = ArrayList<T>()
        for ((_, arr) in groups) {
            arr.sortWith(byRecencyDesc)
            mustKeep += arr[0]
            for (i in 1 until arr.size) spill += arr[i]
        }

        val roomForSpill = max - mustKeep.size

        if (roomForSpill < 0) {
            mustKeep.sortWith(byOldestFirst)
            val survivors = mustKeep.subList(mustKeep.size - max, mustKeep.size).toMutableList()
            survivors.sortWith(byRecencyDesc)
            return survivors
        }

        spill.sortWith(byOldestFirst)
        val keptSpill: List<T> =
            if (roomForSpill == 0) emptyList()
            else spill.subList(spill.size - roomForSpill, spill.size)

        val out = ArrayList<T>(mustKeep.size + keptSpill.size)
        out += mustKeep
        out += keptSpill
        out.sortWith(byRecencyDesc)
        return out
    }

    /** 分组数（续播定位的条数） */
    fun groupCountOf(list: List<Entry>): Int {
        val s = HashSet<String>(list.size)
        for (e in list) s.add(groupKeyOf(e))
        return s.size
    }

    /**
     * 每组最新一集的记录（用于「续播定位是否仍在」的自检）。
     * 键为分组键，值为该组 `updateTime` 最大的记录。
     */
    fun <T : Entry> latestPerGroup(list: List<T>): Map<String, T> {
        val m = HashMap<String, T>()
        for (e in list) {
            val k = groupKeyOf(e)
            val cur = m[k]
            if (cur == null || e.updateTime > cur.updateTime) m[k] = e
        }
        return m
    }
}

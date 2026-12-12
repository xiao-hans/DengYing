package com.dengying.player.ui.viewmodel

/**
 * 定容 LRU 缓存（按访问序淘汰）。
 * 命中时将键移至表尾，容量超限时淘汰最久未访问的条目。
 */
class LruCache<K, V>(private val max: Int) {

    init {
        require(max > 0) { "max 必须为正：容量 0 的退化情形应直接不要这个缓存" }
    }

    private val map = LinkedHashMap<K, V>()

    val size: Int get() = map.size

    /** 当前键的访问序（最久未用在前）。仅供调试与测试 */
    fun keysInOrder(): List<K> = map.keys.toList()

    /**
     * 取值；命中则把它移到表尾（标记为最近使用）。
     */
    fun get(key: K): V? {
        val v = map.remove(key) ?: return null
        map[key] = v
        return v
    }

    /**
     * 写入；超限时淘汰表头（最久未用）直到回到上限。
     *
     * 同键重复写入按「更新」处理：只改值，位置刷新到表尾
     */
    fun put(key: K, value: V) {
        map.remove(key)
        map[key] = value
        while (map.size > max) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    fun clear() = map.clear()
}

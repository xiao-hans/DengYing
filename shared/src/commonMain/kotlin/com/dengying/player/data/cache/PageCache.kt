package com.dengying.player.data.cache

import com.dengying.player.data.json.JsonX
import com.dengying.player.domain.page.PageCacheRules
import com.dengying.player.core.VideoItem
import com.dengying.player.platform.Clock
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.platform.Log
import com.dengying.player.platform.PlatformLock
import kotlinx.serialization.json.JsonObject

/**
 * 首页分页结果缓存，通过 [KeyValueStore] 持久化分页数据并在 [PlatformLock] 保护下维护状态。
 *
 * 缓存键构造、TTL 与 LRU 淘汰策略由 [PageCacheRules] 决定，数据使用独立存储键与用户个人资产隔离。
 */
class PageCache(private val store: KeyValueStore) {

    private companion object {
        const val KEY = "page_cache"
        /** 单页最多存多少条——防止某页异常返回上千条把存储撑爆 */
        const val MAX_ITEMS_PER_PAGE = 60
        const val TAG = "DY/PageCache"
    }

    /** 内存镜像：避免每次读都做 JSON 解析 */
    @kotlin.concurrent.Volatile
    private var loaded = false

    /** 替代原来的 `synchronized(this)`，保护首次加载与落盘遍历 */
    private val lock = PlatformLock()

    private val mem = HashMap<String, Record>()

    private data class Record(
        val items: List<VideoItem>,
        val savedAt: Long,
        val accessedAt: Long,
    )

    private fun ensureLoaded() {
        if (loaded) return
        lock.withLock {
            if (loaded) return@withLock
            try {
                val raw = store.getString(KEY, "")
                if (raw.isNotEmpty()) {
                    val obj = JsonX.parseObject(raw)
                    if (obj != null) {
                        for (k in JsonX.keys(obj)) {
                            val rec = JsonX.optObject(obj, k) ?: continue
                            val arr = JsonX.optArray(rec, "items") ?: continue
                            val items = ArrayList<VideoItem>(JsonX.len(arr))
                            for (i in 0 until JsonX.len(arr)) {
                                JsonX.optObjectAt(arr, i)?.let { items += parseItem(it) }
                            }
                            mem[k] = Record(
                                items = items,
                                savedAt = JsonX.long(rec, "savedAt", 0L),
                                accessedAt = JsonX.long(rec, "accessedAt", 0L),
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "read cache failed: ${e.message}")
                mem.clear()
            }
            loaded = true
        }
    }

    /**
     * 取一页缓存。
     *
     * @return 命中返回条目列表；未命中或已过期返回 null
     */
    fun get(category: String, page: Int, nowMs: Long = Clock.nowMs()): List<VideoItem>? {
        ensureLoaded()
        val key = PageCacheRules.keyOf(category, page)
        val rec = mem[key] ?: return null
        if (!PageCacheRules.shouldServe(
                object : PageCacheRules.Entry {
                    override val key = key
                    override val savedAt = rec.savedAt
                    override val accessedAt = rec.accessedAt
                },
                nowMs,
            )
        ) {
            mem.remove(key)
            persistAsync()
            return null
        }
        mem[key] = rec.copy(accessedAt = nowMs)
        return rec.items
    }

    /** 仅刷新指定分类分页的时间戳，用于后台刷新内容未变化时延长缓存有效期，避免重复请求。 */
    fun touch(category: String, page: Int, nowMs: Long = Clock.nowMs()) {
        ensureLoaded()
        val key = PageCacheRules.keyOf(category, page)
        val rec = mem[key] ?: return
        mem[key] = rec.copy(savedAt = nowMs, accessedAt = nowMs)
        persistAsync()
    }

    /** 该页是否已陈旧（该后台刷新）——用于决定要不要拉新内容 */
    fun isStale(category: String, page: Int, nowMs: Long = Clock.nowMs()): Boolean {
        ensureLoaded()
        val rec = mem[PageCacheRules.keyOf(category, page)] ?: return true
        return PageCacheRules.isStale(
            object : PageCacheRules.Entry {
                override val key = PageCacheRules.keyOf(category, page)
                override val savedAt = rec.savedAt
                override val accessedAt = rec.accessedAt
            },
            nowMs,
        )
    }

    /** 写入一页（含淘汰与过期清理） */
    fun put(category: String, page: Int, items: List<VideoItem>, nowMs: Long = Clock.nowMs()) {
        ensureLoaded()
        val key = PageCacheRules.keyOf(category, page)
        val trimmed = if (items.size > MAX_ITEMS_PER_PAGE) items.take(MAX_ITEMS_PER_PAGE) else items
        mem[key] = Record(trimmed, savedAt = nowMs, accessedAt = nowMs)

        val snapshot = mem.entries.map { (k, v) ->
            object : PageCacheRules.Entry {
                override val key = k
                override val savedAt = v.savedAt
                override val accessedAt = v.accessedAt
            }
        }
        for (k in PageCacheRules.expiredKeys(snapshot, nowMs)) mem.remove(k)
        for (k in PageCacheRules.evictOrder(snapshot, key, nowMs)) mem.remove(k)

        persistAsync()
    }

    /** 整体失效（源启用状态变化、下拉刷新） */
    fun invalidateAll() {
        ensureLoaded()
        mem.clear()
        store.remove(KEY, sync = false)
    }

    /** 仅清理过期条目（进程启动时调一次即可，不必每次读） */
    fun pruneExpired(nowMs: Long = Clock.nowMs()) {
        ensureLoaded()
        val snapshot = mem.entries.map { (k, v) ->
            object : PageCacheRules.Entry {
                override val key = k
                override val savedAt = v.savedAt
                override val accessedAt = v.accessedAt
            }
        }
        val expired = PageCacheRules.expiredKeys(snapshot, nowMs)
        if (expired.isEmpty()) return
        for (k in expired) mem.remove(k)
        persistAsync()
    }

    fun entryCount(): Int {
        ensureLoaded()
        return mem.size
    }

    /** 以异步方式将分页缓存持久化到键值存储，避免阻塞主线程调用。 */
    private fun persistAsync() {
        val obj: JsonObject = lock.withLock {
            val pages = ArrayList<Pair<String, Any?>>(mem.size)
            for ((k, v) in mem) {
                val arr = ArrayList<Any?>(v.items.size)
                for (it in v.items) {
                    arr += JsonX.buildObject(
                        "id" to it.vod_id,
                        "name" to it.vod_name,
                        "pic" to it.vod_pic,
                        "remarks" to (it.vod_remarks ?: ""),
                        "year" to (it.vod_year ?: ""),
                        "actor" to (it.vod_actor ?: ""),
                        "type" to (it.type_name ?: ""),
                        "uri" to (it.vod_uri ?: ""),
                        "src" to (it._source ?: ""),
                    )
                }
                pages += k to JsonX.buildObject(
                    "items" to JsonX.buildArray(arr),
                    "savedAt" to v.savedAt,
                    "accessedAt" to v.accessedAt,
                )
            }
            JsonX.buildObject(*pages.toTypedArray())
        }
        store.putString(KEY, obj.toString(), sync = false)
    }

    private fun parseItem(o: JsonObject): VideoItem = VideoItem(
        vod_id = JsonX.long(o, "id", 0L),
        vod_name = JsonX.str(o, "name", ""),
        vod_pic = JsonX.str(o, "pic", ""),
        vod_remarks = JsonX.str(o, "remarks", ""),
        vod_year = JsonX.str(o, "year", ""),
        vod_actor = JsonX.str(o, "actor", ""),
        type_name = JsonX.str(o, "type", ""),
        vod_uri = JsonX.str(o, "uri", ""),
        _source = JsonX.str(o, "src", ""),
    )
}

package com.dengying.player.data.store

import com.dengying.player.core.CmsClass
import com.dengying.player.core.FavoriteItem
import com.dengying.player.core.HistoryItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.json.StoreEnvelope
import com.dengying.player.data.source.SourceOverrideCodec
import com.dengying.player.domain.source.SourceOverrideRules
import com.dengying.player.domain.store.FavoritePrune
import com.dengying.player.domain.store.LedgerPrune
import com.dengying.player.domain.store.StoreGate
import com.dengying.player.platform.Clock
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.platform.Log
import com.dengying.player.platform.PlatformLock
import com.dengying.player.platform.ioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * 本地键值存储，负责收藏、历史、设置与源覆盖层的读写，就绪状态由 [StoreGate] 管理。
 *
 * 所有写操作同步落盘并返回是否成功，`false` 表示未落盘且已记录日志，内部不向上抛出异常；读路径在异常或未就绪时返回空集合。
 */
class Store(private val store: KeyValueStore) {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val gate = StoreGate().apply {
        this.scope = this@Store.scope
        bind { openStore() }
    }

    private companion object {
        const val KEY_FAV = "favorites"
        const val KEY_HIS = "history"
        const val KEY_SEARCH = "search_history"
        const val KEY_AUTO_NEXT = "auto_next_episode"
        const val KEY_SRC_OVERRIDE = "source_override"
        const val KEY_CLASS_CACHE = "class_type_cache"

        const val MAX_HISTORY = 200
        const val MAX_SEARCH_HISTORY = 20
    }

    /** 初始化动作：把键值存储读一遍，失败即抛出 */
    private suspend fun openStore() {
        store.allKeys()
        loadOverrideCache()
    }

    /** 初始化本地存储；重复调用安全（已就绪直接返回，初始化中共享在途动作） */
    suspend fun init() {
        gate.start()
    }

    /** 在存储初始化失败态下重新触发初始化，已就绪时直接返回 `true`。 */
    suspend fun retryInit(): Boolean {
        if (gate.state() == StoreGate.State.Ready) return true
        return gate.retry()
    }

    fun storeState(): StoreGate.State = gate.state()

    fun storeFailReason(): String = gate.reason()

    /** 等待存储初始化收敛并获取可写状态，失败态下由 [StoreGate] 触发单次重试。 */
    private suspend fun ensure(): Boolean = gate.acquire()

    /** 记录写操作未落盘的警告日志。 */
    private fun warnWrite(op: String, e: Throwable? = null) {
        val why = e?.message ?: "store ${gate.state()}${if (gate.reason().isEmpty()) "" else ":" + gate.reason()}"
        Log.w("DY/Store", "write $op not persisted: $why")
    }

    /** 记录由更高版本数据格式写入的键集合（读返回空集合且拒绝覆盖写），访问受 [newerLock] 保护。 */
    private val newerLock = PlatformLock()
    private val newerKeys = HashSet<String>()

    /** 串行化播放历史的读写与清空事务，保证异步 [saveHistory]、同步 [saveHistoryBlocking] 与 [clearHistory] 共享同一临界区。 */
    private val historyLock = PlatformLock()

    /** 串行化收藏列表的读写与 [toggleFavorite] 检查-写入原子事务。 */
    private val favoriteLock = PlatformLock()

    private fun markNewer(key: String) {
        newerLock.withLock { newerKeys.add(key) }
    }

    private fun unmarkNewer(key: String) {
        newerLock.withLock { newerKeys.remove(key) }
    }

    /** 最近一次添加收藏时因容量上限淘汰的条目数，供页面提示后清零。 */
    @kotlin.concurrent.Volatile
    private var lastFavoriteDrop: Int = 0

    /** 读取指定列表键；数据损坏时保留原始串至诊断键，遇到更高版本格式时记录待提示标记且不清空原数据。 */
    private fun readListRaw(key: String): String = store.getString(key, "")

    private inline fun <T> readList(key: String, parse: (JsonArray) -> List<T>): List<T> {
        val raw = readListRaw(key)
        val d = StoreEnvelope.decodePayload(raw)
        when (d.kind) {
            StoreEnvelope.Kind.Corrupt -> {
                runCatching { store.putString(StoreEnvelope.KEY_CORRUPT, raw, sync = true) }
                Log.w("DY/Store", "key $key corrupt; raw preserved")
                return emptyList()
            }
            StoreEnvelope.Kind.NeedsUpgrade -> {
                markNewer(key)
                Log.w("DY/Store", "key $key written by newer version v=${d.version}")
                return emptyList()
            }
            StoreEnvelope.Kind.Ok -> {
                val arr = JsonX.parseArray(d.payload)
                if (arr == null) return emptyList()
                return runCatching { parse(arr) }.getOrDefault(emptyList())
            }
        }
    }

    /**
     * 将列表写入指定存储键；若检测到更高版本格式数据则拒绝覆盖。
     *
     * @return 是否已成功落盘
     */
    private fun writeList(key: String, jsonArray: JsonArray, op: String): Boolean {
        val raw = readListRaw(key)
        if (!StoreEnvelope.canOverwrite(raw)) {
            markNewer(key)
            Log.w("DY/Store", "write $op blocked: key holds newer-version data")
            return false
        }
        val ok = store.putString(key, StoreEnvelope.encodePayload(jsonArray.toString()), sync = true)
        if (ok) {
            unmarkNewer(key)
        } else {
            Log.w("DY/Store", "write $op not persisted: putString returned false")
        }
        return ok
    }

    /** 判断是否存在由更高版本应用写入的本地数据键。 */
    fun hasNewerVersionData(): Boolean = newerLock.withLock { newerKeys.isNotEmpty() }

    /** 返回高版本本地数据的提示文案，无待提示时返回空字符串。 */
    fun newerVersionNotice(): String =
        if (newerLock.withLock { newerKeys.isEmpty() }) "" else "本地数据由更高版本的应用写入，请升级后再使用"

    /** 读取并消费收藏淘汰提示文案，无淘汰时返回空字符串；调用后清零计数。 */
    fun takeFavoriteDropNotice(): String = FavoritePrune.prunedNotice(takeFavoriteDropCount())

    fun takeFavoriteDropCount(): Int {
        val n = lastFavoriteDrop
        lastFavoriteDrop = 0
        return n
    }

    suspend fun getFavorites(): List<FavoriteItem> {
        if (!ensure()) return emptyList()
        return withContext(ioDispatcher) {
            favoriteLock.withLock { readFavoritesLocked() }
        }
    }

    private fun readFavoritesLocked(): List<FavoriteItem> =
        readList(KEY_FAV) { arr ->
            (0 until JsonX.len(arr)).mapNotNull { i ->
                JsonX.optObjectAt(arr, i)?.let { o ->
                    FavoriteItem(
                        vod_id = JsonX.long(o, "vod_id", 0L),
                        vod_name = JsonX.str(o, "vod_name", ""),
                        vod_pic = JsonX.str(o, "vod_pic", ""),
                        source = JsonX.str(o, "source", ""),
                        addTime = JsonX.long(o, "addTime", 0L),
                        vod_uri = JsonX.str(o, "vod_uri", ""),
                    )
                }
            }
        }

    suspend fun isFavorite(vodId: Long, source: String): Boolean =
        getFavorites().any { it.vod_id == vodId && it.source == source }

    /**
     * 添加收藏条目，若存在更高版本数据则拒绝写入。
     *
     * @return 是否已成功落盘
     */
    suspend fun addFavorite(item: FavoriteItem): Boolean {
        if (!ensure()) {
            warnWrite("addFavorite")
            return false
        }
        return withContext(ioDispatcher) {
            favoriteLock.withLock { addFavoriteLocked(item) }
        }
    }

    private fun addFavoriteLocked(item: FavoriteItem): Boolean {
        return try {
            val list = readFavoritesLocked().toMutableList()
            if (list.any { it.vod_id == item.vod_id && it.source == item.source }) return true
            list.add(0, item)
            val pruned = FavoritePrune.pruneFavorites(
                list.map { FavoritePruneEntry(it.vod_id, it.source, it.addTime, it) }
            )
            lastFavoriteDrop = pruned.dropped
            writeList(KEY_FAV, favoritesJson(pruned.kept.map { it.item }), "addFavorite")
        } catch (e: Exception) {
            warnWrite("addFavorite", e)
            false
        }
    }

    /**
     * 移除指定收藏条目，若存在更高版本数据则拒绝写入。
     *
     * @return 是否已成功落盘
     */
    suspend fun removeFavorite(vodId: Long, source: String): Boolean {
        if (!ensure()) {
            warnWrite("removeFavorite")
            return false
        }
        return withContext(ioDispatcher) {
            favoriteLock.withLock { removeFavoriteLocked(vodId, source) }
        }
    }

    private fun removeFavoriteLocked(vodId: Long, source: String): Boolean {
        return try {
            val next = readFavoritesLocked().filterNot { it.vod_id == vodId && it.source == source }
            writeList(KEY_FAV, favoritesJson(next), "removeFavorite")
        } catch (e: Exception) {
            warnWrite("removeFavorite", e)
            false
        }
    }

    /**
     * 切换收藏状态并持久化。
     *
     * 返回值表示是否已落盘而非切换后的收藏状态；仅在返回 `true` 时更新界面状态。
     *
     * @return 是否已成功落盘
     */
    suspend fun toggleFavorite(item: FavoriteItem): Boolean {
        if (!ensure()) {
            warnWrite("toggleFavorite")
            return false
        }
        return withContext(ioDispatcher) {
            favoriteLock.withLock {
                val exists = readFavoritesLocked().any { it.vod_id == item.vod_id && it.source == item.source }
                if (exists) {
                    removeFavoriteLocked(item.vod_id, item.source)
                } else {
                    addFavoriteLocked(item)
                }
            }
        }
    }

    private fun favoritesJson(list: List<FavoriteItem>): JsonArray =
        JsonX.buildArray(
            list.map { f ->
                JsonX.buildObject(
                    "vod_id" to f.vod_id,
                    "vod_name" to f.vod_name,
                    "vod_pic" to f.vod_pic,
                    "source" to f.source,
                    "addTime" to f.addTime,
                    "vod_uri" to (f.vod_uri ?: ""),
                )
            }
        )

    /** FavoritePrune 要求的形状适配（domain 层不依赖 model 层，故用薄包装） */
    private data class FavoritePruneEntry(
        override val vodId: Long,
        override val source: String,
        override val addTime: Long,
        val item: FavoriteItem,
    ) : FavoritePrune.Entry

    suspend fun getHistory(): List<HistoryItem> {
        if (!ensure()) return emptyList()
        return withContext(ioDispatcher) {
            historyLock.withLock { readHistoryLocked() }
        }
    }

    private fun readHistoryLocked(): List<HistoryItem> =
        readList(KEY_HIS) { arr -> historyOf(arr) }

    private fun historyOf(arr: JsonArray): List<HistoryItem> =
        (0 until JsonX.len(arr)).mapNotNull { i ->
            JsonX.optObjectAt(arr, i)?.let { o ->
                HistoryItem(
                    vod_id = JsonX.long(o, "vod_id", 0L),
                    vod_name = JsonX.str(o, "vod_name", ""),
                    vod_pic = JsonX.str(o, "vod_pic", ""),
                    source = JsonX.str(o, "source", ""),
                    episodeIndex = JsonX.int(o, "episodeIndex", 0),
                    episodeName = JsonX.str(o, "episodeName", ""),
                    position = JsonX.long(o, "position", 0L),
                    duration = JsonX.long(o, "duration", 0L),
                    updateTime = JsonX.long(o, "updateTime", 0L),
                    vod_uri = JsonX.str(o, "vod_uri", ""),
                )
            }
        }

    /**
     * 保存播放历史记录，按影片、线路与集数去重。
     *
     * @return 是否已成功落盘
     */
    suspend fun saveHistory(item: HistoryItem): Boolean {
        if (!ensure()) {
            warnWrite("saveHistory")
            return false
        }
        return withContext(ioDispatcher) {
            historyLock.withLock {
                try {
                    val next = readHistoryLocked()
                        .filterNot {
                            it.vod_id == item.vod_id && it.source == item.source &&
                                it.episodeIndex == item.episodeIndex
                        }
                        .toMutableList()
                    next.add(0, item)
                    val pruned = LedgerPrune.pruneLedger(
                        next.map { LedgerEntry(it) }, MAX_HISTORY
                    ).map { it.item }
                    writeList(KEY_HIS, historyJson(pruned), "saveHistory")
                } catch (e: Exception) {
                    warnWrite("saveHistory", e)
                    false
                }
            }
        }
    }

    private data class LedgerEntry(val item: HistoryItem) : LedgerPrune.Entry {
        override val vodId: Long get() = item.vod_id
        override val source: String get() = item.source
        override val episodeIndex: Int get() = item.episodeIndex
        override val updateTime: Long get() = item.updateTime
    }

    /**
     * 同步保存播放历史，仅供 `ViewModel.onCleared` 在协程作用域取消后调用。
     *
     * 通过同步键值写入直接落盘，会在调用线程执行 IO，不应在常规页面交互中调用。
     *
     * @return 是否已成功落盘
     */
    fun saveHistoryBlocking(item: HistoryItem): Boolean {
        return historyLock.withLock {
            try {
                val list = runCatching { readHistoryLocked() }.getOrDefault(emptyList())
                val next = list.filterNot {
                    it.vod_id == item.vod_id && it.source == item.source &&
                        it.episodeIndex == item.episodeIndex
                }.toMutableList()
                next.add(0, item)
                val pruned = LedgerPrune.pruneLedger(next.map { LedgerEntry(it) }, MAX_HISTORY)
                    .map { it.item }
                writeList(KEY_HIS, historyJson(pruned), "saveHistoryBlocking")
            } catch (e: Exception) {
                warnWrite("saveHistoryBlocking", e)
                false
            }
        }
    }

    /** 取某集的上次播放进度（按 影片 + 线路 + 集数 精确查找） */
    suspend fun getEpisodePosition(vodId: Long, source: String, episodeIndex: Int): Long =
        getHistory().firstOrNull {
            it.vod_id == vodId && it.source == source && it.episodeIndex == episodeIndex
        }?.position ?: 0L

    /** 取整部影片最近观看的一集（用于详情页高亮「继续观看」） */
    suspend fun getLastEpisode(vodId: Long, source: String): HistoryItem? =
        getHistory().filter { it.vod_id == vodId && it.source == source }
            .maxByOrNull { it.updateTime }

    /**
     * 清空播放历史，若存在更高版本数据则拒绝写入。
     *
     * @return 是否已成功落盘
     */
    suspend fun clearHistory(): Boolean {
        if (!ensure()) {
            warnWrite("clearHistory")
            return false
        }
        return withContext(ioDispatcher) {
            historyLock.withLock {
                try {
                    writeList(KEY_HIS, JsonX.buildArray(emptyList()), "clearHistory")
                } catch (e: Exception) {
                    warnWrite("clearHistory", e)
                    false
                }
            }
        }
    }

    private fun historyJson(list: List<HistoryItem>): JsonArray =
        JsonX.buildArray(
            list.map { h ->
                JsonX.buildObject(
                    "vod_id" to h.vod_id,
                    "vod_name" to h.vod_name,
                    "vod_pic" to h.vod_pic,
                    "source" to h.source,
                    "episodeIndex" to h.episodeIndex,
                    "episodeName" to h.episodeName,
                    "position" to h.position,
                    "duration" to h.duration,
                    "updateTime" to h.updateTime,
                    "vod_uri" to (h.vod_uri ?: ""),
                )
            }
        )

    suspend fun getSearchHistory(): List<String> {
        if (!ensure()) return emptyList()
        return withContext(ioDispatcher) {
            readList(KEY_SEARCH) { arr ->
                (0 until JsonX.len(arr)).mapNotNull { i ->
                    val e = arr[i]
                    if (JsonX.isString(e)) JsonX.textOf(e) else null
                }
            }
        }
    }

    /**
     * 自动记录搜索关键词，按最新优先去重并保留最多 20 条；写入失败不阻断搜索。
     *
     * @return 是否已成功落盘
     */
    suspend fun addSearchHistory(keyword: String): Boolean {
        val kw = keyword.trim()
        if (kw.isEmpty()) return true
        if (!ensure()) {
            warnWrite("addSearchHistory")
            return false
        }
        return withContext(ioDispatcher) {
            try {
                val next = getSearchHistory().filter { it != kw }.toMutableList()
                next.add(0, kw)
                while (next.size > MAX_SEARCH_HISTORY) next.removeAt(next.size - 1)
                writeList(KEY_SEARCH, JsonX.buildArray(next), "addSearchHistory")
            } catch (e: Exception) {
                warnWrite("addSearchHistory", e)
                false
            }
        }
    }

    /**
     * 移除指定搜索历史关键词，若存在更高版本数据则拒绝写入。
     *
     * @return 是否已成功落盘
     */
    suspend fun removeSearchHistory(keyword: String): Boolean {
        if (!ensure()) {
            warnWrite("removeSearchHistory")
            return false
        }
        return withContext(ioDispatcher) {
            try {
                val next = getSearchHistory().filter { it != keyword }
                writeList(KEY_SEARCH, JsonX.buildArray(next), "removeSearchHistory")
            } catch (e: Exception) {
                warnWrite("removeSearchHistory", e)
                false
            }
        }
    }

    /**
     * 清空全部搜索历史记录。
     *
     * @return 是否已成功落盘
     */
    suspend fun clearSearchHistory(): Boolean {
        if (!ensure()) {
            warnWrite("clearSearchHistory")
            return false
        }
        return withContext(ioDispatcher) {
            try {
                writeList(KEY_SEARCH, JsonX.buildArray(emptyList()), "clearSearchHistory")
            } catch (e: Exception) {
                warnWrite("clearSearchHistory", e)
                false
            }
        }
    }

    /**
     * 读取自动连播开关状态，默认开启，读取失败时回落为 `true`。
     *
     * 存储载荷使用 `v1:` 前缀标识版本，无前缀值按旧版数据兼容处理。
     */
    suspend fun getAutoNext(): Boolean {
        if (!ensure()) return true
        return withContext(ioDispatcher) {
            val raw = store.getString(KEY_AUTO_NEXT, "")
            val v = if (raw.startsWith("v1:")) raw.substring(3) else raw
            v != "false"
        }
    }

    /**
     * 保存自动连播开关状态。
     *
     * @return 是否已成功落盘
     */
    suspend fun setAutoNext(on: Boolean): Boolean {
        if (!ensure()) {
            warnWrite("setAutoNext")
            return false
        }
        return withContext(ioDispatcher) {
            try {
                store.putString(KEY_AUTO_NEXT, "v1:${if (on) "true" else "false"}", sync = true)
            } catch (e: Exception) {
                warnWrite("setAutoNext", e)
                false
            }
        }
    }

    @kotlin.concurrent.Volatile
    private var overrideCache: SourceOverrideRules.Payload = SourceOverrideRules.emptyPayload()

    /** 从存储载入覆盖层缓存（仅在初始化时调用一次） */
    private fun loadOverrideCache() {
        try {
            val raw = store.getString(KEY_SRC_OVERRIDE, "")
            val dec = StoreEnvelope.decodePayload(raw)
            overrideCache = if (dec.needsUpgrade) {
                markNewer(KEY_SRC_OVERRIDE)
                SourceOverrideRules.emptyPayload()
            } else {
                SourceOverrideCodec.normalizePayload(dec.payload)
            }
        } catch (e: Exception) {
            overrideCache = SourceOverrideRules.emptyPayload()
            warnWrite("loadSourceOverride", e)
        }
    }

    /** 同步获取当前的源启用状态覆盖配置，供聚合层过滤源时使用。 */
    fun getSourceOverride(): SourceOverrideRules.Payload = overrideCache

    /**
     * 设定指定源的启用状态并持久化。
     *
     * 内存缓存会立即更新，随后同步写入存储。
     *
     * @return 是否已成功落盘
     */
    suspend fun setSourceEnabled(key: String, enabled: Boolean, baselineEnabled: Boolean): Boolean {
        val next = SourceOverrideRules.setEnabled(
            overrideCache, key, enabled, baselineEnabled, Clock.nowMs(),
        )
        overrideCache = next
        if (!ensure()) {
            warnWrite("setSourceEnabled")
            return false
        }
        return withContext(ioDispatcher) {
            writeList(
                KEY_SRC_OVERRIDE,
                JsonX.buildArray(
                    next.list.map {
                        JsonX.buildObject(
                            "key" to it.key,
                            "enabled" to it.enabled,
                            "updatedAt" to it.updatedAt,
                        )
                    }
                ),
                "setSourceEnabled",
            )
        }
    }

    /** 清空全部源启用状态覆盖配置以恢复默认状态。 */
    suspend fun clearSourceOverride(): Boolean {
        overrideCache = SourceOverrideRules.clearAll(overrideCache)
        if (!ensure()) {
            warnWrite("clearSourceOverride")
            return false
        }
        return withContext(ioDispatcher) {
            writeList(KEY_SRC_OVERRIDE, JsonX.buildArray(emptyList()), "clearSourceOverride")
        }
    }

    /** 供分类缓存读取（同一个键值存储） */
    suspend fun readClassCache(): Map<String, Pair<List<CmsClass>, Long>> {
        if (!ensure()) return emptyMap()
        return withContext(ioDispatcher) {
            try {
                val raw = store.getString(KEY_CLASS_CACHE, "")
                val obj = JsonX.parseObject(raw) ?: return@withContext emptyMap()
                val out = HashMap<String, Pair<List<CmsClass>, Long>>()
                for (k in JsonX.keys(obj)) {
                    val v = JsonX.optObject(obj, k) ?: continue
                    val arr = JsonX.optArray(v, "classes") ?: continue
                    val list = ArrayList<CmsClass>(JsonX.len(arr))
                    for (i in 0 until JsonX.len(arr)) {
                        val c = JsonX.optObjectAt(arr, i) ?: continue
                        list += CmsClass(
                            type_id = JsonX.int(c, "type_id", 0),
                            type_name = JsonX.str(c, "type_name", ""),
                            type_pid = if (JsonX.has(c, "type_pid") && !JsonX.isNull(c["type_pid"])) {
                                JsonX.int(c, "type_pid", 0)
                            } else {
                                null
                            },
                        )
                    }
                    out[k] = list to JsonX.long(v, "time", 0L)
                }
                out
            } catch (e: Exception) {
                emptyMap()
            }
        }
    }

    suspend fun writeClassCache(map: Map<String, Pair<List<CmsClass>, Long>>): Boolean {
        if (!ensure()) return false
        return withContext(ioDispatcher) {
            try {
                val pages = ArrayList<Pair<String, Any?>>(map.size)
                for ((k, v) in map) {
                    val arr = JsonX.buildArray(
                        v.first.map { c ->
                            val pairs = ArrayList<Pair<String, Any?>>(3)
                            pairs += "type_id" to c.type_id
                            pairs += "type_name" to c.type_name
                            c.type_pid?.let { pairs += "type_pid" to it }
                            JsonX.buildObject(*pairs.toTypedArray())
                        }
                    )
                    pages += k to JsonX.buildObject("classes" to arr, "time" to v.second)
                }
                val obj: JsonObject = JsonX.buildObject(*pages.toTypedArray())
                store.putString(KEY_CLASS_CACHE, obj.toString(), sync = true)
            } catch (e: Exception) {
                false
            }
        }
    }

    suspend fun deleteClassCache() {
        if (!ensure()) return
        withContext(ioDispatcher) {
            store.remove(KEY_CLASS_CACHE, sync = true)
        }
    }
}

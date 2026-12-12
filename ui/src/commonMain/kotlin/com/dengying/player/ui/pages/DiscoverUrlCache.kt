package com.dengying.player.ui.pages

/**
 * 发现页已解析可播地址的进程级缓存，以「源 + `vodId` + 集序号」为键实现跨批次与跨页面复用。
 *
 * 仅缓存校验通过的可播地址（含试看链，全片换链成功后由 [put] 覆盖），不存储失败结果；所有调用均在主线程执行，不做额外同步。
 */
internal object DiscoverUrlCache {
    fun key(source: String, vodId: Long, episodeIndex: Int): String =
        UrlCacheStore.key(source, vodId, episodeIndex)

    fun get(key: String): UrlCacheStore.Entry? = store.get(key)

    fun put(key: String, url: String, headers: String, previewOnly: Boolean) =
        store.put(key, url, headers, previewOnly)

    internal val store = UrlCacheStore()
}

/** 有容量上限的「地址 → 可播信息」表，最近命中/写入的排在后面，超出容量淘汰最旧。 */
internal class UrlCacheStore(private val maxEntries: Int = 120) {

    class Entry(val url: String, val headers: String, val previewOnly: Boolean)

    private val entries = LinkedHashMap<String, Entry>()

    fun get(key: String): Entry? {
        val hit = entries.remove(key) ?: return null
        entries[key] = hit
        com.dengying.player.player.PlaybackProbe.note("discover-url-cache", "hit key=$key")
        return hit
    }

    fun put(key: String, url: String, headers: String, previewOnly: Boolean) {
        if (url.isEmpty()) return
        com.dengying.player.player.PlaybackProbe.note(
            "discover-url-cache",
            "put key=$key preview=$previewOnly",
        )
        entries.remove(key)
        while (entries.size >= maxEntries) {
            entries.keys.firstOrNull()?.let { entries.remove(it) }
        }
        entries[key] = Entry(url, headers, previewOnly)
    }

    companion object {
        fun key(source: String, vodId: Long, episodeIndex: Int): String =
            "$source|$vodId|$episodeIndex"
    }
}

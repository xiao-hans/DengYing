package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.platform.Clock
import com.dengying.player.ui.pages.UrlCacheStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * 详情缓存条目是否已带可播放线路（非空 `vod_play_url`）。
 *
 * 命中完整缓存时，详情页即可立即进入就绪态并并发拉取跨源播放源，
 * 不必等待后台 SWR `fetchDetail` 返回后才启动。
 */
internal fun hasPlayableCachedDetail(cached: VideoItem?): Boolean =
    cached != null && !cached.vod_play_url.isNullOrBlank()

/**
 * 详情页首集预解析槽位：负责在途句柄管理、代际作废保护与进程级直链缓存复用。
 *
 * 独立成轻量类以便在 JVM 单测中直接验证「命中缓存免解析」「点击复用在途预解析」
 * 与「换源/换线代际作废不污染缓存」，不依赖 Android/Compose 运行时。
 */
internal class PreResolveSlot(
    private val urlCache: UrlCacheStore,
) {
    var seq: Int = 0
        private set
    var resolved: Pair<String, String>? = null
        private set
    var resolving: Boolean = false
        private set
    var idx: Int = -1
        private set
    var inFlight: Deferred<Pair<String, String>?>? = null
        private set

    fun seedHandoff(
        url: String,
        headers: String,
        episodeIdx: Int = 0,
    ) {
        inFlight?.cancel()
        inFlight = null
        resolving = false
        resolved = url to headers
        idx = episodeIdx
    }

    fun invalidate(cancelInFlight: Boolean = true) {
        seq++
        if (cancelInFlight) inFlight?.cancel()
        inFlight = null
        resolved = null
        resolving = false
        idx = -1
    }

    fun cachedFor(
        source: String,
        vodId: Long,
        episodeIdx: Int,
        cacheEligible: Boolean,
    ): Pair<String, String>? {
        if (!cacheEligible || source.isEmpty() || vodId <= 0L) return null
        return urlCache.get(UrlCacheStore.key(source, vodId, episodeIdx))?.let { it.url to it.headers }
    }

    fun start(
        scope: CoroutineScope,
        source: String,
        vodId: Long,
        episodeIdx: Int = 0,
        cacheEligible: Boolean,
        nowMs: () -> Long = { Clock.nowMs() },
        onDone: ((ok: Boolean, elapsedMs: Long, cacheHit: Boolean) -> Unit)? = null,
        onFailed: ((Exception) -> Unit)? = null,
        resolve: suspend () -> Pair<String, String>?,
    ) {
        if (resolving) return
        val cached = cachedFor(source, vodId, episodeIdx, cacheEligible)
        if (cached != null) {
            resolved = cached
            idx = episodeIdx
            resolving = false
            inFlight = null
            onDone?.invoke(true, 0L, true)
            return
        }
        resolving = true
        idx = episodeIdx
        val gen = seq
        val t0 = nowMs()
        inFlight =
            scope.async {
                try {
                    val r = resolve()
                    val elapsed = nowMs() - t0
                    if (gen == seq) {
                        resolved = r
                        if (r != null && cacheEligible && source.isNotEmpty() && vodId > 0L) {
                            urlCache.put(
                                UrlCacheStore.key(source, vodId, episodeIdx),
                                r.first,
                                r.second,
                                r.first.contains("end=300"),
                            )
                        }
                    }
                    onDone?.invoke(r != null, elapsed, false)
                    r
                } catch (e: CancellationException) {
                    onFailed?.invoke(e)
                    throw e
                } catch (e: Exception) {
                    onFailed?.invoke(e)
                    null
                } finally {
                    if (gen == seq) {
                        resolving = false
                        inFlight = null
                    }
                }
            }
    }

    fun readyFor(episodeIdx: Int): Pair<String, String>? =
        if (episodeIdx == idx) resolved else null

    fun activeInFlightFor(episodeIdx: Int): Deferred<Pair<String, String>?>? =
        if (episodeIdx == idx && resolved == null) inFlight?.takeIf { it.isActive } else null
}

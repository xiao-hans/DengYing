package com.dengying.player.ui.viewmodel

import com.dengying.player.core.VideoItem
import com.dengying.player.domain.search.TitleKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 豆瓣首页卡「片名 -> 可播命中」的进程内缓存。
 *
 * 只缓存成功命中，不缓存空结果：匹配失败后用户再点同一张卡时仍应重试，
 * 不能因为一次慢源超时就永久跳到搜索页。
 */
internal object HomeBridgeCache {

    private const val MAX = 48

    private val cache = LruCache<String, VideoItem>(MAX)

    fun get(title: String, year: Int = 0): VideoItem? =
        cache.get(TitleKey.of(title, year.takeIf { it > 0 }))

    fun put(title: String, year: Int, hit: VideoItem) {
        cache.put(TitleKey.of(title, year.takeIf { it > 0 }), hit)
    }
}

/** 首页卡重复进入时，新请求取代旧请求；旧页面销毁不能取消新页面的请求。 */
internal object HomeBridgeRequests {
    private var sequence = 0L
    private var job: Job? = null

    fun start(scope: CoroutineScope, block: suspend (Long) -> Unit): Long {
        val token = ++sequence
        job?.cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) { block(token) }
        job = next
        next.start()
        return token
    }

    fun isCurrent(token: Long): Boolean = token == sequence

    fun cancel(token: Long) {
        if (!isCurrent(token)) return
        sequence++
        job?.cancel()
        job = null
    }
}

/** 调用和缓存均在主线程；同片名共用一次搜索，页面退出或超时不取消搜索。 */
internal class HomeBridgeFlights(
    private val scope: CoroutineScope,
    private val cacheResult: (String, Int, VideoItem) -> Unit,
) {
    private val inFlight = mutableMapOf<String, Deferred<VideoItem?>>()

    fun request(
        title: String,
        year: Int = 0,
        search: suspend ((List<VideoItem>) -> Unit) -> List<VideoItem>,
    ): Deferred<VideoItem?> {
        val key = TitleKey.of(title, year.takeIf { it > 0 })
        inFlight[key]?.let { return it }
        val result = CompletableDeferred<VideoItem?>()
        inFlight[key] = result
        scope.launch {
            val hit = try {
                val hit = searchHomeBridge(title, year, search)
                if (hit != null && !hit._source.isNullOrBlank()) cacheResult(title, year, hit)
                hit
            } catch (e: CancellationException) {
                if (inFlight[key] === result) inFlight.remove(key)
                result.cancel(e)
                throw e
            } catch (_: Exception) {
                null
            } finally {
                if (inFlight[key] === result) inFlight.remove(key)
            }
            result.complete(hit)
        }
        return result
    }
}

internal object HomeBridgeSearch {
    val flights = HomeBridgeFlights(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        HomeBridgeCache::put,
    )
}

internal suspend fun awaitHomeBridge(result: Deferred<VideoItem?>, timeoutMs: Long): VideoItem? =
    withTimeoutOrNull(timeoutMs) { result.await() }

/** 4s 超时后挂一次晚到命中回调；已完成/失败/取消的结果不再触发。 */
internal fun Deferred<VideoItem?>.attach(onHit: (VideoItem) -> Unit) {
    val alreadyCompleted = isCompleted
    invokeOnCompletion { cause ->
        if (!alreadyCompleted && cause == null) {
            getCompleted()?.let(onHit)
        }
    }
}

/** 部分结果的精确命中可提前返回；搜索结束才接受非精确候选。 */
internal suspend fun searchHomeBridge(
    title: String,
    year: Int = 0,
    search: suspend ((List<VideoItem>) -> Unit) -> List<VideoItem>,
): VideoItem? =
    coroutineScope {
        val early = CompletableDeferred<VideoItem?>()
        val searchJob = launch {
            val hits = try {
                search { partial ->
                    if (isActive) pickExactPlayable(partial, title, year)?.let { early.complete(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (isActive) early.complete(pickHomeBridgeHit(hits, title, year))
        }
        try {
            early.await()
        } finally {
            searchJob.cancel()
        }
    }

package com.dengying.player.ui.components

import com.dengying.player.platform.PlatformLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 海报加载的跨平台调度器，负责单飞去重、并发上限控制与内存缓存回填。
 *
 * 使用泛型 [T] 解耦平台图形类型；注入的解码器失败时返回 `null`，所有等待同一 URL 的协程共享同一结果，且下载协程取消时通过兜底唤醒避免等待者永久挂起。
 */
internal class PosterLoader<T : Any>(
    /** 全局并发上限：同时在飞的下载总数 */
    private val concurrency: Int,
    /** 单域名并发上限：防止同一图床在服务端排队，默认等于全局上限 */
    private val perHostConcurrency: Int = concurrency,
    /** 真正取数据；失败返回 null，不得抛异常 */
    private val decode: suspend (String) -> T?,
) {
    private val semaphore = Semaphore(concurrency)

    /** 按域名分桶的信号量，避免单图床排队同时也不挤占全局名额 */
    private val hostSemaphores = HashMap<String, Semaphore>()

    /** 正在下载的 URL（避免同一张图被多个 Composable 同时拉） */
    private val inflight = HashSet<String>()

    /** 单飞等待表：URL → 那次下载的完成信号 */
    private var results = HashMap<String, CompletableDeferred<T?>>()

    /**
     * 单独一把锁：`results` 与 `inflight` 必须同锁读写，
     * 但**不能**和 `semaphore` 的等待混在一起（否则一次慢下载会卡住别的 URL 的登记）。
     */
    private val lock = PlatformLock()

    private fun hostSemaphoreFor(url: String): Semaphore? {
        if (perHostConcurrency >= concurrency) return null
        val host = posterHost(url)
        if (host.isEmpty()) return null
        return lock.withLock {
            hostSemaphores.getOrPut(host) { Semaphore(perHostConcurrency) }
        }
    }

    /**
     * 取一张图。
     *
     * @return 数据；失败返回 null
     */
    suspend fun load(url: String): T? {
        if (url.isEmpty()) return null

        val mine = CompletableDeferred<T?>()
        val claimed = lock.withLock {
            if (inflight.add(url)) {
                results[url] = mine
                true
            } else {
                false
            }
        }
        if (!claimed) {
            val other = lock.withLock { results[url] }
            return if (other != null) other.await() else null
        }

        try {
            val hostSem = hostSemaphoreFor(url)
            val value = if (hostSem != null) {
                hostSem.withPermit {
                    semaphore.withPermit { decode(url) }
                }
            } else {
                semaphore.withPermit { decode(url) }
            }
            mine.complete(value)
            return value
        } finally {
            mine.complete(null)
            lock.withLock {
                inflight.remove(url)
                results.remove(url)
            }
        }
    }
}

/** 提取海报 URL 的小写主机名，供单域名并发分桶使用。 */
internal fun posterHost(url: String): String {
    val afterScheme = url.substringAfter("://", "")
    if (afterScheme.isEmpty()) return ""
    return afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
}

package com.dengying.player.data.download

import com.dengying.player.core.capsOf
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.net.HttpClient
import com.dengying.player.data.net.NetPriority
import com.dengying.player.data.net.StreamAbortException
import com.dengying.player.data.net.StreamDisposition
import com.dengying.player.domain.playback.HlsVariants
import com.dengying.player.platform.Clock
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.platform.Log
import com.dengying.player.platform.PlatformLock
import com.dengying.player.platform.ioDispatcher
import com.dengying.player.player.PlaybackProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * 离线下载中心，独立于播放缓存管理下载任务与本地媒体文件。
 *
 * 任务元数据持久化在 [KeyValueStore]，文件存储在 [DownloadStorage]，请求走统一 [HttpClient]；HLS 解析主列表并逐片下载生成本地 m3u8，直链按原始字节保存。
 */
object DownloadCenter {
    const val KEY_ITEMS = "downloads_v1"

    /** 全局同时运行的下载任务数。 */
    const val MAX_ACTIVE_JOBS = 3

    /** 直链与 HLS 分片共用的全局连接预算。 */
    const val DOWNLOAD_CONNECTION_BUDGET = 3

    /** 单次任务最多自动重试 3 次（共 4 次尝试）。 */
    private const val MAX_RETRY = 3

    /** HLS 同一任务连续失败达到此值立即熔断。 */
    private const val HLS_FAILURE_FUSE = 5

    /** UI 进度推送节流：100ms 或 0.5%。 */
    private const val PROGRESS_INTERVAL_MS = 100L
    private const val PROGRESS_MIN_DELTA = 0.005f

    /** KV 进度落盘节流：2000ms 或累计新增 2MiB。 */
    private const val DISK_INTERVAL_MS = 2000L
    private const val DISK_MIN_DELTA_BYTES = 2L * 1024L * 1024L

    enum class Status { QUEUED, RUNNING, DONE, FAILED }

    data class Request(
        val vodId: Long,
        val source: String,
        val vodName: String,
        val vodPic: String,
        val episodeIndex: Int,
        val episodeName: String,
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        /** 源站剧集原始地址；短效链接过期时用它重新解析。 */
        val rawEpisodeUrl: String = "",
    )

    data class Item(
        val id: String,
        val vodId: Long,
        val source: String,
        val vodName: String,
        val vodPic: String,
        val episodeIndex: Int,
        val episodeName: String,
        val status: Status,
        val progress: Float,
        val bytes: Long,
        val localPath: String,
        val error: String,
        val createdAt: Long,
        val retryAttempt: Int = 0,
        val rawEpisodeUrl: String = "",
    ) {
        val canPlay: Boolean get() = status == Status.DONE && localPath.isNotEmpty()
    }

    private data class Pending(
        val id: String,
        val req: Request,
        val runToken: Long,
    )

    private data class RunningJob(
        val token: Long,
        val job: Job,
    )

    private data class TaskState(
        var resolvedUrl: String,
        var headers: Map<String, String>,
        var rawEpisodeUrl: String,
        var expectedTotal: Long = -1L,
        var etag: String = "",
        var lastModified: String = "",
        var refreshUsed: Boolean = false,
        var urlRefreshed: Boolean = false,
        var consecutiveFailures: Int = 0,
    )

    private sealed class DownloadOutcome {
        data class Success(
            val relPath: String,
            val bytes: Long,
        ) : DownloadOutcome()

        data class Retryable(
            val status: Int,
            val message: String,
        ) : DownloadOutcome()

        data class Failure(
            val message: String,
        ) : DownloadOutcome()
    }

    private data class VariantPlaylist(
        val text: String,
        val url: String,
    )

    private val lock = PlatformLock()
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val items = ArrayList<Item>()
    private val jobs = HashMap<String, RunningJob>()
    private val pending = ArrayDeque<Pending>()
    private val taskRunTokens = HashMap<String, Long>()
    private val activeTokens = HashSet<Long>()
    private var nextRunToken: Long = 0L
    private var store: KeyValueStore? = null
    private var loaded = false
    private val connectionBudget = Semaphore(DOWNLOAD_CONNECTION_BUDGET)
    private var urlResolver: PlayUrlResolver? = null
    private val taskStates = HashMap<String, TaskState>()
    private val lastProgress = HashMap<String, Pair<Long, Float>>()
    private val lastDiskWrite = HashMap<String, Pair<Long, Long>>()

    private val _itemsFlow = MutableStateFlow<List<Item>>(emptyList())
    val itemsFlow: StateFlow<List<Item>> = _itemsFlow.asStateFlow()

    private val observers = mutableListOf<(List<Item>) -> Unit>()

    fun addObserver(observer: (List<Item>) -> Unit) {
        val initial = lock.withLock {
            observers += observer
            items.toList()
        }
        runCatching { observer(initial) }
    }

    fun removeObserver(observer: (List<Item>) -> Unit) {
        lock.withLock {
            observers -= observer
        }
    }

    /** 仅测试注入：记录每次推送给 UI 的进度值，生产恒为 null。 */
    internal var onProgress: ((String, Float) -> Unit)? = null

    /** 仅测试注入：延迟分片完成，用于验证并发上限，生产恒为 0。 */
    internal var segmentDelayMs: Long = 0L

    /** 仅测试注入：让第 N 个分片请求失败（1 起算），生产恒为 0。 */
    internal var failSegmentAt: Int = 0
    /** 仅测试注入：从第 N 个分片起全部失败（1 起算），生产恒为 0。 */
    internal var failSegmentsFrom: Int = 0
    /** 仅测试注入：每个分片开始前回调序号（1 起算），生产恒为 null。 */
    internal var onSegmentAttempt: ((Int) -> Unit)? = null
    /** 仅测试注入：每次网络退避前回调等待毫秒，生产恒为 null。 */
    internal var onRetryDelay: ((Long) -> Unit)? = null

    fun init(kv: KeyValueStore) {
        var shouldDrain = false
        lock.withLock {
            store = kv
            if (loaded) return@withLock
            loaded = true
            items.clear()
            items.addAll(loadLocked(kv))
            var changed = false
            for (index in items.indices) {
                val item = items[index]
                when {
                    item.status == Status.DONE && DownloadStorage.exists(item.localPath) -> {
                        Unit
                    }

                    item.status == Status.DONE -> {
                        items[index] =
                            item.copy(
                                status = Status.FAILED,
                                error = "本地文件已丢失，请重新下载",
                                progress = 0f,
                            )
                        changed = true
                    }

                    item.status == Status.RUNNING || item.status == Status.QUEUED -> {
                        val dir = safeDownloadDir(item.id)
                        val knownBytes = savedBytes(dir)
                        items[index] =
                            item.copy(
                                status = Status.QUEUED,
                                error = "",
                                bytes = knownBytes,
                            )
                        val resume = DownloadResumeStore.readResume(dir)
                        val hlsPlan = DownloadResumeStore.readHlsPlan(dir)
                        val resolvedUrl =
                            resume?.resolvedUrl?.ifEmpty { null }
                                ?: hlsPlan?.variantUrl?.ifEmpty { null }
                                ?: ""
                        val rawUrl = item.rawEpisodeUrl.ifEmpty { resolvedUrl }
                        val token = ++nextRunToken
                        taskRunTokens[item.id] = token
                        taskStates[item.id] =
                            TaskState(
                                resolvedUrl = resolvedUrl,
                                headers = resume?.headers.orEmpty(),
                                rawEpisodeUrl = rawUrl,
                                expectedTotal = resume?.expectedTotalBytes ?: -1L,
                                etag = resume?.etag.orEmpty(),
                                lastModified = resume?.lastModified.orEmpty(),
                            )
                        pending.addLast(
                            Pending(
                                item.id,
                                Request(
                                    vodId = item.vodId,
                                    source = item.source,
                                    vodName = item.vodName,
                                    vodPic = item.vodPic,
                                    episodeIndex = item.episodeIndex,
                                    episodeName = item.episodeName,
                                    url = resolvedUrl,
                                    headers = resume?.headers.orEmpty(),
                                    rawEpisodeUrl = rawUrl,
                                ),
                                token,
                            ),
                        )
                        shouldDrain = true
                        changed = true
                    }
                }
            }
            if (changed) persistLocked(sync = true)
            publishLocked()
            if (shouldDrain) {
                scope.launch {
                    yield()
                    drain()
                }
            }
        }
    }

    internal fun resetForTest() {
        lock.withLock {
            for (running in jobs.values) running.job.cancel()
            jobs.clear()
            pending.clear()
            taskRunTokens.clear()
            activeTokens.clear()
            items.clear()
            taskStates.clear()
            lastProgress.clear()
            lastDiskWrite.clear()
            loaded = false
            store = null
            publishLocked()
        }
    }

    /** 注入短效地址重解析器；未注入时遇到过期地址直接失败。 */
    fun setUrlResolver(resolver: PlayUrlResolver?) {
        lock.withLock { urlResolver = resolver }
    }

    fun isAvailable(): Boolean = DownloadStorage.supported && DownloadStorage.isReady()

    fun snapshot(): List<Item> = lock.withLock { items.toList() }

    fun itemFor(
        source: String,
        vodId: Long,
        episodeIndex: Int,
    ): Item? =
        lock.withLock {
            items.firstOrNull {
                it.source == source && it.vodId == vodId && it.episodeIndex == episodeIndex
            }
        }

    fun totalBytes(): Long = lock.withLock { items.sumOf { it.bytes } }

    fun localPlayUrl(item: Item): String = if (item.canPlay) DownloadStorage.fileUrl(item.localPath) else ""

    /** 入队。同一影片、同一源、同一集只保留一个任务；已完成或下载中返回 false。 */
    fun enqueue(req: Request): Boolean {
        if (!isAvailable()) return false
        if (req.url.isEmpty() || !req.url.contains("://")) return false
        val id = idOf(req)
        val fresh =
            Item(
                id = id,
                vodId = req.vodId,
                source = req.source,
                vodName = req.vodName,
                vodPic = req.vodPic,
                episodeIndex = req.episodeIndex,
                episodeName = req.episodeName,
                status = Status.QUEUED,
                progress = 0f,
                bytes = 0L,
                localPath = "",
                error = "",
                createdAt = Clock.nowMs(),
                rawEpisodeUrl = req.rawEpisodeUrl.ifEmpty { req.url },
            )
        var accepted = false
        lock.withLock {
            val oldIndex = items.indexOfFirst { it.id == id }
            val old = if (oldIndex >= 0) items[oldIndex] else null
            if (old != null) {
                if (old.status == Status.QUEUED || old.status == Status.RUNNING ||
                    old.status == Status.DONE
                ) {
                    return@withLock
                }
                items.removeAt(oldIndex)
            }
            items.add(fresh)
            if (!persistLocked(sync = true)) {
                items.removeAt(items.lastIndex)
                if (old != null) items.add(oldIndex, old)
                return@withLock
            }
            jobs.remove(id)?.job?.cancel()
            pending.removeAll { it.id == id }
            val token = ++nextRunToken
            taskRunTokens[id] = token
            taskStates[id] =
                TaskState(
                    resolvedUrl = req.url,
                    headers = req.headers,
                    rawEpisodeUrl = fresh.rawEpisodeUrl,
                )
            pending.addLast(Pending(id, req.copy(rawEpisodeUrl = fresh.rawEpisodeUrl), token))
            publishLocked()
            accepted = true
        }
        if (!accepted) return false
        drain()
        DownloadProbe.note("enqueue", "id=$id ep=${req.episodeIndex}")
        return true
    }

    /** 用户主动重试：状态改回 QUEUED，保留 .part 和清单，走续传路径。 */
    fun retry(id: String): Boolean {
        if (!isAvailable()) return false
        var accepted = false
        lock.withLock {
            val index = items.indexOfFirst { it.id == id }
            if (index < 0 || items[index].status != Status.FAILED) return@withLock
            val item = items[index]
            val state = taskStates[id]
            val dir = safeDownloadDir(id)
            val resume = DownloadResumeStore.readResume(dir)
            val hlsPlan = DownloadResumeStore.readHlsPlan(dir)
            val resolvedUrl =
                state?.resolvedUrl?.ifEmpty { null }
                    ?: resume?.resolvedUrl?.ifEmpty { null }
                    ?: hlsPlan?.variantUrl?.ifEmpty { null }
                    ?: ""
            val rawUrl = item.rawEpisodeUrl.ifEmpty { state?.rawEpisodeUrl.orEmpty() }.ifEmpty { resolvedUrl }
            val canResolve = resolvedUrl.isNotEmpty() || rawUrl.contains("://") || urlResolver != null
            if (!canResolve) return@withLock
            items[index] = item.copy(status = Status.QUEUED, error = "", progress = 0f)
            if (!persistLocked(sync = true)) {
                items[index] = item
                return@withLock
            }
            jobs.remove(id)?.job?.cancel()
            pending.removeAll { it.id == id }
            val token = ++nextRunToken
            taskRunTokens[id] = token
            val nextHeaders = state?.headers?.ifEmpty { resume?.headers }.orEmpty()
            taskStates[id] =
                TaskState(
                    resolvedUrl = resolvedUrl,
                    headers = nextHeaders,
                    rawEpisodeUrl = rawUrl,
                    expectedTotal = resume?.expectedTotalBytes ?: state?.expectedTotal ?: -1L,
                    etag = resume?.etag ?: state?.etag.orEmpty(),
                    lastModified = resume?.lastModified ?: state?.lastModified.orEmpty(),
                )
            pending.addLast(
                Pending(
                    id,
                    Request(
                        vodId = item.vodId,
                        source = item.source,
                        vodName = item.vodName,
                        vodPic = item.vodPic,
                        episodeIndex = item.episodeIndex,
                        episodeName = item.episodeName,
                        url = resolvedUrl,
                        headers = nextHeaders,
                        rawEpisodeUrl = rawUrl,
                    ),
                    token,
                ),
            )
            publishLocked()
            accepted = true
        }
        if (accepted) drain()
        return accepted
    }

    fun remove(id: String): Boolean {
        val removed =
            lock.withLock {
                val idx = items.indexOfFirst { it.id == id }
                if (idx < 0) return@withLock false
                val removedItem = items.removeAt(idx)
                if (!persistLocked(sync = true)) {
                    items.add(idx, removedItem)
                    return@withLock false
                }
                taskRunTokens.remove(id)
                pending.removeAll { it.id == id }
                jobs.remove(id)?.job?.cancel()
                taskStates.remove(id)
                lastProgress.remove(id)
                lastDiskWrite.remove(id)
                publishLocked()
                true
            }
        if (!removed) return false
        DownloadStorage.deleteTree(safeDownloadDir(id))
        PlaybackProbe.note("download-remove", "id=$id")
        return true
    }

    fun removeGroup(
        source: String,
        vodId: Long,
    ): Int {
        val ids =
            lock.withLock {
                items.filter { it.source == source && it.vodId == vodId }.map { it.id }
            }
        var removed = 0
        for (id in ids) if (remove(id)) removed++
        return removed
    }

    fun clearAll(): Boolean {
        val persisted =
            lock.withLock {
                val backup = items.toList()
                items.clear()
                if (!persistLocked(sync = true)) {
                    items.addAll(backup)
                    return@withLock false
                }
                taskRunTokens.clear()
                pending.clear()
                for (running in jobs.values) running.job.cancel()
                jobs.clear()
                taskStates.clear()
                lastProgress.clear()
                lastDiskWrite.clear()
                publishLocked()
                true
            }
        if (!persisted) return false
        val ok = DownloadStorage.deleteAll()
        PlaybackProbe.note("download-clear", "ok=$ok")
        return ok
    }

    /** 系统前台服务配额耗尽：取消在途任务，保留 .part，置为可续传的 FAILED。 */
    fun pauseOnSystemQuota(message: String) {
        lock.withLock {
            taskRunTokens.clear()
            pending.clear()
            for (running in jobs.values) running.job.cancel()
            jobs.clear()
            for (index in items.indices) {
                if (items[index].status == Status.RUNNING || items[index].status == Status.QUEUED) {
                    items[index] = items[index].copy(status = Status.FAILED, error = message)
                }
            }
            persistLocked(sync = true)
            publishLocked()
        }
        PlaybackProbe.note("dload-fgs-quota", "paused")
    }

    /**
     * 下载内容是否其实是网页。只看前 256 字节的 HTML 特征，不引入 MIME 嗅探依赖。
     */
    internal fun looksLikeHtmlPage(bytes: ByteArray): Boolean {
        val head = bytes.decodeToString(0, minOf(bytes.size, 256)).lowercase()
        return head.contains("<!doctype") ||
            head.contains("<html") ||
            head.contains("<script") ||
            head.trimStart().startsWith("<?xml")
    }

    /** 队列调度：同时最多 MAX_ACTIVE_JOBS 个任务在跑。 */
    private fun drain() {
        while (true) {
            val next =
                lock.withLock {
                    if (activeTokens.size >= MAX_ACTIVE_JOBS) return@withLock null
                    var chosen: Pending? = null
                    while (pending.isNotEmpty()) {
                        val head = pending.removeFirst()
                        if (taskRunTokens[head.id] == head.runToken &&
                            items.any { it.id == head.id && it.status == Status.QUEUED }
                        ) {
                            chosen = head
                            break
                        }
                    }
                    val target = chosen ?: return@withLock null
                    activeTokens.add(target.runToken)
                    target
                } ?: return
            launchJob(next)
        }
    }

    private fun launchJob(next: Pending) {
        val job =
            scope.launch {
                try {
                    withContext(NetPriority.Background) { runJob(next.id, next.req, next.runToken) }
                } finally {
                    finishRun(next.id, next.runToken)
                }
            }
        val stale =
            lock.withLock {
                if (taskRunTokens[next.id] == next.runToken) {
                    jobs[next.id] = RunningJob(next.runToken, job)
                    false
                } else {
                    true
                }
            }
        if (stale) job.cancel()
        job.invokeOnCompletion { finishRun(next.id, next.runToken) }
    }

    private fun finishRun(
        id: String,
        runToken: Long,
    ) {
        val released =
            lock.withLock {
                val wasActive = activeTokens.remove(runToken)
                if (jobs[id]?.token == runToken) jobs.remove(id)
                wasActive
            }
        if (released) drain()
    }

    private fun isRunActive(
        id: String,
        runToken: Long,
    ): Boolean = lock.withLock { taskRunTokens[id] == runToken }

    private suspend fun resolveInitialUrl(
        id: String,
        req: Request,
        state: TaskState,
    ): Boolean {
        val raw = state.rawEpisodeUrl.ifEmpty { req.rawEpisodeUrl }
        val resolver = lock.withLock { urlResolver }
        if (resolver != null) {
            val target =
                runCatching {
                    resolver.invoke(req.source, req.vodId, req.episodeIndex, raw)
                }.getOrNull()
            if (target != null && target.url.contains("://")) {
                state.resolvedUrl = target.url
                if (target.headers.isNotEmpty()) state.headers = target.headers
                DownloadProbe.note("url-resolve", "id=$id result=ok")
                return true
            }
            DownloadProbe.note("url-resolve", "id=$id result=failed")
            return false
        }
        if (raw.contains("://")) {
            state.resolvedUrl = raw
            return true
        }
        return false
    }

    private suspend fun runJob(
        id: String,
        req: Request,
        runToken: Long,
    ) {
        if (!isRunActive(id, runToken)) return
        val t0 = Clock.elapsedMs()
        lock.withLock {
            lastProgress.remove(id)
            lastDiskWrite.remove(id)
        }
        if (!update(id, runToken, status = Status.RUNNING, sync = true) {
                it.copy(status = Status.RUNNING, progress = 0f, error = "", retryAttempt = 0)
            } && !isRunActive(id, runToken)
        ) {
            return
        }
        try {
            val state = lock.withLock { taskStates[id] ?: TaskState(req.url, req.headers, req.rawEpisodeUrl) }
            state.consecutiveFailures = 0
            val dir = safeDownloadDir(id)
            val hasHlsPlan = DownloadResumeStore.readHlsPlan(dir) != null
            if (state.resolvedUrl.isEmpty() && !hasHlsPlan) {
                val resolved = resolveInitialUrl(id, req, state)
                if (!isRunActive(id, runToken)) return
                if (!resolved) {
                    update(id, runToken, status = Status.FAILED, sync = true) {
                        it.copy(status = Status.FAILED, error = "下载地址已失效，请重新下载")
                    }
                    DownloadProbe.note("failed", "id=$id reason=unresolved")
                    return
                }
            }
            if (!isRunActive(id, runToken)) return
            val isHls =
                hasHlsPlan ||
                    HlsUtil.isM3u8(state.resolvedUrl) ||
                    state.resolvedUrl.contains(".m3u8", ignoreCase = true)
            val outcome = executeWithRetry(id, req, state, isHls, runToken)
            if (!isRunActive(id, runToken)) return
            when (outcome) {
                is DownloadOutcome.Success -> {
                    val persisted =
                        update(id, runToken, status = Status.DONE, sync = true) {
                            it.copy(
                                status = Status.DONE,
                                progress = 1f,
                                bytes = outcome.bytes,
                                localPath = outcome.relPath,
                                error = "",
                            )
                        }
                    if (!persisted) {
                        update(id, runToken, status = null, sync = false) {
                            it.copy(status = Status.FAILED, error = "保存下载记录失败，请重试")
                        }
                        DownloadProbe.note("failed", "id=$id reason=persist-failed")
                    } else {
                        DownloadProbe.note("done", "id=$id bytes=${outcome.bytes} ${Clock.elapsedMs() - t0}ms")
                    }
                }

                is DownloadOutcome.Retryable -> {
                    update(id, runToken, status = Status.FAILED, sync = true) {
                        it.copy(status = Status.FAILED, error = outcome.message)
                    }
                    DownloadProbe.note("failed", "id=$id reason=${outcome.message}")
                }

                is DownloadOutcome.Failure -> {
                    update(id, runToken, status = Status.FAILED, sync = true) {
                        it.copy(status = Status.FAILED, error = outcome.message)
                    }
                    DownloadProbe.note("failed", "id=$id reason=${outcome.message}")
                }
            }
        } catch (e: CancellationException) {
            DownloadProbe.note("cancel", "id=$id")
            coroutineContext.ensureActive()
            throw e
        } finally {
            val removedFromList =
                lock.withLock {
                    if (taskRunTokens[id] == runToken) {
                        lastProgress.remove(id)
                        lastDiskWrite.remove(id)
                    }
                    items.none { it.id == id }
                }
            if (removedFromList) {
                DownloadStorage.deleteTree(safeDownloadDir(id))
            }
        }
    }

    private suspend fun executeWithRetry(
        id: String,
        req: Request,
        state: TaskState,
        isHls: Boolean,
        runToken: Long,
    ): DownloadOutcome {
        var attempt = 0
        while (attempt <= MAX_RETRY) {
            coroutineContext.ensureActive()
            if (!isRunActive(id, runToken)) throw CancellationException("stale run")
            val result =
                if (isHls) {
                    downloadHls(id, req, state, runToken)
                } else {
                    downloadFile(id, req, state, runToken)
                }
            when (result) {
                is DownloadOutcome.Success -> {
                    return result
                }

                is DownloadOutcome.Failure -> {
                    return result
                }

                is DownloadOutcome.Retryable -> {
                    attempt++
                    if (attempt > MAX_RETRY) return result
                    DownloadProbe.note(
                        "retry_wait",
                        "id=$id status=${result.status} reason=${result.message} attempt=$attempt",
                    )
                    val delayMs =
                        when (attempt) {
                            1 -> 1000L
                            2 -> 2000L
                            else -> 4000L
                        }
                    val jitter = (delayMs * 0.2).toLong()
                    val wait = delayMs + Random.nextLong(-jitter, jitter + 1)
                    update(id, runToken, status = null, sync = true) {
                        it.copy(retryAttempt = attempt, error = "重试中 $attempt/$MAX_RETRY")
                    }
                    onRetryDelay?.invoke(wait)
                    delay(wait)
                }
            }
        }
        return DownloadOutcome.Failure("下载失败，请稍后重试")
    }

    private suspend fun refreshUrl(
        id: String,
        req: Request,
        state: TaskState,
        reason: String,
    ): Boolean {
        if (state.refreshUsed) return false
        state.refreshUsed = true
        val resolver = lock.withLock { urlResolver }
        val target =
            resolver?.invoke(
                req.source,
                req.vodId,
                req.episodeIndex,
                state.rawEpisodeUrl.ifEmpty { req.rawEpisodeUrl },
            ) ?: run {
                DownloadProbe.note("url-refresh", "id=$id reason=$reason result=missing")
                return false
            }
        if (target.url.isEmpty()) return false
        state.resolvedUrl = target.url
        if (target.headers.isNotEmpty()) state.headers = target.headers
        state.urlRefreshed = true
        val dir = safeDownloadDir(id)
        val resume = DownloadResumeStore.readResume(dir)
        if (resume != null) {
            DownloadResumeStore.writeResume(
                dir,
                resume.copy(
                    resolvedUrl = target.url,
                    headers = target.headers.ifEmpty { resume.headers },
                ),
            )
        }
        DownloadProbe.note("url-refresh", "id=$id reason=$reason result=ok")
        return true
    }

    private suspend fun downloadFile(
        id: String,
        req: Request,
        state: TaskState,
        runToken: Long,
    ): DownloadOutcome {
        val ext = extensionOf(state.resolvedUrl, "mp4")
        val dir = safeDownloadDir(id)
        val finalRel = "$dir/video.$ext"
        val partRel = "$dir/video.$ext.part"
        try {
            var partSize = DownloadStorage.sizeOf(partRel).takeIf { it > 0 } ?: 0L
            if (partSize > 0 && looksLikeHtmlPage(DownloadStorage.readHead(partRel, 256) ?: ByteArray(0))) {
                DownloadStorage.delete(partRel)
                partSize = 0L
            }
            var resumeMeta = DownloadResumeStore.readResume(dir)
            if (partSize > 0 && resumeMeta == null) {
                DownloadStorage.delete(partRel)
                partSize = 0L
            }
            val headers = LinkedHashMap(state.headers)
            headers["Accept-Encoding"] = "identity"
            var rangeStart = 0L
            var requestUrl = state.resolvedUrl
            var attemptRefresh = false
            if (partSize > 0 && resumeMeta != null) {
                requestUrl = resumeMeta.resolvedUrl.ifEmpty { state.resolvedUrl }
                state.resolvedUrl = requestUrl
                state.headers = resumeMeta.headers
                headers["Range"] = "bytes=$partSize-"
                val validator = resumeMeta.etag.ifEmpty { resumeMeta.lastModified }
                if (validator.isNotEmpty()) headers["If-Range"] = validator
                rangeStart = partSize
                state.expectedTotal = resumeMeta.expectedTotalBytes
                state.etag = resumeMeta.etag
                state.lastModified = resumeMeta.lastModified
            }
            val captured =
                object {
                    var status = 0
                    var headers = emptyMap<String, String>()
                    var written = 0L
                    var headChecked = partSize > 0
                    var aborted = false
                    var html = false
                    var alreadyComplete = false
                    var rangeReset = false
                }
            val outcome =
                withPermit {
                    HttpClient.sendStreamingWithHeaders(
                        requestUrl,
                        headers,
                        connectMs = 12000,
                        readMs = 120000,
                        onResponse = { code, responseHeaders ->
                            if (!isRunActive(id, runToken)) {
                                captured.aborted = true
                                return@sendStreamingWithHeaders StreamDisposition.ABORT
                            }
                            captured.status = code
                            captured.headers = responseHeaders
                            when (code) {
                                in 200..299 -> {
                                    val total = contentLengthOf(responseHeaders)
                                    if (code == 206) {
                                        val parsed = parseContentRange(responseHeaders["content-range"].orEmpty())
                                        if (parsed == null || parsed.first != rangeStart ||
                                            (state.expectedTotal > 0 && parsed.second != state.expectedTotal)
                                        ) {
                                            captured.aborted = true
                                            DownloadStorage.delete(partRel)
                                            captured.written = 0L
                                            StreamDisposition.ABORT
                                        } else {
                                            captured.written = rangeStart
                                            state.expectedTotal = parsed.second
                                            responseHeaders["etag"]?.takeIf { it.isNotEmpty() }?.let { state.etag = it }
                                            responseHeaders["last-modified"]?.takeIf { it.isNotEmpty() }?.let { state.lastModified = it }
                                            DownloadResumeStore.writeResume(
                                                dir,
                                                DownloadResumeMeta(
                                                    resolvedUrl = requestUrl,
                                                    headers = state.headers,
                                                    etag = state.etag,
                                                    lastModified = state.lastModified,
                                                    expectedTotalBytes = state.expectedTotal,
                                                ),
                                            )
                                            StreamDisposition.PROCEED
                                        }
                                    } else {
                                        DownloadStorage.delete(partRel)
                                        captured.written = 0L
                                        state.expectedTotal = total
                                        state.etag = responseHeaders["etag"].orEmpty()
                                        state.lastModified = responseHeaders["last-modified"].orEmpty()
                                        DownloadResumeStore.writeResume(
                                            dir,
                                            DownloadResumeMeta(
                                                resolvedUrl = requestUrl,
                                                headers = state.headers,
                                                etag = state.etag,
                                                lastModified = state.lastModified,
                                                expectedTotalBytes = state.expectedTotal,
                                            ),
                                        )
                                        StreamDisposition.PROCEED
                                    }
                                }

                                412, 416 -> {
                                    if (rangeStart > 0 && state.expectedTotal > 0 && rangeStart == state.expectedTotal) {
                                        captured.written = rangeStart
                                        captured.alreadyComplete = true
                                        StreamDisposition.ABORT
                                    } else {
                                        DownloadStorage.delete(partRel)
                                        captured.written = 0L
                                        captured.rangeReset = true
                                        StreamDisposition.ABORT
                                    }
                                }

                                401, 403, 410 -> {
                                    attemptRefresh = true
                                    StreamDisposition.ABORT
                                }

                                else -> {
                                    StreamDisposition.ABORT
                                }
                            }
                        },
                    ) { chunk ->
                        if (!isRunActive(id, runToken)) throw CancellationException("removed")
                        if (captured.status !in 200..299 || captured.aborted) return@sendStreamingWithHeaders
                        if (chunk.isEmpty()) return@sendStreamingWithHeaders
                        if (!captured.headChecked) {
                            captured.headChecked = true
                            if (looksLikeHtmlPage(chunk.copyOf(minOf(1024, chunk.size)))) {
                                captured.html = true
                                throw StreamAbortException("html")
                            }
                        }
                        if (!DownloadStorage.appendBytes(partRel, chunk)) error("写入下载文件失败")
                        captured.written += chunk.size
                        reportProgress(id, captured.written, state.expectedTotal)
                    }
                }
            coroutineContext.ensureActive()
            if (attemptRefresh) {
                if (refreshUrl(id, req, state, "http")) {
                    return DownloadOutcome.Retryable(0, "下载地址已更新，正在重新下载")
                }
                return DownloadOutcome.Failure("下载地址已失效，请换源重试")
            }
            val finalStatus = if (outcome.status in 200..299) captured.status else outcome.status
            if (finalStatus in 401..403 || finalStatus == 410 || captured.status in 401..403 || captured.status == 410) {
                val errCode = if (captured.status in 401..403 || captured.status == 410) captured.status else finalStatus
                if (refreshUrl(id, req, state, "http")) {
                    return DownloadOutcome.Retryable(errCode, "下载地址已更新，正在重新下载")
                }
                return DownloadOutcome.Failure("下载地址已失效，请换源重试")
            }
            if (captured.rangeReset) {
                return DownloadOutcome.Retryable(captured.status, "断点已失效，正在重新下载")
            }
            if (captured.alreadyComplete) {
                val actualDone = DownloadStorage.sizeOf(partRel)
                if (actualDone == state.expectedTotal) {
                    if (!isRunActive(id, runToken)) throw CancellationException("removed")
            if (!DownloadStorage.rename(partRel, finalRel)) error("写入下载文件失败")
                    DownloadProbe.note("file", "bytes=$actualDone status=${captured.status} ${outcome.elapsedMs}ms")
                    return DownloadOutcome.Success(finalRel, actualDone)
                }
                DownloadStorage.delete(partRel)
                return DownloadOutcome.Retryable(captured.status, "断点已失效，正在重新下载")
            }
            if (outcome.status !in 200..299) {
                return retryableStatus(outcome.status)
            }
            if (captured.status !in 200..299) {
                return retryableStatus(captured.status)
            }
            if (captured.html) {
                val tokenSource = lock.withLock {
                    com.dengying.player.core.CmsSources.byKey(req.source)?.let { capsOf(it).token }
                } == true
                if (tokenSource && refreshUrl(id, req, state, "html")) {
                    return DownloadOutcome.Retryable(0, "下载地址已更新，正在重新下载")
                }
                DownloadStorage.delete(partRel)
                return DownloadOutcome.Failure("下载到的是网页而不是视频，请换源重试")
            }
            val actual = DownloadStorage.sizeOf(partRel)
            if (captured.aborted || actual <= 0) {
                return DownloadOutcome.Failure("下载失败，请稍后重试")
            }
            if (state.expectedTotal > 0 && actual != state.expectedTotal) {
                if (actual > state.expectedTotal) DownloadStorage.delete(partRel)
                return DownloadOutcome.Retryable(0, "文件不完整，正在重试")
            }
            if (!isRunActive(id, runToken)) throw CancellationException("removed")
            if (!DownloadStorage.rename(partRel, finalRel)) error("写入下载文件失败")
            DownloadProbe.note(
                "file",
                "bytes=$actual status=${captured.status} ${outcome.elapsedMs}ms",
            )
            return DownloadOutcome.Success(finalRel, actual)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamAbortException) {
            val isTokenSource =
                lock.withLock {
                    com.dengying.player.core.CmsSources
                        .byKey(req.source)
                        ?.let { capsOf(it).token }
                } == true
            if (e.message == "html" && !isTokenSource) {
                DownloadStorage.delete(partRel)
                return DownloadOutcome.Failure("下载到的是网页而不是视频，请换源重试")
            }
            if (isTokenSource && refreshUrl(id, req, state, "html")) {
                return DownloadOutcome.Retryable(0, "下载地址已更新，正在重新下载")
            }
            DownloadStorage.delete(partRel)
            return DownloadOutcome.Failure("下载到的是网页而不是视频，请换源重试")
        } catch (e: Exception) {
            return DownloadOutcome.Retryable(0, friendlyError(e))
        }
    }

    private suspend fun downloadHls(
        id: String,
        req: Request,
        state: TaskState,
        runToken: Long,
    ): DownloadOutcome {
        val dir = safeDownloadDir(id)
        try {
            var plan = DownloadResumeStore.readHlsPlan(dir)
            var variantUrl = state.resolvedUrl
            if (plan == null) {
                val outcome = fetchVariantPlaylist(variantUrl, state.headers)
                val playlist =
                    when (outcome) {
                        is FetchVariantResult.Error -> {
                            return DownloadOutcome.Failure(outcome.message)
                        }

                        is FetchVariantResult.Ok -> {
                            outcome.playlist
                        }
                    }
                variantUrl = playlist.url
                val built = HlsOffline.plan(playlist.text, variantUrl)
                if (built.resources.isEmpty()) return DownloadOutcome.Failure("播放列表里没有可下载的分片")
                plan =
                    DownloadHlsPlanData(
                        variantUrl = variantUrl,
                        localPlaylist = built.localPlaylist,
                        resources =
                            built.resources.map {
                                DownloadHlsResource(it.localName, it.url, durationOf(it.localName, built.localPlaylist))
                            },
                    )
                if (!isRunActive(id, runToken)) throw CancellationException("removed")
                DownloadResumeStore.writeHlsPlan(dir, plan)
            }
            var activePlan = plan
            val results =
                withContext(NetPriority.Background) {
                    val counter = PlatformLock()
                    val currentPlan = activePlan
                    var firstError: DownloadOutcome? = null
                    var fuseTripped = false
                    var doneBytes = 0L
                    var doneUnits = 0
                    val hlsScopeJob = SupervisorJob(coroutineContext[Job])
                    val segScope = CoroutineScope(coroutineContext + hlsScopeJob)
                    val tasks =
                        activePlan.resources.mapIndexed { index, resource ->
                            segScope.async {
                                if (counter.withLock { fuseTripped }) {
                                    return@async null
                                }
                                val size = DownloadStorage.sizeOf("$dir/${resource.localName}")
                                if (size > 0) {
                                    val pair =
                                        counter.withLock {
                                            doneBytes += size
                                            doneUnits++
                                            doneBytes to doneUnits
                                        }
                                    reportProgress(id, pair.first, null, pair.second, currentPlan.resources.size)
                                    return@async DownloadOutcome.Success("", size)
                                }
                                val segment =
                                    withPermit {
                                        if (!isRunActive(id, runToken) || counter.withLock { fuseTripped }) {
                                            return@withPermit null
                                        }
                                        DownloadStorage.delete("$dir/${resource.localName}.part")
                                        onSegmentAttempt?.invoke(index + 1)
                                        if (failSegmentsFrom > 0 && index + 1 >= failSegmentsFrom) {
                                            DownloadOutcome.Retryable(0, "分片下载注入失败")
                                        } else {
                                            downloadSegment(id, req, state, resource, index, dir, counter, runToken)
                                        }
                                    } ?: return@async null
                                if (segment is DownloadOutcome.Success) {
                                    val pair =
                                        counter.withLock {
                                            doneBytes += segment.bytes
                                            doneUnits++
                                            state.consecutiveFailures = 0
                                            doneBytes to doneUnits
                                        }
                                    reportProgress(
                                        id,
                                        pair.first,
                                        null,
                                        pair.second,
                                        currentPlan.resources.size,
                                    )
                                } else {
                                    val shouldCancelSiblings =
                                        counter.withLock {
                                            if (fuseTripped) return@withLock false
                                            val failures = ++state.consecutiveFailures
                                            if (failures >= HLS_FAILURE_FUSE) {
                                                fuseTripped = true
                                                firstError = DownloadOutcome.Failure("连续分片失败，已停止下载")
                                                true
                                            } else {
                                                if (firstError == null) firstError = segment
                                                false
                                            }
                                        }
                                    if (shouldCancelSiblings) {
                                        hlsScopeJob.cancel()
                                    }
                                }
                                segment
                            }
                        }
                    try {
                        tasks.awaitAll()
                    } catch (e: CancellationException) {
                        coroutineContext.ensureActive()
                    } finally {
                        withContext(NonCancellable) {
                            hlsScopeJob.cancelAndJoin()
                        }
                    }
                    counter.withLock { firstError } ?: DownloadOutcome.Success("", doneBytes)
                }
            when (results) {
                is DownloadOutcome.Success -> {
                    if (!isRunActive(id, runToken)) throw CancellationException("removed")
                    if (!DownloadStorage.writeText("$dir/index.m3u8", activePlan.localPlaylist)) {
                        return DownloadOutcome.Failure("写入本地播放列表失败")
                    }
                    return DownloadOutcome.Success("$dir/index.m3u8", results.bytes)
                }

                is DownloadOutcome.Retryable -> {
                    return results
                }

                is DownloadOutcome.Failure -> {
                    if (results.message.contains("地址") && refreshUrl(id, req, state, "hls")) {
                        val refreshed = fetchVariantPlaylist(state.resolvedUrl, state.headers)
                        val refreshedPlaylist =
                            when (refreshed) {
                                is FetchVariantResult.Error -> null
                                is FetchVariantResult.Ok -> refreshed.playlist
                            }
                        if (refreshedPlaylist != null) {
                            val built = HlsOffline.plan(refreshedPlaylist.text, refreshedPlaylist.url)
                            val next =
                                DownloadHlsPlanData(
                                    variantUrl = refreshedPlaylist.url,
                                    localPlaylist = built.localPlaylist,
                                    resources =
                                        built.resources.map {
                                            DownloadHlsResource(it.localName, it.url, durationOf(it.localName, built.localPlaylist))
                                        },
                                )
                            if (next.structureKey() == activePlan.structureKey()) {
                                activePlan =
                                    activePlan.copy(
                                        variantUrl = next.variantUrl,
                                        resources =
                                            next.resources.mapIndexed { index, resource ->
                                                resource.copy(
                                                    localName = activePlan.resources[index].localName,
                                                    durationSec = activePlan.resources[index].durationSec,
                                                )
                                            },
                                    )
                                if (!isRunActive(id, runToken)) throw CancellationException("removed")
                                DownloadResumeStore.writeHlsPlan(dir, activePlan)
                                return DownloadOutcome.Retryable(0, "地址已更新，正在重新下载")
                            }
                            DownloadStorage.deleteTree(dir)
                            return DownloadOutcome.Retryable(0, "播放列表变化，正在重新下载")
                        }
                    }
                    return results
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DownloadOutcome.Retryable(0, friendlyError(e))
        }
    }

    private sealed class FetchVariantResult {
        data class Ok(
            val playlist: VariantPlaylist,
        ) : FetchVariantResult()

        data class Error(
            val message: String,
        ) : FetchVariantResult()
    }

    private suspend fun fetchVariantPlaylist(
        url: String,
        headers: Map<String, String>,
    ): FetchVariantResult {
        var text = fetchText(url, headers)
        var variantUrl = url
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variants = HlsVariants.parseVariants(text, variantUrl)
            val best = HlsVariants.pickDefault(variants)
            if (best != null) {
                variantUrl = best.url
                text = fetchText(variantUrl, headers)
            }
        }
        if (!text.contains("#EXTM3U")) return FetchVariantResult.Error("播放列表为空或格式不支持")
        return FetchVariantResult.Ok(VariantPlaylist(text, variantUrl))
    }

    private suspend fun downloadSegment(
        id: String,
        req: Request,
        state: TaskState,
        resource: DownloadHlsResource,
        segmentIndex: Int,
        dir: String,
        counter: PlatformLock,
        runToken: Long,
    ): DownloadOutcome {
        val partRel = "$dir/${resource.localName}.part"
        if (failSegmentAt == segmentIndex + 1) return DownloadOutcome.Retryable(0, "分片下载注入失败")
        if (segmentDelayMs > 0) delay(segmentDelayMs)
        val captured =
            object {
                var status = 0
                var contentLength = -1L
                var headChecked = false
                var html = false
            }
        val result =
            HttpClient.sendStreamingWithHeaders(
                resource.url,
                state.headers,
                connectMs = 12000,
                readMs = 60000,
                onResponse = { code, responseHeaders ->
                    if (!isRunActive(id, runToken)) {
                        return@sendStreamingWithHeaders StreamDisposition.ABORT
                    }
                    captured.status = code
                    captured.contentLength = contentLengthOf(responseHeaders)
                    if (code in 200..299) StreamDisposition.PROCEED else StreamDisposition.ABORT
                },
            ) { chunk ->
                if (!isRunActive(id, runToken)) throw CancellationException("removed")
                if (!captured.headChecked) {
                    captured.headChecked = true
                    if (looksLikeHtmlPage(chunk.copyOf(minOf(1024, chunk.size)))) captured.html = true
                }
                if (!DownloadStorage.appendBytes(partRel, chunk)) error("写入分片失败")
            }
        val actual = DownloadStorage.sizeOf(partRel)
        if (captured.html) {
            DownloadStorage.delete(partRel)
            val tokenSource =
                com.dengying.player.core.CmsSources
                    .byKey(req.source)
                    ?.let { capsOf(it).token } == true
            if (tokenSource && refreshUrl(id, req, state, "html")) {
                return DownloadOutcome.Retryable(result.status, "下载地址已更新，正在重新下载")
            }
            return DownloadOutcome.Failure("下载到的是网页而不是视频，请换源重试")
        }
        if (result.status !in 200..299) {
            DownloadStorage.delete(partRel)
            return retryableStatus(result.status)
        }
        if (actual <= 0 || (captured.contentLength > 0 && actual != captured.contentLength)) {
            DownloadStorage.delete(partRel)
            return DownloadOutcome.Retryable(result.status, "分片不完整，正在重试")
        }
        if (!isRunActive(id, runToken)) throw CancellationException("removed")
        if (!DownloadStorage.rename(partRel, "$dir/${resource.localName}")) {
            DownloadStorage.delete(partRel)
            return DownloadOutcome.Failure("写入分片失败")
        }
        return DownloadOutcome.Success("", actual)
    }

    private suspend fun fetchText(
        url: String,
        headers: Map<String, String>,
    ): String {
        val r = HttpClient.get(url, headers, connectMs = 12000, readMs = 20000)
        if (r.status !in 200..299 || r.body.isEmpty()) error("播放列表请求失败（${r.status}）")
        return r.body
    }

    private suspend inline fun <T> withPermit(crossinline block: suspend () -> T): T = connectionBudget.withPermit { block() }

    private fun retryableStatus(status: Int): DownloadOutcome =
        when {
            status == 0 || status == 408 || status == 429 || status in 500..599 -> {
                DownloadOutcome.Retryable(status, "网络繁忙，正在重试")
            }

            status in 401..403 || status == 410 -> {
                DownloadOutcome.Failure("下载地址已失效，请换源重试")
            }

            else -> {
                DownloadOutcome.Failure("文件请求失败（$status）")
            }
        }

    private fun contentLengthOf(headers: Map<String, String>): Long = headers["content-length"]?.toLongOrNull()?.takeIf { it > 0 } ?: -1L

    private fun parseContentRange(raw: String): Pair<Long, Long>? {
        val body = raw.substringAfter("bytes ", "").trim()
        if (body.isEmpty() || body == "*") return null
        val range = body.substringBefore('/')
        val start = range.substringBefore('-').toLongOrNull() ?: return null
        val total = body.substringAfter('/').toLongOrNull() ?: return null
        return start to total
    }

    private fun durationOf(
        localName: String,
        playlist: String,
    ): Double {
        val prefix = "#EXTINF:"
        var pending = 0.0
        for (line in playlist.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith(prefix)) {
                pending = trimmed.substringAfter(prefix).substringBefore(',').toDoubleOrNull() ?: 0.0
            } else if (trimmed == localName) {
                return pending
            }
        }
        return 0.0
    }

    private fun savedBytes(dir: String): Long {
        val playlist = "$dir/index.m3u8"
        if (DownloadStorage.exists(playlist)) return DownloadStorage.sizeOf(playlist).coerceAtLeast(0L)
        val resume = DownloadResumeStore.readResume(dir)
        val path =
            resume?.let {
                val ext = extensionOf(it.resolvedUrl, "mp4")
                "$dir/video.$ext.part"
            } ?: return 0L
        return DownloadStorage.sizeOf(path).takeIf { it > 0 } ?: 0L
    }

    /** 统一进度节流：UI 100ms/0.5%，磁盘 2000ms/2MiB。 */
    private fun reportProgress(
        id: String,
        bytes: Long,
        total: Long? = null,
        units: Int = 0,
        totalUnits: Int = 0,
    ) {
        val now = Clock.elapsedMs()
        val progress =
            if (total != null && total > 0) {
                (bytes.toFloat() / total.toFloat()).coerceIn(0f, 0.99f)
            } else if (totalUnits > 0) {
                (units.toFloat() / totalUnits.toFloat()).coerceIn(0f, 0.99f)
            } else {
                0f
            }
        var notifyProgress: Float? = null
        lock.withLock {
            val (lastAt, lastP) = lastProgress[id] ?: (0L to -1f)
            if (progress >= lastP &&
                (progress - lastP >= PROGRESS_MIN_DELTA || now - lastAt >= PROGRESS_INTERVAL_MS)
            ) {
                lastProgress[id] = now to progress
                notifyProgress = progress
                val idx = items.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    items[idx] = items[idx].copy(progress = progress, bytes = bytes)
                    publishLocked()
                }
            }
            val (diskAt, diskBytes) = lastDiskWrite[id] ?: (0L to 0L)
            if (bytes - diskBytes >= DISK_MIN_DELTA_BYTES || now - diskAt >= DISK_INTERVAL_MS) {
                lastDiskWrite[id] = now to bytes
                persistLocked(sync = false)
            }
        }
        notifyProgress?.let { onProgress?.invoke(id, it) }
    }

    private fun update(
        id: String,
        runToken: Long? = null,
        status: Status?,
        sync: Boolean,
        block: (Item) -> Item,
    ): Boolean =
        lock.withLock {
            if (runToken != null && taskRunTokens[id] != runToken) return@withLock false
            val idx = items.indexOfFirst { it.id == id }
            if (idx < 0) return@withLock false
            items[idx] = block(items[idx])
            val ok = if (status != null) persistLocked(sync = sync) else true
            publishLocked()
            ok
        }

    private fun friendlyError(e: Exception): String {
        val raw = e.message ?: ""
        return when {
            raw.contains("播放列表") -> raw
            raw.contains("分片") -> raw
            raw.contains("文件请求") -> raw
            raw.contains("写入") -> raw
            raw.contains("网页") -> raw
            else -> "下载失败，请稍后重试"
        }
    }

    private fun idOf(req: Request): String = "v${req.vodId}_${safeDownloadDir(req.source)}_${req.episodeIndex}"

    private fun persistLocked(sync: Boolean): Boolean {
        val kv = store ?: return true
        val arr = JsonX.buildArray(items.map { it.toJson() })
        val ok = runCatching { kv.putString(KEY_ITEMS, arr.toString(), sync = sync) }.getOrDefault(false)
        if (!ok) {
            Log.w("DY/Download", "persist downloads failed: putString returned false")
        }
        return ok
    }

    private fun publishLocked() {
        val next = items.toList()
        _itemsFlow.value = next
        observers.toList().forEach { runCatching { it(next) } }
    }

    private fun loadLocked(kv: KeyValueStore): List<Item> {
        val raw = kv.getString(KEY_ITEMS, "")
        val arr = JsonX.parseArray(raw) ?: return emptyList()
        val out = ArrayList<Item>(arr.size)
        for (i in 0 until arr.size) {
            val o = JsonX.optObjectAt(arr, i) ?: continue
            val id = JsonX.str(o, "id", "")
            if (id.isEmpty()) continue
            out.add(
                Item(
                    id = id,
                    vodId = JsonX.long(o, "vodId", 0L),
                    source = JsonX.str(o, "source", ""),
                    vodName = JsonX.str(o, "vodName", ""),
                    vodPic = JsonX.str(o, "vodPic", ""),
                    episodeIndex = JsonX.int(o, "episodeIndex", 0),
                    episodeName = JsonX.str(o, "episodeName", ""),
                    status = parseStatus(JsonX.str(o, "status", "")),
                    progress = JsonX.double(o, "progress", 0.0).toFloat(),
                    bytes = JsonX.long(o, "bytes", 0L),
                    localPath = JsonX.str(o, "localPath", ""),
                    error = JsonX.str(o, "error", ""),
                    createdAt = JsonX.long(o, "createdAt", 0L),
                    retryAttempt = JsonX.int(o, "retryAttempt", 0),
                    rawEpisodeUrl = JsonX.str(o, "rawEpisodeUrl", ""),
                ),
            )
        }
        return out
    }

    private fun Item.toJson(): JsonObject =
        JsonX.buildObject(
            "id" to id,
            "vodId" to vodId,
            "source" to source,
            "vodName" to vodName,
            "vodPic" to vodPic,
            "episodeIndex" to episodeIndex,
            "episodeName" to episodeName,
            "status" to status.name,
            "progress" to progress.toDouble(),
            "bytes" to bytes,
            "localPath" to localPath,
            "error" to error,
            "createdAt" to createdAt,
            "retryAttempt" to retryAttempt,
            "rawEpisodeUrl" to rawEpisodeUrl,
        )

    private fun parseStatus(raw: String): Status = Status.values().firstOrNull { it.name == raw } ?: Status.FAILED

    private fun extensionOf(
        url: String,
        fallback: String,
    ): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val last = clean.substringAfterLast('/', "")
        val ext = last.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("mp4", "m4v", "webm", "mkv", "flv", "ts", "m4s", "aac")) {
            ext
        } else {
            fallback
        }
    }
}

/** 下载链路探针：只写状态/字节/耗时，不写 URL（SEC-004） */
private object DownloadProbe {
    fun note(
        tag: String,
        detail: String,
    ) = PlaybackProbe.note("dload-$tag", detail)
}

/** HLS 本地化：把媒体播放列表改写成同目录下的本地文件名，并给出需要下载的资源。 */
internal object HlsOffline {
    data class Resource(
        val url: String,
        val localName: String,
    )

    data class Plan(
        val localPlaylist: String,
        val resources: List<Resource>,
    )

    fun plan(
        text: String,
        baseUrl: String,
    ): Plan {
        val resources = ArrayList<Resource>()
        val seen = LinkedHashMap<String, String>()
        val out = StringBuilder(text.length)
        var seq = 0
        var keySeq = 0
        var mapSeq = 0

        fun localFor(
            url: String,
            fallbackExt: String,
            key: String = "",
        ): String {
            seen[url]?.let { return it }
            val prefix =
                when (key) {
                    "key" -> "key${keySeq++}"
                    "map" -> "map${mapSeq++}"
                    else -> "seg${seq++}"
                }
            val ext = extensionOf(url, fallbackExt)
            val name = "$prefix.$ext"
            seen[url] = name
            resources.add(Resource(url, name))
            return name
        }

        for (raw in text.split('\n')) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-KEY:") -> {
                    out.append(rewriteUriAttribute(line, baseUrl) { url -> localFor(url, "key", "key") })
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    out.append(rewriteUriAttribute(line, baseUrl) { url -> localFor(url, "mp4", "map") })
                }

                line.isEmpty() || line.startsWith("#") -> {
                    out.append(line)
                }

                else -> {
                    val full = HlsVariants.resolveVariantUrl(baseUrl, line)
                    out.append(localFor(full, "ts"))
                }
            }
            out.append('\n')
        }
        return Plan(out.toString(), resources)
    }

    private fun rewriteUriAttribute(
        line: String,
        baseUrl: String,
        localFor: (String) -> String,
    ): String {
        val marker = "URI=\""
        val start = line.indexOf(marker)
        if (start < 0) return line
        val valueStart = start + marker.length
        val end = line.indexOf('"', valueStart)
        if (end < 0) return line
        val rawUrl = line.substring(valueStart, end)
        val full = HlsVariants.resolveVariantUrl(baseUrl, rawUrl)
        if (full.isEmpty()) return line
        return line.substring(0, valueStart) + localFor(full) + line.substring(end)
    }

    private fun extensionOf(
        url: String,
        fallback: String,
    ): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val last = clean.substringAfterLast('/', "")
        val ext = last.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("ts", "m4s", "mp4", "m4v", "aac", "key", "webm")) ext else fallback
    }
}

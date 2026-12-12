package com.dengying.player.data.download

import com.dengying.player.core.capsOf
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.net.HttpClient
import com.dengying.player.data.net.HttpTransport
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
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

    /** 直链与 HLS 分片共用的最大公平连接预算上限（桌面/Android 默认 48 路：3 任务 × 16 路或单任务突发 24 路）。 */
    const val DOWNLOAD_CONNECTION_BUDGET = 48

    /** 单个 HLS 任务首片试探窗口大小；首片成功后经 AIMD 快速拉满至 [MAX_WORKERS_PER_TASK]。 */
    const val INITIAL_HLS_WORKERS = 3

    /** 单个 HLS 任务最大并发分片工作协程数。 */
    const val MAX_WORKERS_PER_TASK = 24

    /** 单个直链大文件多 Range 最大并发分块数。 */
    const val DIRECT_MAX_WORKERS_PER_TASK = 16

    /** 单个分片/分块瞬断时就地重试次数，避免重启整条播放列表。 */
    private const val INLINE_SEGMENT_MAX_RETRY = 2

    /** 滑动测速窗口（1.5 秒）与最小有效跨度（300ms）。 */
    private const val SPEED_WINDOW_MS = 1500L
    private const val SPEED_MIN_SPAN_MS = 300L

    /** 热路径分块进度本地聚合门槛，降低高并发锁竞争。 */
    private const val DELTA_BATCH_BYTES = 64 * 1024
    private const val DELTA_BATCH_MS = 120L

    /** 单次任务最多自动重试 3 次（共 4 次尝试）。 */
    private const val MAX_RETRY = 3

    /** HLS / 多分块同一任务连续失败达到此值立即熔断。 */
    private const val HLS_FAILURE_FUSE = 5

    /** UI 进度推送节流：100ms 或 0.5%。 */
    private const val PROGRESS_INTERVAL_MS = 100L
    private const val PROGRESS_MIN_DELTA = 0.005f

    /** KV 进度落盘节流：2000ms 或累计新增 2MiB。 */
    private const val DISK_INTERVAL_MS = 2000L
    private const val DISK_MIN_DELTA_BYTES = 2L * 1024L * 1024L

    /** 多 Range 直链分块启用门槛（默认 4 MiB；仅测试可调小验证并发路径）。 */
    internal var multiRangeMinBytes: Long = 4L * 1024L * 1024L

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
        /** 瞬时下载速度（字节/秒），仅内存实时展示，不持久化。 */
        val bytesPerSec: Long = 0L,
    ) {
        val canPlay: Boolean get() = status == Status.DONE && localPath.isNotEmpty()
    }

    private class SpeedTracker(initialAtMs: Long, initialBytes: Long) {
        private val samples = ArrayDeque<Pair<Long, Long>>().apply {
            addLast(initialAtMs to initialBytes)
        }
        private var maxBytes: Long = initialBytes
        var lastBps: Long = 0L
            private set

        fun record(now: Long, bytes: Long): Long {
            val monotonic = maxOf(maxBytes, bytes)
            maxBytes = monotonic
            val tail = samples.lastOrNull()
            if (tail == null || now - tail.first >= 80L) {
                samples.addLast(now to monotonic)
            } else {
                samples[samples.lastIndex] = now to monotonic
            }
            while (samples.size > 2 && now - samples[1].first >= SPEED_WINDOW_MS) {
                samples.removeFirst()
            }
            val oldest = samples.first()
            val span = now - oldest.first
            if (span >= SPEED_MIN_SPAN_MS) {
                lastBps = ((monotonic - oldest.second).coerceAtLeast(0L) * 1000L) / span
            }
            return lastBps
        }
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
    private val connectionBudget = FairDownloadBudget(
        HttpTransport.recommendedDownloadConnections.coerceIn(6, DOWNLOAD_CONNECTION_BUDGET),
    )
    private var urlResolver: PlayUrlResolver? = null
    private val taskStates = HashMap<String, TaskState>()
    private val lastProgress = HashMap<String, Pair<Long, Float>>()
    private val lastDiskWrite = HashMap<String, Pair<Long, Long>>()
    private val speedTrackers = HashMap<String, SpeedTracker>()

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
        val publish = lock.withLock {
            store = kv
            if (loaded) return@withLock null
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
                                bytesPerSec = 0L,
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
                                bytesPerSec = 0L,
                            )
                        val resume = DownloadResumeStore.readResume(dir)
                        val hlsPlan = DownloadResumeStore.readHlsPlan(dir)
                        val multiPlan = DownloadResumeStore.readMultiRange(dir)
                        val resolvedUrl =
                            multiPlan?.resolvedUrl?.ifEmpty { null }
                                ?: resume?.resolvedUrl?.ifEmpty { null }
                                ?: hlsPlan?.variantUrl?.ifEmpty { null }
                                ?: ""
                        val rawUrl = item.rawEpisodeUrl.ifEmpty { resolvedUrl }
                        val headers = multiPlan?.headers?.ifEmpty { resume?.headers } ?: resume?.headers.orEmpty()
                        val token = ++nextRunToken
                        taskRunTokens[item.id] = token
                        taskStates[item.id] =
                            TaskState(
                                resolvedUrl = resolvedUrl,
                                headers = headers,
                                rawEpisodeUrl = rawUrl,
                                expectedTotal = multiPlan?.totalBytes ?: resume?.expectedTotalBytes ?: -1L,
                                etag = multiPlan?.etag?.ifEmpty { resume?.etag } ?: resume?.etag.orEmpty(),
                                lastModified = multiPlan?.lastModified?.ifEmpty { resume?.lastModified } ?: resume?.lastModified.orEmpty(),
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
                                    headers = headers,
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
            snapshotPublishLocked()
        } ?: return
        dispatchObservers(publish)
        if (shouldDrain) {
            scope.launch {
                yield()
                drain()
            }
        }
    }

    internal fun resetForTest() {
        val publish = lock.withLock {
            for (running in jobs.values) running.job.cancel()
            jobs.clear()
            pending.clear()
            taskRunTokens.clear()
            activeTokens.clear()
            items.clear()
            taskStates.clear()
            lastProgress.clear()
            lastDiskWrite.clear()
            speedTrackers.clear()
            loaded = false
            store = null
            snapshotPublishLocked()
        }
        connectionBudget.resetForTest()
        dispatchObservers(publish)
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
        val publish = lock.withLock {
            val oldIndex = items.indexOfFirst { it.id == id }
            val old = if (oldIndex >= 0) items[oldIndex] else null
            if (old != null) {
                if (old.status == Status.QUEUED || old.status == Status.RUNNING ||
                    old.status == Status.DONE
                ) {
                    return@withLock null
                }
                items.removeAt(oldIndex)
            }
            items.add(fresh)
            if (!persistLocked(sync = true)) {
                items.removeAt(items.lastIndex)
                if (old != null) items.add(oldIndex, old)
                return@withLock null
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
            snapshotPublishLocked()
        } ?: return false
        dispatchObservers(publish)
        drain()
        DownloadProbe.note("enqueue", "id=$id ep=${req.episodeIndex}")
        return true
    }

    /** 用户主动重试：状态改回 QUEUED，保留 .part 和清单，走续传路径。 */
    fun retry(id: String): Boolean {
        if (!isAvailable()) return false
        val publish = lock.withLock {
            val index = items.indexOfFirst { it.id == id }
            if (index < 0 || items[index].status != Status.FAILED) return@withLock null
            val item = items[index]
            val state = taskStates[id]
            val dir = safeDownloadDir(id)
            val resume = DownloadResumeStore.readResume(dir)
            val hlsPlan = DownloadResumeStore.readHlsPlan(dir)
            val multiPlan = DownloadResumeStore.readMultiRange(dir)
            val resolvedUrl =
                state?.resolvedUrl?.ifEmpty { null }
                    ?: multiPlan?.resolvedUrl?.ifEmpty { null }
                    ?: resume?.resolvedUrl?.ifEmpty { null }
                    ?: hlsPlan?.variantUrl?.ifEmpty { null }
                    ?: ""
            val rawUrl = item.rawEpisodeUrl.ifEmpty { state?.rawEpisodeUrl.orEmpty() }.ifEmpty { resolvedUrl }
            val canResolve = resolvedUrl.isNotEmpty() || rawUrl.contains("://") || urlResolver != null
            if (!canResolve) return@withLock null
            items[index] = item.copy(status = Status.QUEUED, error = "", progress = 0f, bytesPerSec = 0L)
            if (!persistLocked(sync = true)) {
                items[index] = item
                return@withLock null
            }
            jobs.remove(id)?.job?.cancel()
            pending.removeAll { it.id == id }
            val token = ++nextRunToken
            taskRunTokens[id] = token
            val nextHeaders = state?.headers?.ifEmpty { multiPlan?.headers ?: resume?.headers }
                ?: multiPlan?.headers ?: resume?.headers.orEmpty()
            taskStates[id] =
                TaskState(
                    resolvedUrl = resolvedUrl,
                    headers = nextHeaders,
                    rawEpisodeUrl = rawUrl,
                    expectedTotal = multiPlan?.totalBytes ?: resume?.expectedTotalBytes ?: state?.expectedTotal ?: -1L,
                    etag = multiPlan?.etag?.ifEmpty { resume?.etag } ?: resume?.etag ?: state?.etag.orEmpty(),
                    lastModified = multiPlan?.lastModified?.ifEmpty { resume?.lastModified } ?: resume?.lastModified ?: state?.lastModified.orEmpty(),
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
            snapshotPublishLocked()
        } ?: return false
        dispatchObservers(publish)
        drain()
        return true
    }

    fun remove(id: String): Boolean {
        val publish =
            lock.withLock {
                val idx = items.indexOfFirst { it.id == id }
                if (idx < 0) return@withLock null
                val removedItem = items.removeAt(idx)
                if (!persistLocked(sync = true)) {
                    items.add(idx, removedItem)
                    return@withLock null
                }
                taskRunTokens.remove(id)
                pending.removeAll { it.id == id }
                jobs.remove(id)?.job?.cancel()
                taskStates.remove(id)
                lastProgress.remove(id)
                lastDiskWrite.remove(id)
                speedTrackers.remove(id)
                snapshotPublishLocked()
            } ?: return false
        dispatchObservers(publish)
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
        val publish =
            lock.withLock {
                val backup = items.toList()
                items.clear()
                if (!persistLocked(sync = true)) {
                    items.addAll(backup)
                    return@withLock null
                }
                taskRunTokens.clear()
                pending.clear()
                for (running in jobs.values) running.job.cancel()
                jobs.clear()
                taskStates.clear()
                lastProgress.clear()
                lastDiskWrite.clear()
                speedTrackers.clear()
                snapshotPublishLocked()
            } ?: return false
        dispatchObservers(publish)
        val ok = DownloadStorage.deleteAll()
        PlaybackProbe.note("download-clear", "ok=$ok")
        return ok
    }

    /** 系统前台服务配额耗尽：取消在途任务，保留 .part，置为可续传的 FAILED。 */
    fun pauseOnSystemQuota(message: String) {
        val publish = lock.withLock {
            taskRunTokens.clear()
            pending.clear()
            for (running in jobs.values) running.job.cancel()
            jobs.clear()
            speedTrackers.clear()
            for (index in items.indices) {
                if (items[index].status == Status.RUNNING || items[index].status == Status.QUEUED) {
                    items[index] = items[index].copy(status = Status.FAILED, error = message, bytesPerSec = 0L)
                }
            }
            persistLocked(sync = true)
            snapshotPublishLocked()
        }
        dispatchObservers(publish)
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
                    withContext(NetPriority.Download) { runJob(next.id, next.req, next.runToken) }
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
                    withContext(NetPriority.Background) {
                        resolver.invoke(req.source, req.vodId, req.episodeIndex, raw)
                    }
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
            speedTrackers.remove(id)
        }
        if (!update(id, runToken, status = Status.RUNNING, sync = true) {
                it.copy(status = Status.RUNNING, progress = 0f, error = "", retryAttempt = 0, bytesPerSec = 0L)
            } && !isRunActive(id, runToken)
        ) {
            return
        }
        try {
            val state = lock.withLock { taskStates[id] ?: TaskState(req.url, req.headers, req.rawEpisodeUrl) }
            state.consecutiveFailures = 0
            val dir = safeDownloadDir(id)
            val hasHlsPlan = DownloadResumeStore.readHlsPlan(dir) != null
            val hasMultiPlan = DownloadResumeStore.readMultiRange(dir) != null
            if (state.resolvedUrl.isEmpty() && !hasHlsPlan && !hasMultiPlan) {
                val resolved = resolveInitialUrl(id, req, state)
                if (!isRunActive(id, runToken)) return
                if (!resolved) {
                    update(id, runToken, status = Status.FAILED, sync = true) {
                        it.copy(status = Status.FAILED, error = "下载地址已失效，请重新下载", bytesPerSec = 0L)
                    }
                    DownloadProbe.note("failed", "id=$id reason=unresolved")
                    return
                }
            }
            if (!isRunActive(id, runToken)) return
            val isHls =
                hasHlsPlan ||
                    (!hasMultiPlan && (HlsUtil.isM3u8(state.resolvedUrl) || state.resolvedUrl.contains(".m3u8", ignoreCase = true)))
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
                                bytesPerSec = 0L,
                            )
                        }
                    if (!persisted) {
                        update(id, runToken, status = null, sync = false) {
                            it.copy(status = Status.FAILED, error = "保存下载记录失败，请重试", bytesPerSec = 0L)
                        }
                        DownloadProbe.note("failed", "id=$id reason=persist-failed")
                    } else {
                        DownloadProbe.note("done", "id=$id bytes=${outcome.bytes} ${Clock.elapsedMs() - t0}ms")
                    }
                }

                is DownloadOutcome.Retryable -> {
                    update(id, runToken, status = Status.FAILED, sync = true) {
                        it.copy(status = Status.FAILED, error = outcome.message, bytesPerSec = 0L)
                    }
                    DownloadProbe.note("failed", "id=$id reason=${outcome.message}")
                }

                is DownloadOutcome.Failure -> {
                    update(id, runToken, status = Status.FAILED, sync = true) {
                        it.copy(status = Status.FAILED, error = outcome.message, bytesPerSec = 0L)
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
                        speedTrackers.remove(id)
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
            withContext(NetPriority.Background) {
                resolver?.invoke(
                    req.source,
                    req.vodId,
                    req.episodeIndex,
                    state.rawEpisodeUrl.ifEmpty { req.rawEpisodeUrl },
                )
            } ?: run {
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
        val multi = DownloadResumeStore.readMultiRange(dir)
        if (multi != null) {
            DownloadResumeStore.writeMultiRange(
                dir,
                multi.copy(
                    resolvedUrl = target.url,
                    headers = target.headers.ifEmpty { multi.headers },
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
        allowMultiRange: Boolean = true,
    ): DownloadOutcome {
        val ext = extensionOf(state.resolvedUrl, "mp4")
        val dir = safeDownloadDir(id)
        val finalRel = "$dir/video.$ext"
        val partRel = "$dir/video.$ext.part"
        try {
            val existingMulti = if (allowMultiRange) DownloadResumeStore.readMultiRange(dir) else null
            if (existingMulti != null) {
                if (DownloadStorage.exists(partRel)) {
                    state.resolvedUrl = existingMulti.resolvedUrl
                    if (existingMulti.headers.isNotEmpty()) state.headers = existingMulti.headers
                    state.expectedTotal = existingMulti.totalBytes
                    state.etag = existingMulti.etag
                    state.lastModified = existingMulti.lastModified
                    return runMultiRangePlan(id, req, state, runToken, dir, partRel, finalRel, existingMulti)
                }
                DownloadResumeStore.deleteMultiRange(dir)
            }

            var partSize = DownloadStorage.sizeOf(partRel).takeIf { it > 0 } ?: 0L
            if (partSize > 0 && looksLikeHtmlPage(DownloadStorage.readHead(partRel, 256) ?: ByteArray(0))) {
                DownloadStorage.delete(partRel)
                partSize = 0L
            }
            val resumeMeta = DownloadResumeStore.readResume(dir)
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
                    var upgradeToMultiRange = false
                    var upgradeTotal = -1L
                    var upgradeEtag = ""
                    var upgradeLastModified = ""
                }
            var appendSink: DownloadSink? = null
            var pendingReportBytes = 0
            var lastReportAt = Clock.elapsedMs()
            val outcome =
                try {
                    connectionBudget.withPermit(id) {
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
                                                val sink = DownloadStorage.openAppendSink(partRel, 256 * 1024)
                                                if (sink == null) {
                                                    captured.aborted = true
                                                    StreamDisposition.ABORT
                                                } else {
                                                    appendSink = sink
                                                    StreamDisposition.PROCEED
                                                }
                                            }
                                        } else {
                                            val acceptRanges = responseHeaders["accept-ranges"].orEmpty()
                                            val canUpgradeMulti = allowMultiRange &&
                                                partSize == 0L &&
                                                code == 200 &&
                                                total >= multiRangeMinBytes &&
                                                HttpTransport.supportsEarlyStreamAbort &&
                                                acceptRanges.contains("bytes", ignoreCase = true)
                                            if (canUpgradeMulti) {
                                                DownloadStorage.delete(partRel)
                                                captured.upgradeTotal = total
                                                captured.upgradeEtag = responseHeaders["etag"].orEmpty()
                                                captured.upgradeLastModified = responseHeaders["last-modified"].orEmpty()
                                                captured.upgradeToMultiRange = true
                                                state.expectedTotal = total
                                                state.etag = captured.upgradeEtag
                                                state.lastModified = captured.upgradeLastModified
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
                                                StreamDisposition.ABORT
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
                                                val sink = DownloadStorage.openAppendSink(partRel, 256 * 1024)
                                                if (sink == null) {
                                                    captured.aborted = true
                                                    StreamDisposition.ABORT
                                                } else {
                                                    appendSink = sink
                                                    StreamDisposition.PROCEED
                                                }
                                            }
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
                            val writtenOk = appendSink?.write(chunk) ?: DownloadStorage.appendBytes(partRel, chunk)
                            if (!writtenOk) error("写入下载文件失败")
                            val firstChunk = captured.written == rangeStart
                            captured.written += chunk.size
                            pendingReportBytes += chunk.size
                            val now = Clock.elapsedMs()
                            if (firstChunk || pendingReportBytes >= DELTA_BATCH_BYTES || now - lastReportAt >= DELTA_BATCH_MS) {
                                pendingReportBytes = 0
                                lastReportAt = now
                                reportProgress(id, captured.written, state.expectedTotal)
                            }
                        }
                    }
                } finally {
                    if (pendingReportBytes > 0 && captured.written > 0) {
                        reportProgress(id, captured.written, state.expectedTotal)
                    }
                    appendSink?.close()
                }
            coroutineContext.ensureActive()
            if (captured.upgradeToMultiRange) {
                val multiPlan = buildMultiRangePlan(
                    resolvedUrl = requestUrl,
                    headers = state.headers,
                    etag = captured.upgradeEtag,
                    lastModified = captured.upgradeLastModified,
                    totalBytes = captured.upgradeTotal,
                )
                if (!DownloadStorage.preallocate(partRel, multiPlan.totalBytes)) {
                    DownloadStorage.delete(partRel)
                    DownloadResumeStore.deleteMultiRange(dir)
                    return downloadFile(id, req, state, runToken, allowMultiRange = false)
                }
                DownloadResumeStore.writeMultiRange(dir, multiPlan)
                return runMultiRangePlan(id, req, state, runToken, dir, partRel, finalRel, multiPlan)
            }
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

    private fun buildMultiRangePlan(
        resolvedUrl: String,
        headers: Map<String, String>,
        etag: String,
        lastModified: String,
        totalBytes: Long,
    ): DownloadMultiRangePlan {
        val chunkSize = if (totalBytes >= 32L * 1024L * 1024L) {
            4L * 1024L * 1024L
        } else {
            maxOf(16L * 1024L, (totalBytes + DIRECT_MAX_WORKERS_PER_TASK - 1L) / DIRECT_MAX_WORKERS_PER_TASK)
        }
        val chunks = ArrayList<DownloadChunkState>()
        var offset = 0L
        var idx = 0
        while (offset < totalBytes) {
            val end = minOf(totalBytes - 1L, offset + chunkSize - 1L)
            chunks += DownloadChunkState(index = idx++, start = offset, end = end, written = 0L)
            offset = end + 1L
        }
        return DownloadMultiRangePlan(
            resolvedUrl = resolvedUrl,
            headers = headers,
            etag = etag,
            lastModified = lastModified,
            totalBytes = totalBytes,
            chunks = chunks,
        )
    }

    private suspend fun runMultiRangePlan(
        id: String,
        req: Request,
        state: TaskState,
        runToken: Long,
        dir: String,
        partRel: String,
        finalRel: String,
        plan: DownloadMultiRangePlan,
    ): DownloadOutcome {
        val planLock = PlatformLock()
        val chunkWritten = LongArray(plan.chunks.size) { plan.chunks[it].written }
        val remaining = ArrayDeque<Int>()
        for (chunk in plan.chunks) {
            if (!chunk.done) remaining.addLast(chunk.index)
        }
        var totalDoneBytes = chunkWritten.sum()
        if (totalDoneBytes > 0L) {
            reportProgress(id, totalDoneBytes, plan.totalBytes)
        }
        if (remaining.isEmpty()) {
            val diskSize = DownloadStorage.sizeOf(partRel)
            if (diskSize == plan.totalBytes) {
                if (!isRunActive(id, runToken)) throw CancellationException("removed")
                DownloadResumeStore.deleteMultiRange(dir)
                if (!DownloadStorage.rename(partRel, finalRel)) error("写入下载文件失败")
                return DownloadOutcome.Success(finalRel, diskSize)
            }
            DownloadResumeStore.deleteMultiRange(dir)
            DownloadStorage.delete(partRel)
            return downloadFile(id, req, state, runToken, allowMultiRange = false)
        }

        fun snapshotPlanLocked(): DownloadMultiRangePlan =
            plan.copy(chunks = plan.chunks.map { it.copy(written = chunkWritten[it.index]) })

        var fallbackToSingle = false
        var needsRefresh = false
        var rangeReset = false
        var htmlDetected = false
        var firstError: DownloadOutcome? = null
        var consecutiveFailures = 0
        var aborted = false
        var lastPersistMs = Clock.elapsedMs()

        val t0 = Clock.elapsedMs()
        val multiJob = SupervisorJob(coroutineContext[Job])
        val multiScope = CoroutineScope(coroutineContext + multiJob)
        val workerCount = minOf(DIRECT_MAX_WORKERS_PER_TASK, remaining.size)
        val workers = List(workerCount) {
            multiScope.launch {
                while (true) {
                    coroutineContext.ensureActive()
                    if (!isRunActive(id, runToken)) throw CancellationException("removed")
                    val chunkIdx = planLock.withLock {
                        if (aborted || remaining.isEmpty()) -1 else remaining.removeFirst()
                    }
                    if (chunkIdx < 0) break
                    val chunk = plan.chunks[chunkIdx]
                    var inlineAttempt = 0
                    var chunkCompleted = false
                    var fatalOutcome: DownloadOutcome? = null
                    while (!chunkCompleted && fatalOutcome == null) {
                        coroutineContext.ensureActive()
                        if (!isRunActive(id, runToken)) throw CancellationException("removed")
                        val curWritten = planLock.withLock { chunkWritten[chunkIdx] }
                        val startOffset = chunk.start + curWritten
                        val endOffset = chunk.end
                        if (startOffset > endOffset) {
                            chunkCompleted = true
                            break
                        }
                        val chunkHeaders = LinkedHashMap(plan.headers)
                        chunkHeaders["Accept-Encoding"] = "identity"
                        chunkHeaders["Range"] = "bytes=$startOffset-$endOffset"
                        val validator = plan.etag.ifEmpty { plan.lastModified }
                        if (validator.isNotEmpty()) chunkHeaders["If-Range"] = validator

                        var respStatus = 0
                        var serverIgnoredRange = false
                        var localRangeMismatch = false
                        var localNeedsRefresh = false
                        var localRangeReset = false
                        var localHtml = false
                        var headChecked = chunkIdx != 0 || startOffset > 0L
                        var localWritten = 0L
                        var localPendingBytes = 0L
                        var lastFlushMs = Clock.elapsedMs()
                        var offsetSink: DownloadSink? = null
                        fun flushMultiProgress(force: Boolean) {
                            if (localPendingBytes <= 0L) return
                            val now = Clock.elapsedMs()
                            if (!force && localPendingBytes < DELTA_BATCH_BYTES && now - lastFlushMs < DELTA_BATCH_MS) return
                            val delta = localPendingBytes
                            localPendingBytes = 0L
                            lastFlushMs = now
                            val (totalProgressBytes, persistSnapshot) = planLock.withLock {
                                chunkWritten[chunkIdx] += delta
                                totalDoneBytes += delta
                                val snap = if (now - lastPersistMs >= 1000L) {
                                    lastPersistMs = now
                                    snapshotPlanLocked()
                                } else {
                                    null
                                }
                                totalDoneBytes to snap
                            }
                            if (persistSnapshot != null) {
                                DownloadResumeStore.writeMultiRange(dir, persistSnapshot)
                            }
                            reportProgress(id, totalProgressBytes, plan.totalBytes)
                        }
                        val httpRes = try {
                            connectionBudget.withPermit(id) {
                                if (!isRunActive(id, runToken) || planLock.withLock { aborted }) {
                                    return@withPermit null
                                }
                                HttpClient.sendStreamingWithHeaders(
                                    plan.resolvedUrl,
                                    chunkHeaders,
                                    connectMs = 12000,
                                    readMs = 120000,
                                    onResponse = { code, respHeaders ->
                                        if (!isRunActive(id, runToken) || planLock.withLock { aborted }) {
                                            return@sendStreamingWithHeaders StreamDisposition.ABORT
                                        }
                                        respStatus = code
                                        when (code) {
                                            206 -> {
                                                val parsed = parseContentRange(respHeaders["content-range"].orEmpty())
                                                if (parsed == null || parsed.first != startOffset || parsed.second != plan.totalBytes) {
                                                    localRangeMismatch = true
                                                    StreamDisposition.ABORT
                                                } else {
                                                    val sink = DownloadStorage.openOffsetSink(partRel, startOffset, 256 * 1024)
                                                    if (sink == null) {
                                                        StreamDisposition.ABORT
                                                    } else {
                                                        offsetSink = sink
                                                        StreamDisposition.PROCEED
                                                    }
                                                }
                                            }

                                            200 -> {
                                                serverIgnoredRange = true
                                                StreamDisposition.ABORT
                                            }

                                            401, 403, 410 -> {
                                                localNeedsRefresh = true
                                                StreamDisposition.ABORT
                                            }

                                            412, 416 -> {
                                                localRangeReset = true
                                                StreamDisposition.ABORT
                                            }

                                            else -> StreamDisposition.ABORT
                                        }
                                    },
                                ) { bytes ->
                                    if (!isRunActive(id, runToken) || planLock.withLock { aborted }) {
                                        throw CancellationException("removed")
                                    }
                                    if (respStatus != 206 || bytes.isEmpty()) return@sendStreamingWithHeaders
                                    if (!headChecked) {
                                        headChecked = true
                                        if (looksLikeHtmlPage(bytes.copyOf(minOf(1024, bytes.size)))) {
                                            localHtml = true
                                            throw StreamAbortException("html")
                                        }
                                    }
                                    val expectedRemaining = (endOffset - startOffset + 1L) - localWritten
                                    if (expectedRemaining <= 0L) return@sendStreamingWithHeaders
                                    val toWrite = minOf(bytes.size.toLong(), expectedRemaining).toInt()
                                    val ok = offsetSink?.write(bytes, 0, toWrite) ?: false
                                    if (!ok) error("写入下载文件失败")
                                    localWritten += toWrite.toLong()
                                    localPendingBytes += toWrite.toLong()
                                    flushMultiProgress(force = false)
                                }
                            }
                        } catch (e: StreamAbortException) {
                            if (localHtml || e.message == "html") {
                                localHtml = true
                            }
                            null
                        } finally {
                            flushMultiProgress(force = true)
                            offsetSink?.close()
                        }

                        if (localHtml) {
                            planLock.withLock {
                                htmlDetected = true
                                aborted = true
                            }
                            multiJob.cancel()
                            return@launch
                        }
                        if (serverIgnoredRange || localRangeMismatch) {
                            planLock.withLock {
                                fallbackToSingle = true
                                aborted = true
                            }
                            multiJob.cancel()
                            return@launch
                        }
                        if (localNeedsRefresh || respStatus in 401..403 || respStatus == 410 ||
                            (httpRes != null && (httpRes.status in 401..403 || httpRes.status == 410))
                        ) {
                            planLock.withLock {
                                needsRefresh = true
                                aborted = true
                            }
                            multiJob.cancel()
                            return@launch
                        }
                        if (localRangeReset || respStatus == 412 || respStatus == 416) {
                            planLock.withLock {
                                rangeReset = true
                                aborted = true
                            }
                            multiJob.cancel()
                            return@launch
                        }
                        if (httpRes == null && planLock.withLock { aborted }) {
                            return@launch
                        }
                        val doneNow = planLock.withLock { chunkWritten[chunkIdx] >= chunk.length }
                        if (doneNow && (httpRes?.status == 206 || respStatus == 206)) {
                            val snap = planLock.withLock {
                                consecutiveFailures = 0
                                snapshotPlanLocked()
                            }
                            DownloadResumeStore.writeMultiRange(dir, snap)
                            chunkCompleted = true
                            break
                        }
                        val effStatus = when {
                            respStatus != 0 -> respStatus
                            httpRes != null -> httpRes.status
                            else -> 0
                        }
                        val out = if (doneNow) {
                            retryableStatus(effStatus)
                        } else if (effStatus in 200..299) {
                            DownloadOutcome.Retryable(effStatus, "文件不完整，正在重试")
                        } else {
                            retryableStatus(effStatus)
                        }
                        val canInlineRetry = out is DownloadOutcome.Retryable &&
                            inlineAttempt < INLINE_SEGMENT_MAX_RETRY &&
                            isRunActive(id, runToken) &&
                            planLock.withLock { !aborted && consecutiveFailures < HLS_FAILURE_FUSE - 1 }
                        if (canInlineRetry) {
                            inlineAttempt++
                            delay(150L * inlineAttempt)
                        } else {
                            fatalOutcome = out
                        }
                    }

                    if (fatalOutcome != null) {
                        val shouldCancel = planLock.withLock {
                            if (aborted) return@withLock false
                            consecutiveFailures++
                            if (firstError == null) firstError = fatalOutcome
                            aborted = true
                            true
                        }
                        if (shouldCancel) multiJob.cancel()
                        return@launch
                    }
                }
            }
        }
        try {
            workers.joinAll()
        } catch (e: CancellationException) {
            coroutineContext.ensureActive()
            val latest = planLock.withLock { snapshotPlanLocked() }
            withContext(NonCancellable) {
                if (latest.chunks.any { it.written > 0L } && DownloadStorage.exists(partRel)) {
                    DownloadResumeStore.writeMultiRange(dir, latest)
                }
                multiJob.cancelAndJoin()
            }
            throw e
        } finally {
            withContext(NonCancellable) {
                multiJob.cancelAndJoin()
            }
        }

        if (htmlDetected) {
            val isTokenSource = lock.withLock {
                com.dengying.player.core.CmsSources.byKey(req.source)?.let { capsOf(it).token }
            } == true
            DownloadResumeStore.deleteMultiRange(dir)
            DownloadStorage.delete(partRel)
            if (isTokenSource && refreshUrl(id, req, state, "html")) {
                return DownloadOutcome.Retryable(0, "下载地址已更新，正在重新下载")
            }
            return DownloadOutcome.Failure("下载到的是网页而不是视频，请换源重试")
        }
        if (fallbackToSingle) {
            DownloadResumeStore.deleteMultiRange(dir)
            DownloadStorage.delete(partRel)
            return downloadFile(id, req, state, runToken, allowMultiRange = false)
        }
        if (needsRefresh) {
            val latest = planLock.withLock { snapshotPlanLocked() }
            DownloadResumeStore.writeMultiRange(dir, latest)
            if (refreshUrl(id, req, state, "http")) {
                return DownloadOutcome.Retryable(403, "下载地址已更新，正在重新下载")
            }
            return DownloadOutcome.Failure("下载地址已失效，请换源重试")
        }
        if (rangeReset) {
            DownloadResumeStore.deleteMultiRange(dir)
            DownloadStorage.delete(partRel)
            return DownloadOutcome.Retryable(416, "断点已失效，正在重新下载")
        }
        val err = planLock.withLock { firstError }
        if (err != null) {
            val latest = planLock.withLock { snapshotPlanLocked() }
            if (DownloadStorage.exists(partRel)) {
                DownloadResumeStore.writeMultiRange(dir, latest)
            }
            return err
        }
        val allDone = planLock.withLock { plan.chunks.all { chunkWritten[it.index] >= it.length } }
        val actualSize = DownloadStorage.sizeOf(partRel)
        if (!allDone || actualSize != plan.totalBytes) {
            val latest = planLock.withLock { snapshotPlanLocked() }
            DownloadResumeStore.writeMultiRange(dir, latest)
            return DownloadOutcome.Retryable(0, "文件不完整，正在重试")
        }
        if (!isRunActive(id, runToken)) throw CancellationException("removed")
        DownloadResumeStore.deleteMultiRange(dir)
        if (!DownloadStorage.rename(partRel, finalRel)) error("写入下载文件失败")
        DownloadProbe.note("multi", "bytes=$actualSize chunks=${plan.chunks.size} ${Clock.elapsedMs() - t0}ms")
        return DownloadOutcome.Success(finalRel, actualSize)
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
            val currentPlan = activePlan
            val totalUnits = currentPlan.resources.size
            var initialDoneBytes = 0L
            var initialDoneUnits = 0
            val pendingIndices = ArrayList<Int>(totalUnits)
            for (index in currentPlan.resources.indices) {
                val resource = currentPlan.resources[index]
                val size = DownloadStorage.sizeOf("$dir/${resource.localName}")
                if (size > 0) {
                    initialDoneBytes += size
                    initialDoneUnits++
                } else {
                    pendingIndices.add(index)
                }
            }
            if (initialDoneUnits > 0) {
                reportProgress(id, initialDoneBytes, null, initialDoneUnits, totalUnits)
            }

            val results =
                if (pendingIndices.isEmpty()) {
                    DownloadOutcome.Success("", initialDoneBytes)
                } else {
                    val counter = PlatformLock()
                    var firstError: DownloadOutcome? = null
                    var fuseTripped = false
                    var hasSucceededOnce = initialDoneUnits > 0
                    var targetWindow = if (initialDoneUnits > 0) 12 else INITIAL_HLS_WORKERS
                    var successStreak = 0
                    var throttledOnce = false
                    var inFlight = 0
                    var cursor = 0
                    var doneBytes = initialDoneBytes
                    var inFlightBytes = 0L
                    var doneUnits = initialDoneUnits
                    val slotWaiters = ArrayList<CompletableDeferred<Unit>>()
                    val hlsScopeJob = SupervisorJob(coroutineContext[Job])
                    val segScope = CoroutineScope(coroutineContext + hlsScopeJob)

                    fun collectWakeWaitersLocked(): List<CompletableDeferred<Unit>> {
                        if (slotWaiters.isEmpty()) return emptyList()
                        val copy = slotWaiters.toList()
                        slotWaiters.clear()
                        return copy
                    }

                    val workerCount = minOf(MAX_WORKERS_PER_TASK, pendingIndices.size)
                    val workers = List(workerCount) {
                        segScope.launch {
                            while (true) {
                                coroutineContext.ensureActive()
                                if (!isRunActive(id, runToken)) throw CancellationException("removed")
                                var segIndex = -1
                                while (true) {
                                    var waitSignal: CompletableDeferred<Unit>? = null
                                    counter.withLock {
                                        if (fuseTripped || cursor >= pendingIndices.size) {
                                            segIndex = -1
                                            return@withLock
                                        }
                                        val blockedByWindow = if (!hasSucceededOnce) {
                                            inFlight >= INITIAL_HLS_WORKERS ||
                                                state.consecutiveFailures + inFlight >= HLS_FAILURE_FUSE
                                        } else {
                                            inFlight >= targetWindow
                                        }
                                        if (blockedByWindow) {
                                            val d = CompletableDeferred<Unit>()
                                            slotWaiters.add(d)
                                            waitSignal = d
                                        } else {
                                            segIndex = pendingIndices[cursor++]
                                            inFlight++
                                        }
                                    }
                                    if (waitSignal != null) {
                                        waitSignal!!.await()
                                        continue
                                    }
                                    break
                                }
                                if (segIndex < 0) break

                                var accounted = false
                                try {
                                    val resource = currentPlan.resources[segIndex]
                                    var inlineAttempt = 0
                                    var finalSegOutcome: DownloadOutcome
                                    var finalAttemptBytes = 0L
                                    while (true) {
                                        var attemptBytes = 0L
                                        var completedOk = false
                                        try {
                                            finalSegOutcome = connectionBudget.withPermit(id) {
                                                if (!isRunActive(id, runToken) || counter.withLock { fuseTripped }) {
                                                    throw CancellationException("aborted")
                                                }
                                                onSegmentAttempt?.invoke(segIndex + 1)
                                                if (failSegmentsFrom > 0 && segIndex + 1 >= failSegmentsFrom) {
                                                    DownloadOutcome.Retryable(0, "分片下载注入失败")
                                                } else {
                                                    downloadSegment(
                                                        id = id,
                                                        req = req,
                                                        state = state,
                                                        resource = resource,
                                                        segmentIndex = segIndex,
                                                        dir = dir,
                                                        runToken = runToken,
                                                        onDeltaBytes = { delta ->
                                                            if (delta > 0) {
                                                                attemptBytes += delta.toLong()
                                                                val snap = counter.withLock {
                                                                    inFlightBytes += delta.toLong()
                                                                    Triple(doneBytes + inFlightBytes, doneUnits, totalUnits)
                                                                }
                                                                reportProgress(id, snap.first, null, snap.second, snap.third)
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                            completedOk = finalSegOutcome is DownloadOutcome.Success
                                        } finally {
                                            if (!completedOk && attemptBytes > 0L) {
                                                counter.withLock {
                                                    inFlightBytes = (inFlightBytes - attemptBytes).coerceAtLeast(0L)
                                                }
                                            }
                                        }
                                        if (completedOk) {
                                            finalAttemptBytes = attemptBytes
                                            break
                                        }
                                        val retryStatus = (finalSegOutcome as? DownloadOutcome.Retryable)?.status ?: -1
                                        val isRateLimit = retryStatus == 429 || retryStatus == 503 || retryStatus == 0
                                        if (isRateLimit) {
                                            counter.withLock {
                                                if (hasSucceededOnce) {
                                                    throttledOnce = true
                                                    successStreak = 0
                                                    targetWindow = maxOf(4, targetWindow / 2)
                                                }
                                            }
                                        }
                                        val canInlineRetry = finalSegOutcome is DownloadOutcome.Retryable &&
                                            inlineAttempt < INLINE_SEGMENT_MAX_RETRY &&
                                            isRunActive(id, runToken) &&
                                            counter.withLock {
                                                hasSucceededOnce && !fuseTripped && state.consecutiveFailures < HLS_FAILURE_FUSE - 1
                                            }
                                        if (!canInlineRetry) break
                                        inlineAttempt++
                                        val backoffMs = if (isRateLimit) {
                                            if (inlineAttempt == 1) 250L else 600L
                                        } else {
                                            150L * inlineAttempt
                                        }
                                        delay(backoffMs)
                                    }

                                    var progressSnap: Triple<Long, Int, Int>? = null
                                    var logInfo: String? = null
                                    var shouldCancelSiblings = false
                                    var toWake: List<CompletableDeferred<Unit>> = emptyList()
                                    counter.withLock {
                                        inFlight--
                                        accounted = true
                                        if (finalSegOutcome is DownloadOutcome.Success) {
                                            if (finalAttemptBytes > 0L) {
                                                inFlightBytes = (inFlightBytes - finalAttemptBytes).coerceAtLeast(0L)
                                            }
                                            doneBytes += (finalSegOutcome as DownloadOutcome.Success).bytes
                                            doneUnits++
                                            hasSucceededOnce = true
                                            state.consecutiveFailures = 0
                                            successStreak++
                                            if (!throttledOnce && targetWindow < 12) {
                                                targetWindow = 12
                                            } else if (!throttledOnce && successStreak % 2 == 0 && targetWindow < MAX_WORKERS_PER_TASK) {
                                                targetWindow = minOf(MAX_WORKERS_PER_TASK, targetWindow + 2)
                                            } else if (throttledOnce && successStreak % 6 == 0 && targetWindow < MAX_WORKERS_PER_TASK) {
                                                targetWindow = minOf(MAX_WORKERS_PER_TASK, targetWindow + 1)
                                            }
                                            progressSnap = Triple(doneBytes + inFlightBytes, doneUnits, totalUnits)
                                            if (doneUnits % 20 == 0 || doneUnits == totalUnits) {
                                                logInfo = "hls id=$id done=$doneUnits/$totalUnits win=$targetWindow"
                                            }
                                        } else if (!fuseTripped) {
                                            val failures = ++state.consecutiveFailures
                                            if (failures >= HLS_FAILURE_FUSE) {
                                                fuseTripped = true
                                                firstError = DownloadOutcome.Failure("连续分片失败，已停止下载")
                                                shouldCancelSiblings = true
                                            } else if (firstError == null) {
                                                firstError = finalSegOutcome
                                            }
                                        }
                                        toWake = collectWakeWaitersLocked()
                                    }
                                    for (d in toWake) d.complete(Unit)
                                    progressSnap?.let { reportProgress(id, it.first, null, it.second, it.third) }
                                    logInfo?.let { info ->
                                        val bps = _itemsFlow.value.firstOrNull { it.id == id }?.bytesPerSec ?: 0L
                                        DownloadProbe.note("hls-win", "$info bps=$bps")
                                    }
                                    if (shouldCancelSiblings) {
                                        hlsScopeJob.cancel()
                                        break
                                    }
                                } finally {
                                    if (!accounted) {
                                        val toWake = counter.withLock {
                                            if (inFlight > 0) inFlight--
                                            collectWakeWaitersLocked()
                                        }
                                        for (d in toWake) d.complete(Unit)
                                    }
                                }
                            }
                        }
                    }
                    try {
                        workers.joinAll()
                    } catch (e: CancellationException) {
                        coroutineContext.ensureActive()
                    } finally {
                        val leftoverWaiters = counter.withLock { collectWakeWaitersLocked() }
                        for (d in leftoverWaiters) d.cancel()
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
        runToken: Long,
        onDeltaBytes: (Int) -> Unit = {},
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
                var openFailed = false
            }
        val segHeaders = LinkedHashMap(state.headers)
        segHeaders["Accept-Encoding"] = "identity"
        var segSink: DownloadSink? = null
        var pendingDelta = 0
        var lastDeltaAt = Clock.elapsedMs()
        val result = try {
            HttpClient.sendStreamingWithHeaders(
                resource.url,
                segHeaders,
                connectMs = 12000,
                readMs = 60000,
                onResponse = { code, responseHeaders ->
                    if (!isRunActive(id, runToken)) {
                        return@sendStreamingWithHeaders StreamDisposition.ABORT
                    }
                    captured.status = code
                    captured.contentLength = contentLengthOf(responseHeaders)
                    if (code in 200..299) {
                        DownloadStorage.delete(partRel)
                        val sink = DownloadStorage.openAppendSink(partRel, 128 * 1024)
                        if (sink == null) {
                            captured.openFailed = true
                            StreamDisposition.ABORT
                        } else {
                            segSink = sink
                            StreamDisposition.PROCEED
                        }
                    } else {
                        StreamDisposition.ABORT
                    }
                },
            ) { chunk ->
                if (!isRunActive(id, runToken)) throw CancellationException("removed")
                if (chunk.isEmpty()) return@sendStreamingWithHeaders
                if (!captured.headChecked) {
                    captured.headChecked = true
                    if (looksLikeHtmlPage(chunk.copyOf(minOf(1024, chunk.size)))) {
                        captured.html = true
                        throw StreamAbortException("html")
                    }
                }
                val wrote = segSink?.write(chunk) ?: DownloadStorage.appendBytes(partRel, chunk)
                if (!wrote) error("写入分片失败")
                pendingDelta += chunk.size
                val now = Clock.elapsedMs()
                if (pendingDelta >= DELTA_BATCH_BYTES || now - lastDeltaAt >= DELTA_BATCH_MS) {
                    val flush = pendingDelta
                    pendingDelta = 0
                    lastDeltaAt = now
                    onDeltaBytes(flush)
                }
            }
        } catch (e: StreamAbortException) {
            HttpClient.HttpBinaryResult(captured.status, ByteArray(0), 0)
        } finally {
            if (pendingDelta > 0) {
                val flush = pendingDelta
                pendingDelta = 0
                onDeltaBytes(flush)
            }
            segSink?.close()
        }
        if (captured.openFailed) {
            DownloadStorage.delete(partRel)
            return DownloadOutcome.Failure("写入分片失败")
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
        val multi = DownloadResumeStore.readMultiRange(dir)
        if (multi != null) return multi.chunks.sumOf { it.written.coerceAtLeast(0L) }
        val resume = DownloadResumeStore.readResume(dir)
        val path =
            resume?.let {
                val ext = extensionOf(it.resolvedUrl, "mp4")
                "$dir/video.$ext.part"
            } ?: return 0L
        return DownloadStorage.sizeOf(path).takeIf { it > 0 } ?: 0L
    }

    /** 统一进度节流与 EWMA 速率计算：UI 100ms/0.5%，磁盘 2000ms/2MiB，observer 在锁外派发。 */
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
        val publish = lock.withLock {
            val tracker = speedTrackers.getOrPut(id) { SpeedTracker(now, bytes) }
            val bps = tracker.record(now, bytes)

            var publishPayload: Pair<List<Item>, List<(List<Item>) -> Unit>>? = null
            val (lastAt, lastP) = lastProgress[id] ?: (0L to -1f)
            if (progress >= lastP &&
                (progress - lastP >= PROGRESS_MIN_DELTA || now - lastAt >= PROGRESS_INTERVAL_MS)
            ) {
                lastProgress[id] = now to progress
                notifyProgress = progress
                val idx = items.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    val cur = items[idx]
                    val nextBytes = maxOf(cur.bytes, bytes)
                    items[idx] = cur.copy(progress = progress, bytes = nextBytes, bytesPerSec = bps)
                    publishPayload = snapshotPublishLocked()
                }
            }
            val (diskAt, diskBytes) = lastDiskWrite[id] ?: (0L to 0L)
            if (bytes - diskBytes >= DISK_MIN_DELTA_BYTES || now - diskAt >= DISK_INTERVAL_MS) {
                lastDiskWrite[id] = now to bytes
                persistLocked(sync = false)
            }
            publishPayload
        }
        publish?.let { dispatchObservers(it) }
        notifyProgress?.let { onProgress?.invoke(id, it) }
    }

    private fun update(
        id: String,
        runToken: Long? = null,
        status: Status?,
        sync: Boolean,
        block: (Item) -> Item,
    ): Boolean {
        var persisted = false
        val publish = lock.withLock {
            if (runToken != null && taskRunTokens[id] != runToken) return@withLock null
            val idx = items.indexOfFirst { it.id == id }
            if (idx < 0) return@withLock null
            items[idx] = block(items[idx])
            persisted = if (status != null) persistLocked(sync = sync) else true
            snapshotPublishLocked()
        } ?: return false
        dispatchObservers(publish)
        return persisted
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

    private fun snapshotPublishLocked(): Pair<List<Item>, List<(List<Item>) -> Unit>> {
        val next = items.toList()
        _itemsFlow.value = next
        return next to observers.toList()
    }

    private fun dispatchObservers(payload: Pair<List<Item>, List<(List<Item>) -> Unit>>) {
        val (next, list) = payload
        for (observer in list) {
            runCatching { observer(next) }
        }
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

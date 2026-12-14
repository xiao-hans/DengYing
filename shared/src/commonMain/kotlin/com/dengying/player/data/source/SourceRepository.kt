package com.dengying.player.data.source

import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.net.NetPriority
import com.dengying.player.data.net.NetRequestGroup
import com.dengying.player.data.source.adapters.AhHomeAdapter
import com.dengying.player.data.source.adapters.CmsAdapter
import com.dengying.player.data.source.adapters.DoubanHomeAdapter
import com.dengying.player.data.source.adapters.DubokuAdapter
import com.dengying.player.data.source.adapters.GuapiAdapter
import com.dengying.player.data.source.adapters.JuzhiAdapter
import com.dengying.player.data.source.adapters.MinoAdapter
import com.dengying.player.data.source.adapters.ShanzhaAdapter
import com.dengying.player.data.source.adapters.Tv189Adapter
import com.dengying.player.data.source.adapters.WebAdapter
import com.dengying.player.data.source.adapters.WencaiAdapter
import com.dengying.player.data.source.adapters.XptvAdapter
import com.dengying.player.domain.page.ConcurrencyGate
import com.dengying.player.core.HealthSignal
import com.dengying.player.domain.page.ListBatch
import com.dengying.player.domain.page.PageBudget
import com.dengying.player.domain.page.PageClock
import com.dengying.player.core.RequestOutcome
import com.dengying.player.domain.source.SourceHealthRules
import com.dengying.player.domain.source.SourceOverrideRules
import com.dengying.player.domain.search.TitleKey
import com.dengying.player.domain.search.SearchRelevance
import com.dengying.player.core.isSourceHealthy
import com.dengying.player.core.shouldFailover
import com.dengying.player.core.toHealthSignal
import com.dengying.player.core.CmsClass
import com.dengying.player.core.HomeSection
import com.dengying.player.core.HomeTab
import com.dengying.player.core.VideoItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.dengying.player.platform.Clock
import com.dengying.player.platform.PlatformLock
import com.dengying.player.platform.ioDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import com.dengying.player.core.CmsSource
import com.dengying.player.core.CmsSources
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.SourceProtocol
import com.dengying.player.player.PlaybackProbe

/** 首页桥接首波搜索源的启动优先级顺序（权重从高到低），使高命中源优先获取前台并发闸门槽位。 */
val HOME_BRIDGE_FIRST_WAVE_ORDER: List<String> = listOf(
    "ah_duboku", "jyzy", "tv189", "baofeng", "hhzy", "huyazy", "lzi", "ah_wencai",
)

/**
 * 多协议源接入聚合仓库，负责协议适配器分派、并发调度、健康追踪与结果缓存。
 * 单次请求独立超时并经 [com.dengying.player.domain.page.ConcurrencyGate] 控流，按 `caps` 筛选支持对应能力的源并防御非 JSON 响应。
 * 持有会话级不持久化的源健康表与跨调用递增的搜索序号，用于动态排序与丢弃过期结果。
 */
class SourceRepository {

    /** 跨源候选每凑够 N 个新结果就回调一次，让详情页提前上屏、不用等最慢源 */
    companion object {
        const val ALT_BATCH_NOTIFY_SIZE = 2
        const val ALT_SEED_MAX = 32
        private const val ALT_SEED_GLOBAL_MAX = 512
        private const val ALT_SINGLE_SOURCE_TIMEOUT_MS = 6_000L
        private const val ALT_HARD_DEADLINE_MS = 18_000L
        internal var nowMsForTest: () -> Long = { Clock.nowMs() }
        internal var altBudgetMsForTest: Long? = null
        internal var altSingleSourceTimeoutMsForTest: Long? = null
        internal var altHardDeadlineMsForTest: Long? = null
        internal var searchForTest: (suspend (CmsSource, String, Boolean) -> FetchResult)? = null
        internal var onExpandForTest: (() -> Unit)? = null
        internal var fetchClassesForTest: (suspend (CmsSource) -> List<CmsClass>)? = null
        internal var fetchListForTest: (suspend (CmsSource, Int?, Int) -> FetchResult)? = null
        internal var fetchDetailForTest: (suspend (CmsSource, Long, String) -> VideoItem?)? = null
        internal var categoryWarmupDelayMsForTest: Long = 8_000L
    }

    /**
     * 仓库自有后台作用域，仅用于不阻塞主路径的后台补齐任务。
     * 使用 [SupervisorJob] 隔离单个任务失败，避免使用会等待所有子协程结束的 `coroutineScope` 拖慢首批响应。
     */
    private val bgScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @kotlin.concurrent.Volatile
    private var categoryWarmupJob: kotlinx.coroutines.Job? = null

    /** 源覆盖层内存缓存，由 Store 在初始化时载入并在写入时同步更新，以支持聚合路径的同步源过滤。 */
    @kotlin.concurrent.Volatile
    var override: SourceOverrideRules.Payload = SourceOverrideRules.emptyPayload()

    /** 判断指定源是否启用的统一入口，全项目统一经此判定。 */
    fun isSourceEnabled(s: CmsSource): Boolean =
        SourceOverrideRules.enabledOf(override, s.key, s.enabled)

    /** 返回应用覆盖层后的启用源列表，顺序与源清单保持一致。 */
    fun effectiveSources(): List<CmsSource> = CmsSources.ALL.filter { isSourceEnabled(it) }

    /** 返回应用覆盖层后的启用源数量。 */
    fun enabledSourceCount(): Int =
        SourceOverrideRules.effectiveEnabledCount(override, CmsSources.baselines())

    /** 源健康表，读写统一通过 [healthLock] 同步；锁内仅执行短时内存读写，不跨越挂起点。 */
    private val health = HashMap<String, SourceHealthRules.Health>()
    private val healthLock = PlatformLock()

    private fun healthOf(key: String): SourceHealthRules.Health? = healthLock.withLock { health[key] }

    private fun noteOutcome(key: String, signal: HealthSignal) {
        val outcome = when (signal) {
            HealthSignal.Ok -> SourceHealthRules.Outcome.Ok
            HealthSignal.SuccessNoData -> SourceHealthRules.Outcome.SuccessNoData
            HealthSignal.Failed -> SourceHealthRules.Outcome.Failed
        }
        healthLock.withLock {
            val cur = health[key]
            health[key] = SourceHealthRules.record(cur ?: SourceHealthRules.newHealth(key), outcome)
        }
    }

    /** OPS-005：导出健康视图行（只含**启用**源，含尚无记录的） */
    fun sourceHealthRows(): List<SourceHealthRules.Row> =
        CmsSources.ALL.filter { isSourceEnabled(it) }
            .map { healthOf(it.key) ?: SourceHealthRules.newHealth(it.key) }
            .let { SourceHealthRules.toRows(it) }

    /** 导出全部源的健康视图行（含已停用源），供应用内查看并重新启用；与仅含启用源的 [sourceHealthRows] 区分。 */
    fun allSourceHealthRows(): List<SourceHealthRules.Row> =
        SourceHealthRules.toRows(
            CmsSources.ALL.map { healthOf(it.key) ?: SourceHealthRules.newHealth(it.key) }
        )

    /** 检查启用源是否全部处于可疑状态；返回 `true` 时调用方应兜底全试。 */
    fun allSourcesSuspicious(): Boolean = SourceHealthRules.needFallbackAll(
        CmsSources.ALL.filter { isSourceEnabled(it) }
            .mapNotNull { healthOf(it.key) }
    )

    /** 单源不支持某能力时的统一失败结果 */
    private fun unsupported(source: CmsSource, what: String) = FetchResult(
        outcome = RequestOutcome.RequestFailed,
        sourceName = source.name,
        err = "该源不支持$what",
    )

    /** 单源：按分类取列表（CMS 家族与 Tv189 支持分类） */
    suspend fun fetchList(source: CmsSource, typeId: Int?, page: Int): FetchResult {
        if (!source.caps.category) return unsupported(source, "分类浏览")
        fetchListForTest?.let { return it(source, typeId, page) }
        return when (source.protocol) {
            SourceProtocol.Cms, SourceProtocol.Api2233 -> CmsAdapter.list(source, typeId, page)
            SourceProtocol.Tv189 -> Tv189Adapter.list(source, typeId, page)
            SourceProtocol.Xptv -> XptvAdapter.list(source, typeId, page)
            else -> unsupported(source, "分类浏览")
        }
    }

    /** 单源：搜索（按协议分派；命中即用，死源快速出局） */
    suspend fun search(source: CmsSource, keyword: String, quick: Boolean = false): FetchResult {
        if (!source.caps.search) return unsupported(source, "搜索")
        return when (source.protocol) {
            SourceProtocol.Api2233 -> CmsAdapter.api2233Search(source, keyword)
            SourceProtocol.Mino -> MinoAdapter.search(source, keyword)
            SourceProtocol.Wencai -> WencaiAdapter.search(source, keyword)
            SourceProtocol.Duboku -> DubokuAdapter.search(source, keyword)
            SourceProtocol.Html -> source.rule?.let { WebAdapter.search(source, keyword, it) }
                ?: unsupported(source, "搜索")
            SourceProtocol.Juzhi -> JuzhiAdapter.search(source, keyword)
            SourceProtocol.Guapi -> GuapiAdapter.search(source, keyword)
            SourceProtocol.Shanzha -> ShanzhaAdapter.search(source, keyword)
            SourceProtocol.Cms -> if (quick) CmsAdapter.searchQuick(source, keyword) else CmsAdapter.search(source, keyword)
            SourceProtocol.Tv189 -> Tv189Adapter.search(source, keyword)
            SourceProtocol.Xptv -> XptvAdapter.search(source, keyword)
            SourceProtocol.Douban -> unsupported(source, "搜索")
        }
    }

    /** 取详情（按 ID / 原站寻址串） */
    suspend fun fetchDetail(source: CmsSource, vodId: Long, vodUri: String = ""): VideoItem? {
        fetchDetailForTest?.let { return it(source, vodId, vodUri) }
        return when (source.protocol) {
            SourceProtocol.Mino -> MinoAdapter.detail(source, vodId)
            SourceProtocol.Wencai -> WencaiAdapter.detail(source, vodId)
            SourceProtocol.Tv189 -> Tv189Adapter.detail(source, vodId, vodUri)
            SourceProtocol.Duboku -> DubokuAdapter.detail(source, vodId)
            SourceProtocol.Html -> source.rule?.let { WebAdapter.detail(source, vodId, it, vodUri) }
            SourceProtocol.Juzhi -> JuzhiAdapter.detail(source, vodId)
            SourceProtocol.Guapi -> GuapiAdapter.detail(source, vodId)
            SourceProtocol.Cms, SourceProtocol.Api2233 -> CmsAdapter.detail(source, vodId)
            SourceProtocol.Xptv -> XptvAdapter.detail(source, vodId, vodUri)
            SourceProtocol.Shanzha -> null
            SourceProtocol.Douban -> null
        }
    }

    /**
     * 播放地址换取（token 型源唯一入口）。
     *
     * 直链型源直接返回入参地址；token 型源在此换出最终媒体地址与所需请求头。
     */
    suspend fun resolveSourcePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        if (!source.caps.token) return PlayResolveResult(url = token, headers = "")
        return when (source.protocol) {
            SourceProtocol.Mino -> MinoAdapter.resolvePlay(source, vodId, token, from)
            SourceProtocol.Wencai -> WencaiAdapter.resolvePlay(source, vodId, token, from)
            SourceProtocol.Tv189 -> Tv189Adapter.resolvePlay(source, vodId, token, from)
            SourceProtocol.Duboku -> DubokuAdapter.resolvePlay(source, vodId, token, from)
            SourceProtocol.Html -> source.rule?.let { WebAdapter.resolvePlay(source, token, it) }
                ?: PlayResolveResult()
            SourceProtocol.Juzhi -> JuzhiAdapter.resolvePlay(source, vodId, token, from)
            SourceProtocol.Guapi -> GuapiAdapter.resolvePlay(source, vodId, token, from)
            SourceProtocol.Xptv -> XptvAdapter.resolvePlay(source, vodId, token, from)
            else -> PlayResolveResult(url = token, headers = "")
        }
    }

    /** 搜索会话序号：每次 [searchAll] 递增；迟到回调校验序号，过期即丢弃 */
    private var searchSessionSeq: Int = 0

    /**
     * 当前搜索会话挂在仓库作用域上的后台任务列表，用于超时后继续补发批次。
     * 仅在切换关键词时取消，同词重搜不取消上一轮以免共享 `HomeBridgeFlights` 的等待者收到 `CancellationException`。
     */
    private val searchSessionJobs = ArrayList<Job>()
    private var searchSessionKeyword: String? = null

    /** 开新会话：递增序号（作废旧回调）；仅关键词变化时取消上一轮后台任务。 */
    private fun beginSearchSession(keyword: String): Int {
        val norm = keyword.trim()
        if (searchSessionKeyword != norm) {
            searchSessionJobs.forEach { it.cancel() }
            searchSessionJobs.clear()
            searchSessionKeyword = norm
        }
        return ++searchSessionSeq
    }

    /** 登记本会话的后台任务；同词多轮会并存，换词时统一取消。 */
    private fun registerSearchSession(job: Job) {
        searchSessionJobs.removeAll { it.isCompleted }
        searchSessionJobs.add(job)
    }

    /**
     * 多源流式聚合搜索：启用源全并发请求，每源返回即通过 [onPartial] 回调上屏，并在总预算 [PageBudget.PAGE_BUDGET_MS] 到期时返回已有结果。
     *
     * @param onPartial 部分结果回调，已折叠去重并按相关度重排（同分保持到达顺序）
     */
    suspend fun searchAll(
        sources: List<CmsSource>,
        keyword: String,
        onPartial: ((List<VideoItem>) -> Unit)? = null,
    ): List<VideoItem> {
        val session = beginSearchSession(keyword)
        val sessionJob = SupervisorJob()
        registerSearchSession(sessionJob)
        val scope = CoroutineScope(sessionJob + currentCoroutineContext().minusKey(Job))

        val enabled = sources
            .filter { isSourceEnabled(it) && it.caps.search }
            .sortedWith(
                compareBy<CmsSource> { it.tier }
                    .thenByDescending { healthOf(it.key)?.score ?: 0 }
                    .thenBy { it.speed }
            )

        val dedup = DedupAccumulator()
        val mergedLock = PlatformLock()
        var lastNotifiedRev = -1L
        fun publish(force: Boolean = false) {
            val snap = mergedLock.withLock {
                if (dedup.isEmpty || (!force && dedup.revision == lastNotifiedRev)) {
                    null
                } else {
                    lastNotifiedRev = dedup.revision
                    dedup.snapshot()
                }
            }
            if (snap != null) onPartial?.invoke(SearchRelevance.rank(snap, keyword))
        }
        val clock = PageClock(Clock.nowMs())
        val timeoutMs = clock.remaining(Clock.nowMs())

        val tasks = enabled.map { s ->
            scope.async {
                val r = try {
                    searchForTest?.invoke(s, keyword, false) ?: search(s, keyword)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FetchResult(RequestOutcome.RequestFailed, sourceName = s.name)
                }
                noteOutcome(s.key, r.outcome.toHealthSignal())

                if (session != searchSessionSeq) return@async

                val changed = r.hasData && mergedLock.withLock { dedup.ingest(r.items, s) }
                if (changed) publish()
            }
        }

        val all = scope.async { tasks.awaitAll() }
        val finished = try {
            withTimeoutOrNull(timeoutMs) {
                all.await()
                true
            } ?: false
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            false
        }
        val snapshot = mergedLock.withLock { dedup.snapshot() }
        if (!finished) {
            scope.launch {
                try {
                    all.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                publish(force = true)
            }
        }
        return SearchRelevance.rank(snapshot, keyword)
    }

    /**
     * 首页卡进详情桥接专用的分波搜索：首波仅启用高优源并开启 quick 模式，到达 [expandDelayMs] 后无论首波是否命中均补搜剩余启用源。
     * 两波共用去重集合与会话守卫，先到的结果仍逐批回调。
     */
    suspend fun searchAllTiered(
        sources: List<CmsSource>,
        keyword: String,
        onPartial: (List<VideoItem>) -> Unit,
        firstWaveKeys: Set<String>,
        expandDelayMs: Long = 2_000L,
    ): List<VideoItem> {
        val keywordChanged = searchSessionKeyword != keyword.trim()
        val session = beginSearchSession(keyword)
        val sessionJob = SupervisorJob()
        registerSearchSession(sessionJob)
        val bridgeGroup = "bridge:$session"
        if (keywordChanged) {
            lastBridgeGroup?.let { ConcurrencyGate.outbound.cancelQueued(it) }
        }
        lastBridgeGroup = bridgeGroup
        val scope = CoroutineScope(
            sessionJob + currentCoroutineContext().minusKey(Job) + NetRequestGroup(bridgeGroup)
        )
        val enabled = sources
            .filter { isSourceEnabled(it) && it.caps.search }
            .sortedWith(
                compareBy<CmsSource> { it.tier }
                    .thenByDescending { healthOf(it.key)?.score ?: 0 }
                    .thenBy { it.speed }
            )
        val orderIndex = HOME_BRIDGE_FIRST_WAVE_ORDER.withIndex().associate { (i, key) -> key to i }
        val firstWave = enabled
            .filter { it.key in firstWaveKeys }
            .sortedBy { orderIndex[it.key] ?: Int.MAX_VALUE }
        val lateWave = enabled.filter { it.key !in firstWaveKeys }
        val clock = PageClock(nowMsForTest())
        val dedup = DedupAccumulator()
        val mergedLock = PlatformLock()
        var lastNotifiedRev = -1L
        fun publish(force: Boolean = false) {
            val snap = mergedLock.withLock {
                if (dedup.isEmpty || (!force && dedup.revision == lastNotifiedRev)) {
                    null
                } else {
                    lastNotifiedRev = dedup.revision
                    SearchRelevance.rank(dedup.snapshot(), keyword)
                }
            }
            if (snap != null) onPartial(snap)
        }

        PlaybackProbe.note(
            "home-bridge-wave",
            "first=${firstWave.size} total=${enabled.size} expand=${expandDelayMs}ms",
        )

        suspend fun searchAndIngest(source: CmsSource, firstWaveSource: Boolean = false) {
            if (firstWaveSource) {
                PlaybackProbe.note("home-bridge-first-start", "key=${source.key}")
            }
            val startedAt = nowMsForTest()
            val result = try {
                searchForTest?.invoke(source, keyword, true) ?: search(source, keyword, quick = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FetchResult(RequestOutcome.RequestFailed, sourceName = source.name)
            }
            if (firstWaveSource) {
                PlaybackProbe.note(
                    "home-bridge-first-src",
                    "key=${source.key} elapsed=${nowMsForTest() - startedAt}",
                )
            }
            noteOutcome(source.key, result.outcome.toHealthSignal())
            if (session != searchSessionSeq || !result.hasData) return
            recordAltSeed(source.key, result.items)
            val changed = mergedLock.withLock { dedup.ingest(result.items, source) }
            if (changed) publish()
        }

        val firstTasks = firstWave.map { source ->
            scope.async { searchAndIngest(source, firstWaveSource = true) }
        }
        val timeoutMs = clock.remaining(nowMsForTest())
        val firstDone = scope.async {
            val completed = withTimeoutOrNull(timeoutMs) { firstTasks.awaitAll() } != null
            PlaybackProbe.note(
                "home-bridge-wave",
                "first-done elapsed=${clock.elapsed(nowMsForTest())}ms " +
                    "completed=$completed total=${firstWave.size}",
            )
        }
        val expandTasks = scope.async {
            delay(expandDelayMs.coerceAtLeast(0L))
            onExpandForTest?.invoke()
            lateWave.map { source -> scope.async(NetPriority.Background) { searchAndIngest(source) } }
        }
        val all = scope.async {
            firstDone.await()
            expandTasks.await().awaitAll()
        }
        val finished = try {
            withTimeoutOrNull(timeoutMs) {
                all.await()
                true
            } ?: false
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            false
        }
        val snapshot = mergedLock.withLock { dedup.snapshot() }
        if (!finished) {
            scope.launch {
                try {
                    all.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                publish(force = true)
            }
        }
        return SearchRelevance.rank(snapshot, keyword)
    }

    /** 带完成度的全源聚合搜索，聚合逻辑与 [searchAll] 一致，额外返回搜索是否全部完成以便调用方区分完整结果与预算截断快照。 */
    suspend fun searchAllBudgeted(
        sources: List<CmsSource>,
        keyword: String,
        nowMs: Long,
        onPartial: ((List<VideoItem>) -> Unit)? = null,
    ): PageBudget.Budgeted<VideoItem> {
        val clock = PageClock(nowMs)
        val items = searchAll(sources, keyword, onPartial)
        val used = clock.elapsed(Clock.nowMs())
        val outcome =
            if (used >= clock.getBudgetMs()) PageBudget.Outcome.Expired else PageBudget.Outcome.Complete
        return PageBudget.Budgeted(items, outcome, used)
    }

    /** 分类表缓存项。public 是必要的——它出现在 [classCacheReader] 的公开签名里。 */
    data class ClassCacheEntry(val classes: List<CmsClass>, val time: Long)

    /** 分类表内存缓存、在途请求合并表与失败时间戳，三者共用 [classLock] 保护；所有 `await` 操作一律在锁外执行，避免串行化其他源请求。 */
    private val classCache = HashMap<String, ClassCacheEntry>()
    private val inflightClass = HashMap<String, Deferred<List<CmsClass>>>()
    private val classLock = PlatformLock()

    /**
     * 跨源候选搜索的进程级缓存（身份 + 年份桶到候选列表），供详情页预取与播放链兜底复用。
     * 仅在搜索结果非空时写入缓存，失败或空结果下次重新搜索。
     */
    private val altSearchCache = HashMap<String, AltCacheEntry>()
    private val altFlights = HashMap<String, AltFlight>()
    private val altSearchLock = PlatformLock()

    /** 桥接搜索命中过的候选，按源 key 分组，供详情页候选搜索跳过重复请求。 */
    private val altSeed = LinkedHashMap<String, MutableList<AltCandidate>>()

    /** 种子最近访问顺序：key = (sourceKey, vodId)，用于每源与全局 LRU 淘汰。 */
    private val altSeedAccess = LinkedHashMap<Pair<String, Long>, Unit>()

    /** 最近一次首页桥接搜索的请求分组，进入详情搜索时清理其遗留排队任务 */
    private var lastBridgeGroup: String? = null

    /**
     * 跨源搜索的自有协程作用域，与调用方生命周期解耦。
     * 防止单个调用方因导航取消或超时放弃而中止共享的在途搜索，确保其余等待者与缓存仍能拿到完整结果。
     */
    private val altScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 分类表拉取失败的时间戳（负缓存），在 [failTtl]（60s）内直接返回空表，避免对无响应源反复等待超时。
     * 采用短于 [cacheTtl] 的失败窗口，以便源站短暂异常恢复后能及时重试。
     */
    private val classFailAt = HashMap<String, Long>()

    private val cacheTtl = 30 * 60 * 1000L

    /** 分类表拉取失败后的负缓存时长 */
    private val failTtl = 60 * 1000L

    /** 磁盘缓存回调：由 Store 注入（避免 data.source 依赖 data.store 的具体实现） */
    var classCacheReader: (suspend () -> Map<String, ClassCacheEntry>)? = null
    var classCacheWriter: (suspend (Map<String, ClassCacheEntry>) -> Unit)? = null

    /** 取分类表（ac=list）：内存 → 磁盘 → 网络；并发请求按源合并 */
    suspend fun fetchClasses(source: CmsSource): List<CmsClass> = coroutineScope {
        if (!source.caps.category) return@coroutineScope emptyList()

        val now = Clock.nowMs()
        val cached = classLock.withLock {
            val e = classCache[source.key]
            if (e != null && now - e.time < cacheTtl && e.classes.isNotEmpty()) e.classes else null
        }
        if (cached != null) return@coroutineScope cached

        val diskHit = classCacheReader?.invoke()?.get(source.key)
        if (diskHit != null && now - diskHit.time < cacheTtl && diskHit.classes.isNotEmpty()) {
            classLock.withLock { classCache[source.key] = diskHit }
            return@coroutineScope diskHit.classes
        }

        val recentlyFailed = classLock.withLock {
            val at = classFailAt[source.key]
            at != null && now - at < failTtl
        }
        if (recentlyFailed) return@coroutineScope emptyList()

        classLock.withLock { inflightClass[source.key] }
            ?.let { return@coroutineScope it.await() }

        val task = async {
            val classes = fetchClassesForTest?.invoke(source)
                ?: if (source.protocol == SourceProtocol.Tv189) {
                    Tv189Adapter.classes()
                } else if (source.protocol == SourceProtocol.Xptv) {
                    XptvAdapter.classes()
                } else {
                    CmsAdapter.classes(source)
                }
            if (classes.isNotEmpty()) {
                val snapshot = classLock.withLock {
                    classFailAt.remove(source.key)
                    classCache[source.key] = ClassCacheEntry(classes, Clock.nowMs())
                    classCache.toMap()
                }
                classCacheWriter?.invoke(snapshot)
            } else if (diskHit != null) {
                classLock.withLock { classCache[source.key] = diskHit }
                return@async diskHit.classes
            } else {
                classLock.withLock { classFailAt[source.key] = Clock.nowMs() }
            }
            classes
        }
        classLock.withLock { inflightClass[source.key] = task }
        try {
            task.await()
        } finally {
            classLock.withLock { inflightClass.remove(source.key) }
        }
    }

    /** 清空分类缓存（内存；磁盘清理走写入器传空表） */
    suspend fun clearClassCache() {
        classLock.withLock {
            classCache.clear()
            inflightClass.clear()
            classFailAt.clear()
        }
        classCacheWriter?.invoke(emptyMap())
    }

    /**
     * 首页版块数据的内存 TTL 缓存（键为 `"源key|path"`，TTL 与 [cacheTtl] 一致），不做在途合并与磁盘持久化。
     * 配合 [homeFailAt] 负缓存，避免源站间歇拦截时切换 Tab 重复等待超时。
     */
    private data class HomeCacheEntry(val tabs: List<HomeTab>, val sections: List<HomeSection>, val time: Long)
    private val homeCache = HashMap<String, HomeCacheEntry>()
    private val homeFailAt = HashMap<String, Long>()
    private val homeLock = PlatformLock()

    /** 导航 tab（内存缓存，无磁盘层；force=true 跳过缓存与负缓存直拉网络） */
    suspend fun fetchHomeTabs(source: CmsSource, force: Boolean = false): List<HomeTab> {
        if (!source.caps.home) return emptyList()
        val now = Clock.nowMs()
        val key = "${source.key}|"
        if (!force) {
            val cached = homeLock.withLock {
                val e = homeCache[key]
                if (e != null && now - e.time < cacheTtl && e.tabs.isNotEmpty()) e.tabs else null
            }
            if (cached != null) return cached
        }
        val tabs = homeTabsOf(source)
        homeLock.withLock {
            if (tabs.isNotEmpty()) homeCache[key] = HomeCacheEntry(tabs, emptyList(), Clock.nowMs())
            else homeFailAt[key] = Clock.nowMs()
        }
        return tabs
    }

    /** 首页版块（内存 TTL + 失败负缓存；force=true 跳过两者直拉网络） */
    suspend fun fetchHomeSections(
        source: CmsSource,
        path: String,
        force: Boolean = false,
        onPartial: (List<HomeSection>) -> Unit = {},
    ): List<HomeSection> {
        if (!source.caps.home || path.isEmpty()) return emptyList()
        val key = "${source.key}|$path"
        val now = Clock.nowMs()
        if (!force) {
            val cached = homeLock.withLock {
                val e = homeCache[key]
                if (e != null && now - e.time < cacheTtl && e.sections.isNotEmpty()) e.sections else null
            }
            if (cached != null) return cached
            val recentlyFailed = homeLock.withLock {
                val at = homeFailAt[key]
                at != null && now - at < failTtl
            }
            if (recentlyFailed) return emptyList()
        }
        val sections = homeSectionsOf(source, path, onPartial)
        homeLock.withLock {
            if (sections.isNotEmpty()) homeCache[key] = HomeCacheEntry(emptyList(), sections, Clock.nowMs())
            else homeFailAt[key] = Clock.nowMs()
        }
        return sections
    }

    /**
     * 首页适配器统一分派点：按协议选择对应首页数据源（`Api2233` 走 [AhHomeAdapter]，`Douban` 走 [DoubanHomeAdapter]，其余走 jsondata）。
     * 新增首页源时应在此处扩展分支，而非在调用方按源 key 判断。
     */
    private suspend fun homeTabsOf(source: CmsSource): List<HomeTab> = when (source.protocol) {
        SourceProtocol.Api2233 -> AhHomeAdapter.homeTabs()
        SourceProtocol.Douban -> DoubanHomeAdapter.homeTabs()
        else -> Tv189Adapter.homeTabs(source)
    }

    private suspend fun homeSectionsOf(
        source: CmsSource,
        path: String,
        onPartial: (List<HomeSection>) -> Unit,
    ): List<HomeSection> =
        when (source.protocol) {
            SourceProtocol.Api2233 -> AhHomeAdapter.homeSections(source, path, onPartial)
            SourceProtocol.Douban -> DoubanHomeAdapter.homeSections(source, path, onPartial)
            else -> Tv189Adapter.homeSections(source, path)
        }

    /**
     * 单源分类名 → type_id 解析（精确 → 别名 → 双向包含）。
     * 命中后收集该分类下的**全部子分类**——顶级分类常常是空壳，量在子分类里。
     */
    private suspend fun resolveOne(
        source: CmsSource,
        categoryName: String,
        aliases: List<String>,
    ): TypeIdMap? {
        val classes = fetchClasses(source)
        if (classes.isEmpty()) {
            noteOutcome(source.key, HealthSignal.Failed)
            return null
        }

        var hit = classes.firstOrNull { it.type_name == categoryName }
        if (hit == null) {
            hit = classes.firstOrNull { c -> aliases.any { it == c.type_name } }
        }
        if (hit == null) {
            hit = classes.firstOrNull { c ->
                aliases.any { a -> c.type_name.contains(a) || a.contains(c.type_name) }
            }
        }
        if (hit == null) {
            noteOutcome(source.key, HealthSignal.SuccessNoData)
            return null
        }
        noteOutcome(source.key, HealthSignal.Ok)

        val ids = ArrayList<Int>()
        ids += hit.type_id
        for (c in classes) {
            if (c.type_pid != null && c.type_pid == hit.type_id && c.type_id != hit.type_id) {
                ids += c.type_id
            }
        }
        return TypeIdMap(source, hit.type_id, ids)
    }

    /**
     * 按分类名在多源中分层并发查找匹配的 `type_id`；层间采用流水线推进，某层首个命中即并发启动下一层，命中数达到 [warmupCount] 时提前返回。
     *
     * @param onMapped 每命中一个映射即在解析协程内回调，供 [fetchByCategory] 提前拉取列表，须保持轻量
     */
    suspend fun resolveTypeIds(
        sources: List<CmsSource>,
        categoryName: String,
        warmupCount: Int = 3,
        /** 解析预算截止时刻（已有至少一条映射时生效）。到点即用已解析到的映射收口 */
        deadlineMs: Long = Long.MAX_VALUE,
        /** 无进展兜底：一条映射都没拿到时的硬截止。防止全挂时无限等 */
        noProgressDeadlineMs: Long = Long.MAX_VALUE,
        onMapped: ((TypeIdMap) -> Unit)? = null,
    ): List<TypeIdMap> = coroutineScope {
        val enabled = sources.filter { isSourceEnabled(it) && it.caps.category }
        val tiers = ArrayList<MutableList<CmsSource>>()
        for (s in enabled) {
            val t = s.tier
            while (tiers.size < t) tiers.add(ArrayList())
            tiers[t - 1].add(s)
        }
        val aliases = CmsSources.CATEGORY_ALIAS[categoryName] ?: listOf(categoryName)
        val out = ArrayList<TypeIdMap>()

        val running = ArrayList<Deferred<TypeIdMap?>>()
        var tierIdx = 0
        try {
            while (true) {
                if (tierIdx < tiers.size && (out.isNotEmpty() || running.isEmpty())) {
                    val ordered = tiers[tierIdx].sortedWith(
                        compareByDescending<CmsSource> { healthOf(it.key)?.score ?: 0 }
                            .thenBy { it.speed }
                    )
                    val tierCtx = if (out.isNotEmpty()) NetPriority.Background else kotlin.coroutines.EmptyCoroutineContext
                    for (s in ordered) {
                        running += async(tierCtx) { resolveOne(s, categoryName, aliases) }
                    }
                    tierIdx++
                }
                if (running.isEmpty() || out.size >= warmupCount) break

                val cut = if (out.isEmpty()) noProgressDeadlineMs else deadlineMs
                val left = cut - Clock.nowMs()
                if (left <= 0) break

                val timedOut = withTimeoutOrNull(left) {
                    select<Boolean> {
                        running.forEach { d ->
                            d.onAwait { r ->
                                if (r != null) {
                                    out += r
                                    onMapped?.invoke(r)
                                }
                                true
                            }
                        }
                    }
                    false
                } ?: true
                running.removeAll { it.isCompleted }
                if (timedOut) break
            }
        } finally {
            if (out.size >= warmupCount) {
                for (d in running) d.cancel()
            }
        }
        out
    }

    /**
     * 按分类从多源聚合列表，采用「映射 → 列表」全流水线执行。
     * 先走内存与磁盘双层分类缓存并合并在途请求，[resolveTypeIds] 首个映射命中即投递拉取任务、后续增量并入，同时在后台补齐其余层级映射。
     */
    suspend fun fetchByCategory(
        sources: List<CmsSource>,
        categoryName: String,
        page: Int,
        /** 首批（够填满首屏）就绪立即回调，用于「先给内容、再补完整」 */
        onFirstBatch: ((List<VideoItem>) -> Unit)? = null,
        /** 本次聚合的起点（ms）。默认现在，供调用方把解析阶段也算进预算 */
        startedAtMs: Long = Clock.nowMs(),
    ): FetchResult {
        val clock = PageClock(startedAtMs)

        val queue = ArrayDeque<SubTypeTask>()
        var resolveDone = false
        var everMapped = false
        val progressLock = PlatformLock()

        categoryWarmupJob?.cancel()
        categoryWarmupJob = bgScope.launch(NetPriority.Background) {
            kotlinx.coroutines.delay(categoryWarmupDelayMsForTest)
            runCatching { resolveTypeIds(sources, categoryName, 999) }
        }

        return coroutineScope {
            val resolver = async {
                try {
                    resolveTypeIds(
                        sources, categoryName, 3,
                        deadlineMs = startedAtMs + PageBudget.TYPE_RESOLVE_BUDGET_MS,
                        noProgressDeadlineMs = startedAtMs + 10_000,
                    ) { m ->
                        progressLock.withLock {
                            everMapped = true
                            for (id in m.subTypeIds) queue.add(SubTypeTask(m.source, id))
                        }
                    }
                } finally {
                    progressLock.withLock { resolveDone = true }
                }
            }

            val merged = ArrayList<VideoItem>()
            val seen = HashSet<String>()
            var pageCount = 1
            var srcName = ""
            var firstEmitted = false
            val gateLimit = ConcurrencyGate.OUTBOUND_LIMIT
            val running = ArrayList<Deferred<FetchResult>>()

            try {
                while (true) {
                    val pendingCount = progressLock.withLock { queue.size }
                    val window = ListBatch.windowFor(firstEmitted, gateLimit, pendingCount + running.size)
                    while (running.size < window) {
                        val t = progressLock.withLock { queue.removeFirstOrNull() } ?: break
                        val ctx = if (firstEmitted) NetPriority.Background else kotlin.coroutines.EmptyCoroutineContext
                        running += async(ctx) {
                            val r = fetchList(t.source, t.typeId, page)
                            noteOutcome(t.source.key, r.outcome.toHealthSignal())
                            r
                        }
                    }

                    if (running.isEmpty()) {
                        if (progressLock.withLock { resolveDone }) break
                        if (clock.remaining(Clock.nowMs()) <= 0) break
                        kotlinx.coroutines.delay(25)
                        continue
                    }

                    val left = clock.remaining(Clock.nowMs())
                    if (left <= 0) break

                    val r = withTimeoutOrNull(left) {
                        select<FetchResult> { running.forEach { d -> d.onAwait { it } } }
                    }
                    running.removeAll { it.isCompleted }
                    if (r == null) break

                    if (r.hasData) {
                        if (srcName.isEmpty()) srcName = r.sourceName
                        if (r.pageCount > pageCount) pageCount = r.pageCount
                        for (it in r.items) {
                            val k = TitleKey.ofRaw(it.vod_name, it.vod_year)
                            if (seen.contains(k)) continue
                            seen.add(k)
                            merged += it
                        }
                    }

                    if (onFirstBatch != null &&
                        ListBatch.shouldEmitFirstBatch(merged.size, firstEmitted)
                    ) {
                        firstEmitted = true
                        onFirstBatch(merged.toList())
                    }

                    val drained = progressLock.withLock { queue.isEmpty() }
                    if (ListBatch.shouldStop(merged.size, progressLock.withLock { queue.size }) &&
                        (progressLock.withLock { resolveDone } || drained)
                    ) break
                }
            } finally {
                for (d in running) d.cancel()
            }
            resolver.join()

            if (onFirstBatch != null && !firstEmitted && merged.isNotEmpty()) {
                firstEmitted = true
                onFirstBatch(merged.toList())
            }

            if (merged.isEmpty() && !progressLock.withLock { everMapped }) {
                return@coroutineScope FetchResult(
                    outcome = RequestOutcome.RequestFailed,
                    page = page,
                    err = "未找到「$categoryName」分类",
                )
            }

            val outcome =
                if (merged.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
            FetchResult(
                outcome = outcome, items = merged, page = page, pageCount = pageCount,
                total = merged.size, sourceName = srcName,
            )
        }
    }

    /** 一次子分类拉取任务（源 + 分类 id） */
    private data class SubTypeTask(val source: CmsSource, val typeId: Int)

    data class AltCandidate(
        val sourceKey: String,
        val vodId: Long,
        val vodName: String,
        val year: Int = 0,
    ) {
        fun yearFits(queryYear: Int): Boolean =
            queryYear <= 0 || year <= 0 || TitleKey.yearCompatible(queryYear, year)
    }

    private class AltWatcher(
        val currentSourceKey: String,
        val queryYear: Int,
        val onBatch: ((List<AltCandidate>) -> Unit)?,
        val onFinal: ((List<AltCandidate>) -> Unit)?,
    ) {
        var deliveredFirstAlt: Boolean = false
    }

    /**
     * 一次同名片名候选搜索航班。等待者、快照与最终结果全部由航班自身持有，
     * 避免平行 Map 在完成收口时读到已被清空的等待者列表。
     */
    private class AltFlight(
        val identity: String,
        val wholeKey: String,
        val title: TitleKey.AltTitle,
        val seq: Int,
        val sourceMap: Map<String, CmsSource>,
        val plan: List<TitleKey.AltQuery>,
    ) {
        val group: String = "alt:$seq"
        var published: List<AltCandidate> = emptyList()
        val publishedRank = HashMap<String, Int>()
        var cancelled: Boolean = false
        var finished: Boolean = false
        val probeCount = HashMap<String, Int>()
        val deadSources = HashSet<String>()
        val watchers = ArrayList<AltWatcher>()
        val jobs = ArrayList<Job>()
        val snapshotDeferred = CompletableDeferred<List<AltCandidate>>()
        val finalDeferred = CompletableDeferred<List<AltCandidate>>()
    }

    private data class AltCacheEntry(val year: Int, val list: List<AltCandidate>)

    private var altFlightSeq: Int = 0

    private fun recordAltSeed(sourceKey: String, items: List<VideoItem>) {
        if (items.isEmpty()) return
        altSearchLock.withLock {
            val list = altSeed[sourceKey] ?: ArrayList<AltCandidate>().also { altSeed[sourceKey] = it }
            for (item in items) {
                val year = TitleKey.yearOf(item)
                val dup = list.indexOfFirst { it.vodId == item.vod_id && it.year == year }
                if (dup >= 0) list.removeAt(dup)
                list += AltCandidate(sourceKey, item.vod_id, item.vod_name, year)
                bumpSeedAccessLocked(sourceKey, item.vod_id)
            }
            trimSeedsLocked()
        }
    }

    private fun bumpSeedAccessLocked(sourceKey: String, vodId: Long) {
        val key = sourceKey to vodId
        altSeedAccess.remove(key)
        altSeedAccess[key] = Unit
    }

    /** 每源 32 条、全局 512 条，按最近访问顺序淘汰最旧种子。 */
    private fun trimSeedsLocked() {
        for ((sourceKey, list) in altSeed.entries.toList()) {
            while (list.size > ALT_SEED_MAX) {
                val oldest = list.minByOrNull { c ->
                    altSeedAccess.keys.indexOfFirst { it.first == sourceKey && it.second == c.vodId }
                        .let { if (it < 0) Int.MAX_VALUE else it }
                } ?: break
                list.remove(oldest)
                altSeedAccess.remove(sourceKey to oldest.vodId)
            }
        }
        while (altSeed.values.sumOf { it.size } > ALT_SEED_GLOBAL_MAX) {
            val oldestKey = altSeedAccess.keys.firstOrNull() ?: break
            altSeedAccess.remove(oldestKey)
            val (sourceKey, vodId) = oldestKey
            altSeed[sourceKey]?.removeAll { it.vodId == vodId }
            if (altSeed[sourceKey]?.isEmpty() == true) altSeed.remove(sourceKey)
        }
    }

    /** 候选源优先级：可播性 > 健康 > tier > 单跳优先 > 健康分 > 人工 speed。 */
    private fun altCompare(a: CmsSource, b: CmsSource): Int {
        var c = (a.playGap != null).compareTo(b.playGap != null)
        if (c != 0) return c
        val aSusp =
            SourceHealthRules.stateOf(healthOf(a.key) ?: SourceHealthRules.newHealth(a.key)) ==
                SourceHealthRules.State.Suspicious
        val bSusp =
            SourceHealthRules.stateOf(healthOf(b.key) ?: SourceHealthRules.newHealth(b.key)) ==
                SourceHealthRules.State.Suspicious
        c = aSusp.compareTo(bSusp)
        if (c != 0) return c
        c = a.tier.compareTo(b.tier)
        if (c != 0) return c
        c = altHopRank(a).compareTo(altHopRank(b))
        if (c != 0) return c
        c = (healthOf(b.key)?.score ?: 0).compareTo(healthOf(a.key)?.score ?: 0)
        if (c != 0) return c
        return a.speed.compareTo(b.speed)
    }

    /** 0 = 标准单跳 CMS（Cms 协议 + 无镜像 + 无 WebRule），1 = 其它（多跳/HTML/鉴权/Mino/Juzhi/Guapi）。 */
    private fun altHopRank(s: CmsSource): Int =
        if (s.protocol == SourceProtocol.Cms && s.mirrors.isEmpty() && s.rule == null) 0 else 1

    /** 候选按其所属源排序，保证同一源的多条结果相邻。 */
    private fun altCandidateCompare(
        sourceMap: Map<String, CmsSource>,
        a: AltCandidate,
        b: AltCandidate,
    ): Int {
        val sa = sourceMap[a.sourceKey]
        val sb = sourceMap[b.sourceKey]
        if (sa == null || sb == null) {
            return (sa != null).compareTo(sb != null) * -1
        }
        return altCompare(sa, sb)
    }

    /** 必须在 [altSearchLock] 内调用：按 watcher 的当前源与查询年份裁剪投递视图。 */
    private fun deliveryLocked(w: AltWatcher, snapshot: List<AltCandidate>): List<AltCandidate>? {
        val view = if (w.queryYear > 0) snapshot.filter { it.yearFits(w.queryYear) } else snapshot
        if (view.isEmpty()) return null
        val hasOther = w.currentSourceKey.isEmpty() || view.any { it.sourceKey != w.currentSourceKey }
        if (!hasOther && !w.deliveredFirstAlt) return null
        w.deliveredFirstAlt = true
        return view
    }

    /** 按源替换候选（拒绝 rank 降级），再把 watcher 级视图投递出去。 */
    private suspend fun publishAlt(f: AltFlight, delta: List<AltCandidate>, rank: Int) {
        var deliveries: List<Pair<AltWatcher, List<AltCandidate>>> = emptyList()
        altSearchLock.withLock {
            if (f.cancelled || f.finished) return@withLock
            var changed = false
            for (c in delta) {
                val old = f.publishedRank[c.sourceKey]
                if (old != null && old <= rank) continue
                f.published = f.published.filterNot { it.sourceKey == c.sourceKey } + c
                f.publishedRank[c.sourceKey] = rank
                changed = true
            }
            if (!changed) return@withLock
            f.published = f.published.sortedWith { x, y -> altCandidateCompare(f.sourceMap, x, y) }
            deliveries = f.watchers.mapNotNull { w -> deliveryLocked(w, f.published)?.let { w to it } }
        }
        deliveries.forEach { (w, list) -> w.onBatch?.invoke(list) }
    }

    /** 幂等收口：快照与最终结果同时完成，避免快速结束的航班让调用方空等预算计时器。 */
    private suspend fun finishAlt(f: AltFlight) {
        var result: List<AltCandidate> = emptyList()
        var watchers: List<AltWatcher> = emptyList()
        var already = false
        altSearchLock.withLock {
            if (f.finished) {
                already = true
            } else {
                f.finished = true
                if (!f.cancelled && f.published.isNotEmpty()) {
                    val entry = AltCacheEntry(f.title.year, f.published)
                    altSearchCache[f.wholeKey] = entry
                    shareZeroYearCacheLocked(f, entry)
                }
                if (altFlights[f.wholeKey] === f) altFlights.remove(f.wholeKey)
                watchers = f.watchers.toList()
                f.watchers.clear()
                result = f.published
            }
        }
        if (already) return
        f.snapshotDeferred.complete(result)
        f.finalDeferred.complete(result)
        watchers.forEach { w ->
            val view = if (w.queryYear > 0) result.filter { it.yearFits(w.queryYear) } else result
            w.onFinal?.invoke(view)
        }
    }

    /** 已知年份结果可供未知年份查询复用；多版本并存时不得污染 y0 桶。 */
    private fun shareZeroYearCacheLocked(f: AltFlight, entry: AltCacheEntry) {
        if (f.title.year <= 0) return
        val y0Key = TitleKey.altFlightKey(f.identity, 0)
        if (y0Key == f.wholeKey) return
        val known = altSearchCache.keys.filter {
            it.startsWith(f.identity + "\u0001") && !it.endsWith("\u0001y0")
        }
        if (known.isEmpty() || known.singleOrNull() == f.wholeKey) {
            altSearchCache[y0Key] = AltCacheEntry(0, entry.list)
        }
    }

    /** 取消 identity 不在 [keepIdentities] 内的所有航班（null 表示全部取消）。 */
    suspend fun releaseAltSearch(keepIdentities: Set<String>? = null) {
        val keep = keepIdentities ?: emptySet()
        val victims = altSearchLock.withLock {
            val list = altFlights.values.filter { it.identity !in keep }
            list.forEach {
                it.cancelled = true
                altFlights.remove(it.wholeKey)
            }
            list
        }
        for (f in victims) {
            altSearchLock.withLock { f.jobs.toList() }.forEach { it.cancel() }
            ConcurrencyGate.outbound.cancelQueued(f.group)
            finishAlt(f)
        }
        lastBridgeGroup?.let {
            ConcurrencyGate.outbound.cancelQueued(it)
            lastBridgeGroup = null
        }
    }

    /** 进入候选搜索时丢弃桥接搜索遗留的排队与会话内预热任务。 */
    suspend fun cancelBridgeSearch() {
        lastBridgeGroup?.let {
            ConcurrencyGate.outbound.cancelQueued(it)
            lastBridgeGroup = null
        }
        categoryWarmupJob?.cancel()
    }

    /** 精确桶优先；已知年可读 y0 桶，未知年只复用唯一的已知年桶。 */
    private fun lookupCacheLocked(identity: String, year: Int): AltCacheEntry? {
        val prefix = "$identity\u0001"
        val known = altSearchCache.filterKeys { it.startsWith(prefix) && !it.endsWith("\u0001y0") }
        if (year > 0) {
            altSearchCache[TitleKey.altFlightKey(identity, year)]?.let { return it }
            val zero = altSearchCache[TitleKey.altFlightKey(identity, 0)] ?: return null
            val filtered = zero.list.filter { it.yearFits(year) }
            return if (filtered.isEmpty()) null else AltCacheEntry(0, filtered)
        }
        if (known.size > 1) return null
        altSearchCache[TitleKey.altFlightKey(identity, 0)]?.let { return it }
        return if (known.size == 1) known.values.first() else null
    }

    private fun lookupFlightLocked(identity: String, year: Int): AltFlight? {
        altFlights[TitleKey.altFlightKey(identity, year)]?.let { return it }
        val candidates =
            altFlights.values.filter { it.identity == identity && !it.finished && !it.cancelled }
        return when {
            year > 0 -> candidates.firstOrNull { it.title.year <= 0 }
            else -> candidates.singleOrNull { it.title.year > 0 }
        }
    }

    private fun seedCandidatesLocked(f: AltFlight): List<AltCandidate> {
        val baseQuery = TitleKey.AltQuery(f.title.base, TitleKey.AltQueryKind.BASE, f.title)
        val out = ArrayList<AltCandidate>()
        for (s in f.sourceMap.values) {
            if (!isSourceEnabled(s) || !s.caps.search || !s.caps.detail) continue
            val seed = altSeed[s.key]?.lastOrNull { c ->
                c.yearFits(f.title.year) &&
                    TitleKey.altIdentity(c.vodName, c.year) == f.identity &&
                    TitleKey.matchRank(baseQuery, c.vodName, c.year) != null
            } ?: continue
            bumpSeedAccessLocked(seed.sourceKey, seed.vodId)
            out += seed
        }
        return out.distinctBy { it.sourceKey }
    }

    /**
     * 单源按查询计划逐条回退：命中 rank 0/1 即停；命中 rank 2 时继续尝试，直到出现更好的结果；
     * 网络/HTTP 失败视为死源并停止，合法空结果继续下一条查询。
     */
    private enum class ProbeOutcome { HIT, MISS, TIMEOUT, ERROR }

    /** 单源按查询计划顺序回退：HIT/MISS 继续，超时/网络失败即判死并停止该源。 */
    private suspend fun probeSourceChain(
        f: AltFlight,
        source: CmsSource,
        hardDeadlineMs: Long,
        gate: Semaphore,
    ) {
        for (q in f.plan) {
            if (f.cancelled || f.finished || !currentCoroutineContext().isActive) return
            if (nowMsForTest() >= hardDeadlineMs) return
            val published = altSearchLock.withLock { f.publishedRank[source.key] }
            if (published != null && published <= 1) return
            val probes = altSearchLock.withLock { f.probeCount[source.key] ?: 0 }
            if (probes >= TitleKey.ALT_MAX_PROBES_PER_SOURCE) return
            when (probeAltSource(f, source, q, hardDeadlineMs, gate)) {
                ProbeOutcome.HIT -> {
                    val rank = altSearchLock.withLock { f.publishedRank[source.key] }
                    if (rank != null && rank <= 1) return
                }
                ProbeOutcome.MISS -> Unit
                ProbeOutcome.TIMEOUT, ProbeOutcome.ERROR -> {
                    altSearchLock.withLock { f.deadSources += source.key }
                    return
                }
            }
        }
    }

    /** 单条查询：并发闸门排队不计入单源超时预算。 */
    private suspend fun probeAltSource(
        f: AltFlight,
        source: CmsSource,
        q: TitleKey.AltQuery,
        hardDeadlineMs: Long,
        gate: Semaphore,
    ): ProbeOutcome {
        val remaining = hardDeadlineMs - nowMsForTest()
        if (remaining <= 0) return ProbeOutcome.TIMEOUT
        val budget = minOf(
            altSingleSourceTimeoutMsForTest ?: ALT_SINGLE_SOURCE_TIMEOUT_MS,
            remaining,
        )
        altSearchLock.withLock {
            f.probeCount[source.key] = (f.probeCount[source.key] ?: 0) + 1
        }
        val result = gate.withPermit {
            withTimeoutOrNull(budget) {
                try {
                    searchForTest?.invoke(source, q.text, true) ?: search(source, q.text, quick = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
        if (result == null) {
            noteOutcome(source.key, HealthSignal.Failed)
            return ProbeOutcome.TIMEOUT
        }
        if (!(result.outcome == RequestOutcome.RequestFailed && result.err == "cancelled")) {
            noteOutcome(source.key, result.outcome.toHealthSignal())
        }
        if (result.outcome == RequestOutcome.RequestFailed) return ProbeOutcome.ERROR
        if (!result.hasData) return ProbeOutcome.MISS

        val best = bestAltCandidate(result.items, q, source.key) ?: return ProbeOutcome.MISS
        publishAlt(f, listOf(best.second), best.first)
        return ProbeOutcome.HIT
    }

    private fun bestAltCandidate(
        items: List<VideoItem>,
        q: TitleKey.AltQuery,
        sourceKey: String,
    ): Pair<Int, AltCandidate>? {
        var best: Pair<Int, AltCandidate>? = null
        for (item in items) {
            if (!q.title.trailerLike && TitleKey.looksLikeTrailer(item.vod_name)) continue
            val year = TitleKey.yearOf(item)
            val rank = TitleKey.matchRank(q, item.vod_name, year) ?: continue
            val candidate = AltCandidate(sourceKey, item.vod_id, item.vod_name, year)
            if (best == null || rank < best.first) best = rank to candidate
            if (rank == 0) break
        }
        return best
    }

    private suspend fun dispatchAltFlight(f: AltFlight) {
        val hardDeadline = altHardDeadlineMsForTest ?: ALT_HARD_DEADLINE_MS
        val budgetMs = minOf(altBudgetMsForTest ?: PageBudget.ALT_SOURCES_BUDGET_MS, hardDeadline)
        val budgetJob = altScope.launch {
            delay(budgetMs)
            val snap = altSearchLock.withLock { f.published.toList() }
            f.snapshotDeferred.complete(snap)
        }
        val hardDeadlineMs = nowMsForTest() + hardDeadline
        val seeded = altSearchLock.withLock { f.publishedRank.keys.toSet() }
        val targets = f.sourceMap.values
            .filter { it.key !in seeded && isSourceEnabled(it) && it.caps.search && it.caps.detail }
            .sortedWith(::altCompare)
        val gate = Semaphore(ConcurrencyGate.outbound.getBackgroundLimit().coerceAtLeast(1))
        val tasks = targets.map { s ->
            altScope.async(NetPriority.Background + NetRequestGroup(f.group)) {
                probeSourceChain(f, s, hardDeadlineMs, gate)
            }
        }
        altSearchLock.withLock { f.jobs += tasks }
        try {
            withTimeoutOrNull((hardDeadlineMs - nowMsForTest()).coerceAtLeast(1L)) {
                tasks.awaitAll()
            }
        } finally {
            budgetJob.cancel()
            finishAlt(f)
        }
    }

    /**
     * 跨源搜索同名影片候选列表，按源速排序用于自动换线；结果包含当前源本身以便界面保留选中态，由调用方自行剔除。
     *
     * @param onBatch 搜索过程中分批上屏回调（含预算到期时的阶段快照）
     * @param onFinal 全部源执行完成后的最终结果回调（可能为空），用于换源或不可播的最终判定；可能运行于 [altScope]，回调内需自行切回宿主线程
     */
    suspend fun findAltSources(
        sources: List<CmsSource>,
        currentSourceKey: String,
        title: String,
        year: Int = 0,
        onBatch: ((List<AltCandidate>) -> Unit)? = null,
        onFinal: ((List<AltCandidate>) -> Unit)? = null,
    ): List<AltCandidate> {
        val t = TitleKey.altTitle(title, year)
        val identity = TitleKey.altIdentity(title, year)
        val plan = TitleKey.altQueryPlan(title, year)
        if (identity == null || plan.isEmpty()) {
            onFinal?.invoke(emptyList())
            return emptyList()
        }
        cancelBridgeSearch()
        val wholeKey = TitleKey.altFlightKey(identity, t.year)
        val watcher = AltWatcher(currentSourceKey, t.year, onBatch, onFinal)
        val enabled = sources
            .filter { isSourceEnabled(it) && it.caps.search && it.caps.detail }
            .associateBy { it.key }

        var cached: AltCacheEntry? = null
        var joined: AltFlight? = null
        var pending: List<AltCandidate>? = null
        var owner: AltFlight? = null
        altSearchLock.withLock {
            val hit = lookupCacheLocked(identity, t.year)
            if (hit != null && TitleKey.yearCompatible(t.year, hit.year)) {
                cached = hit
                return@withLock
            }
            val existing = lookupFlightLocked(identity, t.year)
            if (existing != null) {
                existing.watchers += watcher
                joined = existing
                pending = deliveryLocked(watcher, existing.published)
                return@withLock
            }
            val created = AltFlight(identity, wholeKey, t, altFlightSeq++, enabled, plan)
            altFlights[wholeKey] = created
            created.watchers += watcher
            owner = created
        }

        cached?.let { entry ->
            val list = entry.list
            if (list.isNotEmpty()) altScope.launch { onBatch?.invoke(list) }
            onFinal?.invoke(list)
            return list
        }

        val budgetMs = minOf(
            altBudgetMsForTest ?: PageBudget.ALT_SOURCES_BUDGET_MS,
            altHardDeadlineMsForTest ?: ALT_HARD_DEADLINE_MS,
        )
        val first = joined ?: owner ?: return emptyList()
        pending?.let { if (it.isNotEmpty()) onBatch?.invoke(it) }
        owner?.let { f ->
            val seeds = altSearchLock.withLock { seedCandidatesLocked(f) }
            if (seeds.isNotEmpty()) {
                publishAlt(f, seeds, 1)
            }
            val job = altScope.launch { dispatchAltFlight(f) }
            altSearchLock.withLock { f.jobs += job }
        }
        val snapshot = withTimeoutOrNull(budgetMs + 200L) { first.snapshotDeferred.await() }
            ?: altSearchLock.withLock { first.published }
        return if (t.year > 0) snapshot.filter { it.yearFits(t.year) } else snapshot
    }

    /**
     * 等待跨源候选搜索「全部源跑完」的最终结果，供调用方在判定不可播或换源前获取确定结论。
     * 已有缓存立即返回，搜索在途中则挂起等待 [findAltSources] 的全量结束；若本轮未在运行且超时则返回 `null`，返回空列表表示全部源均无候选。
     */
    suspend fun awaitCompleteAltSources(
        title: String,
        timeoutMs: Long = PageBudget.ALT_SOURCES_BUDGET_MS * 3,
        year: Int = 0,
    ): List<AltCandidate>? {
        val t = TitleKey.altTitle(title, year)
        val identity = TitleKey.altIdentity(title, year) ?: return null
        altSearchLock.withLock { lookupCacheLocked(identity, t.year) }?.let { entry ->
            if (TitleKey.yearCompatible(t.year, entry.year)) {
                return if (t.year > 0) entry.list.filter { it.yearFits(t.year) } else entry.list
            }
        }
        val flight = altSearchLock.withLock { lookupFlightLocked(identity, t.year) } ?: return null
        val result = withTimeoutOrNull(timeoutMs) { flight.finalDeferred.await() } ?: return null
        return if (t.year > 0) result.filter { it.yearFits(t.year) } else result
    }

    /**
     * 跨源换线：取候选源详情，返回指定集数的播放地址（集数越界回退第 1 集）。
     *
     * token 型源在此一并换取最终地址，调用方不再关心协议差异。
     */
    suspend fun fetchAltPlayUrl(source: CmsSource, vodId: Long, epIndex: Int = 0): String {
        val it = fetchDetail(source, vodId) ?: return ""
        val playUrl = it.vod_play_url ?: return ""
        if (playUrl.isEmpty()) return ""

        val fromNames = (it.vod_play_from ?: "").split("$$$")
        val groups = playUrl.split("$$$")
        var token = ""
        var lineFrom = ""
        for (g in groups.indices) {
            val eps = groups[g].split("#")
            val idx = if (epIndex > 0 && epIndex < eps.size) epIndex else 0
            val part = eps.getOrElse(idx) { "" }
            val cut = part.indexOf('$')
            if (cut > 0) {
                token = part.substring(cut + 1)
                lineFrom = fromNames.getOrElse(g) { "" }
                break
            }
        }
        if (token.isEmpty()) return ""
        return resolveSourcePlay(source, vodId, token, lineFrom).url
    }

    /** 供页面取源清单 */
    fun allSources(): List<CmsSource> = CmsSources.ALL
}

/** 分类 → type_id 映射项（含子分类） */
data class TypeIdMap(
    val source: CmsSource,
    /** 顶级分类 id（保留用于日志/调试） */
    val typeId: Int,
    /** 顶级 + 全部子分类 id，逐个拉取后合并 */
    val subTypeIds: List<Int>,
)

private class DedupAccumulator {
    private val items = ArrayList<VideoItem>()
    private val indexByKey = HashMap<String, Int>()
    private val ranks = ArrayList<Int>()
    var revision = 0L
        private set
    val isEmpty: Boolean get() = items.isEmpty()

    fun ingest(incoming: List<VideoItem>, source: CmsSource): Boolean {
        var changed = false
        for (item in incoming) {
            val key = TitleKey.of(item.vod_name, TitleKey.yearOf(item))
            val rank = ingestRank(item, source)
            val index = indexByKey[key]
            if (index == null) {
                indexByKey[key] = items.size
                items.add(item)
                ranks.add(rank)
            } else if (rank < ranks[index]) {
                items[index] = carryDisplayMetadata(items[index], item)
                ranks[index] = rank
            } else {
                continue
            }
            changed = true
        }
        if (changed) revision++
        return changed
    }

    fun snapshot(): ArrayList<VideoItem> = ArrayList(items)

    private fun ingestRank(item: VideoItem, source: CmsSource): Int = when {
        source.playGap != null -> 2
        !item.vod_play_url.isNullOrBlank() -> 0
        source.caps.detail -> 1
        else -> 2
    }

    private fun carryDisplayMetadata(old: VideoItem, winner: VideoItem): VideoItem = winner.copy(
        vod_pic = winner.vod_pic.ifBlank { old.vod_pic },
        vod_pic_land = winner.vod_pic_land.ifBlank { old.vod_pic_land },
        vod_subtitle = winner.vod_subtitle.ifBlank { old.vod_subtitle },
        vod_rating = winner.vod_rating.ifBlank { old.vod_rating },
        vod_genre = winner.vod_genre.ifBlank { old.vod_genre },
        vod_badge = winner.vod_badge.ifBlank { old.vod_badge },
        vod_remarks = winner.vod_remarks?.takeIf { it.isNotBlank() } ?: old.vod_remarks,
        vod_area = winner.vod_area?.takeIf { it.isNotBlank() } ?: old.vod_area,
        vod_lang = winner.vod_lang?.takeIf { it.isNotBlank() } ?: old.vod_lang,
        vod_actor = winner.vod_actor?.takeIf { it.isNotBlank() } ?: old.vod_actor,
        vod_director = winner.vod_director?.takeIf { it.isNotBlank() } ?: old.vod_director,
        vod_content = winner.vod_content?.takeIf { it.isNotBlank() } ?: old.vod_content,
        type_name = winner.type_name?.takeIf { it.isNotBlank() } ?: old.type_name,
    )
}

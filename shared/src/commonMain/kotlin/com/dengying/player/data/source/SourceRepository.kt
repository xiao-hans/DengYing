package com.dengying.player.data.source

import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.net.NetPriority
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
        internal var nowMsForTest: () -> Long = { Clock.nowMs() }
        internal var searchForTest: (suspend (CmsSource, String, Boolean) -> FetchResult)? = null
        internal var onExpandForTest: (() -> Unit)? = null
        internal var fetchClassesForTest: (suspend (CmsSource) -> List<CmsClass>)? = null
        internal var fetchListForTest: (suspend (CmsSource, Int?, Int) -> FetchResult)? = null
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
    suspend fun fetchDetail(source: CmsSource, vodId: Long, vodUri: String = ""): VideoItem? =
        when (source.protocol) {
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

        val merged = ArrayList<VideoItem>()
        val seen = HashSet<String>()
        val mergedLock = PlatformLock()
        var lastNotified = 0
        fun publish(force: Boolean = false) {
            val snap = mergedLock.withLock {
                if (merged.isEmpty() || (!force && merged.size == lastNotified)) {
                    null
                } else {
                    lastNotified = merged.size
                    ArrayList(merged)
                }
            }
            if (snap != null) onPartial?.invoke(SearchRelevance.rank(snap, keyword))
        }
        val clock = PageClock(Clock.nowMs())
        val timeoutMs = clock.remaining(Clock.nowMs())

        val tasks = enabled.map { s ->
            scope.async {
                val r = try {
                    search(s, keyword)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FetchResult(RequestOutcome.RequestFailed, sourceName = s.name)
                }
                noteOutcome(s.key, r.outcome.toHealthSignal())

                if (session != searchSessionSeq) return@async

                val added = mergedLock.withLock {
                    var n = 0
                    if (r.hasData) {
                        for (it in r.items) {
                            val k = TitleKey.ofRaw(it.vod_name, it.vod_year)
                            if (seen.contains(k)) continue
                            seen.add(k)
                            merged.add(it)
                            n++
                        }
                    }
                    n
                }
                if (added > 0) publish()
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
        val snapshot = mergedLock.withLock { ArrayList(merged) }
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
        val orderIndex = HOME_BRIDGE_FIRST_WAVE_ORDER.withIndex().associate { (i, key) -> key to i }
        val firstWave = enabled
            .filter { it.key in firstWaveKeys }
            .sortedBy { orderIndex[it.key] ?: Int.MAX_VALUE }
        val lateWave = enabled.filter { it.key !in firstWaveKeys }
        val clock = PageClock(nowMsForTest())
        val merged = ArrayList<VideoItem>()
        val seen = HashSet<String>()
        val mergedLock = PlatformLock()
        var lastNotified = 0
        fun publish(force: Boolean = false) {
            val snap = mergedLock.withLock {
                if (merged.isEmpty() || (!force && merged.size == lastNotified)) {
                    null
                } else {
                    lastNotified = merged.size
                    SearchRelevance.rank(ArrayList(merged), keyword)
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
            val added = mergedLock.withLock {
                var n = 0
                for (item in result.items) {
                    val key = TitleKey.ofRaw(item.vod_name, item.vod_year)
                    if (!seen.add(key)) continue
                    merged.add(item)
                    n++
                }
                n
            }
            if (added > 0) publish()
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
        val snapshot = mergedLock.withLock { ArrayList(merged) }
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
     * 跨源候选搜索的进程级缓存（归一化片名到候选列表），供详情页预取与播放链兜底复用。
     * 仅在搜索结果非空时写入缓存，失败或空结果下次重新搜索。
     */
    private val altSearchCache = HashMap<String, List<AltCandidate>>()
    private val inflightAlt = HashMap<String, Deferred<List<AltCandidate>>>()
    private val altSearchLock = PlatformLock()

    /**
     * 跨源搜索「全部源跑完」的一次性等待者表（按归一化片名索引）。
     * 因预算到期仅返回快照，用于判定最终是否无可用线路时通过一次性 [CompletableDeferred] 等待全量结束并在完成后摘牌。
     */
    private val altFinalWaiters = HashMap<String, CompletableDeferred<List<AltCandidate>>>()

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
    )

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
        onBatch: ((List<AltCandidate>) -> Unit)? = null,
        onFinal: ((List<AltCandidate>) -> Unit)? = null,
    ): List<AltCandidate> {
        val norm = title.replace(Regex("[（(].*?[)）]"), "").trim()
        if (norm.isEmpty()) return emptyList()
        categoryWarmupJob?.cancel()

        fun finishFinal(list: List<AltCandidate>) {
            onFinal?.invoke(list)
            altSearchLock.withLock { altFinalWaiters.remove(norm) }?.complete(list)
        }
        altSearchLock.withLock { altSearchCache[norm] }?.let { cached ->
            if (cached.isNotEmpty()) onBatch?.invoke(cached)
            finishFinal(cached)
            return cached
        }
        altSearchLock.withLock { inflightAlt[norm] }?.let { shared ->
            val result = runCatching { shared.await() }.getOrDefault(emptyList())
            if (result.isNotEmpty()) onBatch?.invoke(result)
            altSearchLock.withLock { altSearchCache[norm] }?.let {
                finishFinal(it)
                return it
            }
            val mine = CompletableDeferred<List<AltCandidate>>()
            val waiter = altSearchLock.withLock {
                altFinalWaiters[norm] ?: mine.also { altFinalWaiters[norm] = it }
            }
            val full = withTimeoutOrNull(PageBudget.ALT_SOURCES_BUDGET_MS * 2) { waiter.await() }
            if (full == null) {
                altSearchLock.withLock { if (altFinalWaiters[norm] === waiter) altFinalWaiters.remove(norm) }
                finishFinal(result)
                return result
            }
            if (full.isNotEmpty() && full.size != result.size) onBatch?.invoke(full)
            finishFinal(full)
            return full
        }
        return coroutineScope {
            val task = altScope.async {

            val variants = LinkedHashSet<String>()
            variants.add(norm)
            val stripped = norm.replace(Regex("[·・!！:：、,，]"), " ")
                .replace(Regex("\\s+"), " ").trim()
            if (stripped.isNotEmpty() && stripped != norm) variants.add(stripped)
            val main = norm.substringBefore('·').trim()
            if (main.length >= 2 && !variants.contains(main)) variants.add(main)

            fun cleanForMatch(s: String) =
                s.replace(Regex("[·・!！:：、,，\\s]"), "")

            suspend fun searchRound(q: String): Pair<ArrayList<AltCandidate>, Boolean> {
                val out = ArrayList<AltCandidate>()
                val seenSrc = HashSet<String>()
                val outLock = PlatformLock()
                var lastNotified = 0
                fun publish(force: Boolean = false) {
                    val snap = outLock.withLock {
                        val firstAltReady =
                            lastNotified == 0 &&
                                (currentSourceKey.isEmpty() || out.any { it.sourceKey != currentSourceKey })
                        if (out.isEmpty() || (!force && !firstAltReady && out.size - lastNotified < ALT_BATCH_NOTIFY_SIZE)) {
                            null
                        } else {
                            lastNotified = out.size
                            out.toList()
                        }
                    }
                    if (snap != null) onBatch?.invoke(snap)
                }
                val enabled = sources
                    .filter {
                        isSourceEnabled(it) && it.caps.search && it.caps.detail
                    }
                    .sortedWith(compareBy<CmsSource> { it.tier }.thenBy { it.speed })

                val tasks = enabled.map { s ->
                    altScope.async(NetPriority.Background) {
                        val r = try {
                            searchForTest?.invoke(s, q, true) ?: search(s, q, quick = true)
                        } catch (e: Exception) {
                            return@async
                        }
                        if (!r.hasData) return@async

                        var best: VideoItem? = null
                        val qClean = cleanForMatch(q)
                        for (it in r.items) {
                            val n = it.vod_name.replace(Regex("[（(].*?[)）]"), "").trim()
                            if (n == q || cleanForMatch(n) == qClean) {
                                best = it
                                break
                            }
                            val nClean = cleanForMatch(n)
                            if (best == null && (
                                n.startsWith(q) || q.startsWith(n) ||
                                    nClean.startsWith(qClean) || qClean.startsWith(nClean)
                                )
                            ) best = it
                        }
                        if (best != null) {
                            val added = outLock.withLock {
                                if (!seenSrc.add(s.key)) false else {
                                    out += AltCandidate(s.key, best.vod_id, best.vod_name)
                                    true
                                }
                            }
                            if (added) publish()
                        }
                    }
                }
                val completed = withTimeoutOrNull(PageBudget.ALT_SOURCES_BUDGET_MS) {
                    tasks.awaitAll()
                } != null
                publish(force = true)
                val snapshot = outLock.withLock { ArrayList(out) }
                if (!completed) {
                    altScope.launch {
                        runCatching { tasks.awaitAll() }
                        publish(force = true)
                        val full = outLock.withLock { ArrayList(out) }
                        if (full.isNotEmpty()) {
                            altSearchLock.withLock { altSearchCache[norm] = full }
                        }
                        finishFinal(full)
                    }
                }
                return snapshot to completed
            }

            var out = ArrayList<AltCandidate>()
            var complete = false
            for (q in variants) {
                val (round, done) = searchRound(q)
                out = round
                complete = done
                if (out.isNotEmpty() || !done) break
            }
            if (complete) {
                if (out.isNotEmpty()) {
                    altSearchLock.withLock { altSearchCache[norm] = out.toList() }
                }
                finishFinal(out.toList())
            }
            out
            }
            altSearchLock.withLock { inflightAlt[norm] = task }
            task.invokeOnCompletion { altSearchLock.withLock { inflightAlt.remove(norm) } }
            task.await()
        }
    }

    /**
     * 等待跨源候选搜索「全部源跑完」的最终结果，供调用方在判定不可播或换源前获取确定结论。
     * 已有缓存立即返回，搜索在途中则挂起等待 [findAltSources] 的全量结束；若本轮未在运行且超时则返回 `null`，返回空列表表示全部源均无候选。
     */
    suspend fun awaitCompleteAltSources(
        title: String,
        timeoutMs: Long = PageBudget.ALT_SOURCES_BUDGET_MS * 3,
    ): List<AltCandidate>? {
        val norm = title.replace(Regex("[（(].*?[)）]"), "").trim()
        if (norm.isEmpty()) return null
        altSearchLock.withLock { altSearchCache[norm] }?.let { return it }
        val mine = CompletableDeferred<List<AltCandidate>>()
        val waiter = altSearchLock.withLock { altFinalWaiters[norm] ?: mine.also { altFinalWaiters[norm] = it } }
        val res = withTimeoutOrNull(timeoutMs) { waiter.await() }
        if (res == null) {
            altSearchLock.withLock { if (altFinalWaiters[norm] === waiter) altFinalWaiters.remove(norm) }
        }
        return res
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

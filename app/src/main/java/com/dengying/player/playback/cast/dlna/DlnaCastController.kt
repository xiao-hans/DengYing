package com.dengying.player.playback.cast.dlna

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.dengying.player.domain.playback.CastUtil
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.CastDevice
import com.dengying.player.playback.cast.CastEvent
import com.dengying.player.playback.cast.CastMedia
import com.dengying.player.playback.cast.DisconnectCause
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 基于 DLNA / UPnP AVTransport 协议的 Android 投屏通道。
 *
 * 通过 SSDP 发现设备并解析描述后，使用 SOAP 指令控制播放并每 2 秒轮询 `GetTransportInfo`；失败经 [CastUtil.classifyCastFailure] 归类，收尾 Stop 经 [maySendFinalStop] 校验 [SessionStamp] 以避免误停同设备新会话。
 * 描述抓取运行于 [descExecutor]，控制与轮询运行于 [executor]，收尾 Stop 运行于 [controlExecutor]；[onDevices] 与 [onState] 一律切回主线程回调。
 */
class DlnaCastController(context: Context) : CastController {

    private val appContext: Context = context.applicationContext

    /** 一台已解析完描述、可以下发的设备。 */
    private data class ResolvedDevice(
        val id: String,
        val name: String,
        val controlUrl: String,
        val serviceType: String,
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 用于下发控制指令、轮询与设备发现的调度线程池。
     *
     * 支持在 [release] 关闭后按需重建，调用方通过 [ensureExecutor] 与 [submit] 避免在已关闭线程池上提交任务抛出 `RejectedExecutionException`。
     */
    @Volatile
    private var executor: ScheduledExecutorService = newExecutor()

    private val executorLock = Any()

    @Volatile
    private var discovery: DlnaDiscovery = DlnaDiscovery(executor) { responses -> onDiscovered(responses) }

    /**
     * 专用于抓取设备描述文件的后台守护单线程，与下发及握手线程池隔离以避免阻塞 `handOff`。
     *
     * 在 [release] 时关闭，所有提交点均通过 [ensureDescExecutor] 按需重建。
     */
    @Volatile
    private var descExecutor: ExecutorService = newDescExecutor()

    private val descLock = Any()

    /**
     * 专用于发送收尾 Stop 指令的常驻单线程，与下发线程池隔离以确保页面退出或 [release] 时 Stop 任务有序执行。
     *
     * 在 [release] 时关闭，所有提交点均通过 [ensureControl] 按需重建。
     */
    @Volatile
    private var controlExecutor: java.util.concurrent.ExecutorService = newControlExecutor()

    private val controlLock = Any()

    private val devices = ConcurrentHashMap<String, ResolvedDevice>()

    /** 已经发起过描述抓取的 LOCATION，避免重复 HTTP。 */
    private val fetching = HashSet<String>()

    @Volatile
    private var onDevices: ((List<CastDevice>) -> Unit)? = null

    @Volatile
    private var onState: ((CastEvent) -> Unit)? = null

    /** 令牌兜底序号（上层没给令牌时自己造一个，保证事件仍可区分会话）。 */
    private var tokenSeq = 0

    /**
     * 选中会话的不可变快照，封装 `epoch`、`token` 与目标设备。
     *
     * 异步收尾任务在提交时捕获该快照而非读取可变会话字段，用于精确区分不同会话并避免因令牌复用或状态中间态误停同一设备上的新会话。
     */
    private data class SessionStamp(
        val epoch: Long,
        val token: String,
        val device: ResolvedDevice,
    )

    /** [session] 的读写锁：写入/清空都要原子，代际判断才有意义。 */
    private val sessionLock = Any()

    /** 会话代际号，只增不减；每次「选中设备」推进一代。 */
    private val sessionEpoch = AtomicLong(0)

    /** 当前生效的会话快照；`null` 表示没有活动会话。 */
    @Volatile
    private var session: SessionStamp? = null

    /** 当前会话令牌；没有活动会话时为空串。 */
    private fun currentToken(): String = session?.token.orEmpty()

    /** 建立新会话：推进代际并原子替换快照，返回带代际的戳给在途任务捕获。 */
    private fun beginSession(device: ResolvedDevice, token: String): SessionStamp =
        synchronized(sessionLock) {
            val stamp = SessionStamp(sessionEpoch.incrementAndGet(), token, device)
            session = stamp
            stamp
        }

    /**
     * 结束当前会话，清空 [session] 快照并将 [sessionEpoch] 推进一代。
     *
     * @return 推进后的新代际号，供调用方在提交 Stop 任务时捕获以区分后续新会话。
     */
    private fun retireSession(): Long = synchronized(sessionLock) {
        session = null
        sessionEpoch.incrementAndGet()
    }

    /** 仅当 [stamp] 仍是当前会话时才清空（轮询发现远端已断开时用）。 */
    private fun retireSessionIf(stamp: SessionStamp): Boolean = synchronized(sessionLock) {
        if (session?.epoch != stamp.epoch) return false
        session = null
        sessionEpoch.incrementAndGet()
        true
    }

    /** 捕获时的快照是否仍是当前生效的会话（代际 + 令牌 + 设备三者都要对上）。 */
    private fun isCurrent(stamp: SessionStamp): Boolean {
        val cur = session ?: return false
        return cur.epoch == stamp.epoch &&
            cur.token == stamp.token &&
            cur.device.id == stamp.device.id
    }

    /**
     * 判断两个设备条目是否指向同一接收端。
     *
     * 除比较基于 SSDP `LOCATION` 的 `id` 外，还比对 AVTransport 的 `controlUrl`，以覆盖同一设备经不同网卡或 UUID 应答的场景。
     */
    private fun sameReceiver(a: ResolvedDevice, b: ResolvedDevice): Boolean =
        a.id == b.id || a.controlUrl == b.controlUrl

    /**
     * 判断收尾性 Stop 是否允许发出，校验 `capturedEpoch` 之后是否已有同一设备的新会话接管。
     *
     * 仅当当前仍在同一代际、当前无活跃会话、或新会话指向其他设备时返回 `true`；若新会话已接管同一接收端则返回 `false` 以防误停。
     * 入参均为提交任务时捕获的局部快照；判据求值至 [postSoap] 写入完成之间存在建连耗时窗口，并发切换时仍有极小概率出现竞争。
     */
    private fun maySendFinalStop(capturedEpoch: Long, device: ResolvedDevice): Boolean {
        if (sessionEpoch.get() == capturedEpoch) return true
        val cur = session ?: return true
        return !sameReceiver(cur.device, device)
    }

    /**
     * 在 [handOff] 各步骤间补发收尾 Stop。
     *
     * 仅当通过 [maySendFinalStop] 确认没有新会话接管同一接收端时才实际下发，判据仅依赖入参 [stamp] 快照。
     */
    private fun stopIfNobodyTookOver(stamp: SessionStamp, reason: String) {
        val device = stamp.device
        if (maySendFinalStop(stamp.epoch, device)) {
            runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
        } else {
            android.util.Log.w("DY/dlna", "$reason 的 Stop 放弃：同一台设备已被新会话接管")
        }
    }

    /** 在途下发任务；换设备 / 重新搜索时要能取消。 */
    @Volatile
    private var handOffFuture: java.util.concurrent.Future<*>? = null

    /** 取消标志：HTTP 阻塞读不一定响应中断，所以在每个步骤之间显式检查它。 */
    @Volatile
    private var handOffAborted = false

    /** 最近一次 Stop 任务，[release] 要等它落地再关线程池。 */
    @Volatile
    private var lastStopFuture: java.util.concurrent.Future<*>? = null

    @Volatile
    private var polling: ScheduledFuture<*>? = null

    private var pollFailures = 0

    /** 电视是否真正开始过播放：用来区分「起播前的 STOPPED」与「用户从电视端退出」。 */
    @Volatile
    private var everPlaying = false

    /**
     * 判断 DLNA 投屏通道是否可用：仅在连接 Wi-Fi 或以太网时返回 `true`。
     *
     * 蜂窝网络下无法进行局域网广播发现，故直接判定不可用；当前是否已发现设备由 [onDevices] 单独表达。
     */
    override fun isAvailable(): Boolean {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    override fun startDiscovery(
        onDevices: (List<CastDevice>) -> Unit,
        onState: (CastEvent) -> Unit,
    ) {
        this.onDevices = onDevices
        this.onState = onState
        ensureExecutor()
        devices.clear()
        synchronized(fetching) { fetching.clear() }
        android.util.Log.w("DY/dlna", "startDiscovery available=${isAvailable()}")
        discovery.stop()
        publishDevices()
        discovery.start()
    }

    override fun stopDiscovery() {
        discovery.stop()
    }

    override fun detach() {
        stopDiscovery()
        onDevices = null
        onState = null
    }

    override fun selectDevice(deviceId: String, sessionToken: String): Boolean {
        val device = devices[deviceId] ?: run {
            android.util.Log.w("DY/dlna", "selectDevice 未命中 $deviceId，已知=${devices.keys}")
            return false
        }
        abortPendingSession()
        val token = sessionToken.ifEmpty { "dlna#" + (++tokenSeq) }
        val stamp = beginSession(device, token)
        pollFailures = 0
        everPlaying = false
        mainHandler.post {
            if (isCurrent(stamp)) emit(CastEvent.Connected(token), token)
        }
        return true
    }

    override fun load(media: CastMedia): Boolean {
        val stamp = session ?: return false
        if (!CastUtil.isCastableUrl(media.url)) {
            emit(CastEvent.Failed(CastUtil.Stage.Precheck, hasAddress = false, sessionId = stamp.token))
            return false
        }
        handOffAborted = false
        val future = submit { handOff(stamp, media) }
        if (future == null) {
            emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true, sessionId = stamp.token))
            return false
        }
        handOffFuture = future
        return true
    }

    /**
     * 发送远端暂停与恢复控制指令。
     *
     * @return `true` 仅表示指令已异步提交至 [executor]，实际执行结果由后续状态轮询及 `CastEvent` 反映。
     */
    override fun pause(): Boolean = sendControl(DlnaSoap.Action.Pause) { type -> DlnaSoap.pause(type) }

    override fun resume(): Boolean = sendControl(DlnaSoap.Action.Play) { type -> DlnaSoap.play(type) }

    override fun seekTo(positionMs: Long): Boolean =
        sendControl(DlnaSoap.Action.Seek) { type -> DlnaSoap.seek(positionMs, type) }

    private fun sendControl(action: DlnaSoap.Action, build: (String) -> String): Boolean {
        val device = session?.device ?: return false
        val body = build(device.serviceType)
        submit { runCatching { postSoap(device, action, body) } }
        return true
    }

    override fun endSession() {
        val stamp = session
        val token = stamp?.token.orEmpty()
        stopPolling()
        val capturedEpoch = retireSession()
        everPlaying = false
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        val device = stamp?.device
        if (device == null) {
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated, token))
            return
        }
        lastStopFuture = ensureControl().submit {
            if (maySendFinalStop(capturedEpoch, device)) {
                runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
            } else {
                android.util.Log.w("DY/dlna", "endSession 的 Stop 放弃：同一台设备已被新会话接管")
            }
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated, token))
        }
    }

    override fun abortPendingSession() {
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        stopPolling()
        val stamp = session
        val device = stamp?.device
        val capturedEpoch = retireSession()
        everPlaying = false
        if (device != null) {
            lastStopFuture = ensureControl().submit {
                if (maySendFinalStop(capturedEpoch, device)) {
                    runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
                } else {
                    android.util.Log.w("DY/dlna", "abortPendingSession 的 Stop 放弃：同一台设备已被新会话接管")
                }
            }
        }
    }

    override fun release() {
        stopDiscovery()
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        stopPolling()
        val stamp = session
        val capturedEpoch = retireSession()
        everPlaying = false
        onDevices = null
        onState = null
        devices.clear()
        val stop = if (stamp != null) {
            val device = stamp.device
            ensureControl().submit {
                if (maySendFinalStop(capturedEpoch, device)) {
                    runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
                }
            }
        } else {
            lastStopFuture
        }
        runCatching { stop?.get(STOP_WAIT_MS, TimeUnit.MILLISECONDS) }
        executor.shutdownNow()
        descExecutor.shutdownNow()
        controlExecutor.shutdown()
    }

    private fun onDiscovered(responses: List<Ssdp.Response>) {
        for (response in responses) {
            val isNew = synchronized(fetching) { fetching.add(response.location) }
            if (!isNew) continue
            submitDesc { fetchDescription(response.location) }
        }
    }

    private fun fetchDescription(location: String) {
        val body = httpGet(location) ?: run {
            android.util.Log.w("DY/dlna", "desc GET 失败 $location")
            return
        }
        val parsed = DlnaDescription.parse(body, location) ?: run {
            android.util.Log.w("DY/dlna", "desc 解析失败 ${body.length}B $location")
            return
        }
        android.util.Log.w("DY/dlna", "desc ok name=${parsed.friendlyName} ctrl=${parsed.controlUrl}")
        val device = ResolvedDevice(
            id = location,
            name = parsed.friendlyName,
            controlUrl = parsed.controlUrl,
            serviceType = parsed.serviceType,
        )
        devices[device.id] = device
        publishDevices()
    }

    private fun publishDevices() {
        val list = devices.values
            .distinctBy { it.name to it.controlUrl }
            .sortedBy { it.name }
            .map { CastDevice(id = it.id, name = it.name) }
        android.util.Log.w("DY/dlna", "publishDevices count=${list.size} names=${list.map { it.name }}")
        post { onDevices?.invoke(list) }
    }

    private fun handOff(stamp: SessionStamp, media: CastMedia) {
        val device = stamp.device
        val token = stamp.token
        android.util.Log.w("DY/dlna", "handOff → ${device.name} url=${media.url} token=$token epoch=${stamp.epoch}")
        fun alive(): Boolean = !handOffAborted && isCurrent(stamp)
        val didl = DlnaSoap.didlLite(media.title, media.url, media.contentType)
        val setUri = postSoap(
            device,
            DlnaSoap.Action.SetAvTransportUri,
            DlnaSoap.setAvTransportUri(media.url, didl, device.serviceType),
        )
        if (!alive()) {
            stopIfNobodyTookOver(stamp, "handOff(SetAVTransportURI 后)")
            return
        }
        when {
            setUri == null -> {
                emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true, sessionId = token), token)
                return
            }
            DlnaSoap.isFault(setUri.code, setUri.body) -> {
                emit(CastEvent.Failed(CastUtil.Stage.Handoff, hasAddress = true, sessionId = token), token)
                return
            }
        }
        val play = postSoap(device, DlnaSoap.Action.Play, DlnaSoap.play(device.serviceType))
        if (!alive()) {
            stopIfNobodyTookOver(stamp, "handOff(Play 后)")
            return
        }
        if (play == null) {
            emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true, sessionId = token), token)
            return
        }
        if (DlnaSoap.isFault(play.code, play.body)) {
            emit(CastEvent.Failed(CastUtil.Stage.Handoff, hasAddress = true, sessionId = token), token)
            return
        }
        var remoteStart = media.startPositionMs
        if (remoteStart > 0L) {
            val seek = runCatching {
                postSoap(device, DlnaSoap.Action.Seek, DlnaSoap.seek(remoteStart, device.serviceType))
            }.getOrNull()
            if (seek == null || DlnaSoap.isFault(seek.code, seek.body)) {
                android.util.Log.w("DY/dlna", "seek 失败，按远端 0 起播上报 start=${media.startPositionMs}")
                remoteStart = 0L
            }
        }
        emit(CastEvent.HandoffStarted(token, remoteStart), token)
        startPolling(stamp)
    }

    private fun startPolling(stamp: SessionStamp) {
        stopPolling()
        val ex = ensureExecutor()
        polling = runCatching {
            ex.scheduleAtFixedRate(
                pollTask(stamp),
                POLL_INITIAL_DELAY_MS,
                POLL_PERIOD_MS,
                TimeUnit.MILLISECONDS,
            )
        }.getOrNull()
    }

    private fun pollTask(stamp: SessionStamp) = Runnable {
        if (!isCurrent(stamp)) return@Runnable
        val result = postSoap(
            stamp.device,
            DlnaSoap.Action.GetTransportInfo,
            DlnaSoap.getTransportInfo(stamp.device.serviceType),
        )
        if (!isCurrent(stamp)) return@Runnable
        if (result == null || DlnaSoap.isFault(result.code, result.body)) {
            pollFailures++
            if (pollFailures >= MAX_POLL_FAILURES) {
                emit(CastEvent.Disconnected(DisconnectCause.LinkLost, stamp.token), stamp.token)
                stopPolling()
                retireSessionIf(stamp)
                everPlaying = false
            }
        } else {
            pollFailures = 0
            when (DlnaSoap.parseTransportState(result.body)) {
                DlnaSoap.TransportState.Playing -> everPlaying = true
                DlnaSoap.TransportState.Stopped -> if (everPlaying) {
                    emit(CastEvent.Disconnected(DisconnectCause.LinkLost, stamp.token), stamp.token)
                    stopPolling()
                    retireSessionIf(stamp)
                    everPlaying = false
                }
                else -> Unit
            }
        }
    }

    private fun stopPolling() {
        polling?.cancel(false)
        polling = null
        pollFailures = 0
    }

    private data class SoapResult(val code: Int, val body: String)

    /** SOAP 调用；网络异常返回 null，由调用方分流成 `Stage.Link`。 */
    private fun postSoap(device: ResolvedDevice, action: DlnaSoap.Action, body: String): SoapResult? {
        var opened: HttpURLConnection? = null
        return try {
            val conn = URL(device.controlUrl).openConnection() as HttpURLConnection
            opened = conn
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPACTION", DlnaSoap.soapActionHeader(action, device.serviceType))
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            android.util.Log.w("DY/dlna", "soap ${action.raw} → code=$code url=${device.controlUrl}")
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            SoapResult(code, text)
        } catch (e: Exception) {
            android.util.Log.w("DY/dlna", "soap ${action.raw} 异常 ${e.javaClass.simpleName}: ${e.message}")
            null
        } finally {
            runCatching { opened?.disconnect() }
        }
    }

    private fun httpGet(url: String): String? {
        var opened: HttpURLConnection? = null
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            opened = conn
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) {
                null
            } else {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { opened?.disconnect() }
        }
    }

    private fun newExecutor(): ScheduledExecutorService =
        Executors.newScheduledThreadPool(2) { r -> Thread(r, "dlna-cast").apply { isDaemon = true } }

    private fun newDescExecutor(): ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, "dlna-desc").apply { isDaemon = true } }

    /** 描述抓取线程被 [release] 关过就重建，保证再进播放页还能补全设备名。 */
    private fun ensureDescExecutor(): ExecutorService {
        synchronized(descLock) {
            if (descExecutor.isShutdown) {
                android.util.Log.w("DY/dlna", "desc 线程已关闭，重建一个")
                descExecutor = newDescExecutor()
            }
            return descExecutor
        }
    }

    /** 提交描述抓取；池子不可用时静默放弃 —— 只是少一台设备，不能让整轮发现抛出去。 */
    private fun submitDesc(task: () -> Unit) {
        runCatching { ensureDescExecutor().submit(Runnable(task)) }
    }

    /** 确保调度线程池处于可用状态；若已被 [release] 关闭则重建并同步更新 [DlnaDiscovery]。 */
    private fun ensureExecutor(): ScheduledExecutorService {
        synchronized(executorLock) {
            if (executor.isShutdown) {
                android.util.Log.w("DY/dlna", "executor 已关闭，重建一个")
                executor = newExecutor()
                discovery = DlnaDiscovery(executor) { responses -> onDiscovered(responses) }
            }
            return executor
        }
    }

    private fun newControlExecutor(): java.util.concurrent.ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "dlna-control").apply { isDaemon = true }
        }

    /** Stop 线程被 [release] 关过就重建，保证收尾动作不会被拒。 */
    private fun ensureControl(): java.util.concurrent.ExecutorService {
        synchronized(controlLock) {
            if (controlExecutor.isShutdown) {
                android.util.Log.w("DY/dlna", "control 线程已关闭，重建一个")
                controlExecutor = newControlExecutor()
            }
            return controlExecutor
        }
    }

    /** 提交任务；返回 null 表示池子已不可用（调用方按链路失败分流）。 */
    private fun submit(task: () -> Unit): java.util.concurrent.Future<*>? {
        val ex = ensureExecutor()
        return try {
            ex.submit(Runnable(task))
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            android.util.Log.w("DY/dlna", "submit 被拒，重建线程池后重试")
            synchronized(executorLock) {
                executor = newExecutor()
                discovery = DlnaDiscovery(executor) { responses -> onDiscovered(responses) }
            }
            runCatching { executor.submit(Runnable(task)) }.getOrNull()
        }
    }

    /**
     * 将投屏状态事件调度至主线程回调。
     *
     * @param token 事件所属会话令牌；非空且与当前会话令牌不一致时丢弃非 `Disconnected` 事件，防止旧会话迟到事件污染新会话状态。
     */
    private fun emit(event: CastEvent, token: String = "") {
        if (event !is CastEvent.Disconnected && token.isNotEmpty() && currentToken() != token) return
        post { onState?.invoke(event) }
    }

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 3000

        const val READ_TIMEOUT_MS = 4000

        const val POLL_INITIAL_DELAY_MS = 1500L

        const val POLL_PERIOD_MS = 2000L

        /** 单次丢包不算断开：电视的 HTTP 服务偶发超时是常态。 */
        const val MAX_POLL_FAILURES = 3

        /** release 时等 Stop 落地的最长时间。 */
        const val STOP_WAIT_MS = 2000L

        const val USER_AGENT = "DengYing/1.4 Android UPnP/1.1"
    }
}

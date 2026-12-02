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
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 基于 DLNA / UPnP AVTransport 的投屏通道（Android 侧）。
 *
 * ## 为什么要加这一路
 *
 * `GmsCastController` 走 Google Cast：它只认 Chromecast / Google TV 这类型号的接收端，
 * 而国内客厅里的电视、投影、机顶盒几乎都不是 Cast 认证设备，绝大多数也不带
 * Play 服务。结果是「投屏按钮能点，却一台设备都搜不到」。DLNA 是这些设备的通用协议，
 * 补上这一路之后，同一 Wi-Fi 下的国产电视才能被搜到并接管播放。
 *
 * ## 协议三段
 *
 *  1. 发现：`DlnaDiscovery` 发 M-SEARCH（SSDP），拿回一批 `LOCATION` 地址；
 *  2. 描述：对本机内网地址发 HTTP GET 拿设备描述，取出 friendlyName 与 AVTransport
 *     控制地址（相对路径按 LOCATION 解析成绝对地址）；
 *  3. 下发：向控制地址 POST SOAP —— `SetAVTransportURI` 指定媒体，`Play` 起播，
 *     再 `Seek` 对齐本机进度。
 *
 * ## 为什么状态用轮询而不是 GENA
 *
 * GENA 事件订阅要维护 `SUBSCRIBE`/回调服务端口/`SID` 续订，还得在多网络切换下兜底；
 * 而本功能只需要「电视是否还在播」这一件事。`GetTransportInfo` 每 2 秒一次，
 * 单次报文几十字节，代价可以忽略，实现却简单一个数量级。
 *
 * ## 失败分流
 *
 * 与 GMS 通道同一口径（[CastUtil.classifyCastFailure]）：
 *  - 连接不上控制地址 → `Stage.Link`（设备不可达）；
 *  - SOAP 回 Fault（电视拒绝这个地址） → `Stage.Handoff`（远端拉流失败）；
 *  - 连续 3 次轮询失败、或电视回到 STOPPED → `DisconnectCause.LinkLost`，
 *    由 ViewModel 回落到本机并从当前进度续播。
 *
 * ## 线程
 *
 * socket 与 HTTP 全在 [executor]；[onDevices] / [onState] 一律 post 回主线程，
 * 保证 ViewModel 只在主线程写 `mutableStateOf`（与 GMS 通道一致的行为）。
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
     * 下发 / 发现用的线程池。
     *
     * 【为什么是 var】控制器是进程级单例，但页面销毁时若真有人调了 [release]，
     * 池子会被 `shutdownNow()`；下次进播放页再点投屏就会对着已关闭的池子 `submit`，
     * 抛 `RejectedExecutionException`。这里允许按需重建，[startDiscovery] 入口先
     * [ensureExecutor]，[submit] 再兜一次 `RejectedExecutionException`。
     */
    @Volatile
    private var executor: ScheduledExecutorService = newExecutor()

    private val executorLock = Any()

    @Volatile
    private var discovery: DlnaDiscovery = DlnaDiscovery(executor) { responses -> onDiscovered(responses) }

    /**
     * Stop / 收尾专用线程：**不与下发共用线程池**。
     *
     * 页面退出时如果 Stop 还排在即将被 `shutdownNow()` 的池子里，它会被直接丢掉，
     * 电视继续播。把 Stop 放到这条常驻线程上，[release] 再等它完成，顺序就有保证。
     *
     * 【为什么也要可重建】[release] 会对它 `shutdown()`。当前 UI 已不调 `release()`，
     * 但它仍是进程终态收尾入口；万一将来有人先调了 `release()` 再投屏，
     * `controlExecutor.submit` 就会对着已关闭的池子抛 `RejectedExecutionException`。
     * 所有提交点统一走 [ensureControl]。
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

    @Volatile
    private var selected: ResolvedDevice? = null

    /** 当前会话令牌，由 `CompositeCastController` 生成；每个事件都要带上它。 */
    @Volatile
    private var sessionToken: String = ""

    /** 令牌兜底序号（上层没给令牌时自己造一个，保证事件仍可区分会话）。 */
    private var tokenSeq = 0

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
     * 只要手机在 Wi-Fi / 以太网上就认为通道可用 —— DLNA 不需要 Play 服务或任何外部框架。
     *
     * 为什么把「移动数据」判为不可用：DLNA 设备发现只在同一广播域内有效，
     * 蜂窝网下搜到的永远是 0 台。与其让用户对着「正在搜索设备…」空等，
     * 不如在入口就说明「要连同一个 Wi-Fi」。
     *
     * 「有没有设备」仍由 `onDevices` 单独表达，入口不该因为此刻没搜到东西而消失。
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
        // 池子可能被上一轮的 release 关过：先重建，否则 discovery.start() 的 submit 直接抛。
        ensureExecutor()
        devices.clear()
        synchronized(fetching) { fetching.clear() }
        android.util.Log.w("DY/dlna", "startDiscovery available=${isAvailable()}")
        // 【重新搜索必须真的重启】上一轮 6 秒窗口可能还开着，而列表已被这里清空；
        // 若窗口不重启，这一轮 M-SEARCH 根本不会发出，面板就长期空白。
        // DlnaDiscovery.start() 内部已先 stop，这里保留显式调用是为了意图清楚。
        discovery.stop()
        // 先给一次空列表：让面板立刻从「正在搜索设备…」进入可刷新的状态，
        // 而不是等第一台设备应答才更新。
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
        // 换设备前先把上一台的握手取消并 Stop：否则第一台会在后台继续播。
        abortPendingSession()
        selected = device
        this.sessionToken = sessionToken.ifEmpty { "dlna#" + (++tokenSeq) }
        pollFailures = 0
        everPlaying = false
        emit(CastEvent.Connected(this.sessionToken))
        return true
    }

    override fun load(media: CastMedia): Boolean {
        val device = selected ?: return false
        val token = sessionToken
        if (!CastUtil.isCastableUrl(media.url)) {
            emit(CastEvent.Failed(CastUtil.Stage.Precheck, hasAddress = false, sessionId = token))
            return false
        }
        handOffAborted = false
        val future = submit { handOff(device, media, token) }
        if (future == null) {
            emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true, sessionId = token))
            return false
        }
        handOffFuture = future
        // 下发是异步的：结果通过 HandoffStarted / Failed 事件回到 ViewModel。
        return true
    }

    /**
     * 远端暂停 / 恢复 / 跳转：投屏态下界面上的控件走这里，不再打本机引擎。
     *
     * 【为什么返回 true 就够】SOAP 是异步发出的（排进 [executor]），这里只能承诺
     * 「命令已进入下发」，真正的成败由轮询与 `HandoffStarted`/`Failed` 事件反映。
     * 与 GMS 通道的 `RemoteMediaClient.pause()` 同口径。
     */
    override fun pause(): Boolean = sendControl(DlnaSoap.Action.Pause) { type -> DlnaSoap.pause(type) }

    override fun resume(): Boolean = sendControl(DlnaSoap.Action.Play) { type -> DlnaSoap.play(type) }

    override fun seekTo(positionMs: Long): Boolean =
        sendControl(DlnaSoap.Action.Seek) { type -> DlnaSoap.seek(positionMs, type) }

    private fun sendControl(action: DlnaSoap.Action, build: (String) -> String): Boolean {
        val device = selected ?: return false
        val body = build(device.serviceType)
        submit { runCatching { postSoap(device, action, body) } }
        return true
    }

    override fun endSession() {
        val device = selected
        val token = sessionToken
        stopPolling()
        selected = null
        sessionToken = ""
        everPlaying = false
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        if (device == null) {
            // 没有会话可结束也必须给一次「已断开」，否则调用方会停在「正在断开投屏…」。
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated, token))
            return
        }
        // 【Stop 必须真的发出去】不能排进马上要被 shutdownNow 的发现线程池；
        // 走常驻的 controlExecutor，[release] 会等它落地再关池子。
        lastStopFuture = ensureControl().submit {
            runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated, token))
        }
    }

    override fun abortPendingSession() {
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        stopPolling()
        val device = selected
        selected = null
        sessionToken = ""
        everPlaying = false
        if (device != null) {
            // 握手期被取消：接收端可能已经收到 SetAVTransportURI，补一条 Stop。
            lastStopFuture = ensureControl().submit {
                runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
            }
        }
        // 不 emit：调用方自己掌握状态，不走「断开 → 回落本机」。
    }

    override fun release() {
        stopDiscovery()
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        stopPolling()
        val device = selected
        selected = null
        everPlaying = false
        onDevices = null
        onState = null
        devices.clear()
        // 先等 Stop 落地，再关池子：顺序反了就会把队列里的 Stop 一起丢掉。
        val stop = if (device != null) {
            ensureControl().submit {
                runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
            }
        } else {
            lastStopFuture
        }
        runCatching { stop?.get(STOP_WAIT_MS, TimeUnit.MILLISECONDS) }
        executor.shutdownNow()
        controlExecutor.shutdown()
    }

    // ------------------------------------------------------------------ 发现

    private fun onDiscovered(responses: List<Ssdp.Response>) {
        for (response in responses) {
            val isNew = synchronized(fetching) { fetching.add(response.location) }
            if (!isNew) continue
            submit { fetchDescription(response.location) }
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
            // 用设备描述里自报的服务类型，不再恒填 `:1`：SOAPACTION 与报文里的
            // `xmlns:u` 都要和它对上，否则只声明 `:2` 的电视会回 UPnPError 401。
            serviceType = parsed.serviceType,
        )
        devices[device.id] = device
        publishDevices()
    }

    private fun publishDevices() {
        val list = devices.values
            // 同一台电视可能用两个不同 LOCATION 应答；按「名字 + 控制地址」再去一次重，
            // 否则面板里会出现两张一样的卡。
            .distinctBy { it.name to it.controlUrl }
            .sortedBy { it.name }
            .map { CastDevice(id = it.id, name = it.name) }
        android.util.Log.w("DY/dlna", "publishDevices count=${list.size} names=${list.map { it.name }}")
        post { onDevices?.invoke(list) }
    }

    // ------------------------------------------------------------------ 下发

    private fun handOff(device: ResolvedDevice, media: CastMedia, token: String) {
        android.util.Log.w("DY/dlna", "handOff → ${device.name} url=${media.url} token=$token")
        // HTTP 阻塞读不一定响应线程中断，所以在每个步骤之间显式检查「还被需要吗」。
        fun alive(): Boolean = !handOffAborted && sessionToken == token && selected?.id == device.id
        val didl = DlnaSoap.didlLite(media.title, media.url, media.contentType)
        val setUri = postSoap(
            device,
            DlnaSoap.Action.SetAvTransportUri,
            DlnaSoap.setAvTransportUri(media.url, didl, device.serviceType),
        )
        if (!alive()) {
            // 下发途中被「重新搜索 / 换设备」取消：接收端可能已经接管，补一条 Stop。
            runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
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
            runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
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
        // 起播后再对齐进度：部分机型在 Play 之前 Seek 会被忽略。
        // 【Seek 失败必须诚实上报】电视可能就从 0 开始播；若这里还按本机位置建基准，
        // 断开后会把用户续到一个「没看过」的位置。失败时以 remoteStartMs=0 告知上层。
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
        startPolling(device, token)
    }

    // ------------------------------------------------------------------ 状态轮询

    private fun startPolling(device: ResolvedDevice, token: String) {
        stopPolling()
        val ex = ensureExecutor()
        polling = runCatching {
            ex.scheduleAtFixedRate(
                pollTask(device, token),
                POLL_INITIAL_DELAY_MS,
                POLL_PERIOD_MS,
                TimeUnit.MILLISECONDS,
            )
        }.getOrNull()
    }

    private fun pollTask(device: ResolvedDevice, token: String) = Runnable {
        // 会话已经换了 / 已结束：本轮轮询立刻退出，旧会话不能改动新会话状态。
        if (sessionToken != token || selected?.id != device.id) return@Runnable
        val result = postSoap(
            device,
            DlnaSoap.Action.GetTransportInfo,
            DlnaSoap.getTransportInfo(device.serviceType),
        )
        if (sessionToken != token) return@Runnable
        if (result == null || DlnaSoap.isFault(result.code, result.body)) {
            pollFailures++
            if (pollFailures >= MAX_POLL_FAILURES) {
                emit(CastEvent.Disconnected(DisconnectCause.LinkLost, token), token)
                stopPolling()
                selected = null
                everPlaying = false
            }
        } else {
            pollFailures = 0
            when (DlnaSoap.parseTransportState(result.body)) {
                DlnaSoap.TransportState.Playing -> everPlaying = true
                DlnaSoap.TransportState.Stopped -> if (everPlaying) {
                    // 用户从电视端退出播放：按链路断开处理，让手机接着播。
                    emit(CastEvent.Disconnected(DisconnectCause.LinkLost, token), token)
                    stopPolling()
                    selected = null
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

    // ------------------------------------------------------------------ 网络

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

    // ------------------------------------------------------------------ 线程

    private fun newExecutor(): ScheduledExecutorService =
        Executors.newScheduledThreadPool(2) { r -> Thread(r, "dlna-cast").apply { isDaemon = true } }

    /**
     * 池子被关过就重建（并给 [DlnaDiscovery] 换上新池子）。
     *
     * 页面销毁不再调 `release()`，但 `release()` 仍保留给进程级收尾；万一它先被调过，
     * 这条路径保证「再进播放页 → 点投屏」不会对着已关闭的池子提交任务。
     */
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

    // ------------------------------------------------------------------ 回调

    /**
     * 事件回主线程。
     *
     * @param token 事件所属会话；带令牌时与当前会话不一致就丢弃，避免旧会话的
     *   迟到事件改动新会话的状态。
     */
    private fun emit(event: CastEvent, token: String = "") {
        // 断开事件必须放行：会话被清空后它们才回来（正常收尾顺序）。
        if (event !is CastEvent.Disconnected && token.isNotEmpty() && sessionToken != token) return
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

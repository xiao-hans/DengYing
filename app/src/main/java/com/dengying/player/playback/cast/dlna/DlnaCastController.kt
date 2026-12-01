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

    private val executor: ScheduledExecutorService = Executors.newScheduledThreadPool(2) { r ->
        Thread(r, "dlna-cast").apply { isDaemon = true }
    }

    private val devices = ConcurrentHashMap<String, ResolvedDevice>()

    /** 已经发起过描述抓取的 LOCATION，避免重复 HTTP。 */
    private val fetching = HashSet<String>()

    private val discovery = DlnaDiscovery(executor) { responses -> onDiscovered(responses) }

    @Volatile
    private var onDevices: ((List<CastDevice>) -> Unit)? = null

    @Volatile
    private var onState: ((CastEvent) -> Unit)? = null

    @Volatile
    private var selected: ResolvedDevice? = null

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

    override fun selectDevice(deviceId: String): Boolean {
        val device = devices[deviceId] ?: run {
            android.util.Log.w("DY/dlna", "selectDevice 未命中 $deviceId，已知=${devices.keys}")
            return false
        }
        selected = device
        pollFailures = 0
        everPlaying = false
        emit(CastEvent.Connected)
        return true
    }

    override fun load(media: CastMedia): Boolean {
        val device = selected ?: return false
        if (!CastUtil.isCastableUrl(media.url)) {
            emit(CastEvent.Failed(CastUtil.Stage.Precheck, hasAddress = false))
            return false
        }
        executor.execute { handOff(device, media) }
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
        executor.execute { runCatching { postSoap(device, action, body) } }
        return true
    }

    override fun endSession() {
        val device = selected
        stopPolling()
        selected = null
        everPlaying = false
        if (device == null) {
            // 没有会话可结束也必须给一次「已断开」，否则调用方会停在「正在断开投屏…」。
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
            return
        }
        executor.execute {
            runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
        }
    }

    override fun release() {
        stopDiscovery()
        stopPolling()
        selected = null
        onDevices = null
        onState = null
        devices.clear()
        executor.shutdownNow()
    }

    // ------------------------------------------------------------------ 发现

    private fun onDiscovered(responses: List<Ssdp.Response>) {
        for (response in responses) {
            val isNew = synchronized(fetching) { fetching.add(response.location) }
            if (!isNew) continue
            executor.execute { fetchDescription(response.location) }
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

    private fun handOff(device: ResolvedDevice, media: CastMedia) {
        android.util.Log.w("DY/dlna", "handOff → ${device.name} url=${media.url}")
        val didl = DlnaSoap.didlLite(media.title, media.url, media.contentType)
        val setUri = postSoap(
            device,
            DlnaSoap.Action.SetAvTransportUri,
            DlnaSoap.setAvTransportUri(media.url, didl, device.serviceType),
        )
        when {
            setUri == null -> {
                emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true))
                return
            }
            DlnaSoap.isFault(setUri.code, setUri.body) -> {
                emit(CastEvent.Failed(CastUtil.Stage.Handoff, hasAddress = true))
                return
            }
        }
        val play = postSoap(device, DlnaSoap.Action.Play, DlnaSoap.play(device.serviceType))
        if (play == null) {
            emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true))
            return
        }
        if (DlnaSoap.isFault(play.code, play.body)) {
            emit(CastEvent.Failed(CastUtil.Stage.Handoff, hasAddress = true))
            return
        }
        // 起播后再对齐进度：部分机型在 Play 之前 Seek 会被忽略。
        if (media.startPositionMs > 0L) {
            runCatching {
                postSoap(
                    device,
                    DlnaSoap.Action.Seek,
                    DlnaSoap.seek(media.startPositionMs, device.serviceType),
                )
            }
        }
        emit(CastEvent.HandoffStarted)
        startPolling(device)
    }

    // ------------------------------------------------------------------ 状态轮询

    private fun startPolling(device: ResolvedDevice) {
        stopPolling()
        polling = executor.scheduleAtFixedRate(
            {
                val result = postSoap(
                    device,
                    DlnaSoap.Action.GetTransportInfo,
                    DlnaSoap.getTransportInfo(device.serviceType),
                )
                if (result == null || DlnaSoap.isFault(result.code, result.body)) {
                    pollFailures++
                    if (pollFailures >= MAX_POLL_FAILURES) {
                        emit(CastEvent.Disconnected(DisconnectCause.LinkLost))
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
                            emit(CastEvent.Disconnected(DisconnectCause.LinkLost))
                            stopPolling()
                            selected = null
                            everPlaying = false
                        }
                        else -> Unit
                    }
                }
            },
            POLL_INITIAL_DELAY_MS,
            POLL_PERIOD_MS,
            TimeUnit.MILLISECONDS,
        )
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

    // ------------------------------------------------------------------ 回调

    private fun emit(event: CastEvent) = post { onState?.invoke(event) }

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

        const val USER_AGENT = "DengYing/1.4 Android UPnP/1.1"
    }
}

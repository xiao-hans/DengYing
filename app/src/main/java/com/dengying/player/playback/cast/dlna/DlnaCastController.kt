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
 * ## 会话代际（epoch）
 *
 * 每次选中设备都会拿到一个只增不减的 [SessionStamp]（`epoch + token + 设备` 的不可变快照）。
 * 所有**收尾性** SOAP（`abortPendingSession` / `handOff` 中途放弃 / `endSession` / `release`）
 * 在真正发出前都要过 [maySendFinalStop]：若期间已有新会话接管**同一台接收端**，就放弃发送。
 * 这样「握手期点重新搜索 → 立刻又选同一台电视」不会让旧 Stop 把新会话掐停。
 * 判据只读提交任务时捕获的常量，任务体里不读任何可变会话字段。
 *
 * ## 线程
 *
 * socket 与 SOAP 在 [executor]（下发 / 轮询 / 控制指令）；设备描述抓取在独立单线程
 * [descExecutor]，收尾性 Stop 在常驻单线程 [controlExecutor]。
 * [onDevices] / [onState] 一律 post 回主线程，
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
     * 设备描述抓取专用线程：**不与下发 / 握手共用**。
     *
     * 【为什么必须隔离】一轮发现可能同时应答七八台设备，每台都要 GET 一次
     * description.xml（connect 3s + read 4s 的阻塞读）。这些请求原先和 `handOff`
     * 抢同一个 2 线程池，握手期的 SetAVTransportURI / Play 就排在描述抓取后面，
     * 用户看到的是「选了设备之后界面半天不动」。描述抓取慢一点只是列表晚几秒补齐，
     * 握手慢一点则是投屏体感直接垮掉 —— 两类工作不该互相拖累。
     *
     * 【为什么不引入泄漏风险】与 [controlExecutor] 同一套约定：常驻单线程、daemon、
     * [release] 里 `shutdownNow()`、所有提交点先走 [ensureDescExecutor] 重建。
     * 线程数净增 1（原先下发池的 2 线程仍然承担 handOff / 轮询 / 控制指令）。
     */
    @Volatile
    private var descExecutor: ExecutorService = newDescExecutor()

    private val descLock = Any()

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

    /** 令牌兜底序号（上层没给令牌时自己造一个，保证事件仍可区分会话）。 */
    private var tokenSeq = 0

    /**
     * 选中会话的快照：`epoch + token + 目标设备`，三者必须**一起换、一起读**。
     *
     * 【为什么 sessionToken 不够】「重新搜索 → 马上又选同一台电视」是两次**不同**会话，
     * 而令牌由上层生成，两次完全可能相同；旧会话收尾的 Stop 只按令牌判断就分辨不出来，
     * 会照发到同一台设备上，把刚建立的新会话掐停（线上 A 级缺陷）。
     *
     * 【为什么用不可变快照而不是几个 @Volatile 字段】收尾任务在**提交时**捕获快照，
     * 执行时只读 [session] 这一个引用，不会读到「epoch 已换、设备还没换」的中间态。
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
     * 结束当前会话：清空快照并把代际推进一代，返回推进后的代际号。
     *
     * 【为什么清空也要推进代际】不作废旧代际，[selectDevice] 随后建立的新会话
     * 就可能与刚被清掉的旧会话拿到同一个代际号，收尾判据立刻失效。
     * 返回的新代际号由调用方在**提交 Stop 任务时**捕获，任务体里只读这个局部值。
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
     * 两个设备条目是否指向**同一个接收端**。
     *
     * 【为什么要比 controlUrl，不只比 id】设备 id 是 SSDP 应答里的 LOCATION，
     * 同一台电视经不同网卡/不同 UUID 应答时会给出两个不同 LOCATION，
     * 但 AVTransport 控制地址是同一个 —— Stop 打到的是同一台电视，必须算「同一台」。
     */
    private fun sameReceiver(a: ResolvedDevice, b: ResolvedDevice): Boolean =
        a.id == b.id || a.controlUrl == b.controlUrl

    /**
     * 【收尾性 Stop 的唯一放行判据】capturedEpoch 之后有没有**同一台设备**的新会话接管。
     *
     *  - 代际没变：期间没有新会话，这台设备的 Stop 必须发（用户点停止就是这条路径）。
     *  - 代际变了且当前没有会话：旧会话是被静默收尾的（重新搜索 / 失败清理），
     *    接收端可能已经收下 SetAVTransportURI，仍要 Stop。
     *  - 代际变了但新会话指向**另一台**设备：这台旧设备没人收尾，仍要发。
     *  - 代际变了且新会话指向**同一台**设备：新会话已经接管同一台电视，
     *    再补 Stop 会把刚建立的新会话掐死（线上 A 级缺陷），必须放弃。
     *
     * 注意入参都是提交任务时捕获的局部值，任务体里不读任何可变会话字段。
     *
     * 【残留窗口，已知并接受】判据求值点紧挨着 [postSoap]，但从「判据通过」到
     * 「SOAP 字节写完」之间仍有几十毫秒的建连时间；若新会话恰好在这段窗口里
     * 建立，这条 Stop 仍可能落到它后面。线上复现的那条链路不是这个窗口造成的
     * ——它是 Stop **排队**（等前一条阻塞 SOAP、或排在 `abortPendingSession`
     * 提交的队列上）导致的数秒级延迟，本判据正好覆盖那一段。
     */
    private fun maySendFinalStop(capturedEpoch: Long, device: ResolvedDevice): Boolean {
        if (sessionEpoch.get() == capturedEpoch) return true
        val cur = session ?: return true
        return !sameReceiver(cur.device, device)
    }

    /**
     * 在 [handOff] 各步骤之间补的收尾 Stop。
     *
     * 【为什么这次要判两次】`alive()` 为假只说「我这个会话无效了」，可能是换设备、
     * 也可能是同一台电视被新会话接管。后者必须闭嘴 —— 新会话的
     * `SetAVTransportURI` 可能已经抢先落地，这条 Stop 会把刚起播的电视打停。
     * 判据只读入参常量，不读任何可变会话字段。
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
        // 【顺序是缺陷 1 的修法之一】abortPendingSession() 先把旧代际作废并推进，
        // 再 beginSession() 建立新一代，旧会话排队的 Stop 执行时一定能看到代际已变。
        abortPendingSession()
        val token = sessionToken.ifEmpty { "dlna#" + (++tokenSeq) }
        // 【代际在选中的这一刻推进】同一台电视的两次会话靠它区分：旧会话的收尾任务
        // 在提交时就捕获了旧代际，真正发出前发现「代际已变 + 新会话指向同一台设备」
        // 就会放弃，不会把刚建立的新会话掐停。
        val stamp = beginSession(device, token)
        pollFailures = 0
        everPlaying = false
        // 【Connected 必须晚一拍发】本回调是同步的，而 ViewModel 在 `selectDevice()`
        // 返回之后才写「正在连接投屏设备…」。若这里当场 emit，Connected 的处理
        // （写「正在投屏…」）会先于那句文案落地，两句互相覆盖，用户永远看不到
        // 「正在连接」这一步。排到主线程队列尾部再发，顺序才是
        // 「正在连接投屏设备…」→「正在投屏…」。
        // 投递时再校验一次代际：这一拍里若已被取消/换设备，这条 Connected 就该丢。
        mainHandler.post {
            // 再带一次令牌：即便这一拍里会话被换掉，[emit] 的令牌闸门也会拦住这条迟到事件。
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
        val device = session?.device ?: return false
        val body = build(device.serviceType)
        submit { runCatching { postSoap(device, action, body) } }
        return true
    }

    override fun endSession() {
        val stamp = session
        val token = stamp?.token.orEmpty()
        stopPolling()
        // 【用户主动停止】清空会话并推进代际；这正是「必须真的发 Stop」的场景：
        // 期间没有新会话接管，下面的判据 `sessionEpoch == capturedEpoch`
        // 或「当前会话为空」都会放行。
        val capturedEpoch = retireSession()
        everPlaying = false
        handOffAborted = true
        handOffFuture?.cancel(true)
        handOffFuture = null
        val device = stamp?.device
        if (device == null) {
            // 没有会话可结束也必须给一次「已断开」，否则调用方会停在「正在断开投屏…」。
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated, token))
            return
        }
        // 【Stop 必须真的发出去】不能排进马上要被 shutdownNow 的发现线程池；
        // 走常驻的 controlExecutor，[release] 会等它落地再关池子。
        // capturedEpoch 是提交时捕获的常量，任务体里不再读可变会话字段。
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
        // 【代际必须在校验前就推进】否则排队中的旧 Stop 会在新会话建立前通过判据。
        val capturedEpoch = retireSession()
        everPlaying = false
        if (device != null) {
            // 握手期被取消：接收端可能已经收到 SetAVTransportURI，补一条 Stop。
            // 但【仅在没有新会话接管同一台设备时】才发——「重新搜索 → 立刻选同一台电视」
            // 是线上可复现的 A 级缺陷：这条 Stop 晚于新会话的 SetAVTransportURI 落地，
            // 会把刚起播的新会话掐停，界面永久停在「正在投屏…」。
            lastStopFuture = ensureControl().submit {
                if (maySendFinalStop(capturedEpoch, device)) {
                    runCatching { postSoap(device, DlnaSoap.Action.Stop, DlnaSoap.stop(device.serviceType)) }
                } else {
                    android.util.Log.w("DY/dlna", "abortPendingSession 的 Stop 放弃：同一台设备已被新会话接管")
                }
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
        val stamp = session
        val capturedEpoch = retireSession()
        everPlaying = false
        onDevices = null
        onState = null
        devices.clear()
        // 先等 Stop 落地，再关池子：顺序反了就会把队列里的 Stop 一起丢掉。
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
        // 描述抓取是阻塞 GET，shutdownNow 只能打断排队；线程本身是 daemon，进程退出不阻塞。
        descExecutor.shutdownNow()
        controlExecutor.shutdown()
    }

    // ------------------------------------------------------------------ 发现

    private fun onDiscovered(responses: List<Ssdp.Response>) {
        for (response in responses) {
            val isNew = synchronized(fetching) { fetching.add(response.location) }
            if (!isNew) continue
            // 【走独立线程】描述抓取是阻塞 GET，扔进下发池会和握手抢线程。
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

    private fun handOff(stamp: SessionStamp, media: CastMedia) {
        val device = stamp.device
        val token = stamp.token
        android.util.Log.w("DY/dlna", "handOff → ${device.name} url=${media.url} token=$token epoch=${stamp.epoch}")
        // HTTP 阻塞读不一定响应线程中断，所以在每个步骤之间显式检查「还被需要吗」。
        // 【必须比代际，不能只比令牌/设备】「重新搜索 → 立刻又选同一台电视」时，
        // 令牌可能相同、设备也相同，只有代际能区分这是两次会话。
        fun alive(): Boolean = !handOffAborted && isCurrent(stamp)
        val didl = DlnaSoap.didlLite(media.title, media.url, media.contentType)
        val setUri = postSoap(
            device,
            DlnaSoap.Action.SetAvTransportUri,
            DlnaSoap.setAvTransportUri(media.url, didl, device.serviceType),
        )
        if (!alive()) {
            // 下发途中被「重新搜索 / 换设备」取消：接收端可能已经接管，补一条 Stop。
            // 【但要先确认没人接管同一台设备】新会话若已选中这台电视，这条 Stop
            // 会晚于它的 SetAVTransportURI 落地，把刚起播的会话掐停。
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
        startPolling(stamp)
    }

    // ------------------------------------------------------------------ 状态轮询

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
        // 会话已经换了 / 已结束：本轮轮询立刻退出，旧会话不能改动新会话状态。
        // 【按代际判断】同设备两次会话令牌可能相同，只比令牌会让旧轮询误伤新会话。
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
                    // 用户从电视端退出播放：按链路断开处理，让手机接着播。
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

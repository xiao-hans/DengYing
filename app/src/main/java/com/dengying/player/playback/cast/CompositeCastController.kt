package com.dengying.player.playback.cast

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 多路投屏通道的合并器：GMS Cast（[GmsCastController]）+ DLNA（[DlnaCastController]）。
 *
 * ## 为什么在 `:app` 合并，而不是在 ViewModel 里做两套
 *
 * `PlayerViewModel` 只认识 [CastController] 这一个窄口子（见该接口 KDoc），
 * 界面上的「设备列表 / 选中 / 下发 / 断开回落」也只有一套状态机。
 * 合并放在 `:app` 的装配层，`commonMain` 一行都不用改 —— 依赖方向仍是
 * `:app → :ui → :shared`，也没有把 Android 概念漏进跨端逻辑。
 *
 * ## 设备 id 的约定
 *
 * 两路通道的 id 各自独立（GMS 是 MediaRouter 的 route id，DLNA 是设备描述地址），
 * 直接拼在一个列表里会撞。这里统一加前缀 `"通道名:id"`，选中时再拆回对应通道。
 *
 * ## 事件路由
 *
 * 只有**被选中的那一路**能改变上层状态：两路同时发现时都会回调 `onDevices`，
 * 但 `Connected / HandoffStarted / Failed / Disconnected` 只由 `activeKey` 转发，
 * 避免「用 DLNA 投着，GMS 那边的一个残留会话把界面踢回本机」。
 */
class CompositeCastController(
    private val channels: Map<String, CastController>,
) : CastController {

    private val latest = ConcurrentHashMap<String, List<CastDevice>>()

    /** 设备 id 属于哪一路，供 [selectDevice] 拆分与校验。 */
    private val owners = ConcurrentHashMap<String, String>()

    @Volatile
    private var onDevices: ((List<CastDevice>) -> Unit)? = null

    @Volatile
    private var onState: ((CastEvent) -> Unit)? = null

    @Volatile
    private var activeKey: String? = null

    /**
     * 当前会话的令牌，随每一次 [selectDevice] 递增。
     *
     * 【为什么不能只认通道名】握手期用户可能点「重新搜索」或换一台设备：旧会话的
     * `HandoffStarted` / `Disconnected` 是异步回来的，只按通道名匹配就会把新会话
     * 当成旧会话收尾——电视已经在播，界面却认为没投屏，退出页面也不会去 Stop。
     */
    @Volatile
    private var activeToken: String? = null

    /** 会话令牌序号，只增不减。 */
    private var sessionSeq = 0

    /**
     * 已经发起 `endSession()`、但还没收到 `Disconnected` 的那一路。
     *
     * 【为什么必须有它】`endSession()` 若在调用通道前就把 [activeKey] 置空，
     * 通道随后异步回调的 `Disconnected` 会在 [route] 里被「没有活动会话」挡掉，
     * 上层于是永远停在「正在断开投屏…」、`castConnected` 不复位，
     * 「投屏 → 断开 → 本机续播」这条链路直接失效。
     * 断开中的这一路仍要放行一次 `Disconnected`，收到后立刻清空，不会泄漏。
     */
    @Volatile
    private var endingKey: String? = null

    /** 正在结束中的会话令牌，与 [endingKey] 成对使用。 */
    @Volatile
    private var endingToken: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 断开看门狗：GMS 的 `endCurrentSession()` 在「SessionManager 已无当前会话」时
     * 不会回调 `onSessionEnded`，界面会永久停在「正在断开投屏…」。
     * 超时后由这里补一次 `Disconnected`，把状态机拉回本机。
     */
    private val watchdog: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "cast-watchdog").apply { isDaemon = true }
    }

    override fun isAvailable(): Boolean = channels.values.any { it.isAvailable() }

    override fun startDiscovery(
        onDevices: (List<CastDevice>) -> Unit,
        onState: (CastEvent) -> Unit,
    ) {
        this.onDevices = onDevices
        this.onState = onState
        // 【清场前必须先收尾】面板里点「重新搜索」时，可能已经选中了设备、Connected
        // 已到、但媒体还没下发完（握手期）。此时直接清 activeKey 会把在途 handOff
        // 变成孤儿：电视随后开播，界面认为没投屏，连停止入口都没有。
        abortSessionQuietly()
        latest.clear()
        owners.clear()
        for ((key, channel) in channels) {
            val available = channel.isAvailable()
            android.util.Log.w("DY/dlna", "channel $key available=$available")
            if (!available) continue
            channel.startDiscovery(
                onDevices = { devices ->
                    latest[key] = devices
                    publish()
                },
                onState = { event -> route(key, event) },
            )
        }
        publish()
    }

    override fun stopDiscovery() {
        channels.values.forEach { runCatching { it.stopDiscovery() } }
    }

    override fun detach() {
        stopDiscovery()
        onDevices = null
        onState = null
    }

    override fun selectDevice(deviceId: String, sessionToken: String): Boolean {
        val key = deviceId.substringBefore(':', "")
        val rawId = deviceId.substringAfter(':')
        val channel = channels[key] ?: return false
        // 只认自己发布出去的 id：外部（或上一轮会话）传来的 id 不能盲信。
        val owner = owners[deviceId] ?: return false
        if (owner != key) return false
        // 换设备前先给旧的那台补一条 Stop：握手期改选第二台，若不 Stop，
        // 第一台会在后台继续播，而界面只认识新会话——又是一次孤儿播放。
        abortSessionQuietly()
        val token = sessionToken.ifEmpty { "$key#" + (++sessionSeq) }
        activeKey = key
        activeToken = token
        val accepted = channel.selectDevice(rawId, token)
        if (!accepted) {
            activeKey = null
            activeToken = null
        }
        return accepted
    }

    override fun abortPendingSession() {
        // 通道侧取消在途下发并补 Stop；这里不发事件，状态由 ViewModel 自己收尾。
        abortSessionQuietly()
    }

    override fun load(media: CastMedia): Boolean {
        val key = activeKey ?: return false
        return channels[key]?.load(media) ?: false
    }

    override fun pause(): Boolean = activeChannel()?.pause() ?: false

    override fun resume(): Boolean = activeChannel()?.resume() ?: false

    override fun seekTo(positionMs: Long): Boolean = activeChannel()?.seekTo(positionMs) ?: false

    /**
     * 结束会话：**先让 [endingKey] 就位，再调通道**。
     *
     * 通道的 `Disconnected` 可能同步回调（本仓库两路都是主线程 `emit`），
     * 也可能异步回调。两种都靠 [endingKey] 放行：同步时 [route] 立刻把两个字段
     * 一起清空，异步时等到事件到达再清；无论哪种，`activeKey` 都不会被提前抹掉
     * 而导致断开事件落到地上。
     */
    override fun endSession() {
        val key = endingKey ?: activeKey
        val token = if (key != null && key == endingKey) endingToken else activeToken
        val channel = key?.let { channels[it] }
        if (channel == null) {
            // 没有活动会话：必须立刻给一次断开，否则 ViewModel 停在「正在断开投屏…」。
            activeKey = null
            activeToken = null
            endingKey = null
            endingToken = null
            onState?.invoke(CastEvent.Disconnected(DisconnectCause.UserInitiated))
            return
        }
        // 断开期间不再接受别的通道事件：activeKey 立刻让位，结束中的这一路单独放行。
        activeKey = null
        activeToken = null
        endingKey = key
        endingToken = token
        channel.endSession()
        // 通道没有回调（GMS 在「SessionManager 已无当前会话」时就是静默的）时兜底。
        watchdog.schedule(
            {
                if (endingKey == key && endingToken == token) {
                    endingKey = null
                    endingToken = null
                    post { onState?.invoke(CastEvent.Disconnected(DisconnectCause.UserInitiated, token.orEmpty())) }
                }
            },
            END_TIMEOUT_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    override fun release() {
        abortSessionQuietly()
        onDevices = null
        onState = null
        latest.clear()
        owners.clear()
        channels.values.forEach { runCatching { it.release() } }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 合并两路设备列表。
     *
     * 同一台设备如果既支持 Cast 又响应 DLNA，会出现两张同名卡；按名字去重，
     * 保留先出现的通道（装配顺序把 DLNA 放前面，它在国内电视上的成功率更高）。
     */
    private fun publish() {
        val merged = mutableListOf<CastDevice>()
        val names = mutableSetOf<String>()
        for (key in channels.keys) {
            for (device in latest[key].orEmpty()) {
                if (!names.add(device.name)) continue
                val id = "$key:${device.id}"
                owners[id] = key
                merged += CastDevice(id = id, name = device.name)
            }
        }
        onDevices?.invoke(merged)
    }

    private fun activeChannel(): CastController? = activeKey?.let { channels[it] }

    /** 静默收尾当前/结束中的会话：通道补 Stop、取消在途下发，不发事件。 */
    private fun abortSessionQuietly() {
        val key = activeKey ?: endingKey
        if (key != null) runCatching { channels[key]?.abortPendingSession() }
        activeKey = null
        activeToken = null
        endingKey = null
        endingToken = null
    }

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /**
     * 通道事件进入上层的唯一闸口。
     *
     * 【令牌是身份，不是通配符】`Connected / HandoffStarted / Failed` 必须携带
     * **非空且等于 [activeToken]** 的令牌才放行，空令牌一律丢弃。本仓两路通道
     * （[GmsCastController] / DLNA）在 `selectDevice()` 时都保证拿到令牌并随事件
     * 回带，因此「非 `Disconnected` 事件却没有令牌」只可能来自通道内部状态没对齐
     * 的异常会话（典型是 GMS `onSessionResumed` 时令牌表为空、`sessionToken` 也
     * 还没绑上）。放行这种事件等于把一个谁都不认识的会话认成当前会话：界面被
     * 误导成「已投屏到电视」，电视上其实什么都没播，而且没有停止入口。
     *
     * 【`Disconnected` 为什么保留宽容】断开是状态机的出口：放行的后果只是「多一条
     * 本机回落」，漏放的后果却是界面永久停在「正在断开投屏…」、`castConnected`
     * 不复位，「投屏 → 断开 → 本机续播」整条链路失效。出口必须比入口宽容，
     * 所以它只校验通道归属，令牌为空时仍然放行。
     */
    private fun route(key: String, event: CastEvent) {
        val token = when (event) {
            is CastEvent.Connected -> event.sessionId
            is CastEvent.HandoffStarted -> event.sessionId
            is CastEvent.Disconnected -> event.sessionId
            is CastEvent.Failed -> event.sessionId
        }
        if (event is CastEvent.Disconnected) {
            // 断开事件有两条合法来源：当前会话（链路断了/用户点了停止）与
            // 正在结束中的这一路（endSession 之后才回来的回调）。
            if (key != activeKey && key != endingKey) return
            if (token.isNotEmpty()) {
                val allowed = listOfNotNull(activeToken, endingToken)
                if (allowed.isNotEmpty() && token !in allowed) return
            }
            // 【空令牌的断开是唯一例外】看门狗补的 `Disconnected` 在极端时序下可能
            // 拿不到令牌；它若被挡掉，界面就停在「正在断开投屏…」了。宁多一次回落，
            // 不能少一次收尾。
            activeKey = null
            activeToken = null
            endingKey = null
            endingToken = null
            onState?.invoke(event)
            return
        }
        // 还没选中任何设备时，各路通道的会话事件一律不认：此刻上层没有会话状态可改，
        // GMS 侧若残留一个旧会话回调 Connected，会把界面误导成「已在投屏」。
        val active = activeKey ?: return
        if (active != key) return
        // 【严格等值】空令牌、旧令牌、别的通道的令牌一律丢；见本方法 KDoc。
        val expected = activeToken
        if (expected.isNullOrEmpty() || token != expected) return
        onState?.invoke(event)
    }

    private companion object {
        /** 断开看门狗：GMS 静默结束会话时，最多让界面停在「正在断开…」这么久。 */
        const val END_TIMEOUT_MS = 4000L
    }
}

package com.dengying.player.playback.cast

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 多路投屏通道合并器，在应用装配层将 [GmsCastController] 与 [DlnaCastController] 聚合为单一 [CastController] 契约。
 *
 * 设备 ID 统一附加 `"通道名:id"` 前缀以避免冲突；仅当前选中的活动通道事件可转发至上层，防止非活动通道干扰界面状态。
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

    /** 当前投屏会话令牌，随每次 [selectDevice] 递增，用于在异步回调中区分当前会话与已失效的旧会话。 */
    @Volatile
    private var activeToken: String? = null

    /** 会话令牌序号，只增不减。 */
    private var sessionSeq = 0

    /**
     * 已发起 `endSession()` 但尚未收到 `Disconnected` 回调的通道键。
     *
     * 用于在异步断开完成前放行该通道的 `Disconnected` 事件以复位投屏状态，收到回调后立即清空。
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
        val owner = owners[deviceId] ?: return false
        if (owner != key) return false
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
        abortSessionQuietly()
    }

    override fun load(media: CastMedia): Boolean {
        val key = activeKey ?: return false
        return channels[key]?.load(media) ?: false
    }

    override fun pause(): Boolean = activeChannel()?.pause() ?: false

    override fun resume(): Boolean = activeChannel()?.resume() ?: false

    override fun seekTo(positionMs: Long): Boolean = activeChannel()?.seekTo(positionMs) ?: false

    /** 结束当前投屏会话：先记录 [endingKey] 再通知底层通道断开，确保同步或异步到达的 `Disconnected` 事件均能正确放行并清理状态。 */
    override fun endSession() {
        val key = endingKey ?: activeKey
        val token = if (key != null && key == endingKey) endingToken else activeToken
        val channel = key?.let { channels[it] }
        if (channel == null) {
            activeKey = null
            activeToken = null
            endingKey = null
            endingToken = null
            onState?.invoke(CastEvent.Disconnected(DisconnectCause.UserInitiated))
            return
        }
        activeKey = null
        activeToken = null
        endingKey = key
        endingToken = token
        channel.endSession()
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

    /** 合并各投屏通道的设备列表并按设备名称去重，保留装配顺序中优先出现的通道设备（DLNA 优先于 GMS）。 */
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
     * 投屏通道事件路由闸口，按会话归属与令牌过滤分发事件。
     *
     * `Connected`、`HandoffStarted` 与 `Failed` 必须携带非空且匹配 [activeToken] 的令牌才放行；`Disconnected` 仅校验通道归属，允许无令牌放行以确保断开回落链路可靠完成。
     */
    private fun route(key: String, event: CastEvent) {
        val token = when (event) {
            is CastEvent.Connected -> event.sessionId
            is CastEvent.HandoffStarted -> event.sessionId
            is CastEvent.Disconnected -> event.sessionId
            is CastEvent.Failed -> event.sessionId
        }
        if (event is CastEvent.Disconnected) {
            if (key != activeKey && key != endingKey) return
            if (token.isNotEmpty()) {
                val allowed = listOfNotNull(activeToken, endingToken)
                if (allowed.isNotEmpty() && token !in allowed) return
            }
            activeKey = null
            activeToken = null
            endingKey = null
            endingToken = null
            onState?.invoke(event)
            return
        }
        val active = activeKey ?: return
        if (active != key) return
        val expected = activeToken
        if (expected.isNullOrEmpty() || token != expected) return
        onState?.invoke(event)
    }

    private companion object {
        /** 断开看门狗：GMS 静默结束会话时，最多让界面停在「正在断开…」这么久。 */
        const val END_TIMEOUT_MS = 4000L
    }
}

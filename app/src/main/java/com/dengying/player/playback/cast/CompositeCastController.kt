package com.dengying.player.playback.cast

import java.util.concurrent.ConcurrentHashMap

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

    override fun isAvailable(): Boolean = channels.values.any { it.isAvailable() }

    override fun startDiscovery(
        onDevices: (List<CastDevice>) -> Unit,
        onState: (CastEvent) -> Unit,
    ) {
        this.onDevices = onDevices
        this.onState = onState
        activeKey = null
        latest.clear()
        owners.clear()
        for ((key, channel) in channels) {
            if (!channel.isAvailable()) continue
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

    override fun selectDevice(deviceId: String): Boolean {
        val key = deviceId.substringBefore(':', "")
        val rawId = deviceId.substringAfter(':')
        val channel = channels[key] ?: return false
        // 只认自己发布出去的 id：外部（或上一轮会话）传来的 id 不能盲信。
        val owner = owners[deviceId] ?: return false
        if (owner != key) return false
        activeKey = key
        val accepted = channel.selectDevice(rawId)
        if (!accepted) activeKey = null
        return accepted
    }

    override fun load(media: CastMedia): Boolean {
        val key = activeKey ?: return false
        return channels[key]?.load(media) ?: false
    }

    override fun endSession() {
        val key = activeKey
        activeKey = null
        val channel = key?.let { channels[it] }
        if (channel == null) {
            // 没有活动会话：必须立刻给一次断开，否则 ViewModel 停在「正在断开投屏…」。
            onState?.invoke(CastEvent.Disconnected(DisconnectCause.UserInitiated))
            return
        }
        channel.endSession()
    }

    override fun release() {
        activeKey = null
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

    private fun route(key: String, event: CastEvent) {
        // 还没选中任何设备时，各路通道的会话事件一律不认：此刻上层没有会话状态可改，
        // GMS 侧若残留一个旧会话回调 Connected，会把界面误导成「已在投屏」。
        val active = activeKey ?: return
        if (active != key) return
        if (event is CastEvent.Disconnected) activeKey = null
        onState?.invoke(event)
    }
}

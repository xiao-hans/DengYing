package com.dengying.player.playback.cast

import com.dengying.player.domain.playback.CastUtil

/**
 * 跨平台投屏通道契约，用于驱动设备发现、媒体下发与远端播放控制。
 *
 * 定义在 `commonMain` 以便上层不依赖平台类型，无投屏能力的平台可注入空实现，所有方法均可在单测中替换为测试替身。
 */
interface CastController {

    /** 返回当前平台是否具备可用的投屏通道能力（仅表示通道可用性，不代表当前已发现设备；设备列表由 [startDiscovery] 回调提供）。 */
    fun isAvailable(): Boolean

    /**
     * 开始发现可投屏设备。
     *
     * @param onDevices 设备列表更新回调（可能在任意线程触发，调用方需自行切换线程更新状态）
     * @param onState 投屏会话连接、断开或失败事件回调
     */
    fun startDiscovery(onDevices: (List<CastDevice>) -> Unit, onState: (CastEvent) -> Unit)

    /** 停止发现，注销监听。页面离开或 ViewModel 清理时调用。 */
    fun stopDiscovery()

    /**
     * 选中目标设备并建立投屏会话。
     *
     * @param sessionToken 本次会话令牌，实现方须将其原样透传至后续所有 [CastEvent]，用于区分并发或切设备时的旧会话事件
     * @return 若设备不存在或无法发起连接则返回 false
     */
    fun selectDevice(deviceId: String, sessionToken: String = ""): Boolean

    /**
     * 中止尚未完成握手的投屏会话，取消在途下发并向已接管的接收端发送停止指令。
     *
     * 与 [endSession] 不同，本方法不触发断连回调事件，适用于重新搜索或切换设备时由调用方直接接管状态。
     */
    fun abortPendingSession() = Unit

    /** 仅解绑发现与状态回调而不销毁底层通道资源（如进程级单例持有的线程池），供页面销毁时调用。 */
    fun detach() {
        stopDiscovery()
    }

    /**
     * 把当前媒体下发给接收端。
     *
     * @return 命令是否已进入下发阶段；false 表示没有活动会话，应分流「设备不可达」。
     */
    fun load(media: CastMedia): Boolean

    /**
     * 暂停远端接收端播放；投屏期间控制指令应路由至远端而非本地引擎。
     *
     * @return 若当前通道不支持远端播放控制则返回 false，调用方可据此禁用对应控件
     */
    fun pause(): Boolean = false

    /** 恢复远端播放。语义见 [pause]。 */
    fun resume(): Boolean = false

    /** 把远端播放位置跳到 [positionMs]。语义见 [pause]。 */
    fun seekTo(positionMs: Long): Boolean = false

    /** 结束当前远端投屏会话，由上层协调回落并续接本机播放。 */
    fun endSession()

    /** 释放资源（注销 SessionManagerListener 等）。与 [stopDiscovery] 成对。 */
    fun release()
}

/** 一台可投设备。只暴露选择与显示所需的最小信息。 */
data class CastDevice(val id: String, val name: String)

/** 待下发至远端接收端的媒体信息；因接收端直接拉流而不经过本地请求头注入链路，需专属请求头的媒体应在调用前过滤。 */
data class CastMedia(
    val url: String,
    val title: String,
    val subtitle: String = "",
    /** 接收端起播位置（毫秒），用于断开后本机继续播的对齐口径。 */
    val startPositionMs: Long = 0L,
    /** HLS 用 `application/x-mpegURL`，其它按扩展名推断，空串交接收端嗅探。 */
    val contentType: String = "",
)

/** 投屏通道事件。ViewModel 据此更新提示文案与本机回落。 */
sealed interface CastEvent {
    /**
     * 会话建立成功，但未下发媒体。
     *
     * @param sessionId 会话令牌，见 [CastController.selectDevice]
     */
    data class Connected(val sessionId: String = "") : CastEvent

    /**
     * 表示媒体已被接收端接受并进入远端播放阶段。
     *
     * @param sessionId 对应的会话令牌
     * @param remoteStartMs 远端实际起播位置（毫秒）；`-1` 表示未知并沿用本机进度，`0` 表示从头起播，上层应据此校准续播基准
     */
    data class HandoffStarted(
        val sessionId: String = "",
        val remoteStartMs: Long = -1L,
    ) : CastEvent

    /**
     * 会话断开（用户断开 / 接收端离线 / 会话被系统回收）。
     *
     * @param cause 分类依据，见 [CastUtil.classifyCastFailure]
     */
    data class Disconnected(val cause: DisconnectCause, val sessionId: String = "") : CastEvent

    /** 下发或远端拉流失败。 */
    data class Failed(
        val stage: CastUtil.Stage,
        val hasAddress: Boolean,
        val sessionId: String = "",
    ) : CastEvent
}

/** 断开原因：区分「用户主动」与「链路断了」，决定要不要提示。 */
enum class DisconnectCause {
    /** 用户点「停止投屏」或退出页面，静默回落到本机。 */
    UserInitiated,

    /** 设备离线 / GMS 会话被回收，要给用户可行动提示。 */
    LinkLost,
}

/** 引用纯判定，避免契约层重复定义分类口径。 */
typealias CastFailureKind = CastUtil.FailureKind

/** 无投屏通道时的默认空实现（用于未接入投屏能力的平台与单测）；[isAvailable] 恒返回 false。 */
object NoopCastController : CastController {
    override fun isAvailable(): Boolean = false
    override fun startDiscovery(onDevices: (List<CastDevice>) -> Unit, onState: (CastEvent) -> Unit) {}
    override fun stopDiscovery() {}
    override fun selectDevice(deviceId: String, sessionToken: String): Boolean = false
    override fun load(media: CastMedia): Boolean = false
    override fun endSession() {}
    override fun release() {}
}

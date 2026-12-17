package com.dengying.player.player

/**
 * 播放失败的跨平台错误分类，由平台引擎将底层错误码映射后供业务层决策。
 *
 * [Network] 表示可由引擎自行退避重试的网络抖动；[SourceGone] 表示源侧永久失效需尝试切换线路；[Decode] 表示解码或容器等能力不支持；[Unknown] 表示无法归类的致命错误。
 */
enum class PlaybackErrorKind {
    /** 网络抖动：交给播放器自己重试，应用层不介入 */
    Network,

    /** 源侧永久问题（404/403/内容类型错）：换线路 */
    SourceGone,

    /** 解码或容器问题：换线路可能解决 */
    Decode,

    /** 无法归类：按可致命处理 */
    Unknown,
}

/**
 * 跨平台播放引擎窄接口，隔离底层播放器实现类型。
 *
 * 所有接口方法均约定在主线程调用，实现方不得在内部擅自切换调用线程。
 */
interface PlayerEngine {

    /**
     * 装载媒体并准备播放。
     *
     * @param url 媒体播放地址
     * @param headersJson 请求头 JSON 字符串，空串表示无自定义头；解析失败时降级为空表且不阻断播放
     * @param startPositionMs 起播位置（毫秒），大于 0 时在 prepare 前 seek 至该位置
     */
    fun setMedia(url: String, headersJson: String, startPositionMs: Long)

    /**
     * 装载媒体并准备播放（含直播标记）。
     *
     * 默认转发到三参版本，平台实现按需读取 [live] 切换低延迟缓冲/跳过磁盘缓存。
     */
    fun setMedia(url: String, headersJson: String, startPositionMs: Long, live: Boolean) {
        setMedia(url, headersJson, startPositionMs)
    }

    fun play()

    fun pause()

    /**
     * 立即停止当前媒体并清空装载状态（用于换集/换源瞬间，防止旧剧集继续出声、出画或发出延迟回调）。
     *
     * 默认回退到 [pause] 保持测试替身兼容；平台实现应停止解码与下载并清除当前媒体项。
     */
    fun stop() {
        pause()
    }

    fun seekTo(positionMs: Long)

    fun setSpeed(speed: Float)

    /** 释放引擎。释放后再调任何方法的行为由实现决定（Android 侧为忽略）。 */
    fun release()

    /** 当前进度（ms） */
    val currentPosition: Long

    /** 总时长（ms）；未知为 0 */
    val duration: Long

    val isPlaying: Boolean

    /**
     * 播放意图状态，表示播放开关是否处于请求播放状态。
     *
     * 与 [isPlaying] 的区别在于缓冲或停顿期间本属性仍为 `true`，可用于准确识别非用户主动暂停的状态；默认退化为 [isPlaying]。
     */
    val playWhenReady: Boolean
        get() = isPlaying

    /**
     * 当前装载的媒体地址；未装载或已释放时为 `null`。
     *
     * 调用方可用于判断当前引擎是否仍持有自身媒体，从而决定直接续播还是重新调用 `setMedia`。
     */
    val currentUrl: String?

    /**
     * 当前播放引擎是否支持在媒体请求中注入自定义 HTTP 请求头。
     *
     * Android（Media3）支持；鸿蒙 `OH_AVPlayer`（API 17-20 无 `SetMediaSource`）与 iOS `AVPlayer`（无公开自定义头 API）覆写为 `false`，
     * 供会话与界面层对依赖请求头的线路做显式降级与换源提示（RISK-04）。
     */
    val supportsCustomHeaders: Boolean
        get() = true

    /** 注册状态回调；`release` 会一并清空 */
    fun addListener(listener: PlayerListener)

    /**
     * 注销状态回调监听器，避免进程级单例引擎长期持有已销毁页面的引用。
     *
     * 注销未注册的实例须为幂等无操作，不得抛出异常。
     */
    fun removeListener(listener: PlayerListener)

    /**
     * 返回用于视图层绑定原生播放表面的底层播放器实例，具体类型由平台实现决定。
     *
     * 引擎尚未创建时返回 `null`，视图层应渲染空画面等待而不应抛出异常。
     */
    fun viewHandle(): Any?
}

/** 引擎事件 */
interface PlayerListener {

    /** 就绪（可播）。`durationMs` 未知时为 0 */
    fun onReady(durationMs: Long)

    /** 首帧可渲染 / 开始播放 */
    fun onPlaying()

    fun onPaused()

    /** 缓冲开始/结束 */
    fun onBuffering(active: Boolean)

    /** 播放完成（到达末尾） */
    fun onCompleted()

    /**
     * 播放发生错误时触发的回调。
     *
     * @param kind 跨平台错误分类，用于决定是否切换线路，见 [PlaybackErrorKind]
     * @param code 底层引擎原始错误码，仅用于日志与排障，业务逻辑不应依赖
     * @param message 原始错误描述文本，仅用于日志
     */
    fun onError(kind: PlaybackErrorKind, code: Int, message: String)

    /** 视频尺寸（0x0 表示尚无视频轨，供「有声音没画面」的判定） */
    fun onVideoSize(width: Int, height: Int)
}

/**
 * 全局唯一播放引擎的宿主接口，由平台壳层装配注入。
 *
 * 实现须保证全应用单例，且引用计数仅代表当前活跃的渲染表面数量；计数归零时仅暂停引擎而不释放实例，避免频繁重建解码器。
 */
interface PlayerEngineHost {

    /** 取（必要时创建）全局引擎 */
    fun engine(): PlayerEngine

    /**
     * 发现页预览专用引擎。默认等同 [engine]，由 Android 壳通过
     * `UiDeps.engineHost` 覆盖为独立实例（更低的起播缓冲门槛）——
     * 预览卡顿可接受，正式播放不能。其它平台无第二个播放器，保持默认。
     */
    fun previewEngine(): PlayerEngine = engine()

    /**
     * 取当前已创建的预览引擎，**不创建**。未创建返回 null。
     * 发现页点进详情时用它把正在播的媒体交回会话，避免重新 setMedia。
     * 默认 null：没有独立预览实例的平台不做伪交接（[engine] 不算预览）。
     */
    fun previewEngineIfAny(): PlayerEngine? = null

    /**
     * 获取当前已存在的引擎实例；尚未创建时返回 `null`。
     *
     * 与 [engine] 不同，本方法无创建副作用，适用于仅在已有引擎时挂载内嵌播放位的场景。
     */
    fun peek(): PlayerEngine?

    /** 有表面开始显示 */
    fun surfaceActive()

    /**
     * 有表面停止显示；计数归零时暂停（**不释放**），但交接窗口内保留引擎以便无缝接管。
     */
    fun surfaceInactive()

    /** 强制释放（进程级清理 / 排障用） */
    fun forceRelease()

    /** 当前表面计数（排障用） */
    fun surfaceCount(): Int

    /**
     * 标识从发现页到详情页的播放表面交接是否正在进行。
     *
     * 交接空窗期内壳层应保留预览引擎而非因表面归零直接暂停，待详情页挂载完成或判定交接失败后再清除；默认返回 `false`。
     */
    fun isHandoffInProgress(): Boolean = false

    /** 标记交接开始/结束，见 [isHandoffInProgress]。 */
    fun setHandoffInProgress(inProgress: Boolean) {}

    /**
     * 暂停除 [keep] 之外本宿主已知的全部播放引擎，维持「同一时刻只有一个引擎出声」不变量。
     *
     * 默认覆盖 [peek]（主引擎）与 [previewEngineIfAny]（预览引擎），仅暂停处于播放/请求播放状态的引擎。
     */
    fun pauseEnginesExcept(keep: PlayerEngine?) {
        peek()?.takeIf { it !== keep && (it.isPlaying || it.playWhenReady) }?.pause()
        previewEngineIfAny()?.takeIf { it !== keep && (it.isPlaying || it.playWhenReady) }?.pause()
    }
}

/**
 * 空播放引擎实现，在平台尚未接入真引擎或引擎不可用时作为安全兜底。
 *
 * 所有控制方法均为空操作，[viewHandle] 恒返回 `null`，由视图层渲染空画面并保证不抛出异常。
 */
object NullPlayerEngine : PlayerEngine {
    override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {}
    override fun play() {}
    override fun pause() {}
    override fun seekTo(positionMs: Long) {}
    override fun setSpeed(speed: Float) {}
    override fun release() {}
    override val currentPosition: Long get() = 0L
    override val duration: Long get() = 0L
    override val isPlaying: Boolean get() = false
    override val currentUrl: String? get() = null
    override fun addListener(listener: PlayerListener) {}
    override fun removeListener(listener: PlayerListener) {}
    override fun viewHandle(): Any? = null
}

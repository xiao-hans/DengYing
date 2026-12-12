package com.dengying.player.ui.pages

/** 发现页中心卡播放、重试、失败提示及与详情页交接恢复的纯判定规则集合，不持有状态以支持 JVM 单元测试。 */
internal object DiscoverPlaybackRules {

    /** 判断卡片是否应绘制海报占位；中心卡媒体就绪后返回 `false`，仅保留黑底与视频渲染面以防海报从透明黑边透出。 */
    fun showPoster(isCenter: Boolean, mediaReady: Boolean): Boolean =
        !isCenter || !mediaReady

    /** 判断中心卡解析失败时是否允许重试；仅在当前为中心卡、解析失败且重试次数 [attempts] 小于 `MAX_CENTER_RETRY` 时返回 `true`。 */
    fun shouldRetry(isCenter: Boolean, failed: Boolean, attempts: Int): Boolean =
        isCenter && failed && attempts < MAX_CENTER_RETRY

    /** 判断是否向用户展示「暂时无法播放」提示；仅当失败且重试次数达到 `MAX_CENTER_RETRY` 时返回 `true`，重试期间保持加载态。 */
    fun showFailure(failed: Boolean, attempts: Int): Boolean =
        failed && attempts >= MAX_CENTER_RETRY

    /** 判断中心卡是否确认最终无法播放：须同时满足地址为空、全部源检索完成（[allSourcesDone]）且重试次数用尽。 */
    fun finalFailure(emptyUrl: Boolean, attempts: Int, allSourcesDone: Boolean): Boolean =
        showFailure(failed = emptyUrl && allSourcesDone, attempts = attempts)

    /** 中心卡解析失败后的总尝试次数（含首次批量解析）。 */
    const val MAX_CENTER_RETRY = 3

    /**
     * 发现页转圈是否可见。
     *
     * 解析中和引擎缓冲都要转圈；失败态优先显示「看不了」，不转圈。
     */
    fun showSpinner(resolving: Boolean, buffering: Boolean, failed: Boolean): Boolean =
        (resolving || buffering) && !failed

    /**
     * 从发现页进入详情时的续播位置。
     *
     * 只有视频真的在播（mediaReady）才带位置；否则 -1（详情页按常规流程走）。
     */
    fun handoffStartAtMs(mediaReady: Boolean, positionMs: Long): Long =
        if (mediaReady && positionMs >= 0L) positionMs else -1L

    /**
     * 判断从详情页返回发现页后是否需显式恢复预览引擎播放。
     *
     * 仅当确实由发现页交接过媒体（[adoptedFromDiscovery]）且预览地址仍可用（[previewMediaAvailable]）时返回 `true`，避免误唤醒其他影片。
     */
    fun shouldResumeDiscoveryAfterDetail(
        adoptedFromDiscovery: Boolean,
        previewMediaAvailable: Boolean,
    ): Boolean = adoptedFromDiscovery && previewMediaAvailable

    /** 从完整详情路由里读出发现页交接位置；没带或解析失败视为无交接。 */
    fun routeStartAtMs(route: String): Long =
        route.substringAfter("startAtMs=", "")
            .substringBefore('&')
            .toLongOrNull() ?: -1L

    /** 该详情入口是否由发现页平滑交接发起（位置 >= 0）。 */
    fun isDiscoveryHandoffRoute(route: String): Boolean = routeStartAtMs(route) >= 0L

    /**
     * 判断播放器会话状态是否可激活详情页内嵌位。
     *
     * 仅当会话归属于当前影片（[sessionBelongsToPage]）或已承接来自发现页的预览交接（[adoptedFromDiscovery]）时返回 `true`，否则保持选集空态。
     */
    fun shouldActivateInlineSession(
        sessionBelongsToPage: Boolean,
        adoptedFromDiscovery: Boolean,
        displayEngineActive: Boolean,
    ): Boolean = sessionBelongsToPage || adoptedFromDiscovery || displayEngineActive
}

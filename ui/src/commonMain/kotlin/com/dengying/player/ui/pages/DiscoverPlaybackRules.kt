package com.dengying.player.ui.pages

/** 发现页中心卡播放、重试、失败提示及与详情页交接恢复的纯判定规则集合，不持有状态以支持 JVM 单元测试。 */
/** 详情页返回发现页时的状态迁移动作。 */
internal enum class DiscoverReturnAction {
    CANCELED,
    IGNORE_OTHER_EPISODE,
    INHERIT_PLAY,
    INHERIT_PAUSED,
}

/** 发现页自动播放/恢复时的引擎动作。 */
internal enum class DiscoverResumeAction(val paused: Boolean) {
    SET_MEDIA_PLAY(false),
    SET_MEDIA_PAUSED(true),
    SEEK_PLAY(false),
    SEEK_PAUSED(true),
    PLAY_ONLY(false),
    PAUSE_ONLY(true),
}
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
     * 发现页点击卡片进入详情时的交接位置（ms）。
     *
     * 只有卡片在视口中心、卡片自身已有非空直链、引擎里装的正是这条直链、位置非负时返回位置，否则 -1。
     */
    fun cardHandoffStartAtMs(
        isCenter: Boolean,
        cardUrl: String?,
        engineUrl: String?,
        positionMs: Long,
    ): Long {
        if (!isCenter) return -1L
        val card = cardUrl?.takeIf { it.isNotBlank() } ?: return -1L
        if (engineUrl != card) return -1L
        return if (positionMs >= 0L) positionMs else -1L
    }

    /**
     * 中心卡媒体是否真的可渲染：本卡起播过、未被抑制、解析结果非空且引擎持有同一条直链。
     */
    fun cardMediaReady(
        isCenter: Boolean,
        loadedByCard: Boolean,
        hitUrl: String?,
        engineUrl: String?,
        suppressed: Boolean,
    ): Boolean {
        if (!isCenter || !loadedByCard || suppressed) return false
        val hit = hitUrl?.takeIf { it.isNotBlank() } ?: return false
        return engineUrl == hit
    }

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

    /**
     * 决定发现页中心卡在当前引擎状态下的动作（M2）。
     *
     * - URL 或 headers 不同：必须 setMedia 到目标位置；
     * - 同 URL+headers 且 `target > 0 && drift > 1500`：未就绪/不可 seek 引擎重新 setMedia，否则 seekTo；
     * - keptPlaying=true 且 drift <= 1500：保持连续播放，不重载（PLAY_ONLY）；
     * - 返回暂停态：命中 setMedia/seek 后保持 pause，永不 play。
     */
    fun decideDiscoverResume(
        sameUrlAndHeaders: Boolean,
        keptPlaying: Boolean,
        holdPaused: Boolean,
        targetMs: Long,
        currentPosMs: Long,
        engineReadyForSeek: Boolean,
    ): DiscoverResumeAction {
        val safeTarget = targetMs.coerceAtLeast(0L)
        if (!sameUrlAndHeaders) {
            return if (holdPaused) DiscoverResumeAction.SET_MEDIA_PAUSED else DiscoverResumeAction.SET_MEDIA_PLAY
        }
        val drift = kotlin.math.abs(currentPosMs - safeTarget)
        if (safeTarget > 0L && drift > 1500L && !(keptPlaying && drift <= 1500L)) {
            if (!engineReadyForSeek) {
                return if (holdPaused) DiscoverResumeAction.SET_MEDIA_PAUSED else DiscoverResumeAction.SET_MEDIA_PLAY
            }
            return if (holdPaused) DiscoverResumeAction.SEEK_PAUSED else DiscoverResumeAction.SEEK_PLAY
        }
        return if (holdPaused) DiscoverResumeAction.PAUSE_ONLY else DiscoverResumeAction.PLAY_ONLY
    }

    fun decideReturnHandoff(
        hasMedia: Boolean,
        episodeIndex: Int,
        wasPlaying: Boolean,
    ): DiscoverReturnAction =
        when {
            !hasMedia -> DiscoverReturnAction.CANCELED
            episodeIndex != 0 -> DiscoverReturnAction.IGNORE_OTHER_EPISODE
            wasPlaying -> DiscoverReturnAction.INHERIT_PLAY
            else -> DiscoverReturnAction.INHERIT_PAUSED
        }

    /** 发现页离开组合时是否允许预览引擎继续播放：交接窗口内、引擎已被会话接管，或详情返回正在等待落地时允许。 */
    fun shouldKeepPreviewAliveOnLeave(
        handoffInProgress: Boolean,
        adoptedBySession: Boolean = false,
        pendingReturn: Boolean = false,
    ): Boolean = handoffInProgress || adoptedBySession || pendingReturn

    /**
     * M3 解析写回栅栏：代际匹配、目标尚未有结果且当前不处于等待详情返回窗口时才允许写回。
     */
    fun canWriteResolution(
        currentGeneration: Int,
        capturedGeneration: Int,
        resolvedPresent: Boolean,
        awaitingReturn: Boolean,
    ): Boolean = currentGeneration == capturedGeneration && !resolvedPresent && !awaitingReturn

    /**
     * 发现页试看→全片后台升级写回与切流门禁（P1 竞态防护）。
     *
     * 只有仍停留在当前发现页中心卡、未进入详情交接/等待返回、引擎未被会话接管、未被置为暂停/禁止播放且媒体仍为原试看链时才允许切流起播。
     */
    fun canApplyDiscoverTrialUpgrade(
        active: Boolean,
        sameCenterIndex: Boolean,
        sameMediaUrl: Boolean,
        sameGeneration: Boolean,
        pendingReturn: Boolean,
        awaitingReturn: Boolean,
        handoffInProgress: Boolean,
        engineAdoptedBySession: Boolean,
        heldPaused: Boolean,
        suppressed: Boolean,
    ): Boolean =
        active &&
            sameCenterIndex &&
            sameMediaUrl &&
            sameGeneration &&
            !pendingReturn &&
            !awaitingReturn &&
            !handoffInProgress &&
            !engineAdoptedBySession &&
            !heldPaused &&
            !suppressed
}

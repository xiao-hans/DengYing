package com.dengying.player.playback.cast

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.dengying.player.domain.playback.CastUtil
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.CastDevice
import com.dengying.player.playback.cast.CastEvent
import com.dengying.player.playback.cast.CastMedia
import com.dengying.player.playback.cast.DisconnectCause
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadOptions
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient

/**
 * 基于 Google Cast 与 `MediaRouter` 的 Android 投屏控制器实现，通过程序化路由选择与 [SessionManagerListener] 管理投屏生命周期，适配单 Activity Compose 界面。
 *
 * 所有失败均经 [CastUtil.classifyCastFailure] 归类映射，设备列表与状态回调统一通过 [mainHandler] 投递至主线程。
 */
class GmsCastController(private val context: Context) : CastController {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** null 表示 GMS 不可用（无 Play 服务 / 未登记 Provider），投屏入口据此禁用。 */
    private val castContext: CastContext? = runCatching {
        CastContext.getSharedInstance(context.applicationContext)
    }.getOrNull()

    private val selector: MediaRouteSelector? = castContext?.let {
        MediaRouteSelector.Builder()
            .addControlCategory(
                CastMediaControlIntent.categoryForCast(
                    DengYingCastOptionsProvider.RECEIVER_APPLICATION_ID,
                ),
            )
            .build()
    }

    private val router: MediaRouter? = runCatching {
        MediaRouter.getInstance(context.applicationContext)
    }.getOrNull()

    @Volatile
    private var onDevices: ((List<CastDevice>) -> Unit)? = null

    @Volatile
    private var onState: ((CastEvent) -> Unit)? = null

    @Volatile
    private var discovering = false

    /** 用户主动断开时置 true，用于把 onSessionEnded 区分为「静默回落」。 */
    @Volatile
    private var userEnding = false

    /** 中断操作世代计数器（单调递增），用于在连续或并发握手操作中区分本次 `abortPendingSession` 之前与之后建立的会话。 */
    @Volatile
    private var abortEpoch = 0

    /** [selectDevice] 认领时的中断世代号；与 [abortEpoch] 相等表示当前会话属于有效的新选择，否则视为已被取消的孤儿会话。 */
    @Volatile
    private var selectAbortEpoch = 0

    /** 当前**已建立**会话的令牌（由合并层下发），随事件回传。 */
    @Volatile
    private var sessionToken: String = ""

    /**
     * 在 `selectDevice` 发起后至 `onSessionStarted` 完成前的过渡会话令牌，独立保存以避免并发切换设备时旧会话延迟到达的 `onSessionEnded` 误用新会话的 [sessionToken]。
     */
    @Volatile
    private var pendingToken: String = ""

    /**
     * 会话 id → 令牌。回调里按**该会话自己的** id 取令牌，而不是反查可变字段。
     * Cast SDK 的回调都在主线程，用普通 HashMap 即可。
     */
    private val tokensBySessionId = HashMap<String, String>()

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = publishRoutes()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = publishRoutes()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = publishRoutes()
        override fun onRouteSelected(
            router: MediaRouter,
            route: MediaRouter.RouteInfo,
            reason: Int,
            requestedRoute: MediaRouter.RouteInfo,
        ) = publishRoutes()
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) =
            publishRoutes()
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionStarted(session: CastSession, sessionId: String) =
            onSessionUp(session, sessionId)
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            val token = pendingToken.ifEmpty { sessionToken }
            pendingToken = ""
            emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true, sessionId = token))
        }
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionEnded(session: CastSession, error: Int) {
            val token = releaseToken(session.sessionId)
            val cause = if (userEnding) DisconnectCause.UserInitiated else DisconnectCause.LinkLost
            userEnding = false
            if (token == sessionToken) sessionToken = ""
            emit(CastEvent.Disconnected(cause, token))
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) =
            onSessionUp(session, session.sessionId)
        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            val token = pendingToken.ifEmpty { sessionToken }
            pendingToken = ""
            emit(CastEvent.Failed(CastUtil.Stage.Link, hasAddress = true, sessionId = token))
        }
        override fun onSessionSuspended(session: CastSession, reason: Int) {
            val token = tokenOf(session.sessionId).ifEmpty { sessionToken }
            emit(CastEvent.Disconnected(DisconnectCause.LinkLost, token))
        }
    }

    /**
     * 会话建立与恢复的统一收口（供 [onSessionStarted] 与 [onSessionResumed] 调用）。
     *
     * 当会话认领的世代落后于 [abortEpoch] 时，判定为已被 `abortPendingSession()` 取消的残留回调并忽略，避免发出误导的 `Connected` 状态。
     */
    private fun onSessionUp(session: CastSession, sessionId: String?) {
        val pending = pendingToken
        pendingToken = ""
        val id = sessionId.orEmpty()
        val token = pending.ifEmpty { tokenOf(id).ifEmpty { sessionToken } }
        if (selectAbortEpoch != abortEpoch) {
            bindToken(id, abortedToken(id))
            userEnding = false
            runCatching { castContext?.sessionManager?.endCurrentSession(true) }
            return
        }
        if (token.isEmpty()) {
            bindToken(id, abortedToken(id))
            userEnding = false
            runCatching { castContext?.sessionManager?.endCurrentSession(true) }
            return
        }
        userEnding = false
        sessionToken = token
        bindToken(id, token)
        emit(CastEvent.Connected(token))
    }

    /** 孤儿会话的哨兵令牌：不匹配合并层的任何 activeToken，保证它的收尾事件被丢弃。 */
    private fun abortedToken(sessionId: String): String = "gms#aborted:" + sessionId

    override fun isAvailable(): Boolean =
        castContext != null && selector != null && router != null

    override fun startDiscovery(
        onDevices: (List<CastDevice>) -> Unit,
        onState: (CastEvent) -> Unit,
    ) {
        this.onDevices = onDevices
        this.onState = onState
        val cc = castContext
        val sel = selector
        val mr = router
        if (cc == null || sel == null || mr == null) {
            emit(CastEvent.Failed(CastUtil.Stage.Precheck, hasAddress = true))
            return
        }
        if (discovering) {
            mainHandler.post { publishRoutes() }
            return
        }
        discovering = true
        mainHandler.post {
            cc.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
            mr.addCallback(sel, routeCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            publishRoutes()
        }
    }

    override fun stopDiscovery() {
        if (!discovering) return
        discovering = false
        val cc = castContext
        val mr = router
        mainHandler.post {
            runCatching { mr?.removeCallback(routeCallback) }
            runCatching { cc?.sessionManager?.removeSessionManagerListener(sessionListener, CastSession::class.java) }
        }
    }

    override fun selectDevice(deviceId: String, sessionToken: String): Boolean {
        val cc = castContext
        val mr = router
        val sel = selector
        if (cc == null || mr == null || sel == null) return false
        val route = mr.routes.firstOrNull { it.id == deviceId && it.matchesSelector(sel) }
            ?: return false
        pendingToken = sessionToken.ifEmpty { "gms#" + deviceId }
        selectAbortEpoch = abortEpoch
        mainHandler.post { mr.selectRoute(route) }
        return true
    }

    override fun abortPendingSession() {
        abortEpoch += 1
        userEnding = castContext?.sessionManager?.currentCastSession != null
        pendingToken = ""
        runCatching { castContext?.sessionManager?.endCurrentSession(true) }
    }

    override fun load(media: CastMedia): Boolean {
        val client: RemoteMediaClient = castContext
            ?.sessionManager
            ?.currentCastSession
            ?.remoteMediaClient
            ?: return false
        val token = sessionToken
        if (!CastUtil.isCastableUrl(media.url)) {
            emit(CastEvent.Failed(CastUtil.Stage.Precheck, hasAddress = false, sessionId = token))
            return false
        }
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, media.title)
            if (media.subtitle.isNotEmpty()) putString(MediaMetadata.KEY_SUBTITLE, media.subtitle)
        }
        val info = MediaInfo.Builder(media.url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(media.contentType.ifEmpty { guessContentType(media.url) })
            .setMetadata(metadata)
            .build()
        val options = MediaLoadOptions.Builder()
            .setAutoplay(true)
            .setPlayPosition(media.startPositionMs)
            .build()
        mainHandler.post {
            val result = client.load(info, options)
            result.setResultCallback { channelResult ->
                val status = channelResult.status
                if (status.isSuccess) {
                    emit(CastEvent.HandoffStarted(token, media.startPositionMs))
                } else {
                    emit(CastEvent.Failed(CastUtil.Stage.Remote, hasAddress = true, sessionId = token))
                }
            }
        }
        return true
    }

    /** 投屏态下界面控件的薄转发：只作用于远端，不再驱动本机引擎。 */
    override fun pause(): Boolean = remoteClient()?.let { client ->
        mainHandler.post { runCatching { client.pause() } }
        true
    } ?: false

    override fun resume(): Boolean = remoteClient()?.let { client ->
        mainHandler.post { runCatching { client.play() } }
        true
    } ?: false

    override fun seekTo(positionMs: Long): Boolean = remoteClient()?.let { client ->
        mainHandler.post { runCatching { client.seek(positionMs) } }
        true
    } ?: false

    private fun remoteClient(): RemoteMediaClient? =
        castContext?.sessionManager?.currentCastSession?.remoteMediaClient

    override fun endSession() {
        userEnding = castContext?.sessionManager?.currentCastSession != null
        val cc = castContext
        if (cc == null) {
            userEnding = false
            emit(CastEvent.Disconnected(DisconnectCause.UserInitiated))
            return
        }
        mainHandler.post { cc.sessionManager.endCurrentSession(true) }
    }

    override fun release() {
        stopDiscovery()
        onDevices = null
        onState = null
        sessionToken = ""
        pendingToken = ""
        tokensBySessionId.clear()
    }

    private fun bindToken(sessionId: String?, token: String) {
        val id = sessionId.orEmpty()
        if (id.isEmpty()) return
        tokensBySessionId[id] = token
    }

    private fun tokenOf(sessionId: String?): String =
        tokensBySessionId[sessionId.orEmpty()].orEmpty()

    /** 取出并移除某个会话的令牌（会话结束时调用，避免表无限增长）。 */
    private fun releaseToken(sessionId: String?): String =
        tokensBySessionId.remove(sessionId.orEmpty()).orEmpty()

    private fun publishRoutes() {
        val mr = router ?: return
        val sel = selector ?: return
        val defaultId = mr.defaultRoute?.id
        val devices = mr.routes
            .asSequence()
            .filter { it.id != defaultId && it.matchesSelector(sel) }
            .map { CastDevice(id = it.id, name = it.name?.toString().orEmpty().ifEmpty { "投屏设备" }) }
            .toList()
        post { onDevices?.invoke(devices) }
    }

    private fun emit(event: CastEvent) = post { onState?.invoke(event) }

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun guessContentType(url: String): String {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.contains(".m3u8") -> "application/x-mpegURL"
            path.contains(".mpd") -> "application/dash+xml"
            path.contains(".mp4") -> "video/mp4"
            path.contains(".mkv") -> "video/x-matroska"
            else -> "video/*"
        }
    }
}

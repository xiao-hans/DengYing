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
 * 基于 Google Cast 框架的真实投屏通道（Android 侧，FR-418..423）。
 *
 * ## 为什么用 MediaRouter 而不是 CastButtonFactory 的对话框
 *
 * `CastButtonFactory` 提供的 `MediaRouteButton` / `MediaRouteDialogFactory` 依赖
 * AppCompat 主题与 FragmentActivity，而本应用是单 Activity + 纯 Compose、
 * 主题是 `Theme.DengYing`（非 AppCompat）。故这里用**程序化选择**：
 * 自己注册 [MediaRouter.Callback] 拿设备列表，用户点设备后调
 * [MediaRouter.selectRoute] —— 这一步会让 Cast 框架建立 [CastSession]，
 * 随后由 [SessionManagerListener] 把生命周期事件回给 ViewModel。
 * 界面仍是 `PlayerScreen` 里的 Compose 设备选择面板，无 Android View 混入。
 *
 * ## 失败分流
 *
 * 所有失败都经 [CastUtil.classifyCastFailure] 分类，由 ViewModel 映射文案：
 *  - 没有活动会话就下发 → [CastUtil.Stage.Link] / `hasAddress=true` → 设备不可达；
 *  - `RemoteMediaClient.load` 返回失败 → [CastUtil.Stage.Remote] → 远端拉流失败；
 *  - 会话被系统回收 / 接收端离线 → [DisconnectCause.LinkLost]，回落本机播放。
 *
 * ## 线程
 *
 * MediaRouter / Cast SDK 的回调都在主线程；这里用 [mainHandler] 把所有
 * [onDevices] / [onState] 回调统一 post 回主线程再交给 ViewModel，避免
 * ViewModel 在任意线程写 `mutableStateOf`。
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

    /**
     * abort 的世代号，只增不减。
     *
     * 【为什么不能用 bool】[abortPendingSession] 里的 `endCurrentSession(true)` 在
     * 会话尚未建立时是 no-op；布尔量无法区分「本次 abort 之后才建起来的会话」与
     * 「上一次 abort 残留的 true」，前者必须就地结束，后者不能误伤随后建立的新会话。
     */
    @Volatile
    private var abortEpoch = 0

    /**
     * [selectDevice] 认领到的 abort 世代。
     *
     * 与 [abortEpoch] 相等 ⇒ 正在建立的会话属于一次**新的**选择；
     * 不相等 ⇒ 该会话是 abort 之后没人认领的孤儿，见 [onSessionUp]。
     */
    @Volatile
    private var selectAbortEpoch = 0

    /** 当前**已建立**会话的令牌（由合并层下发），随事件回传。 */
    @Volatile
    private var sessionToken: String = ""

    /**
     * `selectDevice` 之后、`onSessionStarted` 之前那一段的令牌。
     *
     * 【为什么单独存一份】握手期换设备的调用链是 `abortPendingSession()` → `selectDevice()`
     * 连续两步，若回调里直接读 [sessionToken]（emit 那一刻才读），旧会话迟到的
     * `onSessionEnded` 会拿到**新**令牌，被合并层当成新会话收尾 → 新会话变孤儿。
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
            // 用**结束掉的这个会话**自己的令牌上报；旧会话迟到时它天然不等于新令牌，
            // 合并层会丢掉它，新会话不会被误清。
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
            // 【与 onSessionStartFailed 同口径】恢复已有会话属于 selectDevice 认领的那一次选择，
            // 令牌在 pendingToken 上；此时 sessionToken 还是上一轮的值（首次投屏就是空串），
            // 直接上报会被合并层的严格令牌校验丢弃，用户永久卡在「正在连接投屏设备…」。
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
     * 会话建立/恢复的统一收口（[onSessionStarted] 与 [onSessionResumed] 共用）。
     *
     * 【为什么要认 abort 世代】`abortPendingSession()` 的 `endCurrentSession(true)` 在
     * 会话还没建起来时是 no-op，而 abort 之后这个会话仍会晚一步 onSessionStarted。
     * 若照旧 emit `Connected`，合并层要么因空令牌把它丢掉、要么把它当成当前会话——
     * 两种结局都是「电视在播、界面没有停止入口」的孤儿。世代号能精确区分：
     * 会话认领的世代落后于 [abortEpoch] ⇒ 它是 abort 之后没人要的残留。
     */
    private fun onSessionUp(session: CastSession, sessionId: String?) {
        // pendingToken 只属于「一次选择」，无论后面走哪条分支都必须消费掉，
        // 否则下一次会话会误领到上一次的令牌。
        val pending = pendingToken
        pendingToken = ""
        val id = sessionId.orEmpty()
        val token = pending.ifEmpty { tokenOf(id).ifEmpty { sessionToken } }
        if (selectAbortEpoch != abortEpoch) {
            // 【abort 之后的会话直接结束】先给它绑一个不会被任何在途选择认领的哨兵令牌，
            // 这样它随后回吐的 onSessionEnded 在合并层里天然不匹配、不会误清新会话。
            bindToken(id, abortedToken(id))
            userEnding = false
            runCatching { castContext?.sessionManager?.endCurrentSession(true) }
            return
        }
        if (token.isEmpty()) {
            // 【空令牌不能上报】合并层把空令牌当通配符，界面会被一个无法管理的残留会话
            // 误报成「已在投屏」，而且随后它的断开还会清掉真正的新会话。没有令牌就说明
            // 这次恢复没有任何 selectDevice 认领（进程重启后 GMS 自动恢复的旧会话），
            // 保留它只会在后台继续播，故同样绑哨兵并结束。
            bindToken(id, abortedToken(id))
            userEnding = false
            runCatching { castContext?.sessionManager?.endCurrentSession(true) }
            return
        }
        // abort 期间残留的 userEnding 必须在这里复位，否则之后真实的链路断开会
        // 被 onSessionEnded 判成用户主动，用户丢掉「投屏已断开」提示。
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
            // GMS 不可用：投屏入口虽被 isAvailable() 禁用，仍要给一次明确失败分流，
            // 避免用户从别处触发点击后静默无反应。
            emit(CastEvent.Failed(CastUtil.Stage.Precheck, hasAddress = true))
            return
        }
        if (discovering) {
            // 【已在发现中也要重发列表】ViewModel 每次开面板都会把 castDevices 清成空列表；
            // 若这里直接 return，回调虽已登记但没人再触发 publishRoutes()，
            // 纯 Chromecast 用户会永远停在「正在搜索设备…」。onDevices/onState 已在上面重新赋值，保留即可。
            //
            // 【谁会走到这个分支】ViewModel 关面板时是会 stopDiscovery() 的，但会话在途
            // （刚 selectDevice、Connected 未到）时只记一个待办、推迟到会话收尾再停；
            // 握手成功后更是刻意不停 —— 因为下面 stopDiscovery() 会把 sessionListener 摘掉，
            // 而 Connected/Disconnected 只从这个监听器出站。所以「会话活着 + discovering 仍为 true」
            // 是正常状态，不是漏停。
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
        // 只写 pending：会话真正 started 时才把它绑到 sessionId 上（见 sessionListener）。
        pendingToken = sessionToken.ifEmpty { "gms#" + deviceId }
        // 【认领 abort 世代】把这次选择锚在当前世代上，随后建立的会话才算「有人要」；
        // 若中途又发生 abort，世代号会继续前进，late-start 的会话即可被识别为孤儿
        // （见 onSessionUp）。
        selectAbortEpoch = abortEpoch
        mainHandler.post { mr.selectRoute(route) }
        return true
    }

    override fun abortPendingSession() {
        // 握手期取消：会话可能已经建起来但媒体还没 load，直接结束它（不再回事件）。
        // 不清 sessionToken —— 让随后到达的 onSessionEnded 仍按**旧会话自己的**令牌上报，
        // 合并层据此丢弃它，不会误伤紧接着建立的新会话。
        abortEpoch += 1
        // 【userEnding 只在真有会话可结束时置位】否则 endCurrentSession(true) 是 no-op，
        // 布尔量会一直残留到下一个会话，把它真实的链路断开误判成 UserInitiated。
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
        // 【令牌就地捕获】下发是一个异步往返，回来时可能已经换了会话。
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
        // 【userEnding 只在真有会话可结束时置位】与 abortPendingSession 同口径：
        // 没有当前会话时 endCurrentSession(true) 是 no-op，布尔量会残留到下一次真实的
        // 链路断开，被 onSessionEnded 误判成 UserInitiated，用户丢掉「投屏已断开」提示。
        userEnding = castContext?.sessionManager?.currentCastSession != null
        val cc = castContext
        if (cc == null) {
            // 没有 GMS 就没有会话可结束；必须立刻给一次「已断开」，否则调用方
            // 会一直停在「正在断开投屏…」且 castConnected 永不复位。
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

    // ------------------------------------------------------------------ 内部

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

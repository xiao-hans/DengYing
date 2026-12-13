@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.dengying.player.player

import com.dengying.player.platform.Log
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.toKString
import cnames.structs.OH_AVFormat
import cnames.structs.OH_AVPlayer
import platform.ArkGraphics2D.NativeWindow.OHNativeWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.AVCodecKit.Core.OH_AVFormat_GetIntValue
import platform.AVCodecKit.Core.OH_AVFormat_GetLongValue
import platform.MediaKit.AVPlayer.*
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.abs

/**
 * 基于 MediaKit 原生 AVPlayer（`libavplayer.so`）的鸿蒙播放引擎实现。
 *
 * 原生回调在校验归属后派发至主线程，`ReleaseSync` 在后台执行并按 window 串行化以防止并发消费冲突。
 * 当前通过 `SetURLSource` 播放，自定义请求头暂不生效；`Prepare` 后若 surface 重建会自动重设媒体并恢复播放状态。
 */
class OhosPlayerEngine : PlayerEngine {

    private companion object {
        const val TAG = "DY/OhosPlayer"

        /** 等待期间 surface 连续重建的上限，避免绑定协程长时间打转。 */
        const val MAX_BIND_ATTEMPTS = 8

        const val STATE_IDLE = 0
        const val STATE_INITIALIZED = 1
        const val STATE_PREPARED = 2
        const val STATE_PLAYING = 3
        const val STATE_PAUSED = 4
        const val STATE_STOPPED = 5
        const val STATE_COMPLETED = 6
        const val STATE_RELEASED = 7
        const val STATE_ERROR = 8

        const val INFO_EOS = 3
        const val INFO_STATE_CHANGE = 4
        const val INFO_POSITION_UPDATE = 5
        const val INFO_RESOLUTION_CHANGE = 8
        const val INFO_BUFFERING_UPDATE = 9
        const val INFO_DURATION_UPDATE = 12

        val SEEK_CLOSEST: AVPlayerSeekMode = 2u

        val SPEED_TABLE: List<Pair<Float, AVPlaybackSpeed>> = listOf(
            0.125f to AVPlaybackSpeed.AV_SPEED_FORWARD_0_125_X,
            0.25f to AVPlaybackSpeed.AV_SPEED_FORWARD_0_25_X,
            0.5f to AVPlaybackSpeed.AV_SPEED_FORWARD_0_50_X,
            0.75f to AVPlaybackSpeed.AV_SPEED_FORWARD_0_75_X,
            1f to AVPlaybackSpeed.AV_SPEED_FORWARD_1_00_X,
            1.25f to AVPlaybackSpeed.AV_SPEED_FORWARD_1_25_X,
            1.5f to AVPlaybackSpeed.AV_SPEED_FORWARD_1_50_X,
            1.75f to AVPlaybackSpeed.AV_SPEED_FORWARD_1_75_X,
            2f to AVPlaybackSpeed.AV_SPEED_FORWARD_2_00_X,
            3f to AVPlaybackSpeed.AV_SPEED_FORWARD_3_00_X,
        )
    }

    /**
     * 原生回调归属校验锚点，作为 `userData` 传入 `OH_AVPlayer`。
     *
     * 回调触发时核对实例代次、player 指针与激活状态，丢弃已替换或已释放实例的迟到事件。
     */
    private class CallbackAnchor(
        val engine: OhosPlayerEngine,
        val generation: Long,
        val player: CPointer<OH_AVPlayer>,
    ) {
        /** 释放前置 false；在途回调看到后不再触碰引擎状态。 */
        @Volatile
        var active: Boolean = true

        /** player 指针匹配（SDK 未回传时退化为只看代次）。 */
        fun matches(cbPlayer: CPointer<OH_AVPlayer>?): Boolean =
            cbPlayer == null || cbPlayer == player
    }

    /** 监听器快照，回调线程与主线程并发读写；K/N 新内存模型下 @Volatile 引用即可。 */
    @Volatile
    private var listeners: List<PlayerListener> = emptyList()

    /**
     * 主线程派发：native 回调线程只做最小记录与归属校验，真正的状态改写和
     * listener 通知都投到这里（PlayerEngine 契约要求主线程回调）。
     * PlaybackSession 本身也跑在 Dispatchers.Main，故 ohos 上的 Main 调度器可用。
     */
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** ReleaseSync 会阻塞（非 idle 时较长），单独放后台，绝不占主线程/UI。 */
    private val releaseScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 封装单次后台 `ReleaseSync` 的挂起等待信号与结果状态。
     *
     * 用于在主线程协程中串行等待同一 window 上的旧播放器释放完成后再绑定新实例，不同 window 互不阻塞。
     */
    /** 一次 ReleaseSync 的完成信号与结果；[failed] 在 complete 之前由后台线程写入。 */
    private class ReleaseTask(val done: CompletableDeferred<Unit>) {
        @Volatile
        var failed: Boolean = false
    }

    private val pendingReleases =
        mutableMapOf<CPointer<OHNativeWindow>, MutableList<ReleaseTask>>()
    private val windowGates = mutableMapOf<CPointer<OHNativeWindow>, Mutex>()

    /**
     * 记录 `ReleaseSync` 失败的 native window 集合。
     *
     * 此类 window 可能仍被原生层占用，需阻止后续 `SetVideoSurface` 绑定直至 surface 重建。
     */
    private val blockedWindows = mutableSetOf<CPointer<OHNativeWindow>>()

    private fun gateFor(w: CPointer<OHNativeWindow>): Mutex =
        windowGates.getOrPut(w) { Mutex() }

    private fun trackRelease(window: CPointer<OHNativeWindow>?, task: ReleaseTask) {
        if (window == null) return
        pendingReleases.getOrPut(window) { mutableListOf() }.add(task)
        task.done.invokeOnCompletion {
            val failed = task.done.isCancelled || task.failed
            mainScope.launch {
                pendingReleases[window]?.let { list ->
                    list.remove(task)
                    if (list.isEmpty()) pendingReleases.remove(window)
                }
                if (failed) {
                    blockedWindows.add(window)
                    Log.w(TAG, "window marked unbindable: previous ReleaseSync failed")
                }
            }
        }
    }

    /**
     * 等该 window 上所有未完成的 ReleaseSync。返回 false 表示其中一次失败，
     * 该 window 已被标记为不可再绑定，调用方不得 SetVideoSurface。
     * 循环重查，避免等待期间又有新的 release 入表却被漏掉。
     */
    private suspend fun awaitWindowReleased(w: CPointer<OHNativeWindow>): Boolean {
        while (true) {
            if (blockedWindows.contains(w)) return false
            val list = pendingReleases[w] ?: return true
            val it = list.iterator()
            while (it.hasNext()) {
                val task = it.next()
                if (!task.done.isCompleted) continue
                if (task.done.isCancelled || task.failed) {
                    blockedWindows.add(w)
                    Log.w(TAG, "window marked unbindable: previous ReleaseSync failed")
                    return false
                }
                it.remove()
            }
            if (list.isEmpty()) {
                pendingReleases.remove(w)
                return !isWindowBlocked(w)
            }
            list.map { it.done }.awaitAll()
        }
    }

    /** 直接看任务结果，不依赖「清理协程已先于绑定协程执行」的调度顺序。 */
    private fun isWindowBlocked(w: CPointer<OHNativeWindow>): Boolean =
        blockedWindows.contains(w) || pendingReleases[w]?.any { it.failed } == true

    @Volatile
    private var player: CPointer<OH_AVPlayer>? = null

    /** 当前显示面。surface 可能在 player 之前/之后到达，统一由 [onVideoSurfaceChanged] 维护。 */
    @Volatile
    private var videoWindow: CPointer<OHNativeWindow>? = null

    /**
     * 当前播放器持有的目标显示窗口指针，对应 `[OhosVideoSurfaceBridge.retainForPlayerRelease]` 增加的原生引用。
     *
     * 仅在 `OH_AVPlayer_ReleaseSync` 返回后释放引用，防止并发销毁引发悬垂指针访问。
     */
    @Volatile
    private var boundWindow: CPointer<OHNativeWindow>? = null
    private var callbacksAnchor: StableRef<CallbackAnchor>? = null

    /** 每换一次 player 递增，回调按代次过滤旧 player 的异步事件。 */
    private var generation: Long = 0L

    @Volatile
    private var state: Int = STATE_IDLE
    private var durationMs: Long = 0L
    private var positionMs: Long = 0L
    private var playing = false
    private var completedNotified = false

    private var loadedUrl: String? = null
    private var headersJson: String = ""
    private var pendingSeekMs: Long = 0L

    /**
     * `SetURLSource` 已成功返回（native 处于 INITIALIZED）。Prepare 只有在它为
     * true 时才允许发出，避免在 IDLE 上 Prepare 失败或抢在 SetURLSource 之前。
     */
    @Volatile
    private var sourceReady = false

    /** 本轮 player 已发出过 Prepare，防止「setMedia 与 surface 回调都补 Prepare」重复调用。 */
    private var prepareIssued = false
    private var wantPlay = false
    private var speed: Float = 1f

    override fun setMedia(url: String, headersJson: String, startPositionMs: Long) {
        releasePlayer()
        OhosVideoSurfaceBridge.register(this)
        videoWindow = OhosVideoSurfaceBridge.currentWindow()
        loadedUrl = url
        this.headersJson = headersJson
        val safeStartMs = startPositionMs.coerceAtLeast(0L)
        pendingSeekMs = safeStartMs
        wantPlay = false
        completedNotified = false
        durationMs = 0L
        positionMs = safeStartMs
        playing = false
        state = STATE_IDLE

        if (headersJson.isNotEmpty()) {
            Log.w(TAG, "headers ignored: native OH_AVPlayer has no header API ($headersJson)")
        }

        val p = OH_AVPlayer_Create()
        if (p == null) {
            notifyError(PlaybackErrorKind.Unknown, -1, "OH_AVPlayer_Create returned null")
            return
        }
        player = p
        sourceReady = false
        prepareIssued = false

        val anchor = CallbackAnchor(this, generation, p)
        val anchorRef = StableRef.create(anchor)
        callbacksAnchor = anchorRef
        OH_AVPlayer_SetOnInfoCallback(
            p,
            staticCFunction { cbPlayer: CPointer<OH_AVPlayer>?, type: AVPlayerOnInfoType,
                body: CPointer<OH_AVFormat>?, userData: COpaquePointer? ->
                try {
                    val a = userData?.asStableRef<CallbackAnchor>()?.get() ?: return@staticCFunction
                    if (!a.active || !a.matches(cbPlayer)) return@staticCFunction
                    a.engine.dispatchInfoFromCallback(a, type, body)
                } catch (t: Throwable) {
                    Log.w(TAG, "onInfo failed: ${t.message}")
                }
            },
            anchorRef.asCPointer(),
        )
        OH_AVPlayer_SetOnErrorCallback(
            p,
            staticCFunction { cbPlayer: CPointer<OH_AVPlayer>?, code: Int, msg: CPointer<ByteVar>?,
                userData: COpaquePointer? ->
                try {
                    val a = userData?.asStableRef<CallbackAnchor>()?.get() ?: return@staticCFunction
                    if (!a.active || !a.matches(cbPlayer)) return@staticCFunction
                    a.engine.dispatchErrorFromCallback(a, code, msg?.toKString() ?: "")
                } catch (t: Throwable) {
                    Log.w(TAG, "onError failed: ${t.message}")
                }
            },
            anchorRef.asCPointer(),
        )

        val ret = OH_AVPlayer_SetURLSource(p, url)
        if (ret != 0u) {
            player = null
            callbacksAnchor = null
            val failedWindow = boundWindow
            boundWindow = null
            generation++
            state = STATE_ERROR
            loadedUrl = null
            playing = false
            sourceReady = false
            prepareIssued = false
            anchorRef.get().active = false
            releaseAsync(p, failedWindow, anchorRef)
            notifyError(PlaybackErrorKind.SourceGone, ret.toInt(), "SetURLSource failed: $ret")
            return
        }

        sourceReady = true
        val w = videoWindow
        if (w != null) {
            scheduleBind(p)
        } else {
            Log.w(TAG, "no video surface yet: source ready, Prepare deferred until surface arrives")
        }
    }

    override fun play() {
        wantPlay = true
        val p = player ?: return
        if (state == STATE_PREPARED ||
            state == STATE_PAUSED ||
            state == STATE_COMPLETED ||
            state == STATE_STOPPED
        ) {
            applyPendingSeek(p)
            OH_AVPlayer_Play(p)
        }
    }

    override fun pause() {
        wantPlay = false
        val p = player ?: return
        OH_AVPlayer_Pause(p)
    }

    private fun clampSeekMs(ms: Long): Int =
        ms.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    override fun seekTo(positionMs: Long) {
        val targetMs = clampSeekMs(positionMs)
        this.positionMs = targetMs.toLong()
        val p = player ?: return
        if (state == STATE_PREPARED || state == STATE_PLAYING ||
            state == STATE_PAUSED || state == STATE_COMPLETED
        ) {
            OH_AVPlayer_Seek(p, targetMs, SEEK_CLOSEST)
        } else {
            pendingSeekMs = targetMs.toLong()
        }
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed
        val p = player ?: return
        if (state == STATE_PREPARED || state == STATE_PLAYING ||
            state == STATE_PAUSED
        ) {
            OH_AVPlayer_SetPlaybackSpeed(p, avSpeedOf(speed))
        }
    }

    override fun release() {
        wantPlay = false
        loadedUrl = null
        releasePlayer()
        OhosVideoSurfaceBridge.unregister(this)
        listeners = emptyList()
    }

    override val currentPosition: Long
        get() {
            val p = player ?: return positionMs
            return memScoped {
                val t = alloc<IntVar>()
                if (OH_AVPlayer_GetCurrentTime(p, t.ptr) == 0u) t.value.toLong() else positionMs
            }
        }

    override val duration: Long
        get() {
            val p = player ?: return durationMs
            return memScoped {
                val d = alloc<IntVar>()
                if (OH_AVPlayer_GetDuration(p, d.ptr) == 0u) d.value.toLong() else durationMs
            }
        }

    override val isPlaying: Boolean get() = playing

    override val playWhenReady: Boolean get() = wantPlay

    override val currentUrl: String? get() = loadedUrl

    override val supportsCustomHeaders: Boolean get() = false

    override fun addListener(listener: PlayerListener) {
        val current = listeners
        if (current.any { it === listener }) return
        listeners = current + listener
    }

    override fun removeListener(listener: PlayerListener) {
        listeners = listeners.filterNot { it === listener }
    }

    /**
     * 视图绑定口子。画面由 native AVPlayer 直接渲染到 ArkUI XComponent 的
     * surface（见 [OhosVideoSurfaceBridge]），Compose 侧拿不到、也不需要原生视图
     * 句柄，因此恒为 null（合法契约，由 `VideoSurface` 画占位/透明）。
     */
    override fun viewHandle(): Any? = null

    private fun releasePlayer() {
        val p = player
        val releasedWindow = boundWindow
        boundWindow = null
        player = null
        playing = false
        state = STATE_RELEASED
        sourceReady = false
        prepareIssued = false
        generation++

        val anchorRef = callbacksAnchor
        callbacksAnchor = null
        anchorRef?.get()?.active = false

        if (p != null) {
            releaseAsync(p, releasedWindow, anchorRef)
        } else {
            OhosVideoSurfaceBridge.releasePlayerWindow(releasedWindow)
            anchorRef?.dispose()
        }
    }

    /**
     * 在后台线程异步释放播放器实例，并将任务登记到对应 window 供后续绑定串行等待。
     *
     * 若重试后 `ReleaseSync` 仍失败，则保留已失活的锚点与 window 引用以避免原生回调触发 UAF。
     */
    private fun releaseAsync(
        p: CPointer<OH_AVPlayer>,
        window: CPointer<OHNativeWindow>?,
        anchorRef: StableRef<CallbackAnchor>?,
    ) {
        val task = ReleaseTask(CompletableDeferred())
        releaseScope.launch {
            var ret = OH_AVPlayer_ReleaseSync(p)
            if (ret != 0u) {
                Log.w(TAG, "ReleaseSync failed: $ret; retrying once")
                ret = OH_AVPlayer_ReleaseSync(p)
            }
            if (ret != 0u) {
                Log.w(TAG, "ReleaseSync still failed: $ret; keep anchor + window reference")
                task.failed = true
                task.done.complete(Unit)
                return@launch
            }
            OhosVideoSurfaceBridge.releasePlayerWindow(window)
            anchorRef?.dispose()
            task.done.complete(Unit)
        }
        trackRelease(window, task)
    }

    /**
     * 接收 `[OhosVideoSurfaceBridge]` 的显示面变更通知。
     *
     * 在 `Prepare` 前直接补绑新 window；若已进入 `Prepare` 及后续状态，则调用 `[rebuildForSurface]` 重建播放器以确保画面生效。
     */
    fun onVideoSurfaceChanged(window: CPointer<OHNativeWindow>?) {
        videoWindow = window
        if (window == null) return
        val p = player ?: return
        mainScope.launch {
            if (videoWindow != window || player !== p) return@launch
            if (state == STATE_IDLE || state == STATE_INITIALIZED) {
                bindCurrentWindow(p)
            } else {
                rebuildForSurface()
            }
        }
    }

    /**
     * 在 `Prepare` 之后显示面重建时，保留当前媒体地址、请求头、播放进度与起播意图重新创建并绑定播放器。
     *
     * 旧播放器实例在后台异步释放，目标 window 由引用计数保活至释放完成。
     */
    private fun rebuildForSurface() {
        val url = loadedUrl ?: return
        if (player == null) return
        val resume = wantPlay || playing
        val position = if (pendingSeekMs > 0L) pendingSeekMs else currentPosition
        Log.w(TAG, "surface rebuilt after Prepare; re-preparing from ${position}ms")
        setMedia(url, headersJson, position)
        wantPlay = resume
    }

    /**
     * 在主线程协程中串行执行「等待旧释放完成 → 绑定当前 surface → Prepare」。
     *
     * 挂起恢复后需重新读取 `[videoWindow]`，仅对最新有效的显示面执行绑定。
     */
    private fun scheduleBind(p: CPointer<OH_AVPlayer>) {
        mainScope.launch { bindCurrentWindow(p) }
    }

    private suspend fun bindCurrentWindow(p: CPointer<OH_AVPlayer>) {
        repeat(MAX_BIND_ATTEMPTS) {
            if (player !== p) return
            val target = videoWindow ?: return
            if (!awaitWindowReleased(target)) {
                Log.w(TAG, "window blocked by failed ReleaseSync; SetVideoSurface skipped")
                return
            }
            var done = false
            gateFor(target).withLock {
                if (player !== p) return@withLock
                if (videoWindow !== target) return@withLock
                if (boundWindow != target) bindSurface(p, target)
                maybePrepare(p)
                done = true
            }
            if (done) return
        }
        Log.w(TAG, "surface changed repeatedly; binding left to next surface event")
    }

    /** 只有 SetURLSource 成功后、且 player 仍停在 IDLE/INITIALIZED 时才 Prepare。 */
    private fun maybePrepare(p: CPointer<OH_AVPlayer>) {
        if (player !== p || !sourceReady || prepareIssued) return
        if (state != STATE_IDLE && state != STATE_INITIALIZED) return
        prepareIssued = true
        val ret = OH_AVPlayer_Prepare(p)
        if (ret != 0u) {
            prepareIssued = false
            Log.w(TAG, "Prepare failed: $ret")
        }
    }

    /**
     * 把 [w] 绑给 [p]（必须在 Prepare 之前）。先由 bridge 加一次原生引用，
     * 保证这个 window 在本 player 存活期间不会被 surface 销毁回收。
     */
    private fun bindSurface(p: CPointer<OH_AVPlayer>, w: CPointer<OHNativeWindow>) {
        val prev = boundWindow
        if (prev == w) return
        OhosVideoSurfaceBridge.retainForPlayerRelease(w)
        boundWindow = w
        val ret = OH_AVPlayer_SetVideoSurface(p, w)
        if (ret != 0u) Log.w(TAG, "SetVideoSurface failed: $ret")
        if (prev != null) {
            OhosVideoSurfaceBridge.releasePlayerWindow(prev)
        }
    }

    /** 最近档映射：AVPlaybackSpeed 只有离散档位，取绝对差最小的一档。 */
    private fun avSpeedOf(speed: Float): AVPlaybackSpeed =
        SPEED_TABLE.minByOrNull { abs(it.first - speed) }?.second
            ?: AVPlaybackSpeed.AV_SPEED_FORWARD_1_00_X

    /** 回调是否仍属于当前 player（代次 + 指针 + 未失效）。 */
    private fun isCurrent(a: CallbackAnchor): Boolean =
        a.active && a.generation == generation && player == a.player

    private fun applyPendingSeek(p: CPointer<OH_AVPlayer>) {
        if (pendingSeekMs > 0L) {
            OH_AVPlayer_Seek(p, clampSeekMs(pendingSeekMs), SEEK_CLOSEST)
            pendingSeekMs = 0L
        }
        if (speed != 1f) {
            OH_AVPlayer_SetPlaybackSpeed(p, avSpeedOf(speed))
        }
    }

    /** 回调线程拷出的不可变事件；body 指针不得越过 native 回调作用域。 */
    private class NativeInfo(
        val anchor: CallbackAnchor,
        val type: Int,
        val state: Int,
        val duration: Long,
        val position: Int,
        val width: Int,
        val height: Int,
        val bufferingType: Int,
        val bufferingValue: Int,
    )

    /** 在 AVPlayer 回调线程执行：只读 body + 投递主线程，不改任何引擎状态。 */
    private fun dispatchInfoFromCallback(
        a: CallbackAnchor,
        type: AVPlayerOnInfoType,
        body: CPointer<OH_AVFormat>?,
    ) {
        val t = type.toInt()
        val event = NativeInfo(
            anchor = a,
            type = t,
            state = if (t == INFO_STATE_CHANGE) intOf(body, OH_PLAYER_STATE) else -1,
            duration = if (t == INFO_STATE_CHANGE || t == INFO_DURATION_UPDATE)
                longOf(body, OH_PLAYER_DURATION) else -1L,
            position = if (t == INFO_POSITION_UPDATE)
                intOf(body, OH_PLAYER_CURRENT_POSITION) else -1,
            width = if (t == INFO_RESOLUTION_CHANGE) intOf(body, OH_PLAYER_VIDEO_WIDTH) else 0,
            height = if (t == INFO_RESOLUTION_CHANGE) intOf(body, OH_PLAYER_VIDEO_HEIGHT) else 0,
            bufferingType = if (t == INFO_BUFFERING_UPDATE)
                intOf(body, OH_PLAYER_BUFFERING_TYPE) else -1,
            bufferingValue = if (t == INFO_BUFFERING_UPDATE)
                intOf(body, OH_PLAYER_BUFFERING_VALUE) else -1,
        )
        mainScope.launch {
            if (!isCurrent(a)) return@launch
            handleInfo(event)
        }
    }

    private fun dispatchErrorFromCallback(a: CallbackAnchor, code: Int, message: String) {
        mainScope.launch {
            if (!isCurrent(a)) return@launch
            onNativeError(code, message)
        }
    }

    /** 主线程：状态改写与 listener 通知都在这里发生。 */
    private fun handleInfo(ev: NativeInfo) {
        when (ev.type) {
            INFO_STATE_CHANGE -> onStateChanged(ev.state, ev.duration)
            INFO_DURATION_UPDATE -> {
                if (ev.duration > 0L) durationMs = ev.duration
            }
            INFO_POSITION_UPDATE -> {
                if (ev.position >= 0) positionMs = ev.position.toLong()
            }
            INFO_RESOLUTION_CHANGE -> {
                notify { it.onVideoSize(ev.width, ev.height) }
            }
            INFO_BUFFERING_UPDATE -> {
                if (ev.bufferingType == 1 || ev.bufferingType == 2) {
                    notify { it.onBuffering(ev.bufferingType == 1) }
                } else {
                    if (ev.bufferingValue in 1..99) notify { it.onBuffering(true) }
                }
            }
            INFO_EOS -> notifyCompleted()
            else -> Unit
        }
    }

    private fun intOf(body: CPointer<OH_AVFormat>?, key: CPointer<ByteVar>?): Int {
        if (body == null || key == null) return 0
        val name = key.toKString()
        return memScoped {
            val v = alloc<IntVar>()
            if (OH_AVFormat_GetIntValue(body, name, v.ptr)) v.value else 0
        }
    }

    private fun longOf(body: CPointer<OH_AVFormat>?, key: CPointer<ByteVar>?): Long {
        if (body == null || key == null) return 0L
        val name = key.toKString()
        return memScoped {
            val v = alloc<LongVar>()
            if (OH_AVFormat_GetLongValue(body, name, v.ptr)) v.value else 0L
        }
    }

    private fun onStateChanged(rawState: Int, bodyDuration: Long) {
        state = rawState
        when (rawState) {
            STATE_PREPARED -> {
                durationMs = if (bodyDuration > 0L) bodyDuration else duration
                notify { it.onReady(durationMs) }
                player?.let { applyPendingSeek(it) }
                if (wantPlay) player?.let { OH_AVPlayer_Play(it) }
            }
            STATE_PLAYING -> {
                playing = true
                notify { it.onPlaying() }
            }
            STATE_PAUSED, STATE_STOPPED -> {
                playing = false
                notify { it.onPaused() }
            }
            STATE_COMPLETED -> {
                playing = false
                notifyCompleted()
            }
            STATE_ERROR -> notifyError(PlaybackErrorKind.Unknown, -1, "player entered AV_ERROR")
            else -> Unit
        }
    }

    private fun onNativeError(code: Int, message: String) {
        playing = false
        state = STATE_ERROR
        notifyError(classify(code, message), code, message)
    }

    private fun classify(code: Int, message: String): PlaybackErrorKind {
        val text = message.lowercase()
        return when {
            "timeout" in text || "network" in text || "connect" in text -> PlaybackErrorKind.Network
            "404" in text || "403" in text || "not found" in text -> PlaybackErrorKind.SourceGone
            "codec" in text || "decode" in text || "demux" in text -> PlaybackErrorKind.Decode
            else -> PlaybackErrorKind.Unknown
        }
    }

    private fun notifyCompleted() {
        if (completedNotified) return
        completedNotified = true
        playing = false
        notify { it.onCompleted() }
    }

    private fun notifyError(kind: PlaybackErrorKind, code: Int, message: String) {
        Log.w(TAG, "error kind=$kind code=$code msg=$message")
        notify { it.onError(kind, code, message) }
    }

    private inline fun notify(block: (PlayerListener) -> Unit) {
        for (l in listeners) {
            try {
                block(l)
            } catch (t: Throwable) {
                Log.w(TAG, "listener failed: ${t.message}")
            }
        }
    }
}

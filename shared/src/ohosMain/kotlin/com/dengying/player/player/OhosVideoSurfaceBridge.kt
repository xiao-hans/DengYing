@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.dengying.player.player

import platform.ArkGraphics2D.NativeWindow.OHNativeWindow
import com.dengying.player.platform.Log
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlin.concurrent.Volatile
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName
import platform.ArkGraphics2D.NativeWindow.OH_NativeWindow_CreateNativeWindowFromSurfaceId
import platform.ArkGraphics2D.NativeWindow.OH_NativeWindow_DestroyNativeWindow
import platform.ArkGraphics2D.NativeWindow.OH_NativeWindow_NativeObjectReference
import platform.ArkGraphics2D.NativeWindow.OH_NativeWindow_NativeObjectUnreference

/**
 * 维护 ArkUI `XComponent` 的 `surfaceId` 到原生 `OHNativeWindow` 的进程级桥接通道。
 *
 * 缓存当前显示面并通知活动引擎在 `Prepare` 前完成绑定；通过 `retainForPlayerRelease` 与 `releasePlayerWindow` 管理原生引用计数，确保并发销毁时不回收仍被播放器占用的 window。
 */
object OhosVideoSurfaceBridge {

    private const val TAG = "DY/OhosVideoSurface"
    private const val GSERROR_OK = 0

    /** 当前 XComponent surfaceId（ArkTS 侧字符串解析成的 ULong）。 */
    @Volatile
    private var surfaceId: ULong? = null

    /** XComponent surfaceId 之外的窗口状态：ArkTS 推送的真实横竖屏。 */
    @Volatile
    private var landscape: Boolean = false

    fun isLandscape(): Boolean = landscape

    fun setLandscape(value: Boolean) {
        if (landscape == value) return
        landscape = value
        landscapeListeners.toList().forEach { it(value) }
    }

    private val landscapeListeners = mutableListOf<(Boolean) -> Unit>()

    fun addLandscapeListener(listener: (Boolean) -> Unit) {
        if (listener !in landscapeListeners) landscapeListeners += listener
    }

    fun removeLandscapeListener(listener: (Boolean) -> Unit) {
        landscapeListeners -= listener
    }

    /** surface 对应的 native window；null = 尚未就绪。 */
    @Volatile
    private var window: CPointer<OHNativeWindow>? = null

    @Volatile
    private var engines: List<OhosPlayerEngine> = emptyList()

    @Volatile
    private var readyListeners: List<(Boolean) -> Unit> = emptyList()

    fun currentWindow(): CPointer<OHNativeWindow>? = window

    fun isReady(): Boolean = window != null && surfaceId != null

    fun currentSurfaceId(): ULong? = surfaceId

    /** 引擎注册后立即同步一次当前 window（surface 先到、引擎后建的场景）。 */
    fun register(engine: OhosPlayerEngine) {
        if (engines.none { it === engine }) engines = engines + engine
        engine.onVideoSurfaceChanged(window)
    }

    fun unregister(engine: OhosPlayerEngine) {
        engines = engines.filterNot { it === engine }
    }

    fun addReadyListener(listener: (Boolean) -> Unit) {
        if (readyListeners.none { it === listener }) readyListeners = readyListeners + listener
    }

    fun removeReadyListener(listener: (Boolean) -> Unit) {
        readyListeners = readyListeners.filterNot { it === listener }
    }

    /**
     * ArkTS 侧 surface 创建/销毁的唯一入口。
     *
     * @param id null 表示销毁；相同 id 重复上报直接忽略（onLoad 可能重入）。
     */
    fun updateSurface(id: ULong?) {
        val old = surfaceId
        if (id == old) return

        surfaceId = id
        val oldWindow = window
        window = null

        engines.forEach { it.onVideoSurfaceChanged(null) }
        if (oldWindow != null) {
            OH_NativeWindow_DestroyNativeWindow(oldWindow)
        }

        if (id == null) {
            Log.w(TAG, "surface destroyed")
            notifyReady(false)
            return
        }

        val created = memScoped {
            val out = alloc<CPointerVar<OHNativeWindow>>()
            val ret = OH_NativeWindow_CreateNativeWindowFromSurfaceId(id, out.ptr)
            if (ret != GSERROR_OK) {
                Log.w(TAG, "CreateNativeWindowFromSurfaceId($id) failed: $ret")
                null
            } else {
                out.value
            }
        }
        if (created == null) {
            notifyReady(false)
            return
        }

        window = created
        Log.w(TAG, "surface ready id=$id")
        engines.forEach { it.onVideoSurfaceChanged(created) }
        notifyReady(true)
    }

    /** 只清理与 [id] 相同的 surface，避免旧页面的 onDestroy 拆掉新页面的显示面。 */
    fun clearSurface(id: ULong) {
        if (surfaceId == id) updateSurface(null)
    }

    private fun notifyReady(ready: Boolean) {
        for (l in readyListeners) {
            try {
                l(ready)
            } catch (t: Throwable) {
                Log.w(TAG, "ready listener failed: ${t.message}")
            }
        }
    }

    /**
     * 引擎把 window 交给某个 player 使用前，由 bridge 为它加一次引用。
     * 这份引用保证 surface 并发销毁时对象不会被立刻回收。
     */
    fun retainForPlayerRelease(window: CPointer<OHNativeWindow>) {
        OH_NativeWindow_NativeObjectReference(window)
    }

    /**
     * 该 player 的 `OH_AVPlayer_ReleaseSync` 返回后（后台线程）调用，
     * 释放 [retainForPlayerRelease] 加的那一次引用。
     */
    fun releasePlayerWindow(window: CPointer<OHNativeWindow>?) {
        if (window != null) OH_NativeWindow_NativeObjectUnreference(window)
    }
}

@CName("dengy_set_landscape")
fun dengySetLandscape(landscape: Int) {
    OhosVideoSurfaceBridge.setLandscape(landscape != 0)
}

@CName("dengy_set_video_surface")
fun dengySetVideoSurface(surfaceId: ULong) {
    if (surfaceId == 0uL) return
    OhosVideoSurfaceBridge.updateSurface(surfaceId)
}

@CName("dengy_clear_video_surface")
fun dengyClearVideoSurface(surfaceId: ULong) {
    if (surfaceId == 0uL) return
    OhosVideoSurfaceBridge.clearSurface(surfaceId)
}

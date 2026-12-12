package com.dengying.player.playback

import android.content.Context
import android.util.Log
import com.dengying.player.player.PlayerEngine
import com.dengying.player.player.PlayerEngineHost

/**
 * 全局唯一的播放引擎持有者，全应用共享单个主 ExoPlayer 实例以避免重复初始化解码器与资源竞争。
 *
 * 所有引擎操作必须在主线程调用；同一时刻仅允许一个显示表面绑定，无活跃表面时暂停播放而不立即释放。
 */
object PlaybackEngineHolder : PlayerEngineHost {

    private const val TAG = "DY/EngineHolder"

    @Volatile
    private var instance: Media3Engine? = null
    private var previewInstance: Media3Engine? = null

    /**
     * 当前正在显示该引擎的活跃播放表面数量，由 `surfaceActive()` 与 `surfaceInactive()` 维护。
     *
     * 计数归零时仅暂停播放而不销毁引擎，引擎仅在 [forceRelease] 时真正释放。
     */
    @Volatile
    private var surfaceCount = 0

    /**
     * 由平台壳通过 [init] 注入的 Application 上下文，用于在无参 [engine] 契约下构造 ExoPlayer；未注入时调用 [engine] 将抛出异常。
     */
    @Volatile
    private var appContext: Context? = null

    /** 由平台壳（`DengYingApp.onCreate`）注入 Application 上下文。**先于任何取引擎调用** */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** [PlayerEngineHost] 契约实现：取（必要时创建）全局引擎。**必须先 [init]** */
    override fun engine(): PlayerEngine {
        val ctx = appContext
            ?: error("PlaybackEngineHolder.init(context) 未被调用：平台壳必须在取引擎前注入上下文")
        return get(ctx)
    }

    /**
     * 获取或创建主播放引擎实例；与 [surfaceActive] 分离，仅获取引擎不计入活跃显示表面。
     *
     * 必须在主线程调用。
     */
    fun get(context: Context): Media3Engine {
        synchronized(this) {
            instance?.let { return it }
            val e = Media3Engine(context.applicationContext)
            instance = e
            Log.w(TAG, "engine created")
            return e
        }
    }

    /** 发现页预览引擎（2.5s 起播档）。与正式引擎分离，避免把正式播放的振荡问题引回来。 */
    override fun previewEngine(): PlayerEngine =
        appContext?.let { preview(it) } ?: engine()

    /** [PlayerEngineHost] 契约：不创建，只把已经存在的预览引擎交回会话。 */
    override fun previewEngineIfAny(): PlayerEngine? = previewInstance

    /** 发现页 → 详情页交接标记，见 [PlayerEngineHost.isHandoffInProgress]。 */
    @Volatile
    private var handoffInProgress = false

    override fun isHandoffInProgress(): Boolean = handoffInProgress

    override fun setHandoffInProgress(inProgress: Boolean) {
        handoffInProgress = inProgress
        Log.w(TAG, "handoff in progress=$inProgress")
    }

    /** 发现页预览引擎（2.5s 起播档）的带 Context 重载。 */
    fun preview(context: Context): Media3Engine {
        synchronized(this) {
            previewInstance?.let { return it }
            val e = Media3Engine(context.applicationContext, preview = true)
            previewInstance = e
            Log.w(TAG, "preview engine created")
            return e
        }
    }

    /** 某处 UI 开始显示（计数 +1） */
    override fun surfaceActive() {
        synchronized(this) {
            surfaceCount++
            Log.w(TAG, "surface active, count=$surfaceCount")
        }
    }

    /**
     * 减少活跃播放表面计数，归零时暂停主引擎以停止声音输出而不释放实例。
     *
     * 页面交接期间仅暂停主引擎，保留预览引擎流以便详情页直接接管。
     */
    override fun surfaceInactive() {
        synchronized(this) {
            if (surfaceCount > 0) surfaceCount--
            Log.w(TAG, "surface inactive, count=$surfaceCount")
            if (surfaceCount == 0) {
                try {
                    instance?.pause()
                    if (handoffInProgress) {
                        Log.w(TAG, "no surface left, handoff keeps preview alive")
                    } else {
                        previewInstance?.pause()
                        Log.w(TAG, "no surface left, paused")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "pause failed: ${e.message}")
                }
            }
        }
    }

    /** [PlayerEngineHost] 契约实现：当前是否已有引擎（不改变任何计数） */
    override fun peek(): PlayerEngine? = instance

    /** [PlayerEngineHost] 契约实现：当前表面计数（排障用） */
    override fun surfaceCount(): Int = surfaceCount

    /** 强制释放（进程退出、清缓存）。忽略计数。**必须主线程** */
    override fun forceRelease() {
        synchronized(this) {
            surfaceCount = 0
            val e = instance ?: return
            val p = previewInstance
            instance = null
            previewInstance = null
            try {
                e.release()
                p?.release()
                Log.w(TAG, "engine force-released")
            } catch (ex: Exception) {
                Log.w(TAG, "force release failed: ${ex.message}")
            }
        }
    }
}

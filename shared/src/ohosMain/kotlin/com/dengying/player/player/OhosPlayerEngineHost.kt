package com.dengying.player.player

import com.dengying.player.platform.Log
import kotlin.concurrent.Volatile

/**
 * 鸿蒙端全局播放引擎宿主，遵循 `[PlayerEngineHost]` 契约并由主线程调用。
 *
 * 全应用维护单个 `[OhosPlayerEngine]` 实例（含发现页预览与详情页交接），`surfaceCount` 归零时仅暂停不释放。
 */
object OhosPlayerEngineHost : PlayerEngineHost {

    private const val TAG = "DY/OhosEngineHost"

    @Volatile
    private var instance: OhosPlayerEngine? = null

    private var surfaceRefs: Int = 0

    /**
     * 标记发现页向详情页的交接窗口状态，参见 `[PlayerEngineHost.isHandoffInProgress]`。
     *
     * 交接期间显示面计数短暂归零时不暂停播放器，以保持播放流连续。
     */
    @Volatile
    private var handoffInProgress = false

    override fun engine(): PlayerEngine {
        instance?.let { return it }
        val created = OhosPlayerEngine()
        instance = created
        return created
    }

    override fun peek(): PlayerEngine? = instance

    /** 鸿蒙只有一台播放器，预览与正式播放共用。 */
    override fun previewEngine(): PlayerEngine = engine()

    /** 已经装过媒体的主引擎可以当作预览引擎交回会话；没装过就返回 null。 */
    override fun previewEngineIfAny(): PlayerEngine? =
        instance?.takeIf { it.currentUrl != null }

    override fun isHandoffInProgress(): Boolean = handoffInProgress

    override fun setHandoffInProgress(inProgress: Boolean) {
        if (handoffInProgress == inProgress) return
        handoffInProgress = inProgress
        Log.w(TAG, "handoff in progress=$inProgress")
    }

    override fun pauseEnginesExcept(keep: PlayerEngine?) {
        instance?.takeIf { it !== keep && (it.isPlaying || it.playWhenReady) }?.pause()
    }

    override fun surfaceActive() {
        surfaceRefs += 1
    }

    override fun surfaceInactive() {
        if (surfaceRefs > 0) surfaceRefs -= 1
        if (surfaceRefs == 0) {
            if (handoffInProgress) {
                Log.w(TAG, "no surface left, handoff keeps engine alive")
            } else {
                instance?.pause()
            }
        }
    }

    override fun forceRelease() {
        surfaceRefs = 0
        instance?.release()
        instance = null
    }

    override fun surfaceCount(): Int = surfaceRefs
}

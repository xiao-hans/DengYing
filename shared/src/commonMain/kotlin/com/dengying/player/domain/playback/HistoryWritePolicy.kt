package com.dengying.player.domain.playback

/**
 * 观看历史的写入策略与最小进度阈值定义。
 *
 * 播放进度达到门槛后才记录观看历史，避免误触产生无效记录；与 [ResumeRestore.HEAD_GUARD_MS] 语义不同，需独立维护。
 */
object HistoryWritePolicy {
    const val MIN_POSITION_MS: Long = 3_000L

    /** 该位置是否算一次有效观看（达到门槛才允许落盘） */
    fun shouldWrite(positionMs: Long): Boolean = positionMs >= MIN_POSITION_MS

    /**
     * 是否需要写：位置达到门槛，且与上次已落盘的位置不同（避免重复写同一进度）。
     * @param lastSavedPositionMs 上次成功落盘的位置；`-1` 表示本集还没写过
     */
    fun shouldWrite(positionMs: Long, lastSavedPositionMs: Long): Boolean =
        shouldWrite(positionMs) && positionMs != lastSavedPositionMs
}

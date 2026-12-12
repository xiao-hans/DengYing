package com.dengying.player.domain.playback

/**
 * 判定详情页内嵌播放器是否仍允许为当前会话写入观看历史或恢复续播点。
 *
 * 在单引擎实例共享架构下，防止其他页面接管会话后内嵌页错写历史或回跳进度；无活跃会话时允许 [canWriteHistory] 执行兜底写入。
 */
object InlineSessionGate {

    /** 判断当前会话归属是否仍与本页完全一致，需同时匹配影片 ID、采集源与集号。 */
    fun ownsEpisode(
        vodId: Long,
        source: String,
        episodeIndex: Int,
        sessionVodId: Long,
        sessionSource: String,
        sessionEpisodeIndex: Int,
    ): Boolean = vodId == sessionVodId &&
        source == sessionSource &&
        episodeIndex == sessionEpisodeIndex

    /** 历史是否可写：无会话放行（离页补写），会话已指向别处则拦下 */
    fun canWriteHistory(hasSession: Boolean, ownsEpisode: Boolean): Boolean =
        !hasSession || ownsEpisode

    /**
     * 判断内嵌播放是否可执行续播点恢复。
     *
     * 当引擎已播放超过 3 秒时一律不恢复，避免覆盖非本页触发的既有播放进度。
     */
    fun canRestoreInline(
        hasSession: Boolean,
        ownsEpisode: Boolean,
        enginePositionMs: Long,
    ): Boolean = hasSession && ownsEpisode && enginePositionMs < ResumeRestore.HEAD_GUARD_MS
}

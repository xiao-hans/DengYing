package com.dengying.player.domain.playback

/**
 * 判定是否应用历史续播点覆盖当前播放进度的纯函数集合。
 *
 * 以入口是否显式指定起播位置为核心依据，避免内嵌切全屏或用户手动 seek 后被旧历史位置回弹覆盖。
 */
object ResumeRestore {

    /** 小于该值视为从头播放，不做无意义的 seek（用户从片头进入） */
    const val HEAD_GUARD_MS: Long = 3_000L

    /** 第一阶段结论：要不要读历史续播点 */
    data class Load(val shouldLoad: Boolean, val reason: String)

    /** 第二阶段结论：拿到了历史位置，要不要真的 seek */
    data class Apply(val targetMs: Long, val shouldSeek: Boolean, val reason: String)

    /**
     * 第一阶段前置校验：在执行磁盘读取前判断是否需要加载历史续播点。
     *
     * @param startAtMs 路由显式指定的起播位置（`0` 表示未指定）
     * @param vodId 影片 ID（`0` 表示非影片直达入口）
     * @param source 采集源 ID
     * @param alreadyRequested 本次会话是否已请求过恢复，用于防止重复 seek
     */
    fun shouldLoad(
        startAtMs: Long,
        vodId: Long,
        source: String,
        alreadyRequested: Boolean,
    ): Load = when {
        startAtMs > 0L -> Load(false, "explicit-start")
        vodId == 0L || source.isEmpty() -> Load(false, "no-identity")
        alreadyRequested -> Load(false, "already-requested")
        else -> Load(true, "load")
    }

    /**
     * 第二阶段生效判定：校验读取到的历史续播位置是否应当应用。
     *
     * @param storedMs 读取到的历史播放位置，缺失时为 `0`
     * @param manualSeekOccurred 本次会话中用户是否已手动执行过 seek
     */
    fun apply(
        storedMs: Long,
        manualSeekOccurred: Boolean,
        headGuardMs: Long = HEAD_GUARD_MS,
    ): Apply = when {
        manualSeekOccurred -> Apply(storedMs, false, "manual-seek")
        storedMs > headGuardMs -> Apply(storedMs, true, "restore")
        else -> Apply(storedMs, false, "near-start")
    }
}

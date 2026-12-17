package com.dengying.player.playback

/** 判定应用从后台返回前台时是否应自动恢复播放：仅当退后台前处于播放中且仍有活跃播放表面时返回 `true`。 */
fun shouldResumeAfterStop(wasPlayingBeforeStop: Boolean, surfaceCount: Int): Boolean =
    wasPlayingBeforeStop && surfaceCount > 0

/** 退后台后的前台恢复计划，分别记录主引擎与发现页预览引擎是否需要恢复播放。 */
data class ForegroundResumePlan(val resumeMain: Boolean, val resumePreview: Boolean) {
    /** 有任一引擎需要恢复 */
    val any: Boolean get() = resumeMain || resumePreview
}

/** 见 [ForegroundResumePlan]；`onStop` 用当次状态算计划，`onStart` 用计划 + 当次表面数再确认。 */
fun planForegroundResume(
    mainWasPlaying: Boolean,
    previewWasPlaying: Boolean,
    surfaceCount: Int,
): ForegroundResumePlan = ForegroundResumePlan(
    resumeMain = shouldResumeAfterStop(mainWasPlaying, surfaceCount),
    resumePreview = shouldResumeAfterStop(previewWasPlaying, surfaceCount),
)

/**
 * 前台恢复最多只允许恢复一个引擎：若退后台前主/预览同时被判定为可恢复，
 * 按会话实际所在引擎（[sessionOnPreview]）选其一，否则默认主引擎。
 */
fun restrictToSingleEngineResume(
    plan: ForegroundResumePlan,
    sessionOnPreview: Boolean,
): ForegroundResumePlan {
    if (!plan.resumeMain || !plan.resumePreview) return plan
    return if (sessionOnPreview) ForegroundResumePlan(resumeMain = false, resumePreview = true)
    else ForegroundResumePlan(resumeMain = true, resumePreview = false)
}

package com.dengying.player.ui.update

/**
 * 单条版本更新信息。
 *
 * [tag] 保留原始 release 标签作为忽略版本的持久化键，[version] 为规范化的三段版本号用于展示与比较。
 */
data class UpdateInfo(
    val tag: String,
    val version: String,
    val publishedDate: String,
    val notes: String,
    val url: String,
)

/** 单次更新检查的结果。 */
sealed interface UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Failed : UpdateCheckResult
    data object Disabled : UpdateCheckResult
}

/** 页面展示用的检查状态；失败不会打断当前播放或导航。 */
sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data object UpToDate : UpdateCheckState
    data object Failed : UpdateCheckState
    data object Disabled : UpdateCheckState
    data class Available(val info: UpdateInfo) : UpdateCheckState
}

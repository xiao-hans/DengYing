package com.dengying.player.ui.viewmodel

/**
 * 自动换源策略定义及用于判定的源事实数据。
 *
 * 仅选择已探测到集数（`epCount > 0`）的候选源；当前源为 `playGap` 时任意有效候选均可替换，否则仅当候选集数严格更多时替换，并按集数降序及源速原序排列。
 */
internal data class SourceFacts(val key: String, val epCount: Int)

/**
 * 返回按优先级排序的换源目标 key 候选列表，空列表表示保持当前源。
 *
 * 调用方需对候选序列依次校验首集可播性后再执行切换。
 */
internal fun rankedSwitchTargets(
    currentKey: String,
    currentEpCount: Int,
    currentHasGap: Boolean,
    candidates: List<SourceFacts>,
): List<String> {
    val usable = candidates
        .filter { it.key != currentKey && it.epCount > 0 }
        .sortedByDescending { it.epCount }
    if (usable.isEmpty()) return emptyList()
    if (currentHasGap) return usable.map { it.key }
    return usable.filter { it.epCount > currentEpCount }.map { it.key }
}

/**
 * 为 `playGap` 不可播源提供尚未探测集数的兜底候选列表。
 *
 * 按候选原序返回未探测源，仍需经过首集地址解析校验后才可切换。
 */
internal fun unprobedGapFallback(
    currentKey: String,
    candidates: List<SourceFacts>,
): List<String> = candidates
    .filter { it.key != currentKey && it.epCount <= 0 }
    .map { it.key }

/**
 * 判断早选源之后是否允许执行一次自动升级切源。
 *
 * 仅在未起播、未手动选源、尚未升级过且目标集数至少为当前 1.5 倍时返回 `true`。
 */
internal fun shouldUpgradeAutoPick(
    fromEps: Int,
    toEps: Int,
    played: Boolean,
    userPicked: Boolean,
    upgrades: Int,
): Boolean {
    if (played || userPicked) return false
    if (upgrades >= 1) return false
    if (fromEps <= 0 || toEps <= 0) return false
    return toEps * 2 >= fromEps * 3
}

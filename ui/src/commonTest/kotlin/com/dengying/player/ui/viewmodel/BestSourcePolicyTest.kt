package com.dengying.player.ui.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 验证详情页自动优选与换源策略的触发边界，确保优先选中剧集最完整的可用源。 */
class BestSourcePolicyTest {

    @Test
    fun `候选集数更多时换成集数最多的`() {
        val targets = rankedSwitchTargets(
            currentKey = "ah_ap2233",
            currentEpCount = 12,
            currentHasGap = false,
            candidates = listOf(
                SourceFacts("hulu_ffzy", 40),
                SourceFacts("hulu_hongniu", 24),
                SourceFacts("hulu_uku", 40),
            ),
        )
        assertEquals(listOf("hulu_ffzy", "hulu_uku", "hulu_hongniu"), targets)
    }

    @Test
    fun `集数持平时不换源`() {
        val targets = rankedSwitchTargets(
            currentKey = "hulu_ffzy",
            currentEpCount = 40,
            currentHasGap = false,
            candidates = listOf(SourceFacts("hulu_hongniu", 40), SourceFacts("hulu_uku", 12)),
        )
        assertTrue(targets.isEmpty(), "集数不多于当前源就不该打断用户，实际=$targets")
    }

    @Test
    fun `当前源不可播时集数更少也换`() {
        val targets = rankedSwitchTargets(
            currentKey = "ah_ap2233",
            currentEpCount = 0,
            currentHasGap = true,
            candidates = listOf(SourceFacts("hulu_hongniu", 3), SourceFacts("hulu_uku", 0)),
        )
        assertEquals(listOf("hulu_hongniu"), targets)
    }

    @Test
    fun `未探测到集数的候选被忽略`() {
        val targets = rankedSwitchTargets(
            currentKey = "ah_ap2233",
            currentEpCount = 0,
            currentHasGap = true,
            candidates = listOf(SourceFacts("hulu_hongniu", -1), SourceFacts("hulu_uku", 0)),
        )
        assertTrue(targets.isEmpty(), "集数未知的候选不能自动换过去，实际=$targets")
    }

    @Test
    fun `当前源自身永远不是目标`() {
        val targets = rankedSwitchTargets(
            currentKey = "hulu_ffzy",
            currentEpCount = 0,
            currentHasGap = true,
            candidates = listOf(SourceFacts("hulu_ffzy", 99)),
        )
        assertTrue(targets.isEmpty(), "不能换到自己，实际=$targets")
    }

    /** 验证快照仅包含未探测完的候选源时不提前触发换源，继续等待慢速片源返回完整结果。 */
    @Test
    fun `快照缺集数时不换源继续等完整候选`() {
        val snapshot = rankedSwitchTargets(
            currentKey = "ah_ap2233",
            currentEpCount = 12,
            currentHasGap = false,
            candidates = listOf(SourceFacts("hulu_hongniu", -1), SourceFacts("hulu_uku", -1)),
        )
        assertTrue(snapshot.isEmpty(), "未探测的快照不能作为换源依据，实际=$snapshot")

        val complete = rankedSwitchTargets(
            currentKey = "ah_ap2233",
            currentEpCount = 12,
            currentHasGap = false,
            candidates = listOf(
                SourceFacts("hulu_uku", 12),
                SourceFacts("hulu_ffzy", 40),
            ),
        )
        assertEquals(listOf("hulu_ffzy"), complete)
    }

    @Test
    fun `集数未知时不拿它做升级依据`() {
        assertTrue(!shouldUpgradeAutoPick(fromEps = -1, toEps = 40, played = false, userPicked = false, upgrades = 0))
        assertTrue(!shouldUpgradeAutoPick(fromEps = 12, toEps = -1, played = false, userPicked = false, upgrades = 0))
        assertTrue(!shouldUpgradeAutoPick(fromEps = 0, toEps = 40, played = false, userPicked = false, upgrades = 0))
    }

    @Test
    fun `集数到一点五倍才升级`() {
        assertTrue(shouldUpgradeAutoPick(12, 18, played = false, userPicked = false, upgrades = 0))
        assertTrue(shouldUpgradeAutoPick(12, 40, played = false, userPicked = false, upgrades = 0))
    }

    @Test
    fun `只多一两集不升级`() {
        assertTrue(!shouldUpgradeAutoPick(12, 17, played = false, userPicked = false, upgrades = 0))
        assertTrue(!shouldUpgradeAutoPick(40, 41, played = false, userPicked = false, upgrades = 0))
    }

    @Test
    fun `已起播不升级`() {
        assertTrue(!shouldUpgradeAutoPick(12, 40, played = true, userPicked = false, upgrades = 0))
    }

    @Test
    fun `用户手动选过不升级`() {
        assertTrue(!shouldUpgradeAutoPick(12, 40, played = false, userPicked = true, upgrades = 0))
    }

    @Test
    fun `升级用满一次就不再升`() {
        assertTrue(!shouldUpgradeAutoPick(12, 40, played = false, userPicked = false, upgrades = 1))
    }

    @Test
    fun `playGap 源在候选集数全未知时仍给出兜底目标`() {
        val fallback = unprobedGapFallback(
            currentKey = "ah_ap2233",
            candidates = listOf(
                SourceFacts("ah_ap2233", 8),
                SourceFacts("lzi", -1),
                SourceFacts("baofeng", -1),
                SourceFacts("ah_guapi", 0),
            ),
        )
        assertEquals(listOf("lzi", "baofeng", "ah_guapi"), fallback)
    }

    @Test
    fun `兜底目标跳过当前源与已探到集数的候选`() {
        val fallback = unprobedGapFallback(
            currentKey = "ah_ap2233",
            candidates = listOf(
                SourceFacts("hulu_ffzy", 40),
                SourceFacts("lzi", -1),
            ),
        )
        assertEquals(listOf("lzi"), fallback)
    }
}

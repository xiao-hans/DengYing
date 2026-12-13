package com.dengying.player.domain.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §2 标题模型、季解析、查询计划与候选准入的固定用例。 */
class TitleKeySeasonTest {

    // A1 身份折叠
    @Test
    fun identityFoldsSeasonSpellings() {
        val s3 = "咒术回战\u00013"
        assertEquals(s3, TitleKey.altIdentity("咒术回战 第三季"))
        assertEquals(s3, TitleKey.altIdentity("咒术回战第三季"))
        assertEquals(s3, TitleKey.altIdentity("咒术回战 第3季"))
        assertEquals(s3, TitleKey.altIdentity("咒术回战 第三部"))
        assertEquals("咒术回战\u00011", TitleKey.altIdentity("咒术回战"))
        assertEquals("咒术回战\u00012", TitleKey.altIdentity("咒术回战 第二季"))
        assertEquals("咒术回战死灭回游\u00011", TitleKey.altIdentity("咒术回战 死灭回游"))
    }

    // A2 副标题
    @Test
    fun subtitleAfterSeasonKeepsIdentity() {
        assertEquals(
            TitleKey.altIdentity("咒术回战 第三季"),
            TitleKey.altIdentity("咒术回战 第三季 死灭回游"),
        )
        assertTrue(
            TitleKey.altIdentity("咒术回战 死灭回游") != TitleKey.altIdentity("咒术回战 第三季"),
        )
    }

    // A3 方位季词与裸尾数字
    @Test
    fun trailingSeasonWordAndBareNumber() {
        val qing = TitleKey.altTitle("庆余年3季")
        assertEquals(3, qing.season.number)
        assertTrue(qing.season.explicit)
        assertEquals("庆余年", qing.base)

        val bare = TitleKey.altTitle("庆余年2")
        assertEquals(1, bare.season.number)
        assertFalse(bare.season.explicit)
        assertEquals("庆余年2", bare.base)
    }

    // A4 季号边界
    @Test
    fun seasonBoundaries() {
        assertFalse(TitleKey.altTitle("沙丘2").season.explicit)
        assertEquals(3, TitleKey.altTitle("Re:Zero S3").season.number)
        assertFalse(TitleKey.altTitle("X iOS3").season.explicit)
        assertEquals("四季", TitleKey.altTitle("四季").base)
        assertFalse(TitleKey.altTitle("四季").season.explicit)
        assertEquals("第一季", TitleKey.altTitle("第一季").base)
        assertFalse(TitleKey.altTitle("第一季").season.explicit)
    }

    // A5 括号季词与配音版
    @Test
    fun bracketedSeasonAndDubTitle() {
        val s3 = TitleKey.altTitle("X（第三季）")
        assertEquals(3, s3.season.number)
        assertTrue(s3.season.explicit)
        assertEquals("X", s3.base)
        assertTrue(s3.decorated)

        val dub = TitleKey.altTitle("X（国语）")
        assertEquals(1, dub.season.number)
        assertFalse(dub.season.explicit)
        assertEquals("X", dub.base)
        assertTrue(dub.decorated)
    }

    // A6 年番后缀
    @Test
    fun ongoingSuffixIsDecorated() {
        val t = TitleKey.altTitle("某番 年番 123")
        assertEquals("某番", t.base)
        assertTrue(t.decorated)
    }

    // A7 空身份
    @Test
    fun emptyIdentityIsNull() {
        assertNull(TitleKey.altIdentity(""))
        assertNull(TitleKey.altIdentity("《》"))
        assertNull(TitleKey.altIdentity("  "))
    }

    // A8 查询计划顺序/去重/上限
    @Test
    fun queryPlanOrderAndDedup() {
        assertEquals(listOf("预算复用"), TitleKey.altQueryPlan("预算复用").map { it.text })
        assertEquals(listOf("Breaking Bad"), TitleKey.altQueryPlan("Breaking Bad").map { it.text })
        assertEquals(
            listOf("咒术回战第三季", "咒术回战第3季", "咒术回战第3部", "咒术回战"),
            TitleKey.altQueryPlan("咒术回战 第三季").map { it.text },
        )
        assertEquals(
            listOf(
                "咒术回战第三季死灭回游",
                "咒术回战第3季死灭回游",
                "咒术回战第3部死灭回游",
                "咒术回战第3季",
                "咒术回战",
            ),
            TitleKey.altQueryPlan("咒术回战 第三季 死灭回游").map { it.text },
        )
        assertEquals(
            listOf("庆余年3季", "庆余年第3季", "庆余年第3部", "庆余年"),
            TitleKey.altQueryPlan("庆余年3季").map { it.text },
        )
        assertEquals(
            listOf("X第三季", "X第3季", "X第3部", "X"),
            TitleKey.altQueryPlan("X（第三季）").map { it.text },
        )
        assertEquals(
            listOf("ReZero S3", "ReZero第3季", "ReZero"),
            TitleKey.altQueryPlan("Re:Zero S3").map { it.text },
        )
        assertEquals(listOf("沙丘2"), TitleKey.altQueryPlan("沙丘2").map { it.text })

        val longest = listOf(
            "咒术回战 第三季 死灭回游",
            "咒术回战 第三季",
            "庆余年3季",
            "某番 第三季",
        ).maxOf { TitleKey.altQueryPlan(it).size }
        assertTrue(longest <= 5)
    }

    // A9 请求词归一化
    @Test
    fun queryCompactKeepsLatinSpaces() {
        assertEquals("Breaking Bad", TitleKey.queryCompact("Breaking Bad"))
        assertEquals("The Last of Us", TitleKey.queryCompact("The Last of Us"))
        assertEquals("Spider-Man", TitleKey.queryCompact("Spider-Man"))
        assertEquals("咒术回战第三季", TitleKey.queryCompact("咒术回战 第三季"))
        assertEquals("ReZero第三季", TitleKey.queryCompact("Re:Zero 第三季"))
        assertEquals("X", TitleKey.queryCompact("X（国语）"))
    }

    // A10 匹配归一化
    @Test
    fun compactDropsAllSpaces() {
        assertEquals("breakingbad", TitleKey.compact("Breaking Bad"))
        assertEquals("rezero", TitleKey.compact("Re:Zero"))
        assertEquals("x", TitleKey.compact("X（国语）"))
    }

    // A11 matchRank 固定结论
    @Test
    fun matchRankTable() {
        fun rank(query: String, queryYear: Int, candidate: String, candidateYear: Int): Int? {
            val t = TitleKey.altTitle(query, queryYear)
            return TitleKey.matchRank(
                TitleKey.AltQuery(t.raw, TitleKey.AltQueryKind.ORIGINAL, t),
                candidate,
                candidateYear,
            )
        }

        assertNull(rank("咒术回战 第三季", 0, "咒术回战", 0))
        assertEquals(2, rank("咒术回战 第三季", 2026, "咒术回战", 2026))
        assertNull(rank("咒术回战 第三季", 2026, "咒术回战 第二季", 2026))
        assertEquals(0, rank("咒术回战 第三季", 2026, "咒术回战 第三季", 2026))
        assertEquals(1, rank("咒术回战 第三季", 2026, "咒术回战 第3季", 2026))
        assertEquals(1, rank("咒术回战 第三季", 2026, "咒术回战 第三部", 2026))
        assertEquals(1, rank("咒术回战 第三季", 2026, "咒术回战 第三季（国语）", 2026))

        assertEquals(2, rank("庆余年 第一季", 0, "庆余年", 0))
        assertEquals(0, rank("咒术回战", 0, "咒术回战", 0))
        assertEquals(1, rank("咒术回战", 0, "咒术回战 第一季", 0))
        assertNull(rank("咒术回战", 0, "咒术回战 第二季", 0))

        assertNull(rank("沙丘", 2021, "沙丘", 1984))
        assertEquals(1, rank("沙丘", 2021, "沙丘", 2020))
        assertEquals(1, rank("X", 0, "X（国语）", 0))
        assertEquals(0, rank("X", 0, "X", 0))
    }

    // A12 年份容差
    @Test
    fun yearCompatibleTolerance() {
        assertTrue(TitleKey.yearCompatible(0, 1984))
        assertTrue(TitleKey.yearCompatible(2026, 2025))
        assertFalse(TitleKey.yearCompatible(2026, 2024))
    }

    // A13 桥接分级
    @Test
    fun bridgeHitRankTable() {
        assertNull(TitleKey.bridgeHitRank("X", 0, "X（国语）", 0))
        assertEquals(1, TitleKey.bridgeHitRank("目标", 0, "目标 年番4", 0))
        assertEquals(1, TitleKey.bridgeHitRank("X 第三季", 0, "X 第3季", 0))
        assertEquals(2, TitleKey.bridgeHitRank("X 第三季", 0, "X", 0))
        assertNull(TitleKey.bridgeHitRank("X 第三季", 0, "X 第二季", 0))
        assertNull(TitleKey.bridgeHitRank("沙丘", 2021, "沙丘", 1984))
        assertTrue((TitleKey.bridgeHitRank("沙丘", 2021, "沙丘", 2020) ?: 9) <= 2)
        assertEquals(2, TitleKey.bridgeHitRank("信息与职责", 2024, "信息与职责", 2019))
        assertEquals(2, TitleKey.bridgeHitRank("信息与职责", 2024, "信息与职责 2024", 0))
        assertTrue(TitleKey.isBridgeHitStrict("X", 0, "X", 0))
        assertFalse(TitleKey.isBridgeHitStrict("沙丘", 2021, "沙丘", 2020))
    }
}

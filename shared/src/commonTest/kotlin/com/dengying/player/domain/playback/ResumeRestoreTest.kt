package com.dengying.player.domain.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 续播位置恢复判定的契约测试，验证手动 seek 发生后不会在播放器就绪时被历史进度覆盖。 */
class ResumeRestoreTest {

    /** 测试用的预设历史续播位置（54 分 31 秒，单位毫秒）。 */
    private val restored = 3_271_638L

    @Test
    fun explicitStartWins() {
        val load = ResumeRestore.shouldLoad(
            startAtMs = 400_000L,
            vodId = 116807L,
            source = "hhzy",
            alreadyRequested = false,
        )
        assertFalse(load.shouldLoad)
        assertEquals("explicit-start", load.reason)
    }

    @Test
    fun noIdentitySkips() {
        assertFalse(ResumeRestore.shouldLoad(0L, 0L, "hhzy", false).shouldLoad)
        assertFalse(ResumeRestore.shouldLoad(0L, 116807L, "", false).shouldLoad)
        assertEquals("no-identity", ResumeRestore.shouldLoad(0L, 0L, "", false).reason)
    }

    @Test
    fun alreadyRequestedSkips() {
        val load = ResumeRestore.shouldLoad(0L, 116807L, "hhzy", alreadyRequested = true)
        assertFalse(load.shouldLoad)
        assertEquals("already-requested", load.reason)
    }

    @Test
    fun normalResumeLoads() {
        val load = ResumeRestore.shouldLoad(0L, 116807L, "hhzy", alreadyRequested = false)
        assertTrue(load.shouldLoad)
        assertEquals("load", load.reason)
    }

    @Test
    fun normalResumeApplies() {
        val apply = ResumeRestore.apply(storedMs = restored, manualSeekOccurred = false)
        assertTrue(apply.shouldSeek)
        assertEquals(restored, apply.targetMs)
        assertEquals("restore", apply.reason)
    }

    @Test
    fun manualSeekNotOverridden() {
        val apply = ResumeRestore.apply(storedMs = restored, manualSeekOccurred = true)
        assertFalse(apply.shouldSeek)
        assertEquals("manual-seek", apply.reason)
    }

    @Test
    fun nearStartSkips() {
        val apply = ResumeRestore.apply(storedMs = 2_000L, manualSeekOccurred = false)
        assertFalse(apply.shouldSeek)
 assertEquals("near-start", apply.reason)

 assertFalse(ResumeRestore.apply(ResumeRestore.HEAD_GUARD_MS, false).shouldSeek)
        assertTrue(ResumeRestore.apply(ResumeRestore.HEAD_GUARD_MS + 1, false).shouldSeek)
    }

    @Test
    fun noStoredSkips() {
        assertFalse(ResumeRestore.apply(0L, manualSeekOccurred = false).shouldSeek)
    }

    @Test
    fun manualSeekIndependentOfStored() {
        listOf(0L, 5_000L, restored, 6_000_000L).forEach { stored ->
            assertFalse(
                ResumeRestore.apply(stored, manualSeekOccurred = true).shouldSeek,
                "stored=$stored 时手动 seek 被历史覆盖了",
            )
        }
    }
}

package com.dengying.player.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 前台唤醒时的自动续播判定契约测试。
 *
 * 验证用户主动暂停或播放器已销毁等边界条件下不应在回到前台时自动恢复播放。
 */
class ForegroundResumePolicyTest {

    @Test
    fun 熄屏前在播且有画面时恢复() {
        assertTrue(shouldResumeAfterStop(wasPlayingBeforeStop = true, surfaceCount = 1))
    }

    @Test
    fun 用户主动暂停后回前台不恢复() {
        assertFalse(shouldResumeAfterStop(wasPlayingBeforeStop = false, surfaceCount = 1))
    }

    @Test
    fun 没有存活画面时回前台不恢复() {
        assertFalse(shouldResumeAfterStop(wasPlayingBeforeStop = true, surfaceCount = 0))
        assertFalse(shouldResumeAfterStop(wasPlayingBeforeStop = false, surfaceCount = 0))
    }

    @Test
    fun 只有预览引擎在播且有画面时恢复预览() {
        val plan = planForegroundResume(
            mainWasPlaying = false,
            previewWasPlaying = true,
            surfaceCount = 1,
        )
        assertTrue(plan.resumePreview)
        assertFalse(plan.resumeMain)
        assertTrue(plan.any)
    }

    @Test
    fun 预览引擎已暂停时回前台不恢复() {
        val plan = planForegroundResume(
            mainWasPlaying = false,
            previewWasPlaying = false,
            surfaceCount = 1,
        )
        assertFalse(plan.resumePreview)
        assertFalse(plan.any)
    }

    @Test
    fun 预览引擎有表面与主引擎可同时恢复() {
        val plan = planForegroundResume(
            mainWasPlaying = true,
            previewWasPlaying = true,
            surfaceCount = 2,
        )
        assertTrue(plan.resumeMain)
        assertTrue(plan.resumePreview)
    }

    @Test
    fun 没有表面时哪个引擎都不恢复() {
        val plan = planForegroundResume(
            mainWasPlaying = true,
            previewWasPlaying = true,
            surfaceCount = 0,
        )
        assertFalse(plan.any)
    }

    @Test
    fun restrictToSingleEngineResumeBothTruePrefersMain() {
        val plan = ForegroundResumePlan(resumeMain = true, resumePreview = true)
        val restricted = restrictToSingleEngineResume(plan, sessionOnPreview = false)
        assertTrue(restricted.resumeMain)
        assertFalse(restricted.resumePreview)
    }

    @Test
    fun restrictToSingleEngineResumeBothTruePrefersPreview() {
        val plan = ForegroundResumePlan(resumeMain = true, resumePreview = true)
        val restricted = restrictToSingleEngineResume(plan, sessionOnPreview = true)
        assertFalse(restricted.resumeMain)
        assertTrue(restricted.resumePreview)
    }

    @Test
    fun restrictToSingleEngineResumeLeavesSingleOrNoneUnchanged() {
        val mainOnly = ForegroundResumePlan(resumeMain = true, resumePreview = false)
        val previewOnly = ForegroundResumePlan(resumeMain = false, resumePreview = true)
        val none = ForegroundResumePlan(resumeMain = false, resumePreview = false)
        listOf(false, true).forEach { sessionOnPreview ->
            assertEquals(mainOnly, restrictToSingleEngineResume(mainOnly, sessionOnPreview))
            assertEquals(previewOnly, restrictToSingleEngineResume(previewOnly, sessionOnPreview))
            assertEquals(none, restrictToSingleEngineResume(none, sessionOnPreview))
        }
    }
}

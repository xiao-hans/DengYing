package com.dengying.player.download

import com.dengying.player.data.download.DownloadCenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [DownloadServiceController] 边沿启动回归测试：高频进度回调不得重复触发前台服务启动（RISK-07）。 */
class DownloadServiceControllerTest {

    @Before
    fun setUp() {
        DownloadServiceController.resetForTest()
    }

    private fun item(status: DownloadCenter.Status, progress: Float = 0f) = DownloadCenter.Item(
        id = "v1_test_1",
        vodId = 1L,
        source = "test",
        vodName = "影片",
        vodPic = "",
        episodeIndex = 1,
        episodeName = "第1集",
        status = status,
        progress = progress,
        bytes = (progress * 1000).toLong(),
        localPath = "",
        error = "",
        createdAt = 1L,
    )

    @Test
    fun hundredProgressUpdatesTriggerOnlyOneServiceStart() {
        var starts = 0
        assertTrue(DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.QUEUED))) { starts++ })
        repeat(100) { i ->
            assertFalse(
                DownloadServiceController.syncWithStarter(
                    listOf(item(DownloadCenter.Status.RUNNING, progress = i / 100f)),
                ) { starts++ },
            )
        }
        assertEquals(1, starts)
    }

    @Test
    fun idleOrServiceStopResetsEdgeForNextDownload() {
        var starts = 0
        assertTrue(DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.RUNNING))) { starts++ })
        assertEquals(1, starts)

        // 全部完成后回到空闲态，下一批新任务应重新启动
        assertFalse(DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.DONE, 1f))) { starts++ })
        assertTrue(DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.QUEUED))) { starts++ })
        assertEquals(2, starts)

        // 服务被系统销毁回调后，活跃任务再次触发时应重新启动
        DownloadServiceController.onServiceStopped()
        assertTrue(DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.RUNNING))) { starts++ })
        assertEquals(3, starts)
    }

    @Test
    fun failedStartResetsStateSoLaterAttemptCanRetry() {
        var attempts = 0
        val failed = runCatching {
            DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.RUNNING))) {
                attempts++
                throw IllegalStateException("denied")
            }
        }
        assertTrue(failed.isFailure)
        assertEquals(1, attempts)

        assertTrue(DownloadServiceController.syncWithStarter(listOf(item(DownloadCenter.Status.RUNNING))) { attempts++ })
        assertEquals(2, attempts)
    }
}

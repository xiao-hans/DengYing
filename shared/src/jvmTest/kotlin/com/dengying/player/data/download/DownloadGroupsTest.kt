package com.dengying.player.data.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadGroupsTest {
    private fun item(
        id: String,
        source: String = "s1",
        vodId: Long = 10L,
        episodeIndex: Int = 0,
        status: DownloadCenter.Status = DownloadCenter.Status.QUEUED,
        createdAt: Long = 0L,
        progress: Float = 0f,
        bytes: Long = 0L,
    ) = DownloadCenter.Item(
        id = id,
        vodId = vodId,
        source = source,
        vodName = "影片",
        vodPic = "pic",
        episodeIndex = episodeIndex,
        episodeName = "第${episodeIndex + 1}集",
        status = status,
        progress = progress,
        bytes = bytes,
        localPath = if (status == DownloadCenter.Status.DONE) "/tmp/$id.mp4" else "",
        error = "",
        createdAt = createdAt,
    )

    @Test
    fun groupsByMediaKeySortEpisodesAndNewestFirst() {
        val older = listOf(
            item("a1", episodeIndex = 1, createdAt = 10L, status = DownloadCenter.Status.DONE),
            item("a0", episodeIndex = 0, createdAt = 9L),
        )
        val newer = listOf(item("b0", source = "s2", vodId = 20L, createdAt = 20L))
        val groups = groupDownloads(older + newer)

        assertEquals(2, groups.size)
        assertEquals("s2", groups[0].key.source)
        assertEquals(20L, groups[0].key.vodId)
        assertEquals(listOf("a0", "a1"), groups[1].items.map { it.id })
        assertEquals("s1:10", groups[1].key.storageKey())
    }

    @Test
    fun statusPriorityRunningQueuedFailedDone() {
        val items = listOf(
            item("q", episodeIndex = 0, status = DownloadCenter.Status.QUEUED),
            item("f", episodeIndex = 1, status = DownloadCenter.Status.FAILED),
            item("d", episodeIndex = 2, status = DownloadCenter.Status.DONE),
        )
        assertEquals(DownloadCenter.Status.QUEUED, groupDownloads(items).single().status)

        val withRunning = items + item("r", episodeIndex = 3, status = DownloadCenter.Status.RUNNING, progress = 0.5f)
        val group = groupDownloads(withRunning).single()
        assertEquals(DownloadCenter.Status.RUNNING, group.status)
        assertEquals(1, group.doneCount)
        assertEquals(1, group.failedCount)
        assertEquals(4, group.totalCount)
        assertEquals(0.375f, group.progress)
        assertTrue(group.canPlay)

        val onlyFailed = listOf(item("f2", status = DownloadCenter.Status.FAILED))
        assertFalse(groupDownloads(onlyFailed).single().canPlay)
    }
}

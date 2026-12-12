package com.dengying.player.data.download

/** 同一部影片的主键：全仓没有全局 mediaId，统一用 source + vodId。 */
data class MediaKey(val source: String, val vodId: Long) {
    fun storageKey(): String = "$source:$vodId"
}

/** 「我的下载」里一张可折叠影片卡片。 */
data class DownloadGroup(
    val key: MediaKey,
    val vodName: String,
    val vodPic: String,
    val items: List<DownloadCenter.Item>,
    val doneCount: Int,
    val totalCount: Int,
    val totalBytes: Long,
    val progress: Float,
    val status: DownloadCenter.Status,
    val failedCount: Int,
    val bytesPerSec: Long = 0L,
    val runningCount: Int = 0,
) {
    val canPlay: Boolean get() = items.any { it.canPlay }
}

/** 按影片聚合下载任务；组内按集号升序，组间按最新任务时间降序。 */
fun groupDownloads(items: List<DownloadCenter.Item>): List<DownloadGroup> {
    val grouped = LinkedHashMap<MediaKey, MutableList<DownloadCenter.Item>>()
    for (item in items) {
        grouped.getOrPut(MediaKey(item.source, item.vodId)) { ArrayList() } += item
    }
    return grouped.map { (key, groupItems) ->
        val sorted = groupItems.sortedWith(
            compareBy<DownloadCenter.Item> { it.episodeIndex }.thenBy { it.createdAt },
        )
        val doneCount = sorted.count { it.status == DownloadCenter.Status.DONE }
        val runningProgress = sorted.sumOf { item ->
            if (item.status == DownloadCenter.Status.RUNNING) item.progress.toDouble() else 0.0
        }
        val progress = if (sorted.isEmpty()) {
            0f
        } else {
            ((doneCount.toDouble() + runningProgress) / sorted.size).toFloat().coerceIn(0f, 1f)
        }
        val status = when {
            sorted.any { it.status == DownloadCenter.Status.RUNNING } -> DownloadCenter.Status.RUNNING
            sorted.any { it.status == DownloadCenter.Status.QUEUED } -> DownloadCenter.Status.QUEUED
            sorted.any { it.status == DownloadCenter.Status.FAILED } -> DownloadCenter.Status.FAILED
            else -> DownloadCenter.Status.DONE
        }
        val running = sorted.filter { it.status == DownloadCenter.Status.RUNNING }
        DownloadGroup(
            key = key,
            vodName = sorted.firstOrNull()?.vodName.orEmpty(),
            vodPic = sorted.firstOrNull()?.vodPic.orEmpty(),
            items = sorted,
            doneCount = doneCount,
            totalCount = sorted.size,
            totalBytes = sorted.sumOf { maxOf(0L, it.bytes) },
            progress = progress,
            status = status,
            failedCount = sorted.count { it.status == DownloadCenter.Status.FAILED },
            bytesPerSec = running.sumOf { maxOf(0L, it.bytesPerSec) },
            runningCount = running.size,
        )
    }.sortedByDescending { group -> group.items.maxOfOrNull { it.createdAt } ?: 0L }
}

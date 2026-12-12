package com.dengying.player.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.dengying.player.MainActivity
import com.dengying.player.R
import com.dengying.player.data.download.DownloadCenter

internal object AndroidDownloadNotifier {
    const val CHANNEL_ID = "dengying_download"
    const val ID_PROGRESS = 1001
    const val ID_RESULT = 1002
    @Volatile
    private var lastNotifMs: Long = 0L

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "离线下载",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "离线下载进度与结果" }
        manager.createNotificationChannel(channel)
    }

    fun buildProgressNotification(context: Context, items: List<DownloadCenter.Item>): Notification {
        val active = items.count {
            it.status == DownloadCenter.Status.RUNNING || it.status == DownloadCenter.Status.QUEUED
        }
        val running = items.filter { it.status == DownloadCenter.Status.RUNNING }
        val done = items.count { it.status == DownloadCenter.Status.DONE }
        val percent = if (running.isEmpty()) {
            0
        } else {
            (running.sumOf { it.progress.toDouble() } / running.size * 100).toInt()
        }
        val bytes = running.sumOf { maxOf(0L, it.bytes) }
        val totalBps = running.sumOf { maxOf(0L, it.bytesPerSec) }
        val speedPart = formatSpeed(totalBps)
        val contentText = buildString {
            append("并发 ${running.size} 集")
            if (active > running.size) append(" / 排队 ${active - running.size}")
            if (speedPart.isNotEmpty()) append(" · $speedPart")
            append(" · 已下载 ${formatBytes(bytes)}")
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("正在下载 $done/${items.size} 集 · $percent%")
            .setContentText(contentText)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openDownloadsIntent(context))
            .build()
    }

    fun buildResultNotification(context: Context, items: List<DownloadCenter.Item>): Notification {
        val done = items.count { it.status == DownloadCenter.Status.DONE }
        val failed = items.count { it.status == DownloadCenter.Status.FAILED }
        val title = if (failed == 0) {
            "已完成 $done 集下载，可离线播放"
        } else {
            "已完成 $done 集，$failed 集下载失败"
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText("点击打开「我的下载」")
            .setAutoCancel(true)
            .setContentIntent(openDownloadsIntent(context))
            .build()
    }

    fun notifyProgress(context: Context, items: List<DownloadCenter.Item>) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val now = System.currentTimeMillis()
        if (now - lastNotifMs < 1000L) return
        lastNotifMs = now
        manager.notify(ID_PROGRESS, buildProgressNotification(context, items))
    }

    fun notifyResult(context: Context, items: List<DownloadCenter.Item>) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(ID_RESULT, buildResultNotification(context, items))
    }

    private fun openDownloadsIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_ROUTE
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, com.dengying.player.ui.navigation.Routes.DOWNLOADS)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getActivity(context, 0, intent, flags)
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    private fun formatSpeed(bps: Long): String = when {
        bps >= 1024L * 1024L -> {
            val tenths = (bps * 10L) / (1024L * 1024L)
            "${tenths / 10L}.${tenths % 10L} MB/s"
        }
        bps >= 1024L -> "${bps / 1024L} KB/s"
        else -> ""
    }
}

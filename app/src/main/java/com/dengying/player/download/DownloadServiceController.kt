package com.dengying.player.download

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.dengying.player.data.download.DownloadCenter
import com.dengying.player.player.PlaybackProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal object DownloadServiceController {
    private var appContext: Context? = null
    private var observer: ((List<DownloadCenter.Item>) -> Unit)? = null
    @Volatile
    private var serviceActive = false

    fun init(context: Context) {
        appContext = context.applicationContext
        val ctx = appContext ?: return
        observer?.let { DownloadCenter.removeObserver(it) }
        observer = { items -> sync(ctx, items) }
        DownloadCenter.addObserver(requireNotNull(observer))
    }

    fun check(context: Context) {
        sync(context.applicationContext, DownloadCenter.snapshot())
    }

    internal fun onServiceStopped() {
        synchronized(this) {
            serviceActive = false
        }
    }

    internal fun resetForTest() {
        synchronized(this) {
            serviceActive = false
        }
    }

    internal fun syncWithStarter(items: List<DownloadCenter.Item>, start: () -> Unit): Boolean {
        val active = items.any {
            it.status == DownloadCenter.Status.RUNNING ||
                it.status == DownloadCenter.Status.QUEUED
        }
        val shouldStart = synchronized(this) {
            if (!active) {
                serviceActive = false
                false
            } else if (serviceActive) {
                false
            } else {
                serviceActive = true
                true
            }
        }
        if (!shouldStart) return false
        return try {
            start()
            true
        } catch (t: Throwable) {
            synchronized(this) { serviceActive = false }
            throw t
        }
    }

    private fun sync(context: Context, items: List<DownloadCenter.Item>) {
        runCatching {
            syncWithStarter(items) {
                val intent = Intent(context, DownloadService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            }
        }.onFailure { error ->
            val denied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is ForegroundServiceStartNotAllowedException
            if (denied) {
                PlaybackProbe.note("dload-fgs-denied", error.message ?: "foreground service denied")
                DownloadCenter.pauseOnSystemQuota("后台下载受限，打开应用继续")
            }
        }
    }
}

internal class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: ((List<DownloadCenter.Item>) -> Unit)? = null
    private var notifiedEmpty = false

    override fun onCreate() {
        super.onCreate()
        AndroidDownloadNotifier.createChannel(this)
        startAsForeground(DownloadCenter.snapshot())
        observer = { items -> onItems(items) }
        DownloadCenter.addObserver(requireNotNull(observer))
        onItems(DownloadCenter.snapshot())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground(DownloadCenter.snapshot())
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        DownloadCenter.pauseOnSystemQuota("后台下载已达系统时长上限，打开应用继续")
        finish()
    }

    override fun onDestroy() {
        observer?.let { DownloadCenter.removeObserver(it) }
        DownloadServiceController.onServiceStopped()
        scope.cancel()
        super.onDestroy()
    }

    private fun startAsForeground(items: List<DownloadCenter.Item>) {
        val notification = AndroidDownloadNotifier.buildProgressNotification(this, items)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    AndroidDownloadNotifier.ID_PROGRESS,
                    notification,
                    type,
                )
            } else {
                startForeground(AndroidDownloadNotifier.ID_PROGRESS, notification)
            }
        }.onFailure { error ->
            val denied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is ForegroundServiceStartNotAllowedException
            if (denied) {
                PlaybackProbe.note("dload-fgs-denied", error.message ?: "foreground service denied")
                DownloadCenter.pauseOnSystemQuota("后台下载受限，打开应用继续")
                stopSelf()
            }
        }
    }

    private fun onItems(items: List<DownloadCenter.Item>) {
        val active = items.any {
            it.status == DownloadCenter.Status.RUNNING ||
                it.status == DownloadCenter.Status.QUEUED
        }
        if (!active) {
            finish()
            return
        }
        AndroidDownloadNotifier.notifyProgress(this, items)
    }

    private fun finish() {
        if (notifiedEmpty) return
        notifiedEmpty = true
        DownloadServiceController.onServiceStopped()
        AndroidDownloadNotifier.notifyResult(this, DownloadCenter.snapshot())
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}

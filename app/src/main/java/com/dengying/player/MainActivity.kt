package com.dengying.player

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dengying.player.playback.ForegroundResumePlan
import com.dengying.player.playback.PlaybackEngineHolder
import com.dengying.player.playback.PlaybackSession
import com.dengying.player.playback.restrictToSingleEngineResume
import com.dengying.player.playback.planForegroundResume
import com.dengying.player.download.DownloadServiceController
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.ui.navigation.DengYingNavHost
import com.dengying.player.ui.theme.DengYingTheme
import com.dengying.player.ui.theme.ThemeMode
import com.dengying.player.ui.theme.ThemePrefs

/**
 * 应用单 Activity 入口，负责 edge-to-edge 窗口策略、解析调试 Intent 路由并承载 `DengYingNavHost`。
 *
 * 采用单 Activity 配合 Compose 导航以保持横竖屏切换时返回栈稳定，并将跨平台导航层与 Android `Intent` 隔离。
 */
class MainActivity : ComponentActivity() {

    /** 仅在 Debug 构建中使用的调试入口常量，用于通过 Intent 将播放路由直接交由 [DengYingNavHost] 消费。 */
    companion object {
        const val ACTION_DEBUG_ROUTE = "com.dengying.player.DEBUG_ROUTE"
        const val EXTRA_DEBUG_ROUTE = "debug_route"
        const val ACTION_OPEN_ROUTE = "com.dengying.player.OPEN_ROUTE"
        const val EXTRA_OPEN_ROUTE = "open_route"
    }

    /** 待消费的调试路由；由 `onCreate`/`onNewIntent` 写入，Composable 读后清空 */
    private val pendingDebugRoute = mutableStateOf<String?>(null)
    private val pendingOpenRoute = mutableStateOf<String?>(null)

    /** 记录退入后台前主引擎与发现页预览引擎各自是否在播且持有有效播放表面，于 `onStop` 写入并在 `onStart` 读取后清零。 */
    private var resumeAfterStop = ForegroundResumePlan(resumeMain = false, resumePreview = false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        preferHighRefreshRate()
        consumeDebugIntent(intent)
        consumeOpenRouteIntent(intent)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                val engine = PlaybackEngineHolder.peek()
                val preview = PlaybackEngineHolder.previewEngineIfAny()
                val previewPlaying = preview != null && preview !== engine && preview.playWhenReady
                val session = PlaybackSession.currentState()
                val sessionEngine = PlaybackSession.engineOrNull()
                val sessionOnPreview =
                    session.hasSession && sessionEngine != null && sessionEngine === preview
                val basePlan = planForegroundResume(
                    mainWasPlaying = engine?.playWhenReady == true,
                    previewWasPlaying = previewPlaying,
                    surfaceCount = PlaybackEngineHolder.surfaceCount(),
                )
                resumeAfterStop = restrictToSingleEngineResume(basePlan, sessionOnPreview)
                engine?.pause()
                if (preview !== engine) preview?.pause()
                PlaybackProbe.note(
                    "foreground-stop",
                    "main=${resumeAfterStop.resumeMain} preview=${resumeAfterStop.resumePreview} " +
                        "chosenPreview=$sessionOnPreview surfaces=${PlaybackEngineHolder.surfaceCount()}",
                )
            }

            override fun onStart(owner: LifecycleOwner) {
                DownloadServiceController.check(this@MainActivity)
                val wanted = resumeAfterStop
                resumeAfterStop = ForegroundResumePlan(resumeMain = false, resumePreview = false)
                val base = planForegroundResume(
                    mainWasPlaying = wanted.resumeMain,
                    previewWasPlaying = wanted.resumePreview,
                    surfaceCount = PlaybackEngineHolder.surfaceCount(),
                )
                val session = PlaybackSession.currentState()
                val sessionOnPreview =
                    session.hasSession &&
                        PlaybackSession.engineOrNull() === PlaybackEngineHolder.previewEngineIfAny()
                val resume = restrictToSingleEngineResume(base, sessionOnPreview)
                if (!resume.any) return
                val engine = PlaybackEngineHolder.peek()
                val preview = PlaybackEngineHolder.previewEngineIfAny()
                val chosen =
                    when {
                        resume.resumeMain && resume.resumePreview ->
                            if (sessionOnPreview) preview else engine
                        resume.resumeMain -> engine
                        else -> preview
                    }
                PlaybackEngineHolder.pauseEnginesExcept(chosen)
                chosen?.play()
                PlaybackProbe.note(
                    "foreground-resume",
                    "main=${resume.resumeMain} preview=${resume.resumePreview}",
                )
            }
        })
        setContent {
            DengYingTheme {
                val view = LocalView.current
                val dark = when (ThemePrefs.mode) {
                    ThemeMode.DARK -> true
                    ThemeMode.LIGHT -> false
                    ThemeMode.SYSTEM -> isSystemInDarkTheme()
                }
                SideEffect {
                    val window = window ?: return@SideEffect
                    window.setBackgroundDrawable(
                        ColorDrawable(if (dark) 0xFF090A0E.toInt() else 0xFFF5F4F0.toInt()),
                    )
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !dark
                    controller.isAppearanceLightNavigationBars = !dark
                }
                DengYingNavHost(
                    debugRoute = pendingDebugRoute.value,
                    onDebugRouteConsumed = { pendingDebugRoute.value = null },
                    openRoute = pendingOpenRoute.value,
                    onOpenRouteConsumed = { pendingOpenRoute.value = null },
                    coldStartAutoCheck = savedInstanceState == null,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeDebugIntent(intent)
        consumeOpenRouteIntent(intent)
    }

    private fun consumeDebugIntent(intent: Intent?) {
        if (intent?.action == ACTION_DEBUG_ROUTE) {
            pendingDebugRoute.value = intent.getStringExtra(EXTRA_DEBUG_ROUTE)
        }
    }

    private fun consumeOpenRouteIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_ROUTE) {
            pendingOpenRoute.value = intent.getStringExtra(EXTRA_OPEN_ROUTE)
        }
    }

    private fun preferHighRefreshRate() {
        val activeDisplay = display ?: return
        val current = activeDisplay.mode ?: return
        val best = activeDisplay.supportedModes
            .filter {
                it.physicalWidth == current.physicalWidth &&
                    it.physicalHeight == current.physicalHeight
            }
            .maxByOrNull { it.refreshRate }
            ?: return
        if (window.attributes.preferredDisplayModeId != best.modeId) {
            val attrs = window.attributes
            attrs.preferredDisplayModeId = best.modeId
            window.attributes = attrs
        }
    }
}

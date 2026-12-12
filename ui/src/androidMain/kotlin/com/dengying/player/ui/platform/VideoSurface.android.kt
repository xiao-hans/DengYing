package com.dengying.player.ui.platform

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.dengying.player.player.PlayerEngine
import com.dengying.player.ui.R

/**
 * `[VideoSurface]` 的 Android 实现，基于 `AndroidView` 封装 `PlayerView`。
 *
 * 使用 `TextureView` 渲染以参与视图层级合成并避免列表滚动画面漂移，支持 `RESIZE_MODE_FIT` 与字幕层渲染；配合 `key(engine)` 在引擎切换时同步重建视图。
 */
/**
 * 记录每个播放器实例当前绑定的渲染面引用计数。
 *
 * 页面转场期间新旧 `PlayerView` 短暂共存，仅当计数归零时才解绑 `player`，避免旧视图销毁清掉新视图的画面输出。
 */
private val boundRefs = HashMap<Any, Int>()

@UnstableApi
@Composable
actual fun VideoSurface(
    engine: PlayerEngine?,
    modifier: Modifier,
    zoomMode: VideoZoomMode,
    onBind: (bound: Boolean) -> Unit,
) {
    key(engine) {
        AndroidView(
            factory = { c ->
                FrameLayout(c).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    val pv = LayoutInflater.from(c)
                        .inflate(R.layout.dy_player_view, this, false) as PlayerView
                    pv.apply {
                        useController = false
                        resizeMode = when (zoomMode) {
                            VideoZoomMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                            VideoZoomMode.COVER -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            VideoZoomMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        }
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                        val bound = engine?.viewHandle() as? androidx.media3.common.Player
                        player = bound
                        if (bound != null) boundRefs[bound] = (boundRefs[bound] ?: 0) + 1
                        com.dengying.player.player.PlaybackProbe.note(
                            "surface-create", "bound=${bound != null} refs=${bound?.let { boundRefs[it] }} eng=${engine?.hashCode()}",
                        )
                    }
                    onBind(pv.player != null)
                    addView(pv)
                }
            },
            update = { container ->
                val pv = container.getChildAt(0) as PlayerView
                pv.resizeMode = when (zoomMode) {
                    VideoZoomMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    VideoZoomMode.COVER -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    VideoZoomMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
                val player = engine?.viewHandle() as? androidx.media3.common.Player
                if (pv.player !== player) {
                    pv.player = player
                    if (player != null) boundRefs[player] = (boundRefs[player] ?: 0) + 1
                    onBind(player != null)
                }
            },
            modifier = modifier,
            onRelease = { container ->
                val pv = container.getChildAt(0) as? PlayerView
                val p = pv?.player
                com.dengying.player.player.PlaybackProbe.note(
                    "surface-release", "refs=${p?.let { boundRefs[it] }}",
                )
                if (p != null) {
                    val left = (boundRefs[p] ?: 1) - 1
                    if (left > 0) {
                        boundRefs[p] = left
                    } else {
                        boundRefs.remove(p)
                        pv.player = null
                    }
                }
            },
        )
    }
}

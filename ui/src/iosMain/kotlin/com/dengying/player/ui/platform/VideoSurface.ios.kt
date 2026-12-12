package com.dengying.player.ui.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.UIKitView
import com.dengying.player.player.PlayerEngine
import com.dengying.player.ui.player.IosPlayerEngineHost
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVLayerVideoGravityResize
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayerLayer
import platform.QuartzCore.CATransaction
import platform.QuartzCore.kCATransactionDisableActions
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.UIColor

/**
 * iOS 端视频画面承载组件，通过 `UIKitView` 承载挂有 [AVPlayerLayer] 的原生 `UIView` 并保持等比缩放。
 *
 * 在 `engine` 变化时重建原生视图且不拦截触摸事件；离开组合时移除图层并通知宿主 `surfaceInactive()`，句柄无效时不抛异常。
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun VideoSurface(
    engine: PlayerEngine?,
    modifier: Modifier,
    zoomMode: VideoZoomMode,
    onBind: (bound: Boolean) -> Unit,
) {
    key(engine) {
        val layer = remember(engine) { engine?.viewHandle() as? AVPlayerLayer }

        if (layer == null) {
            BlackCanvas(modifier)
            return@key
        }

        UIKitView(
            modifier = modifier,
            factory = {
                val view = UIView().apply {
                    backgroundColor = UIColor.blackColor
                    autoresizingMask =
                        UIViewAutoresizingFlexibleWidth or
                            UIViewAutoresizingFlexibleHeight
                }
                view.layer.addSublayer(layer)
                layer.videoGravity = when (zoomMode) {
                    VideoZoomMode.FIT -> AVLayerVideoGravityResizeAspect
                    VideoZoomMode.COVER -> AVLayerVideoGravityResizeAspectFill
                    VideoZoomMode.FILL -> AVLayerVideoGravityResize
                }
                layer.frame = view.bounds
                CATransaction.begin()
                CATransaction.setValue(true, kCATransactionDisableActions)
                CATransaction.commit()
                view
            },
            update = { view ->
                CATransaction.begin()
                CATransaction.setValue(true, kCATransactionDisableActions)
                layer.frame = view.bounds
                CATransaction.commit()
            },
        )

        DisposableEffect(layer) {
            IosPlayerEngineHost.surfaceActive()
            onBind(true)
            onDispose {
                IosPlayerEngineHost.surfaceInactive()
                onBind(false)
                layer.removeFromSuperlayer()
            }
        }
    }
}

/** 无引擎时的黑底占满，与桌面 actual 同形 */
@Composable
private fun BlackCanvas(modifier: Modifier) {
    Box(modifier.fillMaxSize().background(Color.Black))
}

package com.dengying.player.ui.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.UIKitView
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngine
import com.dengying.player.ui.player.IosPlayerEngineHost
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVLayerVideoGravityResize
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayerLayer
import platform.CoreGraphics.CGRect
import platform.QuartzCore.CATransaction
import platform.QuartzCore.kCATransactionDisableActions
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth

/**
 * iOS 端视频画面承载组件，通过 `UIKitView` 承载挂有 [AVPlayerLayer] 的原生 `UIView` 并保持等比缩放。
 *
 * 在 `engine` 变化时重建原生视图并通过 `onSizeChanged` 同步布局后的 `layer.frame`；离开组合时仅当单例 [AVPlayerLayer] 仍挂载在当前视图上才摘除，防止切换承载面时误摘新视图图层导致有声黑屏。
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
        val surfaceSize = remember(engine) { mutableStateOf(IntSize.Zero) }
        val sizeTick = surfaceSize.value
        val hostView = remember(engine) { arrayOfNulls<UIView>(1) }

        if (layer == null) {
            BlackCanvas(modifier)
            return@key
        }

        UIKitView(
            modifier = modifier.onSizeChanged { surfaceSize.value = it },
            factory = {
                val view =
                    UIView().apply {
                        backgroundColor = UIColor.blackColor
                        autoresizingMask =
                            UIViewAutoresizingFlexibleWidth or
                                UIViewAutoresizingFlexibleHeight
                    }
                hostView[0] = view
                CATransaction.begin()
                CATransaction.setValue(true, kCATransactionDisableActions)
                view.layer.addSublayer(layer)
                layer.videoGravity = videoGravityOf(zoomMode)
                layer.frame = view.bounds
                CATransaction.commit()
                PlaybackProbe.note(
                    "ios-surface-factory",
                    "view=${view.bounds.dims()} tick=${sizeTick.width}x${sizeTick.height}",
                )
                view
            },
            update = { view ->
                hostView[0] = view
                CATransaction.begin()
                CATransaction.setValue(true, kCATransactionDisableActions)
                if (layer.superlayer !== view.layer) {
                    view.layer.addSublayer(layer)
                }
                layer.videoGravity = videoGravityOf(zoomMode)
                layer.frame = view.bounds
                CATransaction.commit()
                PlaybackProbe.note(
                    "ios-surface-update",
                    "view=${view.bounds.dims()} tick=${sizeTick.width}x${sizeTick.height}",
                )
            },
        )

        DisposableEffect(layer) {
            IosPlayerEngineHost.surfaceActive()
            onBind(true)
            onDispose {
                IosPlayerEngineHost.surfaceInactive()
                onBind(false)
                val stillHere = layer.superlayer === hostView[0]?.layer
                PlaybackProbe.note("ios-surface-detach", "stillHere=$stillHere")
                if (stillHere) layer.removeFromSuperlayer()
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun videoGravityOf(zoomMode: VideoZoomMode) =
    when (zoomMode) {
        VideoZoomMode.FIT -> AVLayerVideoGravityResizeAspect
        VideoZoomMode.COVER -> AVLayerVideoGravityResizeAspectFill
        VideoZoomMode.FILL -> AVLayerVideoGravityResize
    }

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CGRect>.dims(): String = useContents { "${size.width.toInt()}x${size.height.toInt()}" }

/** 无引擎时的黑底占满，与桌面 actual 同形 */
@Composable
private fun BlackCanvas(modifier: Modifier) {
    Box(modifier.fillMaxSize().background(Color.Black))
}

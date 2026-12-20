package com.dengying.player.ui.components

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.dengying.player.ui.theme.DyVisual
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** 每个导航宿主只保留一次点击的缓存图，不持有页面或播放器。 */
internal class PosterFlight {
    class Frame(val image: ImageBitmap, val start: Rect) {
        var end by mutableStateOf<Rect?>(null)
        val progress = Animatable(0f)
    }

    var frame by mutableStateOf<Frame?>(null)
}

internal val LocalPosterFlight = staticCompositionLocalOf<PosterFlight?> { null }

internal class PosterAnchor(private val host: PosterFlight?, private val url: String) {
    private var coords: LayoutCoordinates? = null
    val modifier = if (host == null) Modifier else Modifier.onPlaced { coords = it }

    fun open(action: () -> Unit) {
        val bounds = coords?.takeIf { it.isAttached }?.boundsInRoot()
        if (host != null && bounds != null && !bounds.isEmpty) {
            host.frame = peekPosterBitmap(url)?.let { PosterFlight.Frame(it, bounds) }
        }
        action()
    }
}

@Composable
internal fun rememberPosterAnchor(url: String): PosterAnchor {
    val host = if (DyVisual.isVivid) LocalPosterFlight.current else null
    return remember(host, url) { PosterAnchor(host, url) }
}

@Composable
internal fun Modifier.flightDestination(): Modifier {
    val host = LocalPosterFlight.current ?: return this
    val frame = host.frame ?: return this
    return onGloballyPositioned {
        val bounds = it.boundsInRoot()
        if (!bounds.isEmpty && frame.end == null) frame.end = bounds
    }.drawWithContent {
        // 飞行中的缓存图占据海报位置，最后一段再交给详情页（横竖图可能不同）。
        if (frame.progress.value >= 0.90f) drawContent()
    }
}

@Composable
internal fun PosterFlightOverlay(host: PosterFlight, inDetail: Boolean) {
    val frame = host.frame ?: return
    val end = frame.end
    val progress = frame.progress
    LaunchedEffect(frame, end, inDetail) {
        if (end == null) {
            // 导航被中断或详情无海报时自动释放。
            delay(550)
        } else if (inDetail) {
            progress.animateTo(1f, tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
        if (host.frame === frame) host.frame = null
    }
    if (!inDetail || end == null) return
    val path = remember(frame) { Path() }
    Canvas(Modifier.fillMaxSize()) {
        val p = progress.value
        val rect = lerp(frame.start, end, p)
        val bitmap = frame.image
        val scale = maxOf(rect.width / bitmap.width, rect.height / bitmap.height)
        val w = (rect.width / scale).roundToInt().coerceIn(1, bitmap.width)
        val h = (rect.height / scale).roundToInt().coerceIn(1, bitmap.height)
        path.reset()
        path.addRoundRect(RoundRect(rect, CornerRadius((16f - 8f * p).dp.toPx())))
        clipPath(path) {
            drawImage(
                image = bitmap,
                srcOffset = IntOffset((bitmap.width - w) / 2, (bitmap.height - h) / 2),
                srcSize = IntSize(w, h),
                dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                alpha = ((1f - p) * 10f).coerceIn(0f, 1f),
            )
        }
    }
}

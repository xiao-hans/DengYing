package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dengying.player.domain.playback.SeekPreview
import com.dengying.player.ui.theme.Palette

/**
 * 进度拖动与横滑寻址时显示的液态预览浮卡。
 *
 * 展示 16:9 剧照微缩框（命中内存缓存时零延迟呈现）、迷你进度线、时间码、差值与百分比，并随手势速度绕底部支点产生阻尼摆角与可打断弹簧进退场动画。
 */
@Composable
fun SeekPreviewBubble(
    visible: Boolean,
    fromMs: Long,
    targetMs: Long,
    modifier: Modifier = Modifier,
    totalMs: Long = 0L,
    posterUrl: String = "",
    title: String = "",
    tiltDeg: Float = 0f,
    compact: Boolean = false,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(110, easing = DyMotion.FluidEase)) +
            scaleIn(
                initialScale = 0.88f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 480f),
            ),
        exit = fadeOut(animationSpec = tween(140, easing = DyMotion.ExitEase)) +
            scaleOut(
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = tween(140, easing = DyMotion.ExitEase),
            ),
        modifier = modifier,
    ) {
        val forward = SeekPreview.isForward(fromMs, targetMs)
        val delta = SeekPreview.deltaLabel(fromMs, targetMs)
        val progress = if (totalMs > 0L) (targetMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f) else 0f
        val accent = Palette.CinemaAccent
        val rim = Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.46f), Color.White.copy(alpha = 0.12f)),
        )
        val showPosterFrame = !compact && (posterUrl.isNotEmpty() || totalMs > 0L)

        if (showPosterFrame) {
            val cardShape = RoundedCornerShape(16.dp)
            Column(
                modifier = Modifier
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 1f)
                        rotationZ = (tiltDeg * 0.45f).coerceIn(-8f, 8f)
                    }
                    .width(152.dp)
                    .clip(cardShape)
                    .background(Color(0xD80A0D15), cardShape)
                    .border(0.8.dp, rim, cardShape)
                    .padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Color(0xFF141824)),
                ) {
                    if (posterUrl.isNotEmpty()) {
                        Poster(
                            url = posterUrl,
                            title = title,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 0,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.22f),
                                        Color.Black.copy(alpha = 0.45f),
                                        Color.Black.copy(alpha = 0.78f),
                                    ),
                                ),
                            ),
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        DyIcon(
                            icon = if (forward) DyIcons.FastForward else DyIcons.FastRewind,
                            tint = accent,
                            size = 18.dp,
                            contentDescription = if (forward) "快进" else "快退",
                        )
                        if (totalMs > 0L) {
                            Text(
                                text = "${(progress * 100f).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.92f),
                            )
                        }
                    }
                    if (totalMs > 0L) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .height(3.dp)
                                .clip(CapsuleShape)
                                .background(Color.White.copy(alpha = 0.25f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(progress.coerceAtLeast(0.02f))
                                    .clip(CapsuleShape)
                                    .background(accent),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 5.dp, bottom = 2.dp, start = 4.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = fmtSeekTime(targetMs),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    if (delta.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = delta,
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 1f)
                        rotationZ = (tiltDeg * 0.45f).coerceIn(-8f, 8f)
                    }
                    .clip(CapsuleShape)
                    .background(Color(0xC80B0E16), CapsuleShape)
                    .border(0.75.dp, rim, CapsuleShape)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DyIcon(
                    icon = if (forward) DyIcons.FastForward else DyIcons.FastRewind,
                    tint = accent,
                    size = 20.dp,
                    contentDescription = if (forward) "快进" else "快退",
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = fmtSeekTime(targetMs),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                if (delta.isNotEmpty()) {
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = delta,
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                    )
                }
            }
        }
    }
}

private fun fmtSeekTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) {
        "$h:${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    } else {
        "$m:${sec.toString().padStart(2, '0')}"
    }
}

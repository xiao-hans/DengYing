package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.dengying.player.domain.playback.SeekPreview
import com.dengying.player.ui.theme.Palette

/**
 * 滑动 seek 中心液态暗霜胶囊预览浮层（FR-708 / P-02）。
 */
@Composable
fun SeekPreviewBubble(
    visible: Boolean,
    fromMs: Long,
    targetMs: Long,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(120)) +
            scaleIn(initialScale = 0.92f, animationSpec = tween(120)),
        exit = fadeOut(animationSpec = tween(160)) +
            scaleOut(targetScale = 0.96f, animationSpec = tween(160)),
        modifier = modifier,
    ) {
        val forward = SeekPreview.isForward(fromMs, targetMs)
        val delta = SeekPreview.deltaLabel(fromMs, targetMs)
        val rim = Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.12f)),
        )
        Row(
            modifier = Modifier
                .clip(CapsuleShape)
                .background(Color(0xB80B0E16), CapsuleShape)
                .border(0.75.dp, rim, CapsuleShape)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DyIcon(
                icon = if (forward) DyIcons.FastForward else DyIcons.FastRewind,
                tint = Palette.CinemaAccent,
                size = 22.dp,
                contentDescription = if (forward) "快进" else "快退",
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = fmtSeekTime(targetMs),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
            )
            if (delta.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = delta,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.78f),
                )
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

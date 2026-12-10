package com.dengying.player.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.theme.Palette

/**
 * 液态玻璃下拉刷新指示器：使用真实 `GlassSurface(liquid = true, shape = CircleShape)` 承载
 * 琥珀灯影加载环，置于顶栏下方居中显示，拉动时平滑缩放渐显。
 */
@Composable
fun GlassPullIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    val fraction = state.distanceFraction
    val visible = isRefreshing || fraction > 0.01f
    if (!visible) return

    val alpha = if (isRefreshing) 1f else (0.45f + fraction * 0.55f).coerceIn(0f, 1f)
    val scale = if (isRefreshing) 1f else (0.80f + fraction * 0.20f).coerceIn(0.80f, 1f)

    GlassSurface(
        modifier = modifier
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            }
            .size(40.dp),
        shape = CircleShape,
        elevation = 10.dp,
        liquid = true,
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = Palette.Brand,
                strokeWidth = 2.dp,
            )
        }
    }
}

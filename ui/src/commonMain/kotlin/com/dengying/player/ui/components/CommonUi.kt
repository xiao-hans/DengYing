package com.dengying.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dengying.player.domain.ui.ConfirmSpec
import com.dengying.player.ui.theme.Palette

/**
 * 跨两个以上页面复用的通用状态视图与液态确认框。
 */

/** 整页加载态。 */
@Composable
fun LoadingView(text: String = "加载中…", height: Int = 300) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .height(height.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(38.dp),
            color = Palette.Brand,
            strokeWidth = 2.75.dp,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = Palette.TextSecondary,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/** 展示整页错误状态视图，包含徽章容器内的矢量图标、说明文案与可选的液态重试按钮。 */
@Composable
fun ErrorView(message: String, onRetry: (() -> Unit)? = null, height: Int = 300) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .height(height.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(Palette.DangerSoft)
                .border(0.75.dp, Palette.Danger.copy(alpha = 0.24f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            DyIcon(
                icon = DyIcons.ErrorFace,
                tint = Palette.Danger.copy(alpha = 0.90f),
                size = 28.dp,
            )
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp),
        )
        if (onRetry != null) {
            Spacer(Modifier.height(16.dp))
            LiquidGlassButton(
                onClick = onRetry,
                modifier = Modifier.height(42.dp),
            ) {
                Text(
                    text = "点击重试",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.Brand,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
        }
    }
}

/** 居中展示空状态提示文案，搭配轻量化灯影徽章底托。 */
@Composable
fun EmptyView(text: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(Palette.AccentSoft)
                .border(0.75.dp, Palette.CardBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            DyIcon(
                icon = DyIcons.Lantern,
                tint = Palette.Brand.copy(alpha = 0.85f),
                size = 24.dp,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 渲染用于破坏性操作的液态玻璃确认弹窗。
 *
 * 基于 `LiquidDialogContainer` 与双液态胶囊按钮，保持取消优先焦点权重且仅在用户确认时触发 `onConfirm`。
 */
@Composable
fun ConfirmDialog(
    spec: ConfirmSpec.Spec,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    LiquidDialogContainer(onDismiss = onDismiss) {
        Text(
            text = spec.title,
            style = MaterialTheme.typography.titleLarge,
            color = Palette.TextPrimary,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = spec.message,
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.TextSecondary,
        )
        Spacer(Modifier.height(22.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidGlassButton(
                onClick = onDismiss,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
            ) {
                Text(
                    text = spec.cancelText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.TextPrimary,
                )
            }
            LiquidGlassButton(
                onClick = onConfirm,
                tint = Palette.Danger,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
            ) {
                Text(
                    text = spec.confirmText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = androidx.compose.ui.graphics.Color.White,
                )
            }
        }
    }
}

/** 行内告警条：用于详情页空剧集 / 不可播 / 续播失败提示。 */
@Composable
fun InlineNotice(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(Palette.DangerSoft, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics { contentDescription = text },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Danger,
        )
    }
}

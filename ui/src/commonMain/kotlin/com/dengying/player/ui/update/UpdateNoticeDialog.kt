package com.dengying.player.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dengying.player.ui.components.DyIcon
import com.dengying.player.ui.components.DyIcons
import com.dengying.player.ui.components.GlassActionButton
import com.dengying.player.ui.components.LiquidDialogContainer
import com.dengying.player.ui.components.LiquidGlassButton
import com.dengying.player.ui.components.NoopBackdrop
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.delay

/**
 * 非阻断液态玻璃更新提示弹窗：挂在导航根容器上，实时折射当前页面内容。
 */
@Composable
fun UpdateNoticeDialog(
    info: UpdateInfo,
    ignored: Boolean,
    onIgnoreChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onCopy: () -> Boolean,
    onOpen: () -> Boolean,
    onOpenApk: () -> Boolean,
    backdrop: Backdrop = NoopBackdrop,
) {
    val downloadProvider = if (info.url.startsWith("https://gitee.com/")) "Gitee" else "GitHub"
    var copied by remember(info.tag) { mutableStateOf(false) }
    var copyFailed by remember(info.tag) { mutableStateOf(false) }
    var openFailed by remember(info.tag) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2200)
            copied = false
        }
    }

    val feedback = when {
        copied -> "下载链接已复制"
        copyFailed -> "复制失败，请长按链接手动复制"
        openFailed -> "无法打开浏览器，请复制链接后在浏览器访问"
        else -> ""
    }

    LiquidDialogContainer(
        onDismiss = onDismiss,
        backdrop = backdrop,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Palette.AccentSoft)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DyIcon(
                        icon = DyIcons.Refresh,
                        tint = Palette.Brand,
                        size = 22.dp,
                        contentDescription = "应用更新",
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "发现新版本",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Palette.TextPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = buildString {
                            append("最新版本 v")
                            append(info.version)
                            if (info.publishedDate.isNotEmpty()) {
                                append(" · ")
                                append(info.publishedDate)
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.TextSecondary,
                    )
                }
            }

            Text(
                text = info.notes.ifEmpty { "暂无更新说明" },
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextPrimary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Palette.SearchBg.copy(alpha = 0.78f))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = ignored,
                        role = Role.Checkbox,
                        onValueChange = onIgnoreChange,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = ignored,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(
                        checkedColor = Palette.Brand,
                        uncheckedColor = Palette.TextSecondary,
                        checkmarkColor = Palette.OnBrand,
                    ),
                )
                Text(
                    text = "忽略此版本",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextSecondary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LiquidGlassButton(
                    onClick = onDismiss,
                    backdrop = backdrop,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Text(
                        text = "稍后",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = Palette.TextPrimary,
                    )
                }
                LiquidGlassButton(
                    onClick = {
                        val ok = onCopy()
                        copied = ok
                        copyFailed = !ok
                        if (ok) openFailed = false
                    },
                    backdrop = backdrop,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Text(
                        text = "复制下载链接",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = Palette.TextPrimary,
                    )
                }
            }

            if (feedback.isNotEmpty()) {
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Brand,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }

            GlassActionButton(
                text = if (downloadProvider == "Gitee") "下载 APK（GitHub）" else "去 $downloadProvider 下载",
                onClick = {
                    val ok = if (downloadProvider == "Gitee") onOpenApk() else onOpen()
                    openFailed = !ok
                    if (ok) copyFailed = false
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (downloadProvider == "Gitee") {
                Text(
                    text = "Gitee 附件会被浏览器存成 .zip，下载后把后缀改回 .apk 即可安装。",
                    style = MaterialTheme.typography.labelMedium.copy(lineHeight = 17.sp),
                    color = Palette.TextSecondary,
                )
                Text(
                    text = "改用 Gitee 页面下载",
                    style = MaterialTheme.typography.labelLarge,
                    color = Palette.Brand,
                    modifier = Modifier
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                            role = Role.Button,
                            onClick = {
                                val ok = onOpen()
                                openFailed = !ok
                                if (ok) copyFailed = false
                            },
                        )
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

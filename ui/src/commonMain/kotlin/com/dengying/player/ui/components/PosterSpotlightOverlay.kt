package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dengying.player.core.FavoriteItem
import com.dengying.player.core.VideoItem
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * 长按海报弹出的「聚光灯剧场浮层」（借自 Aceternity Focus Cards / Cult UI Expandable）。
 *
 * 须挂载在 `GlassPage` 的 `overlay` 插槽内，以采样背后 `pageBackdrop` 实现真液态玻璃折射。
 */
@Composable
fun PosterSpotlightOverlay(
    item: VideoItem?,
    onDismiss: () -> Unit,
    onWatch: (VideoItem) -> Unit,
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformBackHandler(enabled = item != null) { onDismiss() }

    val visible = item != null
    var lastItem by remember { mutableStateOf(item) }
    if (item != null) lastItem = item
    val shown = item ?: lastItem

    AnimatedVisibility(
        visible = visible && shown != null,
        enter = fadeIn(tween(190, easing = DyMotion.FluidEase)),
        exit = fadeOut(tween(150, easing = DyMotion.ExitEase)),
        modifier = modifier.fillMaxSize(),
    ) {
        val current = shown ?: return@AnimatedVisibility
        val isDark = Palette.IsDark
        val haptics = LocalHapticFeedback.current
        val scope = rememberCoroutineScope()
        val store = remember { UiDepsHolder.get().store }

        val sourceKey = current._source.orEmpty()
        val canFavorite = sourceKey.isNotBlank() && sourceKey != "douban_home"
        var faved by remember(current.vod_id, sourceKey) { mutableStateOf(false) }
        var favBurstKey by remember(current.vod_id, sourceKey) { mutableIntStateOf(0) }

        LaunchedEffect(current.vod_id, sourceKey, canFavorite) {
            faved = if (canFavorite) {
                runCatching { store.isFavorite(current.vod_id, sourceKey) }.getOrDefault(false)
            } else {
                false
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (isDark) Color.Black.copy(alpha = 0.68f) else Color(0xFF0E1016).copy(alpha = 0.46f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val cardShape = RoundedCornerShape(26.dp)
            Box(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 340.dp)
                    .fillMaxWidth()
                    .animateEnterExit(
                        enter = scaleIn(
                            initialScale = 0.86f,
                            animationSpec = DyMotion.BloomSpring,
                        ) + fadeIn(tween(180)),
                        exit = scaleOut(
                            targetScale = 0.90f,
                            animationSpec = tween(150, easing = DyMotion.ExitEase),
                        ) + fadeOut(tween(120)),
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                GlassSurface(
                    shape = cardShape,
                    fill = Glass.ThickSurface,
                    variant = GlassVariant.Thick,
                    elevation = 16.dp,
                    liquid = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val hasLand = current.vod_pic_land.isNotBlank()
                        val picUrl = if (hasLand) current.vod_pic_land else current.vod_pic
                        val ratio = if (hasLand) 16f / 9f else 4f / 3f

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio)
                                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)),
                        ) {
                            Poster(
                                url = picUrl,
                                title = current.vod_name,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 0,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color.Transparent,
                                            0.58f to Color.Transparent,
                                            1f to Color.Black.copy(alpha = 0.62f),
                                        ),
                                    ),
                            )
                            val genre = current.vod_genre.trim()
                            if (genre.isNotEmpty()) {
                                SpotlightBadge(
                                    text = genre,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(12.dp),
                                )
                            }
                            val status = current.vod_remarks?.takeIf { it.isNotBlank() }
                                ?: current.vod_rating.takeIf { it.isNotBlank() }?.let { "豆瓣 $it" }
                                ?: ""
                            if (status.isNotEmpty()) {
                                SpotlightBadge(
                                    text = status,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(12.dp),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                        ) {
                            Text(
                                text = current.vod_name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Palette.TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = listOfNotNull(
                                current.vod_year?.takeIf { it.isNotBlank() },
                                current.vod_area?.split('/')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() },
                                current.vod_subtitle.split('/').take(2).joinToString(" / ").trim().takeIf { it.isNotEmpty() },
                            ).distinct().joinToString(" · ")
                            if (meta.isNotEmpty()) {
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Palette.Brand,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            val synopsis = current.vod_content?.trim().orEmpty()
                            if (synopsis.isNotEmpty()) {
                                Text(
                                    text = synopsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Palette.TextSecondary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 10.dp),
                                )
                            }

                            Spacer(Modifier.height(16.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LiquidGlassButton(
                                    onClick = {
                                        haptics.confirm()
                                        onDismiss()
                                        onWatch(current)
                                    },
                                    tint = Palette.Brand,
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .height(44.dp),
                                ) {
                                    DyIcon(
                                        icon = DyIcons.Play,
                                        tint = Palette.OnBrand,
                                        size = 16.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "立即观看",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Palette.OnBrand,
                                    )
                                }

                                LiquidGlassButton(
                                    onClick = {
                                        if (canFavorite) {
                                            val favItem = FavoriteItem(
                                                vod_id = current.vod_id,
                                                vod_name = current.vod_name,
                                                vod_pic = current.vod_pic,
                                                source = sourceKey,
                                                vod_uri = current.vod_uri ?: "",
                                            )
                                            scope.launch {
                                                val ok = store.toggleFavorite(favItem)
                                                if (ok) {
                                                    val next = !faved
                                                    faved = next
                                                    if (next) {
                                                        favBurstKey++
                                                        haptics.confirm()
                                                    } else {
                                                        haptics.tick()
                                                    }
                                                }
                                            }
                                        } else {
                                            onDismiss()
                                            onSearch(current.vod_name)
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp),
                                ) {
                                    if (canFavorite) {
                                        Box(contentAlignment = Alignment.Center) {
                                            DyIcon(
                                                icon = if (faved) DyIcons.Star else DyIcons.StarOutline,
                                                tint = if (faved) Palette.Brand else Palette.TextPrimary,
                                                size = 16.dp,
                                            )
                                            StarBurstOverlay(
                                                burstKey = favBurstKey,
                                                color = Palette.Brand,
                                                modifier = Modifier.size(34.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = if (faved) "已收藏" else "收藏",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                            color = if (faved) Palette.Brand else Palette.TextPrimary,
                                        )
                                    } else {
                                        DyIcon(
                                            icon = DyIcons.Search,
                                            tint = Palette.TextPrimary,
                                            size = 16.dp,
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = "全站搜片",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                            color = Palette.TextPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpotlightBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(CapsuleShape)
            .background(Palette.BadgeScrim)
            .border(0.5.dp, Color.White.copy(alpha = 0.24f), CapsuleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = Color.White.copy(alpha = 0.94f),
            maxLines = 1,
        )
    }
}

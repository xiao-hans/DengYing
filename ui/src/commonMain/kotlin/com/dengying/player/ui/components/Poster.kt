package com.dengying.player.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import com.dengying.player.platform.PlatformLock
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 内存缓存上限。海报是可重建的派生数据，磁盘缓存要处理失效与容量，收益不抵复杂度。
 */
private const val CACHE_LIMIT = 120

/**
 * 海报内存 LRU 缓存，最多保留 120 张已解码的 `ImageBitmap`。
 *
 * 通过 `LinkedHashMap` 手动维护访问顺序（命中移至表尾，超限淘汰表头），不依赖 JVM 专属集合 API。
 */
private object PosterCache {
    /** 访问顺序：表尾 = 最近使用，表头 = 最久未使用 */
    private val order = LinkedHashMap<String, ImageBitmap>()

    /** 与 `order` 同时读写，必须同锁；单独一把锁避免与 inflight 的等待互相阻塞 */
    private val lock = PlatformLock()

    fun get(url: String): ImageBitmap? = lock.withLock {
        val hit = order.remove(url)
        if (hit != null) order[url] = hit
        hit
    }

    fun put(url: String, bmp: ImageBitmap) = lock.withLock {
        order.remove(url)
        order[url] = bmp
        while (order.size > CACHE_LIMIT) {
            val eldest = order.keys.firstOrNull() ?: break
            order.remove(eldest)
        }
    }
}

/**
 * 海报下载的单主机与全局并发上限。
 *
 * 海报下载独立于源站 API 调度闸门，限制单主机与全局并发数可避免图床请求占满连接池或触发源站同源排队阻塞。
 */
private const val POSTER_PER_HOST_CONCURRENCY = 3
private const val POSTER_GLOBAL_CONCURRENCY = 9

/**
 * 单飞去重 + 按域名与全局并发限流 + 缓存回填。
 *
 * 调度语义整体在 [PosterLoader]（那里可测），本文件只负责「先查缓存、没有再取」。
 */
private val loader = PosterLoader<ImageBitmap>(
    concurrency = POSTER_GLOBAL_CONCURRENCY,
    perHostConcurrency = POSTER_PER_HOST_CONCURRENCY,
) { url ->
    fetchAndDecode(url)?.also { PosterCache.put(url, it) }
}

/**
 * 下载并解码一张海报。
 *
 * @return 解码结果；失败返回 null（由调用方显示占位）
 */
internal fun peekPosterBitmap(url: String): ImageBitmap? = PosterCache.get(url)

internal suspend fun loadPosterBitmap(url: String): ImageBitmap? = loadPoster(url)

private suspend fun loadPoster(url: String): ImageBitmap? {
    PosterCache.get(url)?.let { return it }
    return loader.load(url)
}

/** 真正取字节 + 解码（并发上限由 [PosterLoader] 的信号量保证） */
private suspend fun fetchAndDecode(url: String): ImageBitmap? {
    return try {
        val bytes = PosterFetch.fetch(url)
            ?: if (url.startsWith("https://")) PosterFetch.fetch("http://" + url.substring(8)) else null
        if (bytes == null || bytes.isEmpty()) return null

        val image = withContext(Dispatchers.Default) { PosterDecoder.decode(bytes) } ?: return null
        return image
    } catch (e: Exception) {
        null
    }
}

/**
 * 海报位：有图显示图；下载中浅灰呼吸；失败/空地址显示片名首字渐变兜底。
 *
 * 不再有「有海报位却全灰」的状态：空 URL 直接兜底，失败自动重试一次后停在兜底。
 */
@Composable
fun Poster(
    url: String,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 6,
    contentScale: ContentScale = ContentScale.Crop,
    title: String = "",
) {
    val initialBitmap = remember(url) { PosterCache.get(url) }
    var bitmap by remember(url) { mutableStateOf(initialBitmap) }
    var failed by remember(url) { mutableStateOf(false) }
    var revealed by remember(url) { mutableStateOf(initialBitmap != null) }
    val reveal = remember(url) { if (initialBitmap != null) null else Animatable(0f) }

    LaunchedEffect(url) {
        failed = false
        if (url.isEmpty()) return@LaunchedEffect
        if (bitmap != null) {
            if (!revealed) {
                reveal?.snapTo(1f)
                revealed = true
            }
            return@LaunchedEffect
        }
        PosterCache.get(url)?.let {
            bitmap = it
            reveal?.snapTo(1f)
            revealed = true
            return@LaunchedEffect
        }
        val first = loadPoster(url)
        if (first != null) {
            bitmap = first
            reveal?.animateTo(1f, tween(durationMillis = 220, easing = DyMotion.FluidEase))
            revealed = true
        } else {
            val retry = loadPosterAfterFailure(url)
            bitmap = retry
            failed = retry == null
            if (retry != null) {
                reveal?.animateTo(1f, tween(durationMillis = 220, easing = DyMotion.FluidEase))
                revealed = true
            }
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        when {
            b != null && revealed -> {
                Image(
                    bitmap = b,
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            b != null -> {
                val placeholderBg = Palette.SearchBg.copy(alpha = 0.65f)
                Image(
                    bitmap = b,
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind { drawRect(placeholderBg) }
                        .graphicsLayer {
                            val r = reveal?.value ?: 1f
                            alpha = r
                            val s = 1f + (1f - r) * 0.032f
                            scaleX = s
                            scaleY = s
                        },
                )
            }
            url.isEmpty() || failed -> PosterFallback(title = title)
            else -> PosterLoadingPlaceholder()
        }
    }
}

/** 仅在海报下载期间运行基于自身尺寸的斜向流光扫掠占位，零重组且图片就绪后立即卸载。 */
@Composable
private fun PosterLoadingPlaceholder() {
    val progress = rememberCinemaShimmerProgress()
    Box(
        Modifier.fillMaxSize().cinemaShimmer(
            progressProvider = { progress.value },
            isDark = Palette.IsDark,
        ),
    )
}

@Composable
private fun PosterFallback(title: String) {
    val (c1, c2) = posterFallbackColors(title)
    Box(
        modifier = Modifier.fillMaxSize().background(
            Brush.linearGradient(listOf(Color(c1), Color(c2))),
        ),
        contentAlignment = Alignment.Center,
    ) {
        val ch = posterFallbackChar(title)
        if (ch != null) {
            Text(
                text = ch.toString(),
                style = MaterialTheme.typography.displayMedium.copy(
                    fontWeight = FontWeight.Bold,
                    color = Color.White.copy(alpha = 0.9f),
                ),
            )
        } else {
            DyIcon(
                icon = DyIcons.Play,
                tint = Color.White.copy(alpha = 0.85f),
                size = 36.dp,
                contentDescription = null,
            )
        }
    }
}

/** 绕开单飞缓存强制再拉一次，供失败重试专用。 */
private suspend fun loadPosterAfterFailure(url: String): ImageBitmap? =
    try {
        fetchAndDecode(url)?.also { PosterCache.put(url, it) }
    } catch (_: Exception) {
        null
    }

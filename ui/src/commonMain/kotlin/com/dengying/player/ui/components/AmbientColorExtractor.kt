package com.dengying.player.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.dengying.player.platform.PlatformLock
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 从海报中提取的环境光双色组，供 Ambilight 流体极光背景采样使用。
 */
@Immutable
data class AmbientPair(
    val primary: Color,
    val secondary: Color,
)

private const val AMBIENT_CACHE_LIMIT = 120
private const val HUE_BUCKETS = 12
private const val SECTOR_DEG = 360f / HUE_BUCKETS

private object AmbientPaletteCache {
    private val order = LinkedHashMap<String, AmbientPair>()
    private val lock = PlatformLock()

    fun get(url: String): AmbientPair? = lock.withLock {
        val hit = order.remove(url)
        if (hit != null) order[url] = hit
        hit
    }

    fun put(url: String, pair: AmbientPair) = lock.withLock {
        order.remove(url)
        order[url] = pair
        while (order.size > AMBIENT_CACHE_LIMIT) {
            val eldest = order.keys.firstOrNull() ?: break
            order.remove(eldest)
        }
    }
}

/**
 * 将 ARGB 像素转换为 HSV（h: [0, 360), s: [0, 1], v: [0, 1]）。纯 Kotlin 实现，零平台 API 依赖。
 */
private fun argbToHsv(argb: Int): FloatArray {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val h = when {
        delta <= 1e-5f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val s = if (max <= 1e-5f) 0f else delta / max
    return floatArrayOf(h, s, max)
}

/**
 * 将 HSV 转换为 Compose [Color]（s/v 自动夹取至 [0, 1]，h 归一到 [0, 360)）。
 */
private fun hsvToColor(hue: Float, sat: Float, value: Float): Color {
    val h = ((hue % 360f) + 360f) % 360f
    val s = sat.coerceIn(0f, 1f)
    val v = value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(red = r1 + m, green = g1 + m, blue = b1 + m, alpha = 1f)
}

private fun hueDistance(a: Float, b: Float): Float {
    val diff = abs(((a - b) % 360f + 540f) % 360f - 180f)
    return diff
}

/**
 * 纯函数从 ARGB 采样数组中提取一对协调的影院环境光颜色。
 *
 * 过滤近黑、近白与低饱和灰阶像素，按 12 个色相扇区加权聚桶；
 * 次色优先选择色相距离 >= 60° 的最高分桶，若为单色画面则在主色色相上顺移 +38°。
 * 输出饱和度与明度均夹取至影院安全范围（`s ∈ [0.42, 0.78]`，`v ∈ [0.48, 0.80]`）。
 */
internal fun extractAmbientPair(
    argbSamples: IntArray,
    fallbackPrimary: Color,
    fallbackSecondary: Color,
): AmbientPair {
    if (argbSamples.isEmpty()) return AmbientPair(fallbackPrimary, fallbackSecondary)

    val weights = FloatArray(HUE_BUCKETS)
    val hueSum = FloatArray(HUE_BUCKETS)
    val satSum = FloatArray(HUE_BUCKETS)
    val valSum = FloatArray(HUE_BUCKETS)
    var chromaticCount = 0

    for (argb in argbSamples) {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha < 64) continue
        val hsv = argbToHsv(argb)
        val h = hsv[0]
        val s = hsv[1]
        val v = hsv[2]
        if (v < 0.14f) continue
        if (v > 0.94f && s < 0.12f) continue
        if (s < 0.14f) continue

        val weight = s * (1f - abs(v - 0.58f) * 0.9f).coerceAtLeast(0.15f)
        val bucket = ((h / SECTOR_DEG).toInt()).coerceIn(0, HUE_BUCKETS - 1)
        weights[bucket] += weight
        hueSum[bucket] += h * weight
        satSum[bucket] += s * weight
        valSum[bucket] += v * weight
        chromaticCount++
    }

    if (chromaticCount == 0) return AmbientPair(fallbackPrimary, fallbackSecondary)

    var primaryBucket = -1
    var bestWeight = -1f
    for (i in 0 until HUE_BUCKETS) {
        if (weights[i] > bestWeight) {
            bestWeight = weights[i]
            primaryBucket = i
        }
    }
    if (primaryBucket < 0 || weights[primaryBucket] <= 0f) {
        return AmbientPair(fallbackPrimary, fallbackSecondary)
    }

    val pHue = (hueSum[primaryBucket] / weights[primaryBucket]).let { ((it % 360f) + 360f) % 360f }
    val pSat = (satSum[primaryBucket] / weights[primaryBucket]).coerceIn(0.42f, 0.78f)
    val pVal = (valSum[primaryBucket] / weights[primaryBucket]).coerceIn(0.48f, 0.80f)
    val primary = hsvToColor(pHue, pSat, pVal)

    var secondaryBucket = -1
    var bestSecWeight = -1f
    for (i in 0 until HUE_BUCKETS) {
        if (i == primaryBucket || weights[i] <= 0f) continue
        val candHue = hueSum[i] / weights[i]
        if (hueDistance(pHue, candHue) >= 60f && weights[i] > bestSecWeight) {
            bestSecWeight = weights[i]
            secondaryBucket = i
        }
    }

    val secondary = if (secondaryBucket >= 0) {
        val sHue = hueSum[secondaryBucket] / weights[secondaryBucket]
        val sSat = (satSum[secondaryBucket] / weights[secondaryBucket]).coerceIn(0.42f, 0.78f)
        val sVal = (valSum[secondaryBucket] / weights[secondaryBucket]).coerceIn(0.48f, 0.80f)
        hsvToColor(sHue, sSat, sVal)
    } else {
        hsvToColor(pHue + 38f, (pSat * 0.92f).coerceIn(0.42f, 0.78f), (pVal * 0.94f).coerceIn(0.48f, 0.80f))
    }

    return AmbientPair(primary = primary, secondary = secondary)
}

/**
 * 未拿到海报像素时的确定性兜底环境光色对，基于片名/地址哈希在品牌色邻近色域微偏移。
 */
internal fun fallbackAmbientForSeed(seed: String, brand: Color): AmbientPair {
    val r = (brand.red * 255f).toInt().coerceIn(0, 255)
    val g = (brand.green * 255f).toInt().coerceIn(0, 255)
    val b = (brand.blue * 255f).toInt().coerceIn(0, 255)
    val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    val hsv = argbToHsv(argb)
    val hashOffset = ((seed.hashCode() and 0x7FFFFFFF) % 41 - 20).toFloat()
    val baseHue = if (hsv[1] < 0.12f) 215f else hsv[0]
    val pHue = baseHue + hashOffset
    val sHue = pHue + 52f
    val pSat = (if (hsv[1] < 0.12f) 0.48f else hsv[1]).coerceIn(0.42f, 0.74f)
    val pVal = hsv[2].coerceIn(0.50f, 0.78f)
    return AmbientPair(
        primary = hsvToColor(pHue, pSat, pVal),
        secondary = hsvToColor(sHue, (pSat * 0.90f).coerceIn(0.42f, 0.72f), (pVal * 0.92f).coerceIn(0.48f, 0.76f)),
    )
}

/**
 * 对已解码的 [ImageBitmap] 在 `[10%, 90%]` 安全区域内按 4×4 网格采样（16 次单像素读取，复用单字节数组）。
 */
internal fun sampleBitmapAmbient(
    bitmap: ImageBitmap,
    fallbackPrimary: Color,
    fallbackSecondary: Color,
): AmbientPair = runCatching {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return AmbientPair(fallbackPrimary, fallbackSecondary)
    val steps = 4
    val px = IntArray(1)
    val samples = IntArray(steps * steps)
    var outIdx = 0
    for (gy in 0 until steps) {
        val yFrac = 0.10f + 0.80f * (gy / (steps - 1f))
        val y = (yFrac * (h - 1)).toInt().coerceIn(0, h - 1)
        for (gx in 0 until steps) {
            val xFrac = 0.10f + 0.80f * (gx / (steps - 1f))
            val x = (xFrac * (w - 1)).toInt().coerceIn(0, w - 1)
            bitmap.readPixels(buffer = px, startX = x, startY = y, width = 1, height = 1)
            samples[outIdx++] = px[0]
        }
    }
    extractAmbientPair(samples, fallbackPrimary, fallbackSecondary)
}.getOrElse {
    AmbientPair(fallbackPrimary, fallbackSecondary)
}

/**
 * 读取或异步提取海报的环境光双色组，复用 [PosterCache] / [PosterLoader]，零重复下载。
 */
@Composable
fun rememberPosterAmbient(
    url: String,
    title: String = "",
): AmbientPair? {
    val brand = Palette.Brand
    val seed = remember(url, title) { title.ifBlank { url } }
    val fallback = remember(seed, brand) {
        if (url.isBlank()) null else fallbackAmbientForSeed(seed, brand)
    }
    val cached = remember(url) { if (url.isBlank()) null else AmbientPaletteCache.get(url) }
    var resolved by remember(url) { mutableStateOf(cached) }

    LaunchedEffect(url, brand) {
        if (url.isBlank()) {
            resolved = null
            return@LaunchedEffect
        }
        AmbientPaletteCache.get(url)?.let {
            resolved = it
            return@LaunchedEffect
        }
        val fb = fallback ?: fallbackAmbientForSeed(seed, brand)
        val extracted = withContext(Dispatchers.Default) {
            val bmp = peekPosterBitmap(url) ?: loadPosterBitmap(url)
            if (bmp == null) {
                null
            } else {
                sampleBitmapAmbient(bmp, fb.primary, fb.secondary)
            }
        }
        if (extracted != null) {
            AmbientPaletteCache.put(url, extracted)
            resolved = extracted
        }
    }

    return resolved ?: fallback
}

package com.dengying.player.ui.components

import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dengying.player.ui.theme.DyVisual
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.asComposeShader
import com.kyant.backdrop.isRuntimeShaderSupported
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 纯函数计算数字滚轮滚动方向：递增返回 `1`，递减返回 `-1`，不变返回 `0`。
 */
internal fun computeDigitRollDirection(previous: Int, current: Int): Int = when {
    current > previous -> 1
    current < previous -> -1
    else -> 0
}

/**
 * 轻量等宽数字滚轮组件（借自 Motion Primitives）。
 *
 * 数值变更时仅对变化数位执行竖向弹簧滚替；在简约省电模式下退化为普通静态文本。
 */
@Composable
fun SlidingNumber(
    value: Int,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    suffix: String = "",
) {
    val vivid = DyVisual.isVivid
    val tabularStyle = remember(style) { style.copy(fontFeatureSettings = "tnum") }
    if (!vivid) {
        Text(
            text = "$value$suffix",
            style = tabularStyle,
            color = color,
            maxLines = 1,
            modifier = modifier,
        )
        return
    }

    var previous by remember { mutableIntStateOf(value) }
    val direction = computeDigitRollDirection(previous, value).let { if (it == 0) 1 else it }
    SideEffect {
        previous = value
    }

    val digits = value.toString()
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (idx in digits.indices) {
            val ch = digits[idx]
            val slotKey = digits.length - idx
            AnimatedContent(
                targetState = ch,
                transitionSpec = {
                    val enter = slideInVertically(
                        animationSpec = spring(dampingRatio = 0.82f, stiffness = 460f),
                        initialOffsetY = { fullHeight -> (fullHeight * 0.72f * direction).toInt() },
                    ) + fadeIn(tween(150))
                    val exit = slideOutVertically(
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 460f),
                        targetOffsetY = { fullHeight -> (-fullHeight * 0.72f * direction).toInt() },
                    ) + fadeOut(tween(130))
                    enter togetherWith exit
                },
                label = "slidingDigit_$slotKey",
            ) { digitChar ->
                Text(
                    text = digitChar.toString(),
                    style = tabularStyle,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                style = tabularStyle,
                color = color,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** 控制当前子树内的流光扫掠动画是否启用，离屏 Pager 页置为 false 以避免后台持续重绘。 */
val LocalShimmerActive = compositionLocalOf { true }

/**
 * 滑动只额外激活当前页相邻的页面，避免远端预加载页同时启动动效。
 */
internal fun shouldAnimatePagerPage(
    page: Int,
    currentPage: Int,
    targetPage: Int,
    isScrollInProgress: Boolean,
): Boolean = page == currentPage || page == targetPage ||
    (isScrollInProgress && kotlin.math.abs(page - currentPage) == 1)

/**
 * 返回影院斜向微光扫掠的共享进度状态（`0f..1f`）；简约省电模式、离屏页或显式禁用时返回静止 `-1f` 且不创建无限动画。
 *
 * 作为 `State<Float>` 返回，严禁在组合期解包，由 [cinemaShimmer] 在绘制阶段读取以实现零重组。
 */
@Composable
fun rememberCinemaShimmerProgress(enabled: Boolean = true): State<Float> {
    val active = enabled && LocalShimmerActive.current && DyVisual.isVivid
    if (!active) return remember { mutableFloatStateOf(-1f) }
    val transition = rememberInfiniteTransition(label = "cinemaShimmer")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "cinemaShimmerProgress",
    )
}

/**
 * 基于自身尺寸比例的斜向丝绸流光扫掠修饰符（绘制阶段读取，零重组）。
 *
 * 小尺寸 rail 海报与 16:9 Hero 大图均保持完整可见扫掠节奏与高对比度层次。
 */
fun Modifier.cinemaShimmer(
    progressProvider: () -> Float,
    isDark: Boolean,
): Modifier = this.drawBehind {
    val base = if (isDark) Color(0xFF1C202B) else Color(0xFFE6E4DE)
    val p = progressProvider()
    if (p in 0f..1f && size.width > 1f) {
        val peak = if (isDark) Color(0xFF333A4D) else Color(0xFFFBFBF8)
        val cx = (-0.6f + 2.2f * p) * size.width
        val bandW = size.width * 0.55f
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(base, peak, base),
                start = Offset(cx - bandW, 0f),
                end = Offset(cx + bandW, size.height * 0.45f),
            ),
        )
    } else {
        drawRect(base)
    }
}

/**
 * 影院斜向微光扫掠画刷（兼容保留，建议优先使用零重组的 [rememberCinemaShimmerProgress] + [cinemaShimmer]）。
 */
@Composable
fun rememberCinemaShimmerBrush(baseColor: Color = Palette.TextSecondary): Brush {
    val isDark = Palette.IsDark
    val base = if (isDark) Color(0xFF1C202B) else Color(0xFFE6E4DE)
    val peak = if (isDark) Color(0xFF333A4D) else Color(0xFFFBFBF8)
    if (!DyVisual.isVivid) {
        return remember(base, baseColor) { Brush.linearGradient(colors = listOf(base, base)) }
    }
    val progress = rememberCinemaShimmerProgress()
    val shift = progress.value.coerceIn(0f, 1f)
    val startX = (-0.6f + 2.2f * shift) * 600f
    return Brush.linearGradient(
        colors = listOf(base, peak, base),
        start = Offset(startX - 240f, 0f),
        end = Offset(startX + 240f, 320f),
    )
}

/**
 * 银幕片头字幕揭幕文本：切换时带轻微竖向上浮、缩放与淡入（无逐帧模糊以保障三端帧率）。
 */
@Composable
fun BlurRevealText(
    text: String,
    key: Any?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    if (!DyVisual.isVivid) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }

    AnimatedContent(
        targetState = key to text,
        transitionSpec = {
            (slideInVertically(
                animationSpec = tween(durationMillis = 320, easing = DyMotion.FluidEase),
                initialOffsetY = { (it * 0.45f).toInt() },
            ) + scaleIn(
                initialScale = 0.96f,
                animationSpec = tween(durationMillis = 320, easing = DyMotion.FluidEase),
            ) + fadeIn(
                animationSpec = tween(durationMillis = 280, easing = DyMotion.FluidEase),
            )) togetherWith fadeOut(
                animationSpec = tween(durationMillis = 150, easing = DyMotion.ExitEase),
            )
        },
        modifier = modifier,
        label = "blurRevealText",
    ) { (_, currentText) ->
        Text(
            text = currentText,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 三柱实时跳动音频频谱指示条，用于标记详情页当前正在播放的剧集。
 */
@Composable
fun PlayingEqualizerBars(
    color: Color,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val vivid = DyVisual.isVivid
    if (!active || !vivid) {
        Canvas(modifier = modifier.size(width = 11.dp, height = 10.dp)) {
            val heights = floatArrayOf(0.45f, 0.92f, 0.62f)
            val barW = size.width / 5f
            val gap = barW
            for (i in 0..2) {
                val h = size.height * heights[i]
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x = i * (barW + gap), y = size.height - h),
                    size = Size(width = barW, height = h),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }
        }
        return
    }

    val transition = rememberInfiniteTransition(label = "eqBars")
    val phaseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 920, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "eqPhase",
    )

    Canvas(modifier = modifier.size(width = 11.dp, height = 10.dp)) {
        val phase = phaseState.value
        val barW = size.width / 5f
        val gap = barW
        val offsets = floatArrayOf(0f, 1.9f, 3.8f)
        for (i in 0..2) {
            val wave = (sin(phase + offsets[i]) * 0.5f + 0.5f)
            val h = size.height * (0.28f + 0.72f * wave)
            drawRoundRect(
                color = color,
                topLeft = Offset(x = i * (barW + gap), y = size.height - h),
                size = Size(width = barW, height = h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

private val STAR_BURST_PRISM = listOf(
    Color(0xFFFF6B8A),
    Color(0xFFFFB347),
    Color(0xFFFFE066),
    Color(0xFF4ADE80),
    Color(0xFF38BDF8),
    Color(0xFF818CF8),
    Color(0xFFC084FC),
    Color(0xFFFF90B3),
)

/**
 * 收藏 / 下载确认时的轻量棱镜星屑微爆发层。
 *
 * `burstKey == 0` 时完全静默零绘制；每次 `burstKey` 递增触发一次 440ms 辐射星屑与扩散光环。
 */
@Composable
fun StarBurstOverlay(
    burstKey: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    if (burstKey == 0 || !DyVisual.isVivid) return

    val progress = remember(burstKey) { Animatable(0f) }
    LaunchedEffect(burstKey) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 510, easing = androidx.compose.animation.core.LinearEasing))
    }

    Canvas(modifier = modifier) {
        val p = progress.value
        if (p <= 0f || p >= 1f) return@Canvas
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val baseR = size.minDimension.coerceAtLeast(16f) * 0.48f
        val fade = (1f - p * p).coerceIn(0f, 1f)

        drawCircle(
            color = color.copy(alpha = 0.55f * fade),
            radius = baseR * (0.65f + 1.55f * p),
            center = center,
            style = Stroke(width = (2.4f * fade).coerceAtLeast(0.5f).dp.toPx()),
        )

        val count = 14
        for (i in 0 until count) {
            val angle = (i * (2.0 * PI / count) - PI / 2.0).toFloat()
            val dist = baseR * (0.55f + (if (i % 2 == 0) 1.75f else 1.28f) * p)
            val px = center.x + cos(angle) * dist
            val py = center.y + sin(angle) * dist + p * p * 10.dp.toPx()
            val sparkColor = if (i % 2 == 0) color else STAR_BURST_PRISM[i % STAR_BURST_PRISM.size]
            val tip = Offset(px, py)
            val tail = Offset(cos(angle), sin(angle)) * (8.dp.toPx() * fade)
            drawLine(sparkColor.copy(alpha = fade * 0.8f), tip - tail, tip, 1.6.dp.toPx())
            drawCircle(
                color = sparkColor.copy(alpha = 0.92f * fade),
                radius = (2.6f * (1f - 0.55f * p)).dp.toPx(),
                center = Offset(px, py),
            )
        }
    }
}

/**
 * 列表/网格首屏级联弹簧入场修饰符。
 *
 * 仅对前 6 项（`index in 0..5`）在挂载时执行一次错峰上浮，快速滑动时深处条目零延迟呈现。
 */
fun Modifier.staggeredCascadeEnter(
    index: Int,
    enabled: Boolean = true,
    columns: Int = 1,
    soften: Boolean = false,
    scrolling: () -> Boolean = { false },
): Modifier = composed {
    val vivid = DyVisual.isVivid
    if (!enabled || !vivid || index !in 0..5) return@composed this

    if (!LocalShimmerActive.current) return@composed this
    // 分类切回时重播。列表滚动回收再挂载时，下面的 scrolling 检查会直接展示。
    var done by remember { mutableStateOf(scrolling()) }
    if (done) return@composed this

    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (scrolling()) {
            done = true
            return@LaunchedEffect
        }
        delay(cascadeDelay(index, columns))
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.80f, stiffness = 360f),
        )
        done = true
    }

    // 只在首屏三行短暂使用两档模糊，滑动时立即清除，不逐帧创建滤镜。
    val filters = remember(soften) {
        if (soften) listOf(BlurEffect(6f, 6f, TileMode.Clamp), BlurEffect(3f, 3f, TileMode.Clamp))
        else null
    }
    this.graphicsLayer {
        val p = if (scrolling()) 1f else progress.value
        renderEffect = when {
            filters == null -> null
            p < 0.35f -> filters[0]
            p < 0.68f -> filters[1]
            else -> null
        }
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 28.dp.toPx()
        rotationZ = if (columns > 1) (index % columns - (columns - 1) * 0.5f) * (1f - p) * 3f else 0f
        val s = 0.90f + 0.10f * p
        scaleX = s
        scaleY = s
    }
}

/**
 * 非侵入式触控聚光灯边框：手指按压/划过时沿圆角边框投射跟随触点的径向光晕。
 */
fun Modifier.spotlightTouchBorder(
    shape: Shape,
    accent: Color,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled || !DyVisual.isVivid) return@composed this

    val scope = rememberCoroutineScope()
    val press = remember { Animatable(0f) }
    var touchPos by remember { mutableStateOf(Offset.Zero) }

    this
        .pointerInput(scope) {
            inspectDragGestures(
                onDragStart = { down ->
                    touchPos = down.position
                    scope.launch { press.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 360f)) }
                },
                onDragEnd = {
                    scope.launch { press.animateTo(0f, tween(340, easing = DyMotion.FluidEase)) }
                },
                onDragCancel = {
                    scope.launch { press.animateTo(0f, tween(340, easing = DyMotion.FluidEase)) }
                },
            ) { change, _ ->
                touchPos = change.position
            }
        }
        .drawWithContent {
            drawContent()
            val p = press.value
            if (p > 0.005f) {
                val outline = shape.createOutline(size, layoutDirection, this)
                val radius = size.maxDimension * 0.72f
                val brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = 0.82f * p),
                        Color.White.copy(alpha = 0.45f * p),
                        Color.Transparent,
                    ),
                    center = touchPos,
                    radius = radius.coerceAtLeast(1f),
                )
                drawOutline(
                    outline = outline,
                    brush = brush,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
            }
        }
}

private const val HOLOGRAPHIC_FOIL_SHADER = """
uniform float2 size;
uniform float2 pointer;
uniform float press;
uniform float4 accent;
uniform float isDark;

float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

half4 main(float2 coord) {
    float2 uv = coord / max(size, float2(1.0));
    float2 d = uv - pointer;
    float dist = length(d);

    float diag = uv.x * 0.85 + uv.y * 0.55 + (pointer.x - 0.5) * 0.9 + (pointer.y - 0.5) * 0.6;
    float phase = diag * 9.2;
    float3 rainbow = 0.5 + 0.5 * cos(phase + float3(0.0, 2.094, 4.188));
    float3 tinted = mix(rainbow, accent.rgb, 0.34);

    float sheen = 1.0 - smoothstep(0.0, 0.62, dist);
    float band = pow(max(0.0, sin((uv.x * 1.15 - uv.y * 0.75 - pointer.x * 1.1 + 0.44) * 6.28318)), 6.0);
    float grain = (hash21(coord * 0.65) - 0.5) * 0.06;

    float baseAmt = mix(0.045, 0.085, isDark);
    float interactiveAmt = press * (sheen * 0.34 + band * 0.26);
    float alpha = clamp(baseAmt * (0.35 + 0.65 * band) + interactiveAmt + max(0.0, grain), 0.0, 0.49);

    float3 rgb = tinted * (0.85 + 0.25 * sheen) + float3(grain);
    rgb = clamp(rgb, 0.0, 1.0);
    return half4(rgb * alpha, alpha);
}
"""

/**
 * 35mm 私人影院全息门票卡覆盖层（AGSL / SkSL 彩虹全息光带 + 微胶片颗粒）。
 *
 * 仅使用 `float`/`float2`/`float4` uniform 并输出预乘 `half4`，并在绘制阶段读取触控进度与坐标以避免拖拽期间触发宿主重组；不支持 RuntimeShader 时自动退回渐变流光画刷。
 */
@Composable
fun HolographicFoilOverlay(
    pointerProvider: () -> Offset,
    pressProvider: () -> Float,
    isDark: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    if (!DyVisual.isVivid) return

    val shader = remember {
        if (isRuntimeShaderSupported()) {
            runCatching { RuntimeShader(HOLOGRAPHIC_FOIL_SHADER) }.getOrNull()
        } else {
            null
        }
    }

    if (shader != null) {
        var failed by remember { mutableStateOf(false) }
        if (!failed) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .drawWithCache {
                        var cachedBrush: ShaderBrush? = null
                        var lastSize = Size.Unspecified
                        var lastPtr = Offset.Unspecified
                        var lastPress = Float.NaN
                        var lastIsDark = !isDark
                        var lastAccent = Color.Unspecified
                        onDrawBehind {
                            val ptr = pointerProvider()
                            val clampedPtr = Offset(ptr.x.coerceIn(0f, 1f), ptr.y.coerceIn(0f, 1f))
                            val press = pressProvider().coerceIn(0f, 1f)
                            runCatching {
                                if (cachedBrush == null ||
                                    lastSize != size ||
                                    lastPtr != clampedPtr ||
                                    lastPress != press ||
                                    lastIsDark != isDark ||
                                    lastAccent != accent
                                ) {
                                    shader.setFloatUniform("size", size.width, size.height)
                                    shader.setFloatUniform("pointer", clampedPtr.x, clampedPtr.y)
                                    shader.setFloatUniform("press", press)
                                    shader.setFloatUniform("accent", accent.red, accent.green, accent.blue, 1f)
                                    shader.setFloatUniform("isDark", if (isDark) 1f else 0f)
                                    cachedBrush = ShaderBrush(shader.asComposeShader())
                                    lastSize = size
                                    lastPtr = clampedPtr
                                    lastPress = press
                                    lastIsDark = isDark
                                    lastAccent = accent
                                }
                                drawRect(
                                    brush = cachedBrush!!,
                                    blendMode = if (isDark) BlendMode.Screen else BlendMode.SrcOver,
                                )
                            }.onFailure {
                                failed = true
                            }
                        }
                    },
            )
            return
        }
    }

    // Fallback diagonal iridescent brush when RuntimeShader is unavailable
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val ptr = pointerProvider()
                val press = pressProvider().coerceIn(0f, 1f)
                val px = ptr.x.coerceIn(0f, 1f)
                val py = ptr.y.coerceIn(0f, 1f)
                val alpha = (if (isDark) 0.14f else 0.10f) + press * 0.12f
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFFFF6B8A).copy(alpha = alpha * 0.5f),
                            accent.copy(alpha = alpha),
                            Color(0xFF38BDF8).copy(alpha = alpha * 0.65f),
                            Color(0xFFC084FC).copy(alpha = alpha * 0.5f),
                        ),
                        start = Offset(px * 120f, py * 60f),
                        end = Offset(640f + px * 220f, 220f + py * 140f),
                    ),
                )
            },
    )
}

internal fun cascadeDelay(index: Int, columns: Int): Long {
    val width = columns.coerceAtLeast(1)
    return (index / width * 34L + index % width * 26L).coerceAtMost(160L)
}

package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dengying.player.ui.platform.PlatformBackHandler
import com.dengying.player.ui.theme.Palette
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private data class CinemaFrameQuote(
    val line: String,
    val note: String,
)

private val CINEMA_QUOTES = listOf(
    CinemaFrameQuote("光影交错处，人间好戏开场。", "DENGYING · 35MM PRIVATE SCREENING"),
    CinemaFrameQuote("一盏暖灯，万千世界。\n无广告，只看片。", "NO ADS · NO ACCOUNTS · PURE CINEMA"),
    CinemaFrameQuote("电影把生命延长了三倍。", "杨德昌 · 《一一》"),
    CinemaFrameQuote("关掉喧嚣，只留一束投影仪的光。", "OPTICAL PRISM · LIQUID GLASS"),
    CinemaFrameQuote("胶片会老去，但那一帧光永远年轻。", "24 FRAMES PER SECOND"),
    CinemaFrameQuote("总有一束光，穿过黑暗，落在你眼前。", "LANTERN · LIGHT & SHADOW"),
    CinemaFrameQuote("此间无算法推荐，只有你想看的那一部。", "LOCAL FIRST · YOUR OWN CINEMA"),
    CinemaFrameQuote("我们在别人的梦里，短暂地醒来。", "KEEP THE PROJECTOR RUNNING"),
)

private val PRISM_SPECTRUM = listOf(
    Color(0xFFFF4D6D),
    Color(0xFFFF9E3B),
    Color(0xFFFFE066),
    Color(0xFF4ADE80),
    Color(0xFF38BDF8),
    Color(0xFF818CF8),
    Color(0xFFC084FC),
)

private data class DustMote(
    val xFrac: Float,
    val yFrac: Float,
    val radiusPx: Float,
    val speedY: Float,
    val driftPhase: Float,
    val baseAlpha: Float,
)

private class ShockwaveRing(
    val origin: Offset,
    var progress: Float = 0f,
    val tint: Color,
)

private class PrismSpark(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var life: Float,
    val color: Color,
    val radius: Float,
)

/**
 * 顶栏「灯影」Logo 岛专属彩蛋 —— 「光影棱镜放映厅」。
 *
 * - 从 Logo 岛坐标直接射出一束影院放映机丁达尔光束，同时释出一颗真实光学折射液态玻璃水晶透镜；
 * - 拖动水晶透镜时，放映机光束实时追踪透镜并在另一侧色散出七色光谱光扇，背后 35mm 胶片与光影签语
 *   穿过透镜产生真实的 AGSL / SkSL 放大折射与 RGB 色差；
 * - 轻点水晶透镜激发光学涟漪 + 棱镜星尘爆发，翻阅下一帧电影签语；
 * - 收起时水晶透镜沿弹簧弧线飞回左上角灯笼岛内融合消失。
 */
@Composable
fun LanternEasterEggOverlay(
    visible: Boolean,
    logoOriginPx: Offset,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 保持挂载直到飞回动画完成，确保收起时有完整的“归巢”轨迹
    var mounted by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            closing = false
            mounted = true
        }
    }
    if (!mounted) return

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val accent = Palette.CinemaAccent
    val onAccent = Palette.OnCinemaAccent
    val eggBackdrop = rememberLayerBackdrop()

    var quoteIndex by remember { mutableIntStateOf(Random.Default.nextInt(CINEMA_QUOTES.size)) }
    var hasInteracted by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }

    // 入场/退场进度：0f=收纳在 Logo 岛内，1f=完全展开
    val reveal = remember { Animatable(0f) }
    // 水晶透镜自由坐标（用户拖动后的偏移，以屏幕像素计）
    val orbX = remember { Animatable(0f) }
    val orbY = remember { Animatable(0f) }
    val orbPulse = remember { Animatable(1f) }

    // 拖动速度用于水银液滴弹性拉扯形变
    var velX by remember { mutableFloatStateOf(0f) }
    var velY by remember { mutableFloatStateOf(0f) }
    var clockSec by remember { mutableFloatStateOf(0f) }

    val dustMotes = remember {
        val rng = Random(20261210)
        List(38) {
            DustMote(
                xFrac = rng.nextFloat(),
                yFrac = rng.nextFloat(),
                radiusPx = 1.6f + rng.nextFloat() * 3.4f,
                speedY = 0.008f + rng.nextFloat() * 0.018f,
                driftPhase = rng.nextFloat() * (2f * PI.toFloat()),
                baseAlpha = 0.14f + rng.nextFloat() * 0.34f,
            )
        }
    }
    val shockwaves = remember { mutableStateListOf<ShockwaveRing>() }
    val sparks = remember { mutableStateListOf<PrismSpark>() }

    fun emitPrismBurst(center: Offset) {
        shockwaves.add(ShockwaveRing(origin = center, tint = accent))
        val count = 20
        val baseAngle = Random.Default.nextFloat() * (2f * PI.toFloat())
        for (i in 0 until count) {
            val a = baseAngle + (i.toFloat() / count) * (2f * PI.toFloat()) + Random.Default.nextFloat() * 0.2f
            val speed = 180f + Random.Default.nextFloat() * 380f
            sparks.add(
                PrismSpark(
                    x = center.x,
                    y = center.y,
                    vx = cos(a) * speed,
                    vy = sin(a) * speed,
                    life = 1f,
                    color = PRISM_SPECTRUM[i % PRISM_SPECTRUM.size],
                    radius = 2.4f + Random.Default.nextFloat() * 3.2f,
                ),
            )
        }
        if (shockwaves.size > 5) shockwaves.removeAt(0)
        if (sparks.size > 60) {
            repeat(sparks.size - 60) { sparks.removeAt(0) }
        }
    }

    fun triggerClose() {
        if (closing) return
        closing = true
        scope.launch {
            reveal.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
            )
            mounted = false
            closing = false
            onDismiss()
        }
    }

    PlatformBackHandler(enabled = mounted && !closing) {
        triggerClose()
    }

    // 实时物理时钟：驱动微尘漂浮、涟漪扩散、星尘衰减与液滴速度回弹
    LaunchedEffect(mounted) {
        var lastNanos = 0L
        while (mounted) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNanos = frameNanos
                clockSec += dt

                if (!isDragging) {
                    val decay = (1f - dt * 10f).coerceIn(0f, 1f)
                    velX *= decay
                    velY *= decay
                }

                var i = shockwaves.lastIndex
                while (i >= 0) {
                    val ring = shockwaves[i]
                    ring.progress += dt * 1.45f
                    if (ring.progress >= 1f) {
                        shockwaves.removeAt(i)
                    }
                    i--
                }

                var j = sparks.lastIndex
                while (j >= 0) {
                    val p = sparks[j]
                    p.x += p.vx * dt
                    p.y += p.vy * dt
                    p.vx *= (1f - dt * 2.4f).coerceIn(0f, 1f)
                    p.vy *= (1f - dt * 2.4f).coerceIn(0f, 1f)
                    p.life -= dt * 1.35f
                    if (p.life <= 0f) {
                        sparks.removeAt(j)
                    }
                    j--
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
    ) {
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val orbDiameterDp = 118.dp
        val orbRadiusPx = with(density) { (orbDiameterDp / 2).toPx() }
        val safeOrigin = remember(logoOriginPx, widthPx, heightPx) {
            if (logoOriginPx != Offset.Zero) {
                logoOriginPx
            } else {
                Offset(widthPx * 0.16f, with(density) { 64.dp.toPx() })
            }
        }
        val homeCenter = Offset(widthPx * 0.5f, heightPx * 0.40f)

        // 展开动画：从 Logo 岛弹出到黄金视觉焦点的弹性轨迹
        LaunchedEffect(visible, widthPx, heightPx) {
            if (visible && !closing) {
                orbX.snapTo(homeCenter.x)
                orbY.snapTo(homeCenter.y)
                reveal.snapTo(0f)
                reveal.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.74f,
                        stiffness = 260f,
                    ),
                )
                emitPrismBurst(Offset(orbX.value, orbY.value))
            }
        }

        val t = reveal.value.coerceIn(0f, 1f)
        // 当前透镜真实屏幕位置：t=0 在灯笼岛中心，t=1 在自由拖放位置
        val liveOrbX = safeOrigin.x + (orbX.value - safeOrigin.x) * t
        val liveOrbY = safeOrigin.y + (orbY.value - safeOrigin.y) * t
        val liveOrbCenter = Offset(liveOrbX, liveOrbY)

        fun advanceQuote() {
            hasInteracted = true
            quoteIndex = (quoteIndex + 1) % CINEMA_QUOTES.size
            emitPrismBurst(liveOrbCenter)
            scope.launch {
                orbPulse.snapTo(1.16f)
                orbPulse.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                )
            }
        }

        // ---- 被水晶棱镜实时采样的深邃放映厅世界（Layer 1） ----
        // 轻点幕布任意空白处：水晶棱镜会带着弹性弧线追光滑到指尖，并激起柔和涟漪
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = t }
                .pointerInput(widthPx, heightPx) {
                    detectTapGestures { tapOffset ->
                        if (closing) return@detectTapGestures
                        hasInteracted = true
                        val margin = orbRadiusPx * 0.65f
                        val tx = tapOffset.x.coerceIn(margin, widthPx - margin)
                        val ty = tapOffset.y.coerceIn(margin, heightPx - margin)
                        velX = (tx - orbX.value) * 3.5f
                        velY = (ty - orbY.value) * 3.5f
                        shockwaves.add(ShockwaveRing(origin = Offset(tx, ty), tint = accent))
                        if (shockwaves.size > 5) shockwaves.removeAt(0)
                        scope.launch {
                            launch {
                                orbX.animateTo(
                                    tx,
                                    spring(dampingRatio = 0.68f, stiffness = 260f),
                                )
                            }
                            launch {
                                orbY.animateTo(
                                    ty,
                                    spring(dampingRatio = 0.68f, stiffness = 260f),
                                )
                            }
                        }
                    }
                }
                .layerBackdrop(eggBackdrop),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawScreeningRoom(
                    accent = accent,
                    origin = safeOrigin,
                    orbCenter = liveOrbCenter,
                    orbRadius = orbRadiusPx * (0.28f + 0.72f * t),
                    reveal = t,
                    clockSec = clockSec,
                    dustMotes = dustMotes,
                    shockwaves = shockwaves,
                    sparks = sparks,
                )
            }

            // 中央 35mm 电影胶片签语（可被水晶透镜盖在上方实时放大折射）
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .padding(top = 156.dp)
                    .widthIn(max = 460.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val frameNo = (quoteIndex + 1).toString().padStart(2, '0')
                val frameTotal = CINEMA_QUOTES.size.toString().padStart(2, '0')
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                    Text(
                        text = "FRAME $frameNo / $frameTotal  ·  35MM",
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 2.2.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = accent.copy(alpha = 0.88f),
                    )
                }

                Spacer(Modifier.height(14.dp))

                AnimatedContent(
                    targetState = CINEMA_QUOTES[quoteIndex],
                    transitionSpec = {
                        (fadeIn(tween(280)) + slideInVertically(tween(280)) { it / 5 })
                            .togetherWith(fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 6 })
                    },
                    label = "eggQuote",
                ) { quote ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = quote.line,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                lineHeight = 34.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = Color(0xFFF6F5F0),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = quote.note,
                            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.4.sp),
                            color = Color.White.copy(alpha = 0.56f),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        // ---- Layer 2：真实光学折射液态玻璃水晶棱镜（浮于采样世界之上，零自采样） ----
        val speed = hypot(velX, velY)
        val stretch = (speed / 2400f).coerceIn(0f, 0.20f)
        val motionAngleDeg = if (speed > 20f) (atan2(velY, velX) * 180f / PI.toFloat()) else 0f
        val orbScale = (0.24f + 0.76f * t) * orbPulse.value

        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (liveOrbX - orbRadiusPx).roundToInt(),
                        y = (liveOrbY - orbRadiusPx).roundToInt(),
                    )
                }
                .size(orbDiameterDp)
                .pointerInput(widthPx, heightPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalDist = 0f
                        var dragged = false
                        val touchSlop = viewConfiguration.touchSlop
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            if (!change.pressed) {
                                isDragging = false
                                if (!dragged) {
                                    advanceQuote()
                                }
                                break
                            }
                            val delta = change.positionChange()
                            if (delta != Offset.Zero) {
                                totalDist += hypot(delta.x, delta.y)
                                if (!dragged && totalDist > touchSlop) {
                                    dragged = true
                                    isDragging = true
                                    hasInteracted = true
                                }
                                if (dragged) {
                                    change.consume()
                                    val margin = orbRadiusPx * 0.65f
                                    val nx = (orbX.value + delta.x).coerceIn(margin, widthPx - margin)
                                    val ny = (orbY.value + delta.y).coerceIn(margin, heightPx - margin)
                                    velX = delta.x * 46f
                                    velY = delta.y * 46f
                                    scope.launch {
                                        orbX.snapTo(nx)
                                        orbY.snapTo(ny)
                                    }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = orbScale * (1f + stretch)
                        scaleY = orbScale * (1f - stretch * 0.72f)
                        rotationZ = if (speed > 20f) motionAngleDeg else 0f
                        alpha = t.coerceIn(0f, 1f)
                    }
                    .drawBackdrop(
                        backdrop = eggBackdrop,
                        shape = { CircleShape },
                        effects = {
                            vibrancy()
                            blur(1.4.dp.toPx())
                            lens(
                                refractionHeight = 32.dp.toPx(),
                                refractionAmount = 58.dp.toPx(),
                                depthEffect = true,
                                chromaticAberration = true,
                            )
                        },
                        highlight = {
                            Highlight(
                                width = 1.0.dp,
                                blurRadius = 0.5.dp,
                                alpha = 0.92f,
                                style = HighlightStyle.Default(
                                    color = Color.White.copy(alpha = 0.86f),
                                    angle = 45f,
                                    falloff = 1.05f,
                                ),
                            )
                        },
                        shadow = {
                            Shadow(
                                radius = 30.dp,
                                color = accent.copy(alpha = 0.34f),
                            )
                        },
                        onDrawSurface = {
                            drawRect(Color.White.copy(alpha = 0.04f))
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                // 反向抵消运动旋转，让水晶核心里的微弱灯笼印记永远端正
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            rotationZ = if (speed > 20f) -motionAngleDeg else 0f
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    DyIcon(
                        icon = DyIcons.Lantern,
                        tint = Color.White.copy(alpha = 0.32f),
                        size = 28.dp,
                    )
                }
            }
        }

        // ---- 左上角光源原点：灯笼发光锚点，点它立刻收起归巢 ----
        Box(
            modifier = Modifier
                .offset {
                    val r = with(density) { 24.dp.toPx() }
                    IntOffset((safeOrigin.x - r).roundToInt(), (safeOrigin.y - r).roundToInt())
                }
                .size(48.dp)
                .graphicsLayer { alpha = t }
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.18f), CircleShape)
                .border(0.8.dp, accent.copy(alpha = 0.55f), CircleShape)
                .clickable { triggerClose() },
            contentAlignment = Alignment.Center,
        ) {
            DyIcon(
                icon = DyIcons.Lantern,
                tint = accent,
                size = 22.dp,
                contentDescription = "收起光影彩蛋",
            )
        }

        // ---- 底部极简交互提示与操作胶囊 ----
        val hintAlpha by animateFloatAsState(
            targetValue = if (hasInteracted) 0f else 0.72f * t,
            animationSpec = tween(420),
            label = "eggHintAlpha",
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 26.dp, start = 20.dp, end = 20.dp)
                .graphicsLayer { alpha = t },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "拖动水晶棱镜折射光束  ·  轻点棱镜换一帧",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = hintAlpha),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(CapsuleShape)
                        .background(accent, CapsuleShape)
                        .clickable { advanceQuote() }
                        .padding(horizontal = 20.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = "换一帧光影",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = onAccent,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CapsuleShape)
                        .background(Color.White.copy(alpha = 0.12f), CapsuleShape)
                        .border(0.75.dp, Color.White.copy(alpha = 0.28f), CapsuleShape)
                        .clickable { triggerClose() }
                        .padding(horizontal = 20.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = "收起灯影",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

/**
 * 绘制放映厅深邃画布、35mm 胶片齿孔、实时追踪透镜的丁达尔光束、
 * 七色棱镜色散光扇、漂浮微尘、冲击波涟漪与星尘粒子。
 */
private fun DrawScope.drawScreeningRoom(
    accent: Color,
    origin: Offset,
    orbCenter: Offset,
    orbRadius: Float,
    reveal: Float,
    clockSec: Float,
    dustMotes: List<DustMote>,
    shockwaves: List<ShockwaveRing>,
    sparks: List<PrismSpark>,
) {
    // 1. 影院深邃底色与微光晕染
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFF141826),
                Color(0xFF080A11),
                Color(0xFF040508),
            ),
            center = orbCenter,
            radius = size.maxDimension * 0.92f,
        ),
    )

    // 2. 左右两侧 35mm 电影胶片齿孔（匀速慢滚，致敬电影放映机）
    drawFilmPerforations(clockSec = clockSec, accent = accent)

    // 3. 计算从左上角灯笼光源指向水晶透镜的单位向量
    val dx = orbCenter.x - origin.x
    val dy = orbCenter.y - origin.y
    val dist = hypot(dx, dy).coerceAtLeast(1f)
    val ux = dx / dist
    val uy = dy / dist
    val px = -uy
    val py = ux

    // 4. 放映机丁达尔主光束（灯笼 → 水晶透镜）
    val startHalf = 10f
    val endHalf = orbRadius * 0.92f
    val beamPath = Path().apply {
        moveTo(origin.x + px * startHalf, origin.y + py * startHalf)
        lineTo(orbCenter.x + px * endHalf, orbCenter.y + py * endHalf)
        lineTo(orbCenter.x - px * endHalf, orbCenter.y - py * endHalf)
        lineTo(origin.x - px * startHalf, origin.y - py * startHalf)
        close()
    }
    drawPath(
        path = beamPath,
        brush = Brush.linearGradient(
            colors = listOf(
                accent.copy(alpha = 0.50f * reveal),
                accent.copy(alpha = 0.22f * reveal),
                Color.White.copy(alpha = 0.14f * reveal),
            ),
            start = origin,
            end = orbCenter,
        ),
        blendMode = BlendMode.Plus,
    )

    // 光束内核细亮线
    val coreHalf = orbRadius * 0.34f
    val corePath = Path().apply {
        moveTo(origin.x + px * 3f, origin.y + py * 3f)
        lineTo(orbCenter.x + px * coreHalf, orbCenter.y + py * coreHalf)
        lineTo(orbCenter.x - px * coreHalf, orbCenter.y - py * coreHalf)
        lineTo(origin.x - px * 3f, origin.y - py * 3f)
        close()
    }
    drawPath(
        path = corePath,
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.48f * reveal),
                accent.copy(alpha = 0.24f * reveal),
                Color.Transparent,
            ),
            start = origin,
            end = orbCenter,
        ),
        blendMode = BlendMode.Plus,
    )

    // 5. 水晶棱镜远端七色光谱色散扇（真正按入射角物理出射！）
    val baseAngle = atan2(uy, ux)
    val fanLength = size.maxDimension * 0.85f
    val bandCount = PRISM_SPECTRUM.size
    val totalSpreadRad = 0.56f // 约 ±16° 优雅光谱扇角
    val bandStep = totalSpreadRad / bandCount
    for (idx in 0 until bandCount) {
        val a0 = baseAngle - totalSpreadRad / 2f + idx * bandStep
        val a1 = a0 + bandStep * 1.18f
        val startOffset = orbRadius * 0.55f
        val pStart0 = Offset(orbCenter.x + cos(a0) * startOffset, orbCenter.y + sin(a0) * startOffset)
        val pStart1 = Offset(orbCenter.x + cos(a1) * startOffset, orbCenter.y + sin(a1) * startOffset)
        val pEnd0 = Offset(orbCenter.x + cos(a0) * fanLength, orbCenter.y + sin(a0) * fanLength)
        val pEnd1 = Offset(orbCenter.x + cos(a1) * fanLength, orbCenter.y + sin(a1) * fanLength)
        val rayPath = Path().apply {
            moveTo(pStart0.x, pStart0.y)
            lineTo(pEnd0.x, pEnd0.y)
            lineTo(pEnd1.x, pEnd1.y)
            lineTo(pStart1.x, pStart1.y)
            close()
        }
        val midAngle = (a0 + a1) * 0.5f
        val rayEnd = Offset(orbCenter.x + cos(midAngle) * fanLength, orbCenter.y + sin(midAngle) * fanLength)
        val rayColor = PRISM_SPECTRUM[idx]
        drawPath(
            path = rayPath,
            brush = Brush.linearGradient(
                colors = listOf(
                    rayColor.copy(alpha = 0.34f * reveal),
                    rayColor.copy(alpha = 0.11f * reveal),
                    Color.Transparent,
                ),
                start = orbCenter,
                end = rayEnd,
            ),
            blendMode = BlendMode.Plus,
        )
    }

    // 透镜背后的焦散亮晕（透过真实透镜看会呈现高对比光晕）
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.32f * reveal),
                accent.copy(alpha = 0.26f * reveal),
                Color.Transparent,
            ),
            center = orbCenter,
            radius = orbRadius * 1.85f,
        ),
        radius = orbRadius * 1.85f,
        center = orbCenter,
        blendMode = BlendMode.Plus,
    )

    // 6. 漂浮在空气里的光影微尘（落入光束附近时被照亮闪烁）
    for (mote in dustMotes) {
        val yNorm = ((mote.yFrac - clockSec * mote.speedY) % 1f + 1f) % 1f
        val xJitter = sin(clockSec * 0.85f + mote.driftPhase) * 14f
        val mx = mote.xFrac * size.width + xJitter
        val my = yNorm * size.height
        val distToOrb = hypot(mx - orbCenter.x, my - orbCenter.y)
        val boost = (1f - (distToOrb / (size.minDimension * 0.45f)).coerceIn(0f, 1f))
        val twinkle = 0.65f + 0.35f * sin(clockSec * 2.4f + mote.driftPhase)
        val alpha = ((mote.baseAlpha + boost * 0.55f) * twinkle * reveal).coerceIn(0f, 0.95f)
        drawCircle(
            color = if (boost > 0.35f) accent.copy(alpha = alpha) else Color.White.copy(alpha = alpha),
            radius = mote.radiusPx * (1f + boost * 0.55f),
            center = Offset(mx, my),
            blendMode = BlendMode.Plus,
        )
    }

    // 7. 点击激发的扩散光学涟漪
    for (ring in shockwaves) {
        val eased = 1f - (1f - ring.progress) * (1f - ring.progress)
        val r = orbRadius * 0.7f + eased * size.minDimension * 0.62f
        val a = (1f - ring.progress).coerceIn(0f, 1f)
        drawCircle(
            color = ring.tint.copy(alpha = a * 0.55f),
            radius = r,
            center = ring.origin,
            style = Stroke(width = (3.5f * a + 0.8f)),
            blendMode = BlendMode.Plus,
        )
        drawCircle(
            color = Color.White.copy(alpha = a * 0.35f),
            radius = r * 0.94f,
            center = ring.origin,
            style = Stroke(width = 1.4f),
            blendMode = BlendMode.Plus,
        )
    }

    // 8. 棱镜爆发星尘粒子
    for (p in sparks) {
        val a = p.life.coerceIn(0f, 1f)
        drawCircle(
            color = p.color.copy(alpha = a * 0.9f),
            radius = p.radius * (0.4f + 0.6f * a),
            center = Offset(p.x, p.y),
            blendMode = BlendMode.Plus,
        )
    }
}

private fun DrawScope.drawFilmPerforations(clockSec: Float, accent: Color) {
    val holeW = 9.dp.toPx()
    val holeH = 14.dp.toPx()
    val spacing = 28.dp.toPx()
    val scroll = (clockSec * 24.dp.toPx()) % spacing
    val leftX = 10.dp.toPx()
    val rightX = size.width - leftX - holeW
    val cr = CornerRadius(3.dp.toPx(), 3.dp.toPx())
    val holeColor = Color.White.copy(alpha = 0.08f)
    val railColor = accent.copy(alpha = 0.09f)

    // 细胶片轨道边线
    drawLine(
        color = railColor,
        start = Offset(leftX + holeW + 7.dp.toPx(), 0f),
        end = Offset(leftX + holeW + 7.dp.toPx(), size.height),
        strokeWidth = 0.8.dp.toPx(),
    )
    drawLine(
        color = railColor,
        start = Offset(rightX - 7.dp.toPx(), 0f),
        end = Offset(rightX - 7.dp.toPx(), size.height),
        strokeWidth = 0.8.dp.toPx(),
    )

    var y = -spacing + scroll
    while (y < size.height + spacing) {
        drawRoundRect(
            color = holeColor,
            topLeft = Offset(leftX, y),
            size = Size(holeW, holeH),
            cornerRadius = cr,
        )
        drawRoundRect(
            color = holeColor,
            topLeft = Offset(rightX, y),
            size = Size(holeW, holeH),
            cornerRadius = cr,
        )
        y += spacing
    }
}

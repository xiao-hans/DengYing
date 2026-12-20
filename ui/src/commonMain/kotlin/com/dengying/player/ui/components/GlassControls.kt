package com.dengying.player.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import com.dengying.player.ui.theme.DyVisual
import com.dengying.player.ui.theme.Glass
import com.dengying.player.ui.theme.Palette
import kotlinx.coroutines.delay
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

private val ControlSize = 44.dp
private val FieldShape = RoundedCornerShape(16.dp)

/**
 * 液态玻璃交互按钮。
 *
 * 按下时提供微胀、阻尼位移、方向拉伸与触控点高光反馈；传入 [tint] 时启用 Hue 混合染色效果作为主操作按钮。
 */
@Composable
fun LiquidGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CapsuleShape,
    enabled: Boolean = true,
    isInteractive: Boolean = true,
    tint: Color = Color.Unspecified,
    surfaceColor: Color = Color.Unspecified,
    dark: Boolean = false,
    backdrop: Backdrop = LocalBackdrop.current,
    content: @Composable RowScope.() -> Unit,
) {
    val inSampled = LocalGlassInSampledContent.current
    val isDark = Palette.IsDark
    val animationScope = rememberCoroutineScope()
    val interactiveHighlight = remember(animationScope) {
        InteractiveHighlight(animationScope = animationScope)
    }

    val resolvedSurface = when {
        surfaceColor.isSpecified -> surfaceColor
        dark -> Glass.ClearSurface
        tint.isSpecified -> Color.Unspecified
        else -> Glass.RegularSurface
    }
    val highlightColor = if (dark) Color.White.copy(alpha = 0.56f) else Glass.HighlightColor
    val shadowColor = Glass.AmbientShadow
    val useRealBackdrop = !inSampled && backdrop !== NoopBackdrop

    val drawMod = if (!inSampled) {
        Modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    if (useRealBackdrop) {
                        vibrancy()
                        blur(if (dark) 4.dp.toPx() else 5.dp.toPx())
                        val minHalf = (size.minDimension * 0.45f).coerceAtLeast(1f)
                        lens(
                            refractionHeight = 11.dp.toPx().coerceAtMost(minHalf),
                            refractionAmount = 22.dp.toPx().coerceAtMost(size.minDimension * 0.6f),
                            depthEffect = true,
                        )
                    }
                },
                highlight = {
                    Highlight(
                        width = 0.65.dp,
                        blurRadius = 0.35.dp,
                        alpha = if (dark || isDark) 0.78f else 0.95f,
                        style = HighlightStyle.Default(
                            color = highlightColor,
                            angle = 45f,
                            falloff = 1.15f,
                        ),
                    )
                },
                shadow = {
                    Shadow(
                        radius = 14.dp,
                        offset = DpOffset(0.dp, 4.dp),
                        color = shadowColor,
                    )
                },
                layerBlock = if (isInteractive && enabled) {
                    {
                        val width = size.width.coerceAtLeast(1f)
                        val height = size.height.coerceAtLeast(1f)
                        val progress = interactiveHighlight.pressProgress
                        val scale = lerp(1f, 1f + 4.dp.toPx() / height, progress)
                        val maxOffset = size.minDimension.coerceAtLeast(1f)
                        val offset = interactiveHighlight.offset
                        translationX = maxOffset * tanh(0.05f * offset.x / maxOffset)
                        translationY = maxOffset * tanh(0.05f * offset.y / maxOffset)

                        val maxDragScale = 4.dp.toPx() / height
                        val offsetAngle = atan2(offset.y, offset.x)
                        val maxDim = size.maxDimension.coerceAtLeast(1f)
                        scaleX = scale + maxDragScale * abs(cos(offsetAngle) * offset.x / maxDim) *
                            (width / height).fastCoerceAtMost(1f)
                        scaleY = scale + maxDragScale * abs(sin(offsetAngle) * offset.y / maxDim) *
                            (height / width).fastCoerceAtMost(1f)
                    }
                } else {
                    null
                },
                onDrawSurface = {
                    if (tint.isSpecified) {
                        if (useRealBackdrop) {
                            drawRect(tint, blendMode = BlendMode.Hue)
                            drawRect(tint.copy(alpha = 0.80f))
                        } else {
                            drawRect(tint)
                        }
                    }
                    if (resolvedSurface.isSpecified) {
                        drawRect(resolvedSurface)
                    }
                },
            )
            .then(if (isInteractive && enabled) interactiveHighlight.modifier else Modifier)
            .then(if (isInteractive && enabled) interactiveHighlight.gestureModifier else Modifier)
    } else {
        val fallbackBg = when {
            tint.isSpecified -> tint
            dark -> Glass.ClearSurface
            else -> Palette.SearchBg
        }
        Modifier
            .then(
                if (isInteractive && enabled) {
                    Modifier.graphicsLayer {
                        val s = lerp(1f, 0.965f, interactiveHighlight.pressProgress)
                        scaleX = s
                        scaleY = s
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (!isDark && tint.isSpecified) {
                    Modifier.shadow(
                        elevation = 6.dp,
                        shape = shape,
                        ambientColor = tint.copy(alpha = 0.30f),
                        spotColor = tint.copy(alpha = 0.30f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(fallbackBg, shape)
            .border(
                width = 0.75.dp,
                color = if (tint.isSpecified) Color.White.copy(alpha = 0.25f) else Palette.CardBorder,
                shape = shape,
            )
            .then(if (isInteractive && enabled) interactiveHighlight.modifier else Modifier)
            .then(if (isInteractive && enabled) interactiveHighlight.gestureModifier else Modifier)
    }

    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .then(drawMod)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.tick()
                    onClick()
                },
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 圆形液态玻璃图标按钮：返回、设置、更多等单点动作共用（统一 44dp 热区）。 */
@Composable
fun GlassCircleButton(
    icon: DyIcon,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    tint: Color = if (dark) Color.White else Palette.TextPrimary,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
) {
    LiquidGlassButton(
        onClick = onClick,
        modifier = modifier.size(ControlSize),
        shape = CircleShape,
        enabled = enabled,
        dark = dark,
    ) {
        DyIcon(
            icon = icon,
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
            size = iconSize,
            contentDescription = contentDescription,
        )
    }
}

/** 统一液态返回圆钮。 */
@Composable
fun GlassBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
) {
    GlassCircleButton(
        icon = DyIcons.ArrowBack,
        contentDescription = "返回",
        onClick = onClick,
        modifier = modifier,
        dark = dark,
    )
}

/** 清空液态胶囊按钮：破坏性操作警示红标识。 */
@Composable
fun GlassClearButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val danger = if (enabled) Palette.Danger else Palette.TextSecondary.copy(alpha = 0.45f)
    LiquidGlassButton(
        onClick = onClick,
        modifier = modifier.height(ControlSize),
        shape = CapsuleShape,
        enabled = enabled,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DyIcon(
                icon = DyIcons.ClearAll,
                tint = danger,
                size = 16.dp,
                contentDescription = null,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = danger,
            )
        }
    }
}

/**
 * 液态玻璃风格文本输入框。
 *
 * 支持悬浮折射胶囊与表单抬升输入槽两种表面形态，聚焦时呈现琥珀色光环。
 */
@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onSearch: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    trailingText: String? = null,
    onTrailingClick: (() -> Unit)? = null,
    trailingIcon: DyIcon? = null,
    leadingIcon: DyIcon? = null,
    animatedPlaceholders: List<String> = emptyList(),
) {
    val inSampled = LocalGlassInSampledContent.current
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val focusRing by animateColorAsState(
        targetValue = if (focused) Palette.Brand.copy(alpha = 0.75f) else Color.Transparent,
        animationSpec = tween(180),
        label = "fieldFocusRing",
    )
    val shape = if (!inSampled) CapsuleShape else FieldShape

    GlassSurface(
        modifier = modifier
            .height(48.dp)
            .then(
                if (focused) Modifier.border(1.5.dp, focusRing, shape) else Modifier,
            ),
        shape = shape,
        fill = if (inSampled) Palette.SearchBg else Glass.Fill,
        elevation = if (inSampled) 0.dp else 8.dp,
        liquid = !inSampled,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(start = 16.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                DyIcon(
                    icon = leadingIcon,
                    tint = if (focused) Palette.Brand else Palette.TextSecondary,
                    size = 18.dp,
                    contentDescription = null,
                )
                Spacer(Modifier.width(10.dp))
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    val vivid = DyVisual.isVivid
                    if (animatedPlaceholders.size > 1 && vivid) {
                        var phIdx by remember(animatedPlaceholders) { mutableIntStateOf(0) }
                        LaunchedEffect(animatedPlaceholders) {
                            while (true) {
                                delay(3_200L)
                                phIdx = (phIdx + 1) % animatedPlaceholders.size
                            }
                        }
                        AnimatedContent(
                            targetState = animatedPlaceholders[phIdx],
                            transitionSpec = {
                                (slideInVertically(
                                    animationSpec = tween(280, easing = DyMotion.FluidEase),
                                    initialOffsetY = { (it * 0.55f).toInt() },
                                ) + fadeIn(tween(240))) togetherWith (slideOutVertically(
                                    animationSpec = tween(200, easing = DyMotion.ExitEase),
                                    targetOffsetY = { (-it * 0.55f).toInt() },
                                ) + fadeOut(tween(180)))
                            },
                            label = "rotatingPlaceholder",
                        ) { phText ->
                            Text(
                                text = phText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Palette.TextSecondary,
                                maxLines = 1,
                            )
                        }
                    } else {
                        Text(
                            text = animatedPlaceholders.firstOrNull() ?: placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextSecondary,
                            maxLines = 1,
                        )
                    }
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = Palette.TextPrimary,
                    ),
                    cursorBrush = SolidColor(Palette.Brand),
                    visualTransformation = if (password) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = keyboardType,
                        imeAction = imeAction,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { onSearch?.invoke() },
                        onDone = { onSearch?.invoke() },
                    ),
                    interactionSource = interactionSource,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (focusRequester != null) Modifier.focusRequester(focusRequester)
                            else Modifier,
                        ),
                )
            }
            when {
                trailingIcon != null && onTrailingClick != null -> {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onTrailingClick,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        DyIcon(
                            icon = trailingIcon,
                            tint = Palette.TextSecondary,
                            size = 18.dp,
                        )
                    }
                }

                trailingText != null && onTrailingClick != null -> {
                    Text(
                        text = trailingText,
                        style = MaterialTheme.typography.labelLarge,
                        color = Palette.Brand,
                        modifier = Modifier
                            .clip(CapsuleShape)
                            .clickable(onClick = onTrailingClick)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * 主动作按钮（搜索 / 登录 / 注册 / 更新主 CTA）：
 * 琥珀灯影染色液态玻璃按钮（`BlendMode.Hue` + 78% 透色），每页克制使用 ≤1–2 个。
 */
@Composable
fun GlassActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    prominent: Boolean = true,
) {
    val bgTint = if (prominent) {
        if (enabled) Glass.ActionFill else Glass.ActionFill.copy(alpha = 0.45f)
    } else {
        Color.Unspecified
    }
    val fg = if (prominent) Glass.ActionText else Palette.TextPrimary

    LiquidGlassButton(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        shape = CapsuleShape,
        enabled = enabled && !busy,
        tint = bgTint,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = fg,
                )
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                )
            }
        }
    }
}

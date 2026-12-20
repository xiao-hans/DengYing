package com.dengying.player.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.ui.components.DyMotion

/**
 * 全局关闭默认灰色按压波纹：液态控件由 `InteractiveHighlight` 触控高光与弹性缩放承担交互反馈。
 */
private object NoIndication : IndicationNodeFactory {
    private class NoIndicationNode : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            drawContent()
        }
    }

    override fun create(interactionSource: InteractionSource): DelegatableNode = NoIndicationNode()

    override fun hashCode(): Int = 0
    override fun equals(other: Any?): Boolean = other === this
}

/** 主题风格偏好（「我的」页切换，支持跟随系统 / 浅色 / 深色并持久化）。 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

/** 动效与光影风格偏好（支持灵动光影 / 简约省电并持久化）。 */
enum class MotionStyle(val key: String, val label: String, val description: String) {
    VIVID("vivid", "灵动光影", "动态环境光、3D 视差、全息光泽与物理微动效"),
    SIMPLE("simple", "简约省电", "保留液态玻璃与基础触感，减少持续光影动画"),
    ;

    companion object {
        fun fromKey(key: String?): MotionStyle =
            entries.firstOrNull { it.key == key } ?: VIVID
    }
}

/** 当前是否开启灵动光影动效模式。 */
val LocalMotionVivid = staticCompositionLocalOf { true }

/** 视觉与动效偏好访问入口。 */
object DyVisual {
    val isVivid: Boolean @Composable get() = LocalMotionVivid.current
}

object ThemePrefs {
    private const val KEY = "ui_theme_mode"
    private const val ACCENT_KEY = "ui_theme_accent"
    private const val MOTION_KEY = "ui_motion_style"
    private var kv: KeyValueStore? = null

    /** 当前风格；默认跟随系统。写它即触发根主题重组。 */
    var mode by mutableStateOf(ThemeMode.SYSTEM)
        private set

    /** 当前主题强调色；默认晴空蓝。写它即触发全站主题色重组。 */
    var accent by mutableStateOf(ThemeAccent.BLUE)
        private set

    /** 当前动效与光影风格；默认灵动光影。写它即触发全局视觉强度重组。 */
    var motionStyle by mutableStateOf(MotionStyle.VIVID)
        private set

    fun init(store: KeyValueStore?) {
        kv = store
        mode = when (store?.getString(KEY, "system")) {
            "light" -> ThemeMode.LIGHT
            "dark" -> ThemeMode.DARK
            else -> ThemeMode.SYSTEM
        }
        accent = ThemeAccent.fromKey(store?.getString(ACCENT_KEY, ThemeAccent.BLUE.key))
        motionStyle = MotionStyle.fromKey(store?.getString(MOTION_KEY, MotionStyle.VIVID.key))
    }

    fun set(m: ThemeMode) {
        mode = m
        kv?.putString(
            KEY,
            when (m) {
                ThemeMode.LIGHT -> "light"
                ThemeMode.DARK -> "dark"
                ThemeMode.SYSTEM -> "system"
            },
            sync = false,
        )
    }

    fun selectAccent(a: ThemeAccent) {
        accent = a
        kv?.putString(ACCENT_KEY, a.key, sync = false)
    }

    fun selectMotionStyle(style: MotionStyle) {
        motionStyle = style
        kv?.putString(MOTION_KEY, style.key, sync = false)
    }
}

private fun lightColors(p: PaletteScheme) = lightColorScheme(
    primary = p.brand,
    onPrimary = p.onBrand,
    secondary = p.brandSecondary,
    onSecondary = p.onBrand,
    background = p.appBg,
    onBackground = p.textPrimary,
    surface = p.cardBg,
    onSurface = p.textPrimary,
    surfaceVariant = p.searchBg,
    onSurfaceVariant = p.textSecondary,
    outline = p.divider,
    error = p.danger,
)

private fun darkColors(p: PaletteScheme) = darkColorScheme(
    primary = p.brand,
    onPrimary = p.onBrand,
    secondary = p.brandSecondary,
    onSecondary = p.onBrand,
    background = p.appBg,
    onBackground = p.textPrimary,
    surface = p.cardBg,
    onSurface = p.textPrimary,
    surfaceVariant = p.searchBg,
    onSurfaceVariant = p.textSecondary,
    outline = p.divider,
    error = p.danger,
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = 31.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 24.sp,
        letterSpacing = (-0.15).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 23.sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 21.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 17.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
)

@Composable
fun DengYingTheme(
    darkTheme: Boolean = when (ThemePrefs.mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    },
    accent: ThemeAccent = ThemePrefs.accent,
    content: @Composable () -> Unit,
) {
    val targetPalette = if (darkTheme) darkPaletteFor(accent) else lightPaletteFor(accent)
    val targetGlass = if (darkTheme) darkGlassFor(accent) else lightGlassFor(accent)
    val spec = tween<androidx.compose.ui.graphics.Color>(durationMillis = 240, easing = DyMotion.FluidEase)

    val brand by animateColorAsState(targetPalette.brand, spec, label = "themeBrand")
    val onBrand by animateColorAsState(targetPalette.onBrand, spec, label = "themeOnBrand")
    val brandSecondary by animateColorAsState(targetPalette.brandSecondary, spec, label = "themeBrandSec")
    val accentSoft by animateColorAsState(targetPalette.accentSoft, spec, label = "themeAccentSoft")
    val cinemaAccent by animateColorAsState(targetPalette.cinemaAccent, spec, label = "themeCinema")
    val appBg by animateColorAsState(targetPalette.appBg, spec, label = "themeAppBg")
    val cardBg by animateColorAsState(targetPalette.cardBg, spec, label = "themeCardBg")
    val searchBg by animateColorAsState(targetPalette.searchBg, spec, label = "themeSearchBg")
    val textPrimary by animateColorAsState(targetPalette.textPrimary, spec, label = "themeTextPri")
    val textSecondary by animateColorAsState(targetPalette.textSecondary, spec, label = "themeTextSec")
    val divider by animateColorAsState(targetPalette.divider, spec, label = "themeDivider")

    val palette = targetPalette.copy(
        brand = brand,
        onBrand = onBrand,
        brandSecondary = brandSecondary,
        accentSoft = accentSoft,
        cinemaAccent = cinemaAccent,
        appBg = appBg,
        cardBg = cardBg,
        searchBg = searchBg,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        divider = divider,
    )
    val glass = targetGlass.copy(
        actionFill = brand,
        actionText = onBrand,
    )

    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalGlassScheme provides glass,
        LocalMotionVivid provides (ThemePrefs.motionStyle == MotionStyle.VIVID),
        LocalIndication provides NoIndication,
        LocalRippleConfiguration provides null,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) darkColors(palette) else lightColors(palette),
            typography = AppTypography,
            content = content,
        )
    }
}

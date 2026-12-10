package com.dengying.player.ui.theme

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dengying.player.platform.KeyValueStore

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

object ThemePrefs {
    private const val KEY = "ui_theme_mode"
    private const val ACCENT_KEY = "ui_theme_accent"
    private var kv: KeyValueStore? = null

    /** 当前风格；默认跟随系统。写它即触发根主题重组。 */
    var mode by mutableStateOf(ThemeMode.SYSTEM)
        private set

    /** 当前主题强调色；默认晴空蓝。写它即触发全站主题色重组。 */
    var accent by mutableStateOf(ThemeAccent.BLUE)
        private set

    fun init(store: KeyValueStore?) {
        kv = store
        mode = when (store?.getString(KEY, "system")) {
            "light" -> ThemeMode.LIGHT
            "dark" -> ThemeMode.DARK
            else -> ThemeMode.SYSTEM
        }
        accent = ThemeAccent.fromKey(store?.getString(ACCENT_KEY, ThemeAccent.BLUE.key))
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
    // 大标题 / 独立页头（我的 / 弹窗大标题）
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = 31.sp,
        letterSpacing = (-0.3).sp,
    ),
    // 品牌字 / Hero 标题
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp,
    ),
    // 页面标题 / 版块标题
    titleMedium = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 24.sp,
        letterSpacing = (-0.15).sp,
    ),
    // 详情页片名 / 小节标题
    titleSmall = TextStyle(
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 23.sp,
    ),
    // 列表条目主标题 / 按钮文字
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 21.sp,
    ),
    // 常规正文
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    // 次要正文 / 卡片片名
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    // 醒目标签 / 按钮小字
    labelLarge = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 17.sp,
    ),
    // 元信息（年份、来源、时长）
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    // 最小角标（≥11sp，符合 HIG 可读底线）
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
    val palette = if (darkTheme) darkPaletteFor(accent) else lightPaletteFor(accent)
    val glass = if (darkTheme) darkGlassFor(accent) else lightGlassFor(accent)
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalGlassScheme provides glass,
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

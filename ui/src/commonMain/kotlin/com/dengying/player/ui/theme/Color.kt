package com.dengying.player.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 可选主题强调色（深浅双主题独立调色，全部满足 WCAG AA ≥ 4.5:1）。
 *
 * - 浅色画布「暖玉瓷白」`#F5F4F0` + 纯白浮面 `#FFFFFF` 下使用沉稳高饱和强调色（白字 ≥ 4.5:1）；
 * - 深色画布「影院黑曜」`#090A0E` + `#14161D` 与播放器暗霜浮层下使用明亮通透强调色（暗字 ≥ 4.5:1）。
 */
enum class ThemeAccent(
    val key: String,
    val label: String,
    val swatchLight: Color,
    val swatchDark: Color,
    val lightBrand: Color,
    val lightOnBrand: Color,
    val lightSecondary: Color,
    val lightAccentSoft: Color,
    val darkBrand: Color,
    val darkOnBrand: Color,
    val darkSecondary: Color,
    val darkAccentSoft: Color,
) {
    BLUE(
        key = "blue",
        label = "晴空蓝",
        swatchLight = Color(0xFF007AFF),
        swatchDark = Color(0xFF5EB0FF),
        lightBrand = Color(0xFF0060D6),
        lightOnBrand = Color(0xFFFFFFFF),
        lightSecondary = Color(0xFF0049A8),
        lightAccentSoft = Color(0x1A0060D6),
        darkBrand = Color(0xFF5EB0FF),
        darkOnBrand = Color(0xFF071324),
        darkSecondary = Color(0xFF8CC8FF),
        darkAccentSoft = Color(0x265EB0FF),
    ),
    AMBER(
        key = "amber",
        label = "琥珀金",
        swatchLight = Color(0xFFC96A00),
        swatchDark = Color(0xFFF5B041),
        lightBrand = Color(0xFFA65000),
        lightOnBrand = Color(0xFFFFFFFF),
        lightSecondary = Color(0xFF843E00),
        lightAccentSoft = Color(0x1AA65000),
        darkBrand = Color(0xFFF5B041),
        darkOnBrand = Color(0xFF120E06),
        darkSecondary = Color(0xFFF8C978),
        darkAccentSoft = Color(0x26F5B041),
    ),
    EMERALD(
        key = "emerald",
        label = "翡翠绿",
        swatchLight = Color(0xFF15995E),
        swatchDark = Color(0xFF3DDC97),
        lightBrand = Color(0xFF0B7A4B),
        lightOnBrand = Color(0xFFFFFFFF),
        lightSecondary = Color(0xFF085E39),
        lightAccentSoft = Color(0x1A0B7A4B),
        darkBrand = Color(0xFF3DDC97),
        darkOnBrand = Color(0xFF061A11),
        darkSecondary = Color(0xFF78E9B7),
        darkAccentSoft = Color(0x263DDC97),
    ),
    CRIMSON(
        key = "crimson",
        label = "绯樱红",
        swatchLight = Color(0xFFE03E52),
        swatchDark = Color(0xFFFF7082),
        lightBrand = Color(0xFFC2253E),
        lightOnBrand = Color(0xFFFFFFFF),
        lightSecondary = Color(0xFF9A1B30),
        lightAccentSoft = Color(0x1AC2253E),
        darkBrand = Color(0xFFFF7082),
        darkOnBrand = Color(0xFF21070C),
        darkSecondary = Color(0xFFFF9AA7),
        darkAccentSoft = Color(0x26FF7082),
    ),
    VIOLET(
        key = "violet",
        label = "暮光紫",
        swatchLight = Color(0xFF7752F2),
        swatchDark = Color(0xFFA98BFF),
        lightBrand = Color(0xFF623CE0),
        lightOnBrand = Color(0xFFFFFFFF),
        lightSecondary = Color(0xFF4C2BB8),
        lightAccentSoft = Color(0x1A623CE0),
        darkBrand = Color(0xFFA98BFF),
        darkOnBrand = Color(0xFF120929),
        darkSecondary = Color(0xFFC7B4FF),
        darkAccentSoft = Color(0x26A98BFF),
    ),
    GRAPHITE(
        key = "graphite",
        label = "极简墨",
        swatchLight = Color(0xFF2C2E35),
        swatchDark = Color(0xFFD8DCE6),
        lightBrand = Color(0xFF1C1D22),
        lightOnBrand = Color(0xFFFFFFFF),
        lightSecondary = Color(0xFF464852),
        lightAccentSoft = Color(0x141C1D22),
        darkBrand = Color(0xFFECEEF2),
        darkOnBrand = Color(0xFF101116),
        darkSecondary = Color(0xFFC8CCD4),
        darkAccentSoft = Color(0x24ECEEF2),
    ),
    ;

    companion object {
        fun fromKey(key: String?): ThemeAccent =
            entries.firstOrNull { it.key == key } ?: BLUE
    }
}

/**
 * 灯影双主题语义配色体系（Apple HIG 双层材质 + 可切换主题色 + WCAG AA 实算）。
 *
 * - 浅色「暖玉瓷白」：暖白画布 `#F5F4F0` + 纯白浮面卡片 `#FFFFFF`。
 * - 深色「影院黑曜」：深邃黑曜底 `#090A0E` + 一档抬升面 `#14161D` + 二级浮面 `#1E212B`。
 * - 所有主/次文字、强调钮、警示色均满足 WCAG AA（≥4.5:1），深浅两套独立定调，不做机械反色。
 */
@Immutable
data class PaletteScheme(
    /** 当前方案是否为深色主题（替代亮度猜测，组件直接按语义分支） */
    val isDark: Boolean,
    /** 品牌强调色（随用户在「设置 → 主题色」中的选择变化） */
    val brand: Color,
    /** 品牌强调色底上的前景色（深浅成对配置） */
    val onBrand: Color,
    /** 品牌副色（标签/弱强调文字与描边） */
    val brandSecondary: Color,
    /** 极淡品牌染色底（选中态胶囊、状态徽章底） */
    val accentSoft: Color,
    /** 视频/暗霜影院浮层强调色（恒取暗底高亮版，浅色主题播视频依然清晰） */
    val cinemaAccent: Color,
    /** [cinemaAccent] 底上的高对比前景色 */
    val onCinemaAccent: Color,
    /** 页面画布底色 */
    val appBg: Color,
    /** 一级内容卡片表面（Content Layer，干净分层，不套假玻璃） */
    val cardBg: Color,
    /** 二级抬升面 / 次级胶囊 / 输入槽底色 */
    val searchBg: Color,
    /** 卡片细边线（浅色极微暖灰，深色 10% 顶光微亮线） */
    val cardBorder: Color,
    /** 卡片柔和环境投影 */
    val cardShadow: Color,
    /** 主文字 */
    val textPrimary: Color,
    /** 次要文字 */
    val textSecondary: Color,
    /** 分隔线 */
    val divider: Color,
    /** 警示红 */
    val danger: Color,
    /** 极淡警示底 */
    val dangerSoft: Color,
    /** 海报角标压暗底 */
    val badgeScrim: Color,
)

fun lightPaletteFor(accent: ThemeAccent): PaletteScheme = PaletteScheme(
    isDark = false,
    brand = accent.lightBrand,
    onBrand = accent.lightOnBrand,
    brandSecondary = accent.lightSecondary,
    accentSoft = accent.lightAccentSoft,
    cinemaAccent = accent.darkBrand,
    onCinemaAccent = accent.darkOnBrand,
    appBg = Color(0xFFF5F4F0),
    cardBg = Color(0xFFFFFFFF),
    searchBg = Color(0xFFECEAE4),
    cardBorder = Color(0x14111110),
    cardShadow = Color(0x1412100C),
    textPrimary = Color(0xFF111110),
    textSecondary = Color(0xFF5C5A54),
    divider = Color(0xFFE3E1DA),
    danger = Color(0xFFC8231A),
    dangerSoft = Color(0x16C8231A),
    badgeScrim = Color(0xB8090A0E),
)

fun darkPaletteFor(accent: ThemeAccent): PaletteScheme = PaletteScheme(
    isDark = true,
    brand = accent.darkBrand,
    onBrand = accent.darkOnBrand,
    brandSecondary = accent.darkSecondary,
    accentSoft = accent.darkAccentSoft,
    cinemaAccent = accent.darkBrand,
    onCinemaAccent = accent.darkOnBrand,
    appBg = Color(0xFF090A0E),
    cardBg = Color(0xFF14161D),
    searchBg = Color(0xFF1E212B),
    cardBorder = Color(0x1CFFFFFF),
    cardShadow = Color(0x4D000000),
    textPrimary = Color(0xFFF4F3EF),
    textSecondary = Color(0xFFA6A8B3),
    divider = Color(0xFF242834),
    danger = Color(0xFFFF6B63),
    dangerSoft = Color(0x22FF6B63),
    badgeScrim = Color(0xC4090A0E),
)

val LightPalette = lightPaletteFor(ThemeAccent.BLUE)

val DarkPalette = darkPaletteFor(ThemeAccent.BLUE)

/** 当前主题的配色方案，由 [com.dengying.player.ui.theme.DengYingTheme] 提供。 */
val LocalPalette = staticCompositionLocalOf { LightPalette }

/** 语义配色访问入口：在 `@Composable` 中自动随深浅主题与主题色切换。 */
object Palette {
    val IsDark: Boolean @Composable get() = LocalPalette.current.isDark
    val Brand: Color @Composable get() = LocalPalette.current.brand
    val OnBrand: Color @Composable get() = LocalPalette.current.onBrand
    val BrandSecondary: Color @Composable get() = LocalPalette.current.brandSecondary
    val AccentSoft: Color @Composable get() = LocalPalette.current.accentSoft
    val CinemaAccent: Color @Composable get() = LocalPalette.current.cinemaAccent
    val OnCinemaAccent: Color @Composable get() = LocalPalette.current.onCinemaAccent
    val AppBg: Color @Composable get() = LocalPalette.current.appBg
    val CardBg: Color @Composable get() = LocalPalette.current.cardBg
    val SearchBg: Color @Composable get() = LocalPalette.current.searchBg
    val CardBorder: Color @Composable get() = LocalPalette.current.cardBorder
    val CardShadow: Color @Composable get() = LocalPalette.current.cardShadow
    val TextPrimary: Color @Composable get() = LocalPalette.current.textPrimary
    val TextSecondary: Color @Composable get() = LocalPalette.current.textSecondary
    val Divider: Color @Composable get() = LocalPalette.current.divider
    val Danger: Color @Composable get() = LocalPalette.current.danger
    val DangerSoft: Color @Composable get() = LocalPalette.current.dangerSoft
    val BadgeScrim: Color @Composable get() = LocalPalette.current.badgeScrim
}

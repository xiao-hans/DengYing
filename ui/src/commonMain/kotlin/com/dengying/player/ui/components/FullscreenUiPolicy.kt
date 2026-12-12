package com.dengying.player.ui.components

import com.dengying.player.ui.platform.VideoZoomMode

/**
 * 新全屏 UI 的纯展示规则。抽出来是为了在 JVM 单测里覆盖，
 * Compose 侧只调用这些函数，不在这里依赖任何平台 API。
 */

/** 返回键右边显示的文字：多集才带集名；直播只显示频道名。 */
internal fun fullscreenTitleText(
    title: String,
    episodeName: String,
    episodeCount: Int,
    live: Boolean,
): String {
    val name = title.trim()
    if (live) return name
    val episode = episodeName.trim()
    if (episode.isEmpty() || episodeCount <= 1) return name
    return if (name.isEmpty()) episode else "$name $episode"
}

/** 三档缩放的固定文案，与 PlayerViewModel.zoomLabel 保持一致。 */
internal fun zoomLabel(mode: VideoZoomMode): String = when (mode) {
    VideoZoomMode.FIT -> "保留比例"
    VideoZoomMode.COVER -> "裁剪铺满"
    VideoZoomMode.FILL -> "拉伸铺满"
}

/** 点「画面」下拉：打开时关闭倍速；已打开则关闭。 */
internal fun toggleZoomSheet(open: Boolean, speedOpen: Boolean): Pair<Boolean, Boolean> =
    !open to false

/** 点「倍速」下拉：打开时关闭画面；已打开则关闭。返回 (画面, 倍速)。 */
internal fun toggleSpeedSheet(open: Boolean, zoomOpen: Boolean): Pair<Boolean, Boolean> =
    false to !open

/** 单击画面之后对上下栏（控制层）的处理：翻转显隐，或直接收起。 */
internal enum class ControlsAction {
    /** 都没展开：照旧翻转显隐。 */
    Toggle,

    /** 有下拉展开：关下拉的同时把上下栏收起（不是保持，也不是翻转）。 */
    Hide,
}

/** 单击画面之后的面板/控制层状态：(画面面板, 倍速面板, 控制层动作)。 */
internal data class TapOutcome(
    val zoomOpen: Boolean,
    val speedOpen: Boolean,
    val controls: ControlsAction,
)

/**
 * 判定全屏画面单击后的面板与控制栏动作。
 *
 * 存在展开面板时收起面板并同步隐藏上下控制栏；无面板展开时仅翻转控制栏显隐，不影响双击手势。
 */
internal fun resolveSurfaceTap(zoomOpen: Boolean, speedOpen: Boolean): TapOutcome =
    if (zoomOpen || speedOpen) {
        TapOutcome(zoomOpen = false, speedOpen = false, controls = ControlsAction.Hide)
    } else {
        TapOutcome(zoomOpen = false, speedOpen = false, controls = ControlsAction.Toggle)
    }

/** 双击播放器画面的水平三分区语义：左 30% 累加快退 10 秒，中 40% 切换播放或暂停，右 30% 累加快进 10 秒。 */
internal enum class DoubleTapZone {
    Rewind,
    TogglePlay,
    Forward,
}

internal const val DOUBLE_TAP_SEEK_STEP_MS: Long = 10_000L

internal fun resolveDoubleTapZone(
    tapX: Float,
    viewWidth: Float,
): DoubleTapZone {
    if (viewWidth <= 0f) return DoubleTapZone.TogglePlay
    val ratio = (tapX / viewWidth).coerceIn(0f, 1f)
    return when {
        ratio < 0.30f -> DoubleTapZone.Rewind
        ratio > 0.70f -> DoubleTapZone.Forward
        else -> DoubleTapZone.TogglePlay
    }
}

/** 计算连续左右双击累加后的目标位置（毫秒），安全钳位在 `0..totalMs`。 */
internal fun computeDoubleTapSeekTarget(
    baseMs: Long,
    deltaMs: Long,
    totalMs: Long,
): Long {
    val raw = baseMs + deltaMs
    return if (totalMs > 0L) raw.coerceIn(0L, totalMs) else raw.coerceAtLeast(0L)
}

/**
 * 仲裁滑动关闭手势应顺势关闭还是弹回原位。
 *
 * 拖拽位移超过容器比例阈值（默认 32%）或同向甩动速度越过阈值（默认 650 px/s）时关闭；反向急甩（速度低于 -320 px/s）时强制弹回。
 */
internal fun shouldDismissSwipe(
    dragOffsetPx: Float,
    velocityPxPerSec: Float,
    containerSizePx: Float,
    distanceFraction: Float = 0.32f,
    flingVelocityPxPerSec: Float = 650f,
): Boolean {
    if (containerSizePx <= 0f) return false
    if (velocityPxPerSec < -320f) return false
    if (velocityPxPerSec >= flingVelocityPxPerSec && dragOffsetPx > 12f) return true
    return dragOffsetPx >= containerSizePx * distanceFraction
}

/** 播放中、无下拉、未拖动、未 seek、无错误时，3 秒后自动隐藏上下栏。 */
internal fun shouldAutoHideControls(
    playing: Boolean,
    buffering: Boolean,
    dragging: Boolean,
    seeking: Boolean,
    hasError: Boolean,
    dropdownOpen: Boolean,
): Boolean = playing && !buffering && !dragging && !seeking && !hasError && !dropdownOpen

/** 直播左下角的 LIVE 标记，点播不显示。 */
internal fun liveBadgeVisible(live: Boolean): Boolean = live

/**
 * 渲染面是否应挂载到组合树：退出隐藏态或正在切换/解析新集时卸载旧渲染面，
 * 避免上一集画面留在界面上或 `key(...)` 在切换期被反复重建。
 */
internal fun shouldMountVideoSurface(
    hidden: Boolean,
    hasEngine: Boolean,
    resolving: Boolean,
): Boolean = !hidden && hasEngine && !resolving

/**
 * 判断是否显示播放器加载遮罩层。
 *
 * 点播模式在 `buffering`、存在状态文本或未获取有效总时长（`totalTime <= 0`）时显示；直播流时长恒为 0，仅在 `buffering`、存在状态文本或尚未开播（`!isPlaying`）时显示。
 */
internal fun shouldShowLoadingOverlay(
    buffering: Boolean,
    totalTime: Long,
    isPlaying: Boolean,
    live: Boolean,
    status: String,
): Boolean = buffering || status.isNotEmpty() || (!live && totalTime <= 0L) || (live && !isPlaying)

/** 海报失败兜底首字：空白名返回 null（UI 画播放图标）。 */
internal fun posterFallbackChar(title: String): Char? = title.trim().firstOrNull()

/** 稳定渐变色对：同名总是同一对颜色，纯函数便于测试。 */
internal fun posterFallbackColors(title: String): Pair<Long, Long> {
    var hash = 5381L
    for (ch in title) hash = (hash * 33 + ch.code) and 0x7FFFFFFF
    val hue = (hash % 360).toFloat()
    val color1 = hsvToArgb(hue, 0.38f, 0.34f)
    val color2 = hsvToArgb((hue + 28f) % 360f, 0.42f, 0.20f)
    return color1 to color2
}

private fun hsvToArgb(hue: Float, saturation: Float, value: Float): Long {
    val h = ((hue % 360f) + 360f) % 360f / 60f
    val c = value * saturation
    val x = c * (1f - kotlin.math.abs(h % 2f - 1f))
    val m = value - c
    val (r, g, b) = when (h.toInt()) {
        0 -> triple(c, x, 0f)
        1 -> triple(x, c, 0f)
        2 -> triple(0f, c, x)
        3 -> triple(0f, x, c)
        4 -> triple(x, 0f, c)
        else -> triple(c, 0f, x)
    }
    fun channel(v: Float) = ((v + m) * 255).toLong().coerceIn(0L, 255L)
    return 0xFF000000L or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}

private fun triple(a: Float, b: Float, c: Float) = Triple(a, b, c)

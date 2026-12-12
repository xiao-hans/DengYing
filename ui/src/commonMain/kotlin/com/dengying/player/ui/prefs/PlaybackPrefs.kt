package com.dengying.player.ui.prefs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dengying.player.data.cache.MediaCache
import com.dengying.player.platform.KeyValueStore
import kotlin.math.abs

/**
 * 播放偏好设置存储，管理长按临时倍速与媒体缓存等开关。
 *
 * 持久化结构与 [com.dengying.player.ui.theme.ThemePrefs] 一致，在 `KeyValueStore` 字符串存取之上完成布尔与浮点转换。
 */
object PlaybackPrefs {

    const val DEFAULT_BOOST_SPEED = 2f

    /** 长按画面触发的临时倍速档位列表；受 OHOS 播放内核倍速上限约束，三端统一最高为 3x。 */
    val boostSpeeds = listOf(1.5f, 2f, 3f)

    private const val KEY_BOOST_SPEED = "ui_boost_speed"
    private const val KEY_MEDIA_CACHE = "ui_media_cache"

    private var kv: KeyValueStore? = null

    var boostSpeed by mutableStateOf(DEFAULT_BOOST_SPEED)
        private set

    /** 用户是否开启媒体缓存。是否真正生效还取决于平台实现。 */
    var cacheEnabled by mutableStateOf(false)
        private set

    fun init(store: KeyValueStore?) {
        kv = store
        boostSpeed = normalizeBoost(store?.getString(KEY_BOOST_SPEED, "")?.toFloatOrNull())
        cacheEnabled = store?.getString(KEY_MEDIA_CACHE, "0") == "1"
        MediaCache.setEnabled(cacheEnabled)
    }

    fun selectBoostSpeed(value: Float) {
        boostSpeed = normalizeBoost(value)
        kv?.putString(KEY_BOOST_SPEED, boostSpeed.toString(), sync = false)
    }

    fun setMediaCache(on: Boolean) {
        cacheEnabled = on
        kv?.putString(KEY_MEDIA_CACHE, if (on) "1" else "0", sync = false)
        MediaCache.setEnabled(on)
    }

    fun labelOf(value: Float): String =
        if (value == value.toInt().toFloat()) "${value.toInt()}x" else "${value}x"

    private fun normalizeBoost(value: Float?): Float {
        val target = value?.takeIf { it.isFinite() } ?: return DEFAULT_BOOST_SPEED
        return boostSpeeds.minByOrNull { abs(it - target) } ?: DEFAULT_BOOST_SPEED
    }
}

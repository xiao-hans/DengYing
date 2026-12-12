package com.dengying.player.ui.ohos

import com.dengying.player.app.OhosApp
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.player.OhosPlayerEngineHost
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.platform.Log
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.platform.OhosAppInfo
import com.dengying.player.platform.OhosShellControl
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.ui.UiDeps
import com.dengying.player.ui.UiDepsHolder
import com.dengying.player.ui.account.AhAuth
import com.dengying.player.ui.theme.ThemePrefs
import com.dengying.player.ui.update.UpdateChecker

/**
 * `:ui` 模块所需依赖的 HarmonyOS 侧实现。
 *
 * 依赖 [OhosApp] 延迟初始化的字段均通过属性 getter 动态转发，避免强绑定原生初始化调用顺序。
 */
object OhosUiDeps : UiDeps {

    override val sources: SourceRepository get() = OhosApp.sources

    override val store: Store get() = OhosApp.store

    override val pageCache: PageCache get() = OhosApp.pageCache

    /**
     * HarmonyOS 端播放引擎宿主（[OhosPlayerEngineHost]），基于 `OH_AVPlayer` 实现单例复用与表面归零仅暂停语义；内嵌小窗暂以黑底占位且自定义请求头暂不生效。
     */
    override val engineHost: PlayerEngineHost = OhosPlayerEngineHost

    /** HarmonyOS 端投屏控制器占位实现（[NoopCastController]），使投屏入口 `isAvailable()` 恒返回 `false`。 */
    override val castController: CastController = NoopCastController

    /**
     * 标识当前 HAP 是否为 debug 构建，由 ArkTS 宿主从系统 `bundleManager` 读取并推送至 [OhosAppInfo]，未推送时默认为 `false`。
     */
    override val isDebug: Boolean get() = OhosAppInfo.isDebug

    /** 动态读取 [OhosAppInfo.versionName]，确保在 NAPI 延迟注入后仍能获取最新应用版本号；未注入时返回空串以跳过更新检查。 */
    override val appVersionName: String
        get() = OhosAppInfo.versionName

    override val appVersionCode: Long
        get() = OhosAppInfo.versionCode

    /**
     * 仅允许打开通过 [UpdateChecker.isAllowedReleaseUrl] 白名单校验的 Release 页面，并经 `OhosShellControl` 交由系统浏览器打开。
     */
    override fun openExternalUrl(url: String): Boolean {
        if (!UpdateChecker.isAllowedReleaseUrl(url)) return false
        return OhosShellControl.call(OhosShellControl.OP_OPEN_URL, url)
    }

    override fun copyText(text: String): Boolean {
        if (text.isBlank()) return false
        return OhosShellControl.call(OhosShellControl.OP_COPY_TEXT, text)
    }

    /** 提供用于持久化更新偏好设置的 [KeyValueStore]，与 [OhosApp.kvOrNull] 共享底层存储实例；底层存储未就绪时返回 `null`。 */
    override val keyValueStore: KeyValueStore?
        get() = OhosApp.kvOrNull
}

/**
 * 向 `UiDepsHolder` 注入 HarmonyOS 平台 UI 依赖，必须在 [mainArkUIViewController] 首帧组合前调用，否则读取 `UiDepsHolder.get()` 时会崩溃。
 */
fun installOhosUiDeps() {
    UiDepsHolder.init(OhosUiDeps)

    val kv = OhosApp.kvOrNull
    if (kv == null) {
        Log.w("DY/Ui", "kv 未就绪，跳过 AhAuth/ThemePrefs 初始化（账号与主题走默认值）")
    } else {
        AhAuth.init(kv)
        ThemePrefs.init(kv)
        com.dengying.player.ui.prefs.PlaybackPrefs.init(kv)
    }
}

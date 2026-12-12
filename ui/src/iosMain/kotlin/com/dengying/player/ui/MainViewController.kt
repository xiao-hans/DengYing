package com.dengying.player.ui

import androidx.compose.ui.window.ComposeUIViewController
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.platform.UserDefaultsStore
import com.dengying.player.player.PlaybackProbe
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.playback.cast.CastController
import com.dengying.player.playback.cast.NoopCastController
import com.dengying.player.ui.navigation.DengYingNavHost
import com.dengying.player.ui.platform.configureAudioSession
import com.dengying.player.ui.player.IosPlayerEngineHost
import com.dengying.player.ui.theme.DengYingTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSLibraryDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import com.dengying.player.ui.update.UpdateChecker
import platform.UIKit.UIViewController

/**
 * iOS 平台依赖装配容器，实现 [UiDeps] 并通过 [UiDepsHolder.init] 向共享 UI 层注入存储、仓储与缓存实例。
 *
 * 播放引擎由 [IosPlayerEngineHost] 懒加载管理单例 `AvPlayerEngine`，通过 Kotlin/Native cinterop 直连 AVFoundation 并将 `AVPlayerLayer` 句柄暴露给 Compose。
 */
class IosAppDeps : UiDeps {

    /** 应用级协程作用域：只承载「不该阻塞首帧」的初始化与后台补齐 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override lateinit var store: Store
        private set

    override lateinit var sources: SourceRepository
        private set

    override lateinit var pageCache: PageCache
        private set

    /**
     * 播放引擎宿主：真实现，与 Android `PlaybackEngineHolder` 逐条同语义
     * （单例引擎、surface 计数归零只暂停不释放、`peek()` 不创建）。
     */
    override val engineHost: PlayerEngineHost = IosPlayerEngineHost

    /**
     * iOS 侧无 Google Cast：保留投屏入口但不可用，与鸿蒙无 GMS 口径一致。
     */
    override val castController: CastController = NoopCastController

    /** 指示当前是否为 Debug 构建，读取编译期写入二进制的 `Platform.isDebugBinary` 标记。 */
    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    override val isDebug: Boolean = kotlin.native.Platform.isDebugBinary

    /** 当前应用版本名，直接读取主束 `Info.plist` 中的 `CFBundleShortVersionString` 字段。 */
    override val appVersionName: String =
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: ""

    override val appVersionCode: Long =
        (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion") as? String)
            ?.toLongOrNull() ?: 0L

    /**
     * 校验并调用系统浏览器打开外部 Release 链接。
     *
     * 仅放行通过 [UpdateChecker.isAllowedReleaseUrl] 校验的地址，通过 `openURL(_:options:completionHandler:)` 异步唤起系统处理；返回值仅表示系统是否接收该请求。
     */
    override fun openExternalUrl(url: String): Boolean {
        if (!UpdateChecker.isAllowedReleaseUrl(url)) return false
        val nsUrl = NSURL.URLWithString(url) ?: return false
        val app = UIApplication.sharedApplication
        if (!app.canOpenURL(nsUrl)) return false
        app.openURL(nsUrl, emptyMap<Any?, Any?>(), null)
        return true
    }

    override fun copyText(text: String): Boolean {
        if (text.isBlank()) return false
        UIPasteboard.generalPasteboard.string = text
        return true
    }

    /** 幂等装配 iOS 端探针、音频会话、存储与源聚合，仅在首次调用时执行。 */
    fun ensureStarted() {
        if (started) return
        started = true

        PlaybackProbe.init(probeDir())
        com.dengying.player.data.download.DownloadStorage.init(downloadsDir())

        runCatching { configureAudioSession() }

        val kv = UserDefaultsStore()
        keyValueStore = kv
        store = Store(kv)
        com.dengying.player.playback.PlaybackSession.init(IosPlayerEngineHost)
        com.dengying.player.data.source.adapters.BttwoAuth.init(kv)
        com.dengying.player.ui.account.AhAuth.init(kv)
        com.dengying.player.ui.theme.ThemePrefs.init(kv)
        com.dengying.player.ui.prefs.PlaybackPrefs.init(kv)
        com.dengying.player.data.download.DownloadCenter.init(kv)
        sources = SourceRepository()
        com.dengying.player.data.download.DownloadCenter.setUrlResolver(
            com.dengying.player.data.download.DownloadUrlResolver.create(sources),
        )
        pageCache = PageCache(kv)

        pageCache.pruneExpired()

        sources.classCacheReader = {
            store.readClassCache().mapValues {
                SourceRepository.ClassCacheEntry(it.value.first, it.value.second)
            }
        }
        sources.classCacheWriter = { map ->
            store.writeClassCache(map.mapValues { it.value.classes to it.value.time })
        }

        appScope.launch {
            store.init()
            sources.override = store.getSourceOverride()
        }
    }

    /** 返回诊断探针存储目录 `<Library>/Caches`，当 Library 目录不可用时回退到沙盒根目录且不抛异常。 */
    private fun probeDir(): String {
        val lib = NSSearchPathForDirectoriesInDomains(
            NSLibraryDirectory,
            NSUserDomainMask,
            true,
        ).firstOrNull() as? String
        return (lib ?: NSHomeDirectory()) + "/Caches"
    }

    /** 返回离线下载目录 `<Documents>/downloads`，使下载内容随系统备份保留在用户可见文档目录中。 */
    private fun downloadsDir(): String {
        val docs = NSSearchPathForDirectoriesInDomains(
            NSDocumentDirectory,
            NSUserDomainMask,
            true,
        ).firstOrNull() as? String
        return (docs ?: NSHomeDirectory()) + "/downloads"
    }

    /**
     * 更新提示的「忽略此版本 / 上次检查时间」要跨进程留存：与 `store` 共用同一份
     * `NSUserDefaults` 域（键互不相交），在 `ensureStarted` 里赋值。
     */
    override var keyValueStore: KeyValueStore? = null
        private set

    private var started = false
}

/**
 * 创建 iOS 根视图控制器，供 Swift 宿主嵌入 Compose 界面。
 *
 * 调用时先初始化依赖并注入 [UiDeps]，再构建 Compose 根视图。
 */
fun MainViewController(): UIViewController {
    val deps = IosAppDeps()
    deps.ensureStarted()
    UiDepsHolder.init(deps)
    return ComposeUIViewController {
        DengYingTheme {
            DengYingNavHost()
        }
    }
}

package com.dengying.player.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.platform.SharedPrefsStore
import com.dengying.player.ui.UiDeps
import com.dengying.player.ui.UiDepsHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 应用容器，以显式手写装配向 UI 层提供 [UiDeps] 所需的长生命周期依赖，保持单向依赖边界。 */
class DengYingApp : Application(), UiDeps {

    /** 应用级协程作用域：只承载「不该阻塞首帧」的初始化与后台补齐 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 本地存储（收藏/历史/搜索历史/源覆盖层/分类缓存） */
    override lateinit var store: Store
        private set

    /** 更新提示状态使用的键值存储实例，与 [store] 共用同一偏好设置文件。 */
    override lateinit var keyValueStore: KeyValueStore
        private set

    /** 源接入聚合客户端（含健康表与分类缓存） */
    override lateinit var sources: SourceRepository
        private set

    /** 提供 [UiDeps] 的播放引擎宿主实现，直接委托给 [PlaybackEngineHolder] 以向 `:ui` 层隐藏具体引擎持有者。 */
    override val engineHost: com.dengying.player.player.PlayerEngineHost
        get() = com.dengying.player.playback.PlaybackEngineHolder

    /**
     * 提供 [UiDeps] 的组合投屏控制器，延迟初始化并合并 `DlnaCastController` 与 `GmsCastController` 两路通道。
     *
     * `GmsCastController` 依赖清单中登记的 `DengYingCastOptionsProvider`，Play 服务不可用时自动降级为 `isAvailable() == false`。
     */
    override val castController: com.dengying.player.playback.cast.CastController by lazy {
        com.dengying.player.playback.cast.CompositeCastController(
            linkedMapOf(
                "dlna" to com.dengying.player.playback.cast.dlna.DlnaCastController(this),
                "gms" to com.dengying.player.playback.cast.GmsCastController(this),
            ),
        )
    }

    /** 提供 [UiDeps] 的构建模式标识，由应用壳注入模块可见的 `BuildConfig.DEBUG`（Release 下恒为 `false`）。 */
    override val isDebug: Boolean
        get() = com.dengying.player.BuildConfig.DEBUG

    override val appVersionName: String
        get() = com.dengying.player.BuildConfig.VERSION_NAME

    override val appVersionCode: Long
        get() = com.dengying.player.BuildConfig.VERSION_CODE.toLong()

    /** 首页分页结果缓存实例，作为派生数据与用户资产隔离存储。 */
    override lateinit var pageCache: com.dengying.player.data.cache.PageCache
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        if (System.getProperty("http.maxConnections").isNullOrBlank()) {
            System.setProperty("http.maxConnections", "64")
        }
        runCatching {
            if (android.net.http.HttpResponseCache.getInstalled() == null) {
                android.net.http.HttpResponseCache.install(
                    java.io.File(cacheDir, "poster_http"),
                    32L * 1024L * 1024L,
                )
            }
        }

        com.dengying.player.player.PlaybackProbe.init(filesDir.absolutePath)
        com.dengying.player.data.download.DownloadStorage.init(
            java.io.File(filesDir, "downloads").absolutePath,
        )

        com.dengying.player.playback.PlaybackEngineHolder.init(this)
        com.dengying.player.playback.PlaybackSession.init(
            com.dengying.player.playback.PlaybackEngineHolder,
        )

        com.dengying.player.data.cache.MediaCacheHost.init(this)

        UiDepsHolder.init(this)

        val prefs = getSharedPreferences("hmvideo_store", Context.MODE_PRIVATE)
        keyValueStore = SharedPrefsStore(prefs)
        val kv = keyValueStore
        store = Store(kv)
        com.dengying.player.data.source.adapters.BttwoAuth.init(kv)
        com.dengying.player.ui.account.AhAuth.init(kv)
        com.dengying.player.ui.theme.ThemePrefs.init(kv)
        com.dengying.player.ui.prefs.PlaybackPrefs.init(kv)
        sources = SourceRepository()
        com.dengying.player.data.download.DownloadCenter.setUrlResolver(
            com.dengying.player.data.download.DownloadUrlResolver.create(sources),
        )
        com.dengying.player.data.download.DownloadCenter.init(kv)
        com.dengying.player.download.AndroidDownloadNotifier.createChannel(this)
        com.dengying.player.download.DownloadServiceController.init(this)
        pageCache = com.dengying.player.data.cache.PageCache(kv)

        pageCache.pruneExpired()

        sources.classCacheReader = {
            store.readClassCache().mapValues { com.dengying.player.data.source.SourceRepository.ClassCacheEntry(it.value.first, it.value.second) }
        }
        sources.classCacheWriter = { map ->
            store.writeClassCache(map.mapValues { it.value.classes to it.value.time })
        }

        appScope.launch {
            store.init()
            sources.override = store.getSourceOverride()
            android.util.Log.w("DY/App", "store ${store.storeState()} reason=${store.storeFailReason()}")
        }
    }

    /** 仅允许打开本仓库的 GitHub 或 Gitee Releases HTTPS 页面，在发起系统跳转前校验 scheme、host 与路径。 */
    override fun openExternalUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (uri.scheme != "https") return false
        val path = uri.path ?: return false
        val allowed = when (uri.host) {
            "github.com" -> {
                path == "/xiao-hans/DengYing/releases" ||
                    path.startsWith("/xiao-hans/DengYing/releases/")
            }
            "gitee.com" -> {
                path == "/han-xiaos-whisper/DengYing/releases" ||
                    path.startsWith("/han-xiaos-whisper/DengYing/releases/")
            }
            else -> false
        }
        if (!allowed) return false
        return runCatching {
            startActivity(
                Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    override fun copyText(text: String): Boolean {
        if (text.isBlank()) return false
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("DengYing 下载链接", text))
        return true
    }

    companion object {
        @Volatile
        private var instance: DengYingApp? = null

        /**
         * 获取已初始化的 [DengYingApp] 容器实例；若未完成初始化则抛出含具体配置提示的 [IllegalStateException]，以便调用方与网络异常区分。
         */
        fun get(): DengYingApp = instance ?: error(
            "DengYingApp 未初始化：AndroidManifest.xml 的 <application> 缺少 " +
                "android:name=\".DengYingApp\"，或应用进程被重建后尚未走完 onCreate"
        )
    }
}

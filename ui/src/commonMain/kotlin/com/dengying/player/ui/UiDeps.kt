package com.dengying.player.ui

import com.dengying.player.core.VideoItem
import com.dengying.player.data.cache.PageCache
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.platform.KeyValueStore
import com.dengying.player.player.PlayerEngineHost
import com.dengying.player.playback.cast.CastController
import com.dengying.player.ui.viewmodel.AltItem
import com.dengying.player.ui.viewmodel.LruCache

/** `:ui` 模块所需的应用级依赖契约，由各平台壳在启动时实现并注入，保持 `:app -> :ui -> :shared` 的单向依赖。 */
interface UiDeps {

    /** 源接入聚合客户端（含健康表与分类缓存） */
    val sources: SourceRepository

    /** 本地存储（收藏/历史/搜索历史/源覆盖层/分类缓存） */
    val store: Store

    /** 首页分页结果缓存。 */
    val pageCache: PageCache

    /** 播放引擎宿主（全局唯一引擎的计数与生命周期） */
    val engineHost: PlayerEngineHost

    /** 投屏控制通道；Android 端注入 GMS Cast 实现，其余平台使用空实现 `NoopCastController`。 */
    val castController: CastController

    /** 当前宿主包是否为 Debug 构建，由平台壳从各自构建配置注入。 */
    val isDebug: Boolean

    /** 当前应用版本名称，由平台壳从构建产物注入；为空字符串时跳过更新检查。 */
    val appVersionName: String
        get() = ""

    /** 当前应用 versionCode；与 [appVersionName] 同一来源，保留给后续版本策略使用。 */
    val appVersionCode: Long
        get() = 0L

    /** 用于持久化更新提示状态（上次检查时间与已忽略版本）的键值存储；为 `null` 时仅在当前进程内生效。 */
    val keyValueStore: KeyValueStore?
        get() = null

    /**
     * 打开外部 HTTPS 链接。返回 false 表示当前平台不支持或系统没有可用浏览器。
     *
     * 默认实现不打开任何东西；Android 壳会校验 host 后再交给系统浏览器。
     */
    fun openExternalUrl(url: String): Boolean = false

    /** 复制纯文本到系统剪贴板；返回是否成功。默认不支持的平台返回 false。 */
    fun copyText(text: String): Boolean = false

    /** 进程级跨源候选缓存，避免详情页销毁重建后重复发起多源聚合搜索。 */
    val altSourceCache: LruCache<String, List<AltItem>>
        get() = sharedAltSourceCache

    /** 进程级影片详情缓存（键为 `"源key/vodId"` 到 `[VideoItem]`），减少同一会话内的重复详情请求。 */
    val detailCache: LruCache<String, VideoItem>
        get() = sharedDetailCache

    companion object {
        private val sharedAltSourceCache = LruCache<String, List<AltItem>>(ALT_CACHE_MAX)
        private val sharedDetailCache = LruCache<String, VideoItem>(DETAIL_CACHE_MAX)

        /** 候选缓存最多记多少部片：一次会话里不太可能翻过这个数 */
        const val ALT_CACHE_MAX = 32

        /** 详情缓存条数：详情比候选小得多，多留一些 */
        const val DETAIL_CACHE_MAX = 64

        /** 生成 `[detailCache]` 使用的标准缓存键（`"源key/vodId"`），保证预取写入与详情页读取一致。 */
        fun detailCacheKey(source: String, vodId: Long): String = "$source/$vodId"
    }
}

/** `[UiDeps]` 的全局注册表，由平台壳在启动时注入一次以同时支持 Composable 与非 UI 装配代码读取。 */
object UiDepsHolder {

    @kotlin.concurrent.Volatile
    private var instance: UiDeps? = null

    /** 注入全局 `[UiDeps]` 实例；允许重复调用覆盖以支持进程重建与测试装配。 */
    fun init(deps: UiDeps) {
        instance = deps
    }

    /**
     * 获取已注入的 `[UiDeps]` 实例；Composable 中应优先使用 `[uiDeps]`。
     *
     * @throws IllegalStateException 平台壳尚未调用 `[init]` 注入依赖时抛出。
     */
    fun get(): UiDeps = instance ?: error(
        "UiDepsHolder.init(deps) 未被调用：平台壳必须在 Compose 内容设置前注入 UiDeps" +
            "（见 DengYingApp.onCreate → UiDepsHolder.init(this)）",
    )

    /** 仅供测试：清空注入状态，避免用例之间互相污染 */
    fun resetForTest() {
        instance = null
    }
}

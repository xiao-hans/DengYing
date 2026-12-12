package com.dengying.player.data.cache

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.dengying.player.platform.Log
import java.io.File

/**
 * [MediaCacheHost] 的 Android 实现，作为 Media3 `SimpleCache` 的唯一构造点与进程级单例。
 *
 * 需在启动时通过 [init] 注入 Application 上下文，未初始化即访问将抛出 `IllegalStateException`。
 * `SimpleCache` 构造会同步阻塞加载索引且独占目录，因此必须在 IO 线程懒初始化并使用独立子目录，同时传入 `DatabaseProvider` 以使用数据库索引支持并发读写。
 */
@OptIn(UnstableApi::class)
actual object MediaCacheHost {

    private const val TAG = "DY/MediaCache"

    actual val supported: Boolean = true

    /** 缓存子目录名（独立于其他文件，见约束 3） */
    private const val DIR_NAME = "media_cache"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var instance: SimpleCache? = null

    @Volatile
    private var failed = false

    private val lock = Any()

    /**
     * 注入 Application 上下文，必须在首次调用 [getOrCreate] 前完成。
     *
     * 重复调用为幂等操作，仅更新上下文引用而不影响已创建的缓存实例。
     */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun requireContext(): Context = appContext ?: error(
        "MediaCacheHost.init(context) 未被调用：平台壳必须在取缓存实例前注入上下文" +
            "（见 DengYingApp.onCreate）"
    )

    actual fun getOrCreate(): Any? {
        if (failed) return null
        instance?.let { return it }
        synchronized(lock) {
            instance?.let { return it }
            if (failed) return null
            return try {
                val ctx = requireContext()
                val dir = File(ctx.cacheDir, DIR_NAME)
                if (!dir.exists()) dir.mkdirs()
                val cache = SimpleCache(
                    dir,
                    LeastRecentlyUsedCacheEvictor(MediaCache.LIMIT_MB * 1024 * 1024),
                    StandaloneDatabaseProvider(ctx),
                )
                instance = cache
                Log.w(TAG, "media cache ready, limit=${MediaCache.LIMIT_MB}MB")
                cache
            } catch (e: Exception) {
                failed = true
                Log.w(TAG, "media cache init failed, fallback to no-cache: ${e.message}")
                null
            }
        }
    }

    actual fun isReady(): Boolean = instance != null

    actual fun hasFailed(): Boolean = failed

    actual fun sizeBytes(): Long = instance?.cacheSpace ?: 0L

    actual fun clear() {
        synchronized(lock) {
            try {
                instance?.release()
            } catch (e: Exception) {
                Log.w(TAG, "release failed: ${e.message}")
            }
            instance = null
            failed = false
            val ctx = appContext
            if (ctx != null) {
                val dir = File(ctx.cacheDir, DIR_NAME)
                try {
                    SimpleCache.delete(dir, StandaloneDatabaseProvider(ctx))
                } catch (e: Exception) {
                    Log.w(TAG, "delete failed: ${e.message}")
                }
            }
        }
    }
}

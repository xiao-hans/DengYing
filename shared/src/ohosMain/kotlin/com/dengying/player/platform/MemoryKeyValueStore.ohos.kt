package com.dengying.player.platform

/**
 * [KeyValueStore] 的线程安全内存降级实现，用于在文件存储初始化失败时保障应用可继续运行。
 *
 * 数据仅在当前进程生命周期内有效；`sync = true` 写入时返回 `false` 以如实反馈未持久化，`sync = false` 时返回 `true`。
 */
class MemoryKeyValueStore : KeyValueStore {

    private val lock = PlatformLock()
    private val props = HashMap<String, String>()

    override fun getString(key: String, defValue: String): String =
        lock.withLock { props[key] ?: defValue }

    override fun allKeys(): Set<String> = lock.withLock { props.keys.toSet() }

    override fun putString(key: String, value: String, sync: Boolean): Boolean =
        lock.withLock {
            props[key] = value
            !sync
        }

    override fun remove(key: String, sync: Boolean): Boolean =
        lock.withLock {
            props.remove(key)
            !sync
        }
}

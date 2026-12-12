package com.dengying.player.platform

import java.io.File
import java.util.Properties

/**
 * 基于单个 `Properties` 文件的 [KeyValueStore] JVM 实现，用于纯 JVM 单元测试。
 *
 * 首次访问将文件加载至内存以支持内存读；写入时均通过临时文件原子重命名同步落盘（`sync = false` 时按契约仅承诺已提交）。
 * 所有读写操作均通过 [PlatformLock] 保证线程安全。
 */
class FileKeyValueStore(private val file: File) : KeyValueStore {

    private val lock = PlatformLock()
    private var loaded = false
    private val props = Properties()

    private fun ensureLoaded() {
        if (loaded) return
        lock.withLock {
            if (loaded) return@withLock
            if (file.exists()) {
                runCatching { file.inputStream().use { props.load(it) } }
            }
            loaded = true
        }
    }

    override fun getString(key: String, defValue: String): String {
        ensureLoaded()
        return lock.withLock { props.getProperty(key) ?: defValue }
    }

    override fun allKeys(): Set<String> {
        ensureLoaded()
        return lock.withLock { props.stringPropertyNames().toSet() }
    }

    override fun putString(key: String, value: String, sync: Boolean): Boolean {
        ensureLoaded()
        return lock.withLock {
            props.setProperty(key, value)
            flush()
        }
    }

    override fun remove(key: String, sync: Boolean): Boolean {
        ensureLoaded()
        return lock.withLock {
            props.remove(key)
            flush()
        }
    }

    /** 调用方必须已持锁。写临时文件再重命名，避免半截文件被读到 */
    private fun flush(): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { props.store(it, null) }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }.isSuccess
}

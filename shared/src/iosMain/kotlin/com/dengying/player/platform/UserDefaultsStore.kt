package com.dengying.player.platform

import platform.Foundation.NSUserDefaults

/**
 * 基于 `NSUserDefaults` 实现的 [KeyValueStore]，提供沙盒内扁平键值存储。
 *
 * 读取直接访问内存缓存；`sync = true` 时调用 `synchronize()` 尝试立即落盘（现代 iOS 上其返回值恒为 `true`），`sync = false` 仅提交内存写入并返回 `true`。
 * `NSUserDefaults` 本身线程安全，无需额外加锁。
 *
 * @param defaults 底层 `NSUserDefaults` 实例，默认使用 `standardUserDefaults`。
 */
class UserDefaultsStore(
    private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : KeyValueStore {

    override fun getString(key: String, defValue: String): String =
        defaults.stringForKey(key) ?: defValue

    /**
     * 返回存储中的所有键名集合。
     *
     * 通过 `dictionaryRepresentation()` 读取真实存储键，结果中可能包含 `NSRegistrationDomain` 注册域的键。
     */
    override fun allKeys(): Set<String> =
        defaults.dictionaryRepresentation().keys
            .mapNotNull { it as? String }
            .toSet()

    override fun putString(key: String, value: String, sync: Boolean): Boolean {
        defaults.setObject(value, forKey = key)
        if (!sync) return true
        return runCatching { defaults.synchronize() }.getOrDefault(false)
    }

    override fun remove(key: String, sync: Boolean): Boolean {
        defaults.removeObjectForKey(key)
        if (!sync) return true
        return runCatching { defaults.synchronize() }.getOrDefault(false)
    }
}

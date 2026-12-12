package com.dengying.player.platform

import android.content.SharedPreferences

/**
 * 基于 `SharedPreferences` 的 [KeyValueStore] Android 实现。
 *
 * 读取操作直接访问内存缓存；写入与删除按同步标志分别委托给一次性的 `Editor.commit()`（同步返回落盘结果）或 `Editor.apply()`（异步排队并固定返回 `true`，不保证已落盘）。
 */
class SharedPrefsStore(private val prefs: SharedPreferences) : KeyValueStore {

    override fun getString(key: String, defValue: String): String =
        prefs.getString(key, defValue) ?: defValue

    override fun allKeys(): Set<String> = prefs.all.keys

    override fun putString(key: String, value: String, sync: Boolean): Boolean {
        val editor = prefs.edit().putString(key, value)
        return if (sync) editor.commit() else { editor.apply(); true }
    }

    override fun remove(key: String, sync: Boolean): Boolean {
        val editor = prefs.edit().remove(key)
        return if (sync) editor.commit() else { editor.apply(); true }
    }
}

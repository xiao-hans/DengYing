package com.dengying.player.platform

/**
 * 轻量键值存储接口，封装跨平台读写、键枚举与删除操作。
 *
 * 写删操作的 `sync` 参数为语义契约：`true` 必须同步落盘并返回真实结果，`false` 为异步提交且仅用于可重建的派生数据。
 */
interface KeyValueStore {

    /** 读字符串；键不存在时返回 [defValue] */
    fun getString(key: String, defValue: String): String

    /** 列出当前全部键（用于启动自检：`SharedPreferences` 不触盘，文件损坏要到读时才发现） */
    fun allKeys(): Set<String>

    /**
     * 写入字符串键值对。
     *
     * @param sync `true` 表示同步落盘（`commit` 语义），`false` 表示异步提交（`apply` 语义）
     * @return 同步模式下返回是否已落盘，异步模式下返回是否已提交写入队列
     */
    fun putString(key: String, value: String, sync: Boolean): Boolean

    /** 删键，[sync] 语义同 [putString] */
    fun remove(key: String, sync: Boolean): Boolean
}

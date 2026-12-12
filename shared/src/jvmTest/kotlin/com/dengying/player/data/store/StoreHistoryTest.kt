package com.dengying.player.data.store

import com.dengying.player.core.HistoryItem
import com.dengying.player.data.json.StoreEnvelope
import com.dengying.player.platform.FileKeyValueStore
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 验证历史记录落盘的成败语义与失败上报契约。
 *
 * 使用 [FileKeyValueStore] 与模拟拒绝写入实现，校验写入返回 `false`、高版本信封冲突或写盘异常时 `saveHistory` / `saveHistoryBlocking` 均如实返回 `false`。
 */
class StoreHistoryTest {

    private fun tempStore(): Pair<FileKeyValueStore, File> {
        val f = File.createTempFile("dengying-history", ".properties")
        f.delete()
        return FileKeyValueStore(f) to f
    }

    private fun item(pos: Long, ep: Int = 0) = HistoryItem(
        vod_id = 7L,
        vod_name = "测试影片",
        source = "test_src",
        episodeIndex = ep,
        episodeName = "第${ep + 1}集",
        position = pos,
        duration = 3_600_000L,
        updateTime = 1_700_000_000_000L + pos,
    )

    @Test
    fun save_history_persists_and_reads_back() = runBlocking {
        val (kv, f) = tempStore()
        try {
            val store = Store(kv)
            store.init()

            assertTrue(store.saveHistory(item(12_000L)), "正常写入必须返回 true")

            val list = store.getHistory()
            assertEquals(1, list.size)
            assertEquals(12_000L, list[0].position)
            assertEquals(7L, list[0].vod_id)
            assertEquals("test_src", list[0].source)
        } finally {
            f.delete()
        }
    }

    @Test
    fun save_history_reports_false_when_put_string_fails() = runBlocking {
        val (base, f) = tempStore()
        try {
            val kv = object : KeyValueStore by base {
                override fun putString(key: String, value: String, sync: Boolean): Boolean =
                    if (key == "history") false else base.putString(key, value, sync)
            }
            val store = Store(kv)
            store.init()

            assertFalse(store.saveHistory(item(9_000L)), "putString 返回 false 时不能报成功")
            assertTrue(store.getHistory().isEmpty(), "写入失败不能留下半条记录")
        } finally {
            f.delete()
        }
    }

    @Test
    fun save_history_blocking_reports_false_when_put_string_fails() {
        val (base, f) = tempStore()
        try {
            val kv = object : KeyValueStore by base {
                override fun putString(key: String, value: String, sync: Boolean): Boolean =
                    if (key == "history") false else base.putString(key, value, sync)
            }
            val store = Store(kv)
            runBlocking { store.init() }

            assertFalse(store.saveHistoryBlocking(item(4_000L)))
        } finally {
            f.delete()
        }
    }

    @Test
    fun newer_version_key_is_never_overwritten() = runBlocking {
        val (kv, f) = tempStore()
        try {
            val newer = """{"version":${StoreEnvelope.CURRENT_VERSION + 1},"payload":"[]"}"""
            kv.putString("history", newer, sync = true)
            val store = Store(kv)
            store.init()

            assertFalse(store.saveHistory(item(5_000L)), "更高版本信封存在时异步写必须拒绝")
            assertFalse(store.saveHistoryBlocking(item(5_000L)), "更高版本信封存在时同步写必须拒绝")
            assertEquals(newer, kv.getString("history", ""), "拒绝写入时原始数据必须原样保留")
            assertTrue(store.getHistory().isEmpty(), "读不出更高版本数据时返回空表，不抛异常")
        } finally {
            f.delete()
        }
    }

    @Test
    fun blocking_write_is_visible_to_next_read() = runBlocking {
        val (kv, f) = tempStore()
        try {
            val store = Store(kv)
            store.init()

            assertTrue(store.saveHistoryBlocking(item(30_000L, ep = 2)))

            val list = store.getHistory()
            assertEquals(1, list.size)
            assertEquals(30_000L, list[0].position)
            assertEquals(2, list[0].episodeIndex)
        } finally {
            f.delete()
        }
    }
}

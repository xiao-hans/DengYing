package com.dengying.player.data.store

import com.dengying.player.core.HistoryItem
import com.dengying.player.data.json.StoreEnvelope
import com.dengying.player.platform.FileKeyValueStore
import com.dengying.player.platform.KeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun concurrent_save_history_preserves_both_episodes() = runBlocking {
        val (base, f) = tempStore()
        try {
            val readCount = AtomicInteger(0)
            val firstEnteredRead = CountDownLatch(1)
            val bothRead = CountDownLatch(2)
            val kv = object : KeyValueStore by base {
                override fun getString(key: String, defValue: String): String {
                    val v = base.getString(key, defValue)
                    if (key == "history") {
                        val n = readCount.incrementAndGet()
                        if (n == 1) {
                            firstEnteredRead.countDown()
                            bothRead.countDown()
                            bothRead.await(150, TimeUnit.MILLISECONDS)
                        } else if (n == 2) {
                            bothRead.countDown()
                        }
                    }
                    return v
                }
            }
            val store = Store(kv)
            store.init()

            val first = async(Dispatchers.IO) { store.saveHistory(item(10_000L, ep = 0)) }
            assertTrue(firstEnteredRead.await(2, TimeUnit.SECONDS))
            val second = async(Dispatchers.IO) { store.saveHistory(item(20_000L, ep = 1)) }

            assertTrue(first.await())
            assertTrue(second.await())

            val episodes = store.getHistory().map { it.episodeIndex }.toSet()
            assertEquals(setOf(0, 1), episodes, "并发保存不同集不能互相覆盖丢失")
        } finally {
            f.delete()
        }
    }

    @Test
    fun concurrent_save_history_and_blocking_preserves_both_episodes() = runBlocking {
        val (base, f) = tempStore()
        try {
            val readCount = AtomicInteger(0)
            val firstEnteredRead = CountDownLatch(1)
            val bothRead = CountDownLatch(2)
            val kv = object : KeyValueStore by base {
                override fun getString(key: String, defValue: String): String {
                    val v = base.getString(key, defValue)
                    if (key == "history") {
                        val n = readCount.incrementAndGet()
                        if (n == 1) {
                            firstEnteredRead.countDown()
                            bothRead.countDown()
                            bothRead.await(150, TimeUnit.MILLISECONDS)
                        } else if (n == 2) {
                            bothRead.countDown()
                        }
                    }
                    return v
                }
            }
            val store = Store(kv)
            store.init()

            val asyncWrite = async(Dispatchers.IO) { store.saveHistory(item(15_000L, ep = 0)) }
            assertTrue(firstEnteredRead.await(2, TimeUnit.SECONDS))
            val blockingWrite = async(Dispatchers.IO) { store.saveHistoryBlocking(item(25_000L, ep = 1)) }

            assertTrue(asyncWrite.await())
            assertTrue(blockingWrite.await())

            val episodes = store.getHistory().map { it.episodeIndex }.toSet()
            assertEquals(setOf(0, 1), episodes, "异步与同步历史写入并发时必须串行，不能丢失记录")
        } finally {
            f.delete()
        }
    }

    @Test
    fun clear_history_serializes_with_in_flight_save_history() = runBlocking {
        val (base, f) = tempStore()
        try {
            val readCount = AtomicInteger(0)
            val firstEnteredRead = CountDownLatch(1)
            val clearEnteredWrite = CountDownLatch(1)
            val kv = object : KeyValueStore by base {
                override fun getString(key: String, defValue: String): String {
                    val v = base.getString(key, defValue)
                    if (key == "history" && readCount.incrementAndGet() == 1) {
                        firstEnteredRead.countDown()
                        clearEnteredWrite.await(150, TimeUnit.MILLISECONDS)
                    }
                    return v
                }

                override fun putString(key: String, value: String, sync: Boolean): Boolean {
                    val ok = base.putString(key, value, sync)
                    if (key == "history" && value.contains("\"payload\":\"[]\"")) {
                        clearEnteredWrite.countDown()
                    }
                    return ok
                }
            }
            val store = Store(kv)
            store.init()

            val save = async(Dispatchers.IO) { store.saveHistory(item(10_000L, ep = 0)) }
            assertTrue(firstEnteredRead.await(2, TimeUnit.SECONDS))
            val clear = async(Dispatchers.IO) { store.clearHistory() }

            assertTrue(save.await())
            assertTrue(clear.await())
            assertTrue(store.getHistory().isEmpty(), "save 开始后再触发 clear，最终必须为空，不能被旧 save 写回")
        } finally {
            f.delete()
        }
    }
}

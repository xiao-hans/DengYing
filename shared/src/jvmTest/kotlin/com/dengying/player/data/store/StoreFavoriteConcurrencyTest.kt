package com.dengying.player.data.store

import com.dengying.player.core.FavoriteItem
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
import kotlin.test.assertTrue

/** 校验收藏增删与 toggle 并发读写不会互相覆盖丢失（RISK-11）。 */
class StoreFavoriteConcurrencyTest {

    private fun tempStore(): Pair<FileKeyValueStore, File> {
        val f = File.createTempFile("dengying-fav", ".properties")
        f.delete()
        return FileKeyValueStore(f) to f
    }

    private fun fav(id: Long) = FavoriteItem(
        vod_id = id,
        vod_name = "影片$id",
        vod_pic = "",
        source = "test_src",
        addTime = 1_700_000_000_000L + id,
        vod_uri = "",
    )

    @Test
    fun concurrent_add_favorite_preserves_both_items() = runBlocking {
        val (base, f) = tempStore()
        try {
            val readCount = AtomicInteger(0)
            val firstEntered = CountDownLatch(1)
            val bothRead = CountDownLatch(2)
            val kv = object : KeyValueStore by base {
                override fun getString(key: String, defValue: String): String {
                    val v = base.getString(key, defValue)
                    if (key == "favorites") {
                        val n = readCount.incrementAndGet()
                        if (n == 1) {
                            firstEntered.countDown()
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

            val first = async(Dispatchers.IO) { store.addFavorite(fav(1L)) }
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            val second = async(Dispatchers.IO) { store.addFavorite(fav(2L)) }

            assertTrue(first.await())
            assertTrue(second.await())

            val ids = store.getFavorites().map { it.vod_id }.toSet()
            assertEquals(setOf(1L, 2L), ids, "并发收藏两部影片不能互相覆盖丢失")
        } finally {
            f.delete()
        }
    }

    @Test
    fun concurrent_toggle_favorite_serializes_atomically() = runBlocking {
        val (base, f) = tempStore()
        try {
            val readCount = AtomicInteger(0)
            val firstEntered = CountDownLatch(1)
            val bothRead = CountDownLatch(2)
            val kv = object : KeyValueStore by base {
                override fun getString(key: String, defValue: String): String {
                    val v = base.getString(key, defValue)
                    if (key == "favorites") {
                        val n = readCount.incrementAndGet()
                        if (n == 1) {
                            firstEntered.countDown()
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

            val target = fav(99L)
            val first = async(Dispatchers.IO) { store.toggleFavorite(target) }
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            val second = async(Dispatchers.IO) { store.toggleFavorite(target) }

            assertTrue(first.await())
            assertTrue(second.await())
            assertTrue(store.getFavorites().isEmpty(), "对同一条目连续两次 toggle 必须严格成对抵消，最终不在收藏中")
        } finally {
            f.delete()
        }
    }
}

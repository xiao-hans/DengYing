package com.dengying.player.ui.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 验证 `LruCache` 按最近访问顺序淘汰条目的语义（命中后刷新访问次序，而非先进先出）。 */
class LruCacheTest {

    @Test
    fun `未超限时不淘汰`() {
        val c = LruCache<String, String>(3)
        c.put("a", "1")
        c.put("b", "2")
        assertEquals(listOf("a", "b"), c.keysInOrder())
        assertEquals(2, c.size)
    }

    @Test
    fun `超限时淘汰最久未用`() {
        val c = LruCache<String, String>(2)
        c.put("a", "1")
        c.put("b", "2")
        c.put("c", "3")

        assertEquals(listOf("b", "c"), c.keysInOrder(), "a 是最久未用，应被淘汰")
        assertNull(c.get("a"))
    }

    @Test
    fun `命中会刷新访问序——这是 LRU 与 FIFO 的分界`() {
        val c = LruCache<String, String>(2)
        c.put("a", "1")
        c.put("b", "2")

        assertEquals("1", c.get("a"))
        assertEquals(listOf("b", "a"), c.keysInOrder())

        c.put("c", "3")
        assertEquals("1", c.get("a"), "刚用过的 a 不该被淘汰")
        assertNull(c.get("b"), "b 才是最久未用的")
    }

    @Test
    fun `反复命中常看的键不会被淘汰`() {
        val c = LruCache<String, String>(2)
        c.put("hot", "H")
        c.put("cold", "C")

        repeat(5) { c.get("hot") }
        c.put("new", "N")

        assertEquals("H", c.get("hot"), "常看的片不该只因看得早而被淘汰")
        assertNull(c.get("cold"))
    }

    @Test
    fun `同键重写只改值并刷新到表尾`() {
        val c = LruCache<String, String>(2)
        c.put("a", "1")
        c.put("b", "2")
        c.put("a", "1-new")

        assertEquals(listOf("b", "a"), c.keysInOrder(), "重写按更新处理，不占新位置但刷新表尾")
        assertEquals("1-new", c.get("a"))
        assertEquals(2, c.size)
    }

    @Test
    fun `未命中不改变顺序`() {
        val c = LruCache<String, String>(3)
        c.put("a", "1")
        c.put("b", "2")

        assertNull(c.get("missing"))
        assertEquals(listOf("a", "b"), c.keysInOrder())
    }

    @Test
    fun `容量为正才允许构造`() {
        assertFailsWith<IllegalArgumentException> { LruCache<String, String>(0) }
        assertFailsWith<IllegalArgumentException> { LruCache<String, String>(-1) }
    }

    @Test
    fun `连续写入远超容量时始终守住上限`() {
        val c = LruCache<Int, Int>(4)
        repeat(100) { c.put(it, it) }

        assertEquals(4, c.size)
        assertEquals(listOf(96, 97, 98, 99), c.keysInOrder())
    }
}

package com.dengying.player.data.source.adapters

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** 轻量级并发辅助工具，用于将两个请求并行发起并按入参顺序返回结果。 */
object Parallel {

    /** 两路并行，按入参顺序返回结果 */
    suspend fun get(
        a: Pair<String, suspend () -> String>,
        b: Pair<String, suspend () -> String>,
    ): List<String> = coroutineScope {
        val da = async { a.second() }
        val db = async { b.second() }
        listOf(da.await(), db.await())
    }

    /** 三路并行，按入参顺序返回结果 */
    suspend fun <T> all3(
        a: suspend () -> T,
        b: suspend () -> T,
        c: suspend () -> T,
    ): List<T> = coroutineScope {
        val da = async { a() }
        val db = async { b() }
        val dc = async { c() }
        listOf(da.await(), db.await(), dc.await())
    }
}

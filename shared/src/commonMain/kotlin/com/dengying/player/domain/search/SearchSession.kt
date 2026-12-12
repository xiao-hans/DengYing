package com.dengying.player.domain.search

/**
 * 搜索会话序号管理类，用于在异步搜索取消或换词时识别并丢弃过期响应。
 *
 * 配合保留旧结果直到新结果到达再整体替换的策略，避免搜索切换时界面出现结果闪烁。
 */
class SearchSession {

    private var seq: Int = 0
    private var running: Boolean = false
    private var cancelled: Boolean = false
    private var currentKeyword: String = ""

    /**
     * 开始新会话，返回其序号。
     *
     * 每次都递增——即使关键词相同也算新会话（用户可能想重试）。
     */
    fun begin(keyword: String): Int {
        seq++
        running = true
        cancelled = false
        currentKeyword = keyword.trim()
        return seq
    }

    /** 取消当前会话：递增序号以作废所有在途结果，结束运行状态，且允许同一关键词再次发起搜索。 */
    fun cancel(): Int {
        seq++
        running = false
        cancelled = true
        return seq
    }

    /** 当前序号 */
    fun current(): Int = seq

    /** 某个序号是否仍是当前会话 */
    fun isCurrent(token: Int): Boolean = token == seq

    /** 结束指定令牌对应的搜索会话；仅当令牌仍为当前会话时生效，防止旧会话的迟到回调错误清除运行状态。 */
    fun finish(token: Int): Boolean {
        if (token != seq) return false
        running = false
        return true
    }

    /** 是否有搜索在跑 */
    fun isRunning(): Boolean = running

    /** 当前会话的关键词 */
    fun keyword(): String = currentKeyword

    /** 判断是否应跳过本次搜索；当关键词为空白，或与当前未取消会话的关键词相同且已有对应结果时返回 `true`（换词与取消后重搜不跳过）。 */
    fun shouldSkip(keyword: String, hasResults: Boolean): Boolean {
        val kw = keyword.trim()
        if (kw.isEmpty()) return true
        if (cancelled) return false
        if (kw == currentKeyword && hasResults) return true
        return false
    }

    /** 判定返回的搜索结果是否应被采纳，需同时满足会话令牌有效且关键词与当前会话一致。 */
    fun shouldAdopt(token: Int, keyword: String): Boolean =
        isCurrent(token) && currentKeyword == keyword.trim()
}

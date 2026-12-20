package com.dengying.player.ui.viewmodel

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.core.CmsSources
import com.dengying.player.core.DiscoverItem
import com.dengying.player.core.VideoItem
import com.dengying.player.core.capsOf
import com.dengying.player.data.net.NetRequestGroup
import com.dengying.player.data.source.discover.DiscoverAdapter
import com.dengying.player.domain.page.ConcurrencyGate
import com.dengying.player.domain.page.PageBudget
import com.dengying.player.domain.search.SearchNotice
import com.dengying.player.domain.search.DiscoverRules
import com.dengying.player.domain.search.SearchSession
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 管理搜索页的多源聚合搜索与搜索历史状态。
 *
 * 通过会话序号隔离并发搜索结果，防止旧请求覆盖新词条；当并发预算耗尽导致结果不完整时向界面提示完成度状态。
 */
class SearchViewModel(
    private val repo: SourceRepository,
    private val store: Store,
    private val searchExecutor: (suspend (keyword: String, onPartial: (List<VideoItem>) -> Unit) -> PageBudget.Budgeted<VideoItem>)? = null,
) : ViewModel() {

    data class UiState(
        val keyword: String = "",
        /** 每次实际发起搜索递增，供页面复位列表滚动位置。 */
        val searchId: Int = 0,
        val results: List<VideoItem> = emptyList(),
        val searching: Boolean = false,
        val searched: Boolean = false,
        val tip: String = "",
        val totalSources: Int = 0,
        val hitSourceCount: Int = 0,
        val history: List<String> = emptyList(),
        val showClearConfirm: Boolean = false,
        /** 爱奇艺联想词（未搜索时的输入提示）。失败静默，见 [loadSuggest] */
        val suggest: List<DiscoverItem> = emptyList(),
    )

    var state by mutableStateOf(UiState())
        private set

    /** 搜索会话令牌，用于校验异步返回结果是否仍属于当前有效搜索。 */
    private val session = SearchSession()

    /** 当前 [UiState.results] 实际对应的搜索词，避免旧词结果被误当成新词结果。 */
    private var resultsKeyword: String = ""

    /** 当前进行中搜索在并发闸门中的分组标识，仅取消本会话排队请求。 */
    private var activeSearchGroup: String? = null

    private companion object {
        /** 联想防抖窗口：低于 250ms 挡不住连击，高于 400ms 用户会觉得「没反应」 */
        const val SUGGEST_DEBOUNCE_MS = 300L
    }

    /** 联想词的独立会话序号：与主搜索互不干扰（两者可同时在飞） */
    private val suggestSession = SearchSession()

    /** 联想请求的防抖：新输入到来时取消上一次的等待（语义见 [SuggestDebouncer]） */
    private val suggestDebounce = SuggestDebouncer(viewModelScope, SUGGEST_DEBOUNCE_MS)

    init {
        reloadHistory()
    }

    fun reloadHistory() {
        viewModelScope.launch {
            val history = store.getSearchHistory()
            state = state.copy(history = history)
        }
    }

    fun onKeywordChange(v: String) {
        state = state.copy(keyword = v)
    }

    /** 统计当前实际参与搜索的片源数量（含用户覆盖配置，口径与聚合层一致）。 */
    fun searchSourceCount(): Int = SearchNotice.countSearchable(
        CmsSources.ALL.map {
            SearchNotice.SearchableSource(enabled = repo.isSourceEnabled(it), capsSearch = capsOf(it).search)
        }
    )

    /**
     * 加载输入关键词对应的搜索联想词。
     *
     * 失败或无结果时静默处理且不展示联想区块，并沿用 [SearchSession] 防止旧词结果覆盖当前输入。
     */
    fun loadSuggest(keyword: String) {
        val kw = keyword.trim()
        if (kw.isEmpty()) {
            suggestDebounce.cancel()
            state = state.copy(suggest = emptyList())
            return
        }
        val token = suggestSession.begin(kw)
        suggestDebounce.submit {
            val feed = try {
                DiscoverAdapter.iqiyiSuggest(kw)
            } catch (e: Exception) {
                null
            }
            if (!suggestSession.shouldAdopt(token, state.keyword.trim())) return@submit
            state = state.copy(suggest = DiscoverRules.suggestItems(feed))
        }
    }

    fun doSearch() {
        val kw = state.keyword.trim()
        val hasResultsForKeyword = state.results.isNotEmpty() && resultsKeyword == kw
        if (session.shouldSkip(kw, hasResultsForKeyword)) {
            if (kw.isEmpty()) state = state.copy(tip = "请输入片名")
            return
        }

        val prevGroup = activeSearchGroup
        val token = session.begin(kw)
        val group = "search:$token"
        activeSearchGroup = group
        val count = searchSourceCount()
        state = state.copy(
            searchId = token,
            searching = true,
            searched = true,
            totalSources = count,
            hitSourceCount = 0,
            tip = SearchNotice.searchingText(count),
        )

        if (prevGroup != null) {
            viewModelScope.launch { ConcurrencyGate.outbound.cancelQueued(group = prevGroup) }
        }
        viewModelScope.launch { store.addSearchHistory(kw) }
        reloadHistory()

        viewModelScope.launch {
            try {
                val r = withContext(NetRequestGroup(group)) {
                    val onPartial: (List<VideoItem>) -> Unit = { partial ->
                        if (session.shouldAdopt(token, kw)) {
                            resultsKeyword = if (partial.isNotEmpty()) kw else ""
                            state = state.copy(
                                results = partial,
                                hitSourceCount = partial.mapNotNull { it._source }.distinct().size,
                            )
                        }
                    }
                    searchExecutor?.invoke(kw, onPartial)
                        ?: repo.searchAllBudgeted(
                            repo.allSources(), kw, com.dengying.player.platform.Clock.nowMs(), onPartial,
                        )
                }

                if (!session.shouldAdopt(token, kw)) return@launch

                resultsKeyword = if (r.items.isNotEmpty()) kw else ""
                state = state.copy(
                    results = r.items,
                    hitSourceCount = r.items.mapNotNull { it._source }.distinct().size,
                    tip = if (r.items.isEmpty()) SearchNotice.doneText(0, kw, count) else "",
                )
            } catch (e: Exception) {
                if (!session.shouldAdopt(token, kw)) return@launch
                resultsKeyword = ""
                state = state.copy(results = emptyList(), tip = "搜索失败，请检查网络")
            } finally {
                if (session.finish(token)) {
                    if (activeSearchGroup == group) activeSearchGroup = null
                    state = state.copy(searching = false)
                }
            }
        }
    }

    fun searchFromHistory(kw: String) {
        state = state.copy(keyword = kw)
        doSearch()
    }

    /**
     * 取消当前进行中的搜索请求。
     *
     * 推进 [SearchSession] 序号以作废在途结果，并仅丢弃当前搜索分组在并发闸门中排队等待的请求。
     */
    fun cancelSearch() {
        if (!state.searching) return
        val kw = state.keyword.trim()
        val groupToCancel = activeSearchGroup
        activeSearchGroup = null
        session.cancel()
        viewModelScope.launch {
            val dropped =
                if (groupToCancel != null) ConcurrencyGate.outbound.cancelQueued(group = groupToCancel) else 0
            val count = searchSourceCount()
            val hasResultsForKeyword = state.results.isNotEmpty() && resultsKeyword == kw
            state = state.copy(
                searching = false,
                tip = if (hasResultsForKeyword) "" else SearchNotice.doneText(0, kw, count),
            )
            com.dengying.player.platform.Log.w("DY/Search", "FR-207 cancelled, dropped=$dropped")
        }
    }

    fun onDeleteHistory(kw: String) {
        viewModelScope.launch {
            if (store.removeSearchHistory(kw)) {
                val history = store.getSearchHistory()
                state = state.copy(history = history)
            } else {
                state = state.copy(tip = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    /** 触发清空搜索历史的二次确认弹窗。 */
    fun requestClearHistory() {
        state = state.copy(showClearConfirm = true)
    }

    fun dismissClearHistory() {
        state = state.copy(showClearConfirm = false)
    }

    fun doClearHistory() {
        state = state.copy(showClearConfirm = false)
        viewModelScope.launch {
            if (store.clearSearchHistory()) {
                val history = store.getSearchHistory()
                state = state.copy(history = history)
            } else {
                state = state.copy(tip = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    fun consumeTip() {
        if (state.tip.isNotEmpty()) state = state.copy(tip = "")
    }
}

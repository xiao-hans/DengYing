package com.dengying.player.ui.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dengying.player.data.store.Store
import com.dengying.player.core.HistoryItem
import kotlinx.coroutines.launch

/**
 * 播放历史页面的 ViewModel，负责历史记录展示与续播入口调度。
 *
 * 因历史记录不缓存会过期的媒体直链，点击条目时将通过详情页拉取最新线路后自动跳转续播。
 */
class HistoryViewModel(
    private val store: Store,
) : ViewModel() {

    data class UiState(
        val list: List<HistoryItem> = emptyList(),
        val newerNotice: String = "",
        val tip: String = "",
        val showClearConfirm: Boolean = false,
        /** 首次读取尚未结束：空列表时不能直接说「暂无记录」 */
        val loading: Boolean = false,
        /** 读取失败：与「确无记录」区分，给可重试的提示 */
        val error: String = "",
    )

    var state by mutableStateOf(UiState())
        private set

    fun reload() {
        viewModelScope.launch {
            state = state.copy(loading = true, error = "")
            try {
                val list = store.getHistory()
                state = state.copy(
                    list = list,
                    newerNotice = store.newerVersionNotice(),
                    loading = false,
                )
            } catch (e: Exception) {
                state = state.copy(loading = false, error = "本地记录暂时读不出来，请稍后再试")
            }
        }
    }

    /** 请求清空播放历史，弹出确认对话框并在用户确认前不执行持久化写入。 */
    fun requestClear() {
        state = state.copy(showClearConfirm = true)
    }

    fun dismissClear() {
        state = state.copy(showClearConfirm = false)
    }

    /** 执行清空播放历史操作；若持久化写入失败，则保留原列表并向界面给出错误提示。 */
    fun doClear() {
        state = state.copy(showClearConfirm = false)
        viewModelScope.launch {
            if (store.clearHistory()) {
                reload()
            } else {
                state = state.copy(tip = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    fun consumeTip() {
        if (state.tip.isNotEmpty()) state = state.copy(tip = "")
    }
}

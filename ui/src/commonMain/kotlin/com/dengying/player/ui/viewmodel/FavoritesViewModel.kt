package com.dengying.player.ui.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dengying.player.data.store.Store
import com.dengying.player.core.FavoriteItem
import kotlinx.coroutines.launch

/**
 * 收藏页面的 ViewModel，负责收藏列表的读取与状态管理。
 *
 * 空状态严格区分「暂无收藏」与「存储数据版本高于当前应用版本」，防止高版本数据被误判为数据丢失。
 */
class FavoritesViewModel(
    private val store: Store,
) : ViewModel() {

    data class UiState(
        val list: List<FavoriteItem> = emptyList(),
        val newerNotice: String = "",
        val tip: String = "",
    )

    var state by mutableStateOf(UiState())
        private set

    fun reload() {
        viewModelScope.launch {
            state = state.copy(
                list = store.getFavorites(),
                newerNotice = store.newerVersionNotice(),
            )
        }
    }

    fun remove(item: FavoriteItem) {
        viewModelScope.launch {
            if (store.removeFavorite(item.vod_id, item.source)) {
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

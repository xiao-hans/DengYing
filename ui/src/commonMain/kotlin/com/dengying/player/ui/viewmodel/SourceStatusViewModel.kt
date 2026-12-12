package com.dengying.player.ui.viewmodel

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dengying.player.data.source.SourceRepository
import com.dengying.player.data.store.Store
import com.dengying.player.core.CmsSources
import com.dengying.player.domain.source.SourceHealthRules
import com.dengying.player.domain.source.SourceOverrideRules
import kotlinx.coroutines.launch

/**
 * 管理片源健康状态与手动启停配置页面状态。
 *
 * 列表包含全部已配置与已停用片源，展示健康状态、滚动评分、样本数与最近结果；异常片源优先置顶并标注仍会参与尝试，避免与停用状态混淆。
 */
class SourceStatusViewModel(
    private val repo: SourceRepository,
    private val store: Store,
) : ViewModel() {

    data class Row(
        val key: String,
        val displayName: String,
        val health: SourceHealthRules.Row,
        val enabled: Boolean,
        val changed: Boolean,
    )

    data class UiState(
        val rows: List<Row> = emptyList(),
        val fallbackAll: Boolean = false,
        val overridden: Int = 0,
        val tip: String = "",
    )

    var state by mutableStateOf(UiState())
        private set

    fun reload() {
        val healthRows = repo.allSourceHealthRows().associateBy { it.key }
        val override = store.getSourceOverride()
        val rows = CmsSources.ALL.map { src ->
            val h = healthRows[src.key] ?: SourceHealthRules.toRow(SourceHealthRules.newHealth(src.key))
            Row(
                key = src.key,
                displayName = src.name,
                health = h,
                enabled = repo.isSourceEnabled(src),
                changed = SourceOverrideRules.overrideOf(override, src.key) != null,
            )
        }
        state = state.copy(
            rows = rows,
            fallbackAll = repo.allSourcesSuspicious(),
            overridden = SourceOverrideRules.changedCount(override),
        )
    }

    /** 切换指定片源的启用状态并持久化保存。 */
    fun toggle(key: String) {
        val src = CmsSources.byKey(key) ?: return
        val next = !repo.isSourceEnabled(src)
        viewModelScope.launch {
            if (store.setSourceEnabled(key, next, src.enabled)) {
                repo.override = store.getSourceOverride()
                reload()
                state = state.copy(tip = if (next) "已启用 ${src.name}" else "已停用 ${src.name}")
            } else {
                state = state.copy(tip = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    /** 清空全部片源启停覆盖配置并恢复默认状态。 */
    fun restoreDefaults() {
        viewModelScope.launch {
            if (store.clearSourceOverride()) {
                repo.override = store.getSourceOverride()
                reload()
                state = state.copy(tip = "已恢复默认源清单")
            } else {
                state = state.copy(tip = "本地存储不可用，改动未保存；请重试")
            }
        }
    }

    fun consumeTip() {
        if (state.tip.isNotEmpty()) state = state.copy(tip = "")
    }
}

package com.dengying.player.domain.source

/**
 * 源启用状态的覆盖层规则（纯内存逻辑，无平台及序列化依赖）。
 *
 * 以编译期内置源清单为基线，仅存储与基线不同的用户启用或停用覆盖项；未覆盖的源直接沿用基线值，以便内置清单更新后自动继承新基线。
 */
object SourceOverrideRules {

    /** 用户对单个源的覆盖决定 */
    data class Override(
        /** 源标识 */
        val key: String,
        /** 用户设定的启用状态 */
        val enabled: Boolean,
        /** 设定时间（毫秒）。供"最近改过哪些源"的展示与排查 */
        val updatedAt: Long,
    )

    /** 覆盖层存储形状（落 preferences 的一个键） */
    data class Payload(val version: Int, val list: List<Override>)

    /** 覆盖层结构版本 */
    const val OVERRIDE_VERSION = 1

    /** 空覆盖层 */
    fun emptyPayload() = Payload(OVERRIDE_VERSION, emptyList())

    /** 覆盖层中查找某源的决定；未覆盖返回 null */
    fun overrideOf(payload: Payload, key: String): Override? =
        payload.list.firstOrNull { it.key == key }

    /**
     * 计算指定源的实际启用状态。
     *
     * @param payload 用户覆盖层配置
     * @param key 源标识
     * @param baselineEnabled 内置基线中的默认启用状态
     * @return 存在覆盖时返回覆盖值，否则返回 [baselineEnabled]
     */
    fun enabledOf(payload: Payload, key: String, baselineEnabled: Boolean): Boolean =
        overrideOf(payload, key)?.enabled ?: baselineEnabled

    /**
     * 更新指定源的启用覆盖状态；若目标状态与基线一致则移除对应覆盖项。
     *
     * @return 新的覆盖层实例（不修改入参）
     */
    fun setEnabled(
        payload: Payload,
        key: String,
        enabled: Boolean,
        baselineEnabled: Boolean,
        nowMs: Long,
    ): Payload {
        val list = payload.list.filterNot { it.key == key }.toMutableList()
        if (enabled != baselineEnabled) {
            list += Override(key, enabled, nowMs)
        }
        return Payload(payload.version, list)
    }

    /** 清空全部覆盖（「恢复默认」） */
    fun clearAll(payload: Payload) = Payload(payload.version, emptyList())

    /** 返回与内置基线存在差异的源数量，用于界面展示已修改项数。 */
    fun changedCount(payload: Payload): Int = payload.list.size

    /** 基线条目：源标识 + 它在**内置清单**里的启用状态 */
    data class Baseline(val key: String, val enabled: Boolean)

    /**
     * 应用覆盖层后的启用源数。
     *
     * 供状态提示使用（与 `SearchNotice.countSearchable` 的口径配合）。
     */
    fun effectiveEnabledCount(payload: Payload, baselines: List<Baseline>): Int =
        baselines.count { enabledOf(payload, it.key, it.enabled) }
}

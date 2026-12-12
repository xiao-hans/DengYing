package com.dengying.player.data.json

/**
 * 本地列表数据的版本信封编解码工具（纯函数），用于包装 `{version, payload}` 结构以隔离格式演进与损坏数据。
 *
 * 兼容无信封裸数组（视为 `version = 0`）与当前版本，高版本数据读取返回空集合并标记 `needsUpgrade` 且拒绝覆写，损坏数据由调用方隔离；内部通过 [JsonX] 编解码。
 */
object StoreEnvelope {

    /** 当前数据结构版本。新增字段或改变语义时递增。 */
    const val CURRENT_VERSION = 1

    /** 损坏数据的诊断键（保留原始串，避免无声清空） */
    const val KEY_CORRUPT = "store_corrupt"

    /** 空集合载荷 */
    const val EMPTY_PAYLOAD = "[]"

    /** 读判定结果种类 */
    enum class Kind { Ok, Corrupt, NeedsUpgrade }

    data class DecodeResult(
        /** 可用（含旧格式） / 损坏 / 由更高版本写入 */
        val kind: Kind,
        /** 解出的版本号；`Corrupt` 时为 -1 */
        val version: Int,
        /** 可用的 JSON 数组文本；不可用时为 `[]` */
        val payload: String,
        /** 存储版本高于当前版本（不可清空，需提示用户升级） */
        val needsUpgrade: Boolean,
    )

    /**
     * 将载荷 JSON 文本封装为带当前版本号的信封字符串。
     *
     * @param payloadJson 内层列表的 JSON 数组文本
     * @return 包含 `version` 与 `payload` 字段的信封 JSON 文本
     */
    fun encodePayload(payloadJson: String): String =
        JsonX.buildObject("version" to CURRENT_VERSION, "payload" to payloadJson).toString()

    /**
     * 读取：判定版本与可用性。
     *
     * 不抛异常——一切异常都归入 `Corrupt`，由调用方决定留痕与提示。
     */
    fun decodePayload(raw: String?): DecodeResult {
        if (raw.isNullOrEmpty()) {
            return DecodeResult(Kind.Ok, 0, EMPTY_PAYLOAD, false)
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return DecodeResult(Kind.Ok, 0, EMPTY_PAYLOAD, false)
        }

        if (trimmed.startsWith("[")) {
            return if (JsonX.parseArray(trimmed) != null) {
                DecodeResult(Kind.Ok, 0, trimmed, false)
            } else {
                corrupt()
            }
        }

        if (!trimmed.startsWith("{")) return corrupt()

        val obj = JsonX.parseObject(trimmed) ?: return corrupt()

        if (!JsonX.has(obj, "version")) return corrupt()
        if (JsonX.isNull(obj["version"])) return corrupt()
        val v = JsonX.int(obj, "version", Int.MIN_VALUE)
        if (v == Int.MIN_VALUE) return corrupt()

        if (v > CURRENT_VERSION) {
            return DecodeResult(Kind.NeedsUpgrade, v, EMPTY_PAYLOAD, true)
        }

        val body = obj["payload"]
        val text = if (JsonX.isString(body)) JsonX.textOf(body) else ""
        val inner = text.ifEmpty { EMPTY_PAYLOAD }

        if (JsonX.parseArray(inner) == null) return corrupt()
        return DecodeResult(Kind.Ok, v, inner, false)
    }

    private fun corrupt() = DecodeResult(Kind.Corrupt, -1, EMPTY_PAYLOAD, false)

    /**
     * 该键是否需要在下次写入时改写信封（惰性升级）。
     *
     * 仅旧格式（version < 当前）需要；损坏与更高版本都不改写。
     */
    fun needsLazyUpgrade(raw: String?): Boolean {
        val d = decodePayload(raw)
        return d.kind == Kind.Ok && d.version < CURRENT_VERSION
    }

    /**
     * 是否允许对该键整体重写。
     *
     * 更高版本写入的数据**拒绝**被旧结构覆盖，否则会抹掉用户数据。
     */
    fun canOverwrite(raw: String?): Boolean = decodePayload(raw).kind != Kind.NeedsUpgrade
}

package com.dengying.player.data.source

import com.dengying.player.data.json.JsonX
import com.dengying.player.domain.source.SourceOverrideRules

/**
 * 源覆盖层的跨平台 JSON 编解码器。
 * 基于 [JsonX] 实现覆盖层配置的序列化与解析，与 [SourceOverrideRules] 配合供存储层读写。
 */
object SourceOverrideCodec {

    /**
     * 校验并归一化外部传入的覆盖层数组 JSON 文本，丢弃损坏项并保留有效条目。
     * 入参对应 `StoreEnvelope` 版本信封解出的数组载荷。
     *
     * @param json 信封解出的数组 JSON 文本；空串或解析失败时返回空覆盖层
     */
    fun normalizePayload(json: String?): SourceOverrideRules.Payload {
        if (json.isNullOrEmpty()) return SourceOverrideRules.emptyPayload()

        val rawList = JsonX.parseArray(json) ?: return SourceOverrideRules.emptyPayload()

        val list = ArrayList<SourceOverrideRules.Override>(rawList.size)
        val seen = HashSet<String>()
        for (i in 0 until rawList.size) {
            val item = JsonX.optObjectAt(rawList, i) ?: continue

            val key: String = if (JsonX.isNull(item["key"])) "" else JsonX.str(item, "key", "")
            if (key.isEmpty()) continue

            val enabled = JsonX.bool(item, "enabled", false)

            val at: Long = if (JsonX.isNull(item["updatedAt"])) 0L else JsonX.long(item, "updatedAt", 0L)

            if (seen.contains(key)) {
                val idx = list.indexOfFirst { it.key == key }
                if (idx >= 0) list[idx] = SourceOverrideRules.Override(key, enabled, at)
                continue
            }
            seen.add(key)
            list += SourceOverrideRules.Override(key, enabled, at)
        }
        return SourceOverrideRules.Payload(SourceOverrideRules.OVERRIDE_VERSION, list)
    }

    /** 将覆盖层配置 [payload] 序列化为数组 JSON 文本，作为写入存储信封的载荷。 */
    fun toJson(payload: SourceOverrideRules.Payload): String {
        val arr = payload.list.map { o ->
            JsonX.buildObject(
                "key" to o.key,
                "enabled" to o.enabled,
                "updatedAt" to o.updatedAt,
            )
        }
        return JsonX.buildArray(arr).toString()
    }
}

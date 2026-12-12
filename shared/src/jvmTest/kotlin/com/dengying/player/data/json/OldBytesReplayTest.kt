package com.dengying.player.data.json

import com.dengying.player.data.source.SourceOverrideCodec
import com.dengying.player.data.source.adapters.Golden
import com.dengying.player.domain.source.SourceOverrideRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 持久化 JSON 数据兼容回放测试，验证基于 `kotlinx.serialization` 的实现能够正确解析由 `org.json` 生成的历史缓存与信封数据（主要存在键序差异）。
 */
class OldBytesReplayTest {

    @Test
    fun replay_old_favorites_envelope_decodes_to_inner_array() {
        val raw = Golden.text("old_favorites_envelope")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind, "旧版收藏信封必须判为 Ok")
        assertEquals(1, d.version, "版本号必须解出 1")
        assertFalse(d.needsUpgrade, "v1 是当前版本，不该要求升级")

        assertEquals(Golden.text("old_favorites_payload"), d.payload, "内层 payload 必须原样取出")
        assertTrue(d.payload.startsWith("["), "内层必须是数组形态")
    }

    @Test
    fun replay_old_history_envelope_decodes_to_inner_array() {
        val raw = Golden.text("old_history_envelope")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind)
        assertEquals(1, d.version)
        assertEquals(Golden.text("old_history_payload"), d.payload)
    }

    @Test
    fun replay_old_search_envelope_decodes_with_escaped_quotes() {
        val raw = Golden.text("old_search_envelope")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind)
        assertEquals(Golden.text("old_search_payload"), d.payload)

        val arr = JsonX.parseArray(d.payload) ?: error("内层必须能解析为数组")
        assertEquals(3, JsonX.len(arr))
        assertEquals("三体 \"黑暗森林\"", JsonX.textOf(arr[2]))
    }

    /** 验证分类缓存绕过 [StoreEnvelope] 信封层、直接按 JSON 对象读取历史缓存字节的行为。 */
    @Test
    fun replay_old_class_cache_bypasses_envelope() {
        val raw = Golden.text("old_class_payload")
        val obj = JsonX.parseObject(raw)
        assertNotNull(obj, "旧版分类缓存必须能按裸对象解析")

        assertEquals(1, JsonX.keys(obj).size, "只有一个源键")
        val src = JsonX.optObject(obj, "ah_wencai")
        assertNotNull(src, "源键下必须是对象")
        val arr = JsonX.optArray(src, "classes")
        assertNotNull(arr, "classes 必须是数组")
        assertEquals(2, JsonX.len(arr))
        assertEquals("电影", JsonX.str(JsonX.optObjectAt(arr, 0), "type_name", ""))
        assertEquals(1700000000999L, JsonX.long(src, "time", 0L))

        assertEquals(
            StoreEnvelope.Kind.Corrupt,
            StoreEnvelope.decodePayload(raw).kind,
            "对象内层不是信封合法形态 —— 说明分类缓存确实没走信封",
        )
    }

    @Test
    fun replay_old_override_envelope_decodes_to_inner_array() {
        val raw = Golden.text("old_override_envelope")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind)
        assertEquals(1, d.version)
        assertEquals(Golden.text("old_override_payload"), d.payload)
    }

    @Test
    fun replay_old_bare_array_is_accepted_as_v0() {
        val raw = Golden.text("old_bare_array")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind, "裸数组是 v0 形态，必须可读")
        assertEquals(0, d.version, "裸数组按 v0 处理")
        assertEquals(raw, d.payload, "裸数组原样作为 payload")

        assertFalse(d.needsUpgrade, "DecodeResult.needsUpgrade 字段只看 kind==NeedsUpgrade")
        assertTrue(StoreEnvelope.needsLazyUpgrade(raw), "v0 应触发惰性升级（独立方法判定）")
        assertTrue(StoreEnvelope.canOverwrite(raw), "v0 允许被覆盖写")
    }

    @Test
    fun replay_old_corrupt_envelope_is_corrupt_not_crash() {
        val raw = Golden.text("old_corrupt_envelope")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Corrupt, d.kind, "截断的信封必须判 Corrupt")
        assertEquals(-1, d.version, "Corrupt 的版本号约定为 -1")
        assertEquals(StoreEnvelope.EMPTY_PAYLOAD, d.payload, "Corrupt 时载荷回落空数组")
        assertFalse(d.needsUpgrade)
        assertTrue(StoreEnvelope.canOverwrite(raw), "Corrupt 允许覆盖（原始字节已先拷入诊断键）")
    }

    @Test
    fun replay_old_newer_envelope_needs_upgrade() {
        val raw = Golden.text("old_newer_envelope")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.NeedsUpgrade, d.kind, "v9 高于当前版本，必须判 NeedsUpgrade")
        assertEquals(9, d.version)
        assertEquals(StoreEnvelope.EMPTY_PAYLOAD, d.payload, "NeedsUpgrade 不得交出内层数据")
        assertTrue(d.needsUpgrade)
        assertFalse(StoreEnvelope.canOverwrite(raw), "更高版本数据禁止覆盖（否则降级会毁数据）")
    }

    /** 验证信封内 `payload` 字段非字符串时按容错策略回落为空载荷（`Ok + "[]"`），而非判定为数据损坏。 */
    @Test
    fun replay_payload_not_string_falls_back_to_empty() {
        val raw = Golden.text("old_payload_not_string")
        val d = StoreEnvelope.decodePayload(raw)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind, "payload 类型不符时按空载荷处理，不判 Corrupt")
        assertEquals(1, d.version)
        assertEquals(StoreEnvelope.EMPTY_PAYLOAD, d.payload, "载荷回落空数组")
        assertTrue(StoreEnvelope.canOverwrite(raw), "空载荷可被覆盖写")
    }

    @Test
    fun replay_version_not_number_is_corrupt() {
        val d = StoreEnvelope.decodePayload(Golden.text("old_version_not_number"))
        assertEquals(StoreEnvelope.Kind.Corrupt, d.kind, "version 取不到整数 -> Corrupt")
    }

    @Test
    fun replay_old_override_payload_normalizes_to_two_entries() {
        val p = SourceOverrideCodec.normalizePayload(Golden.text("old_override_payload"))

        assertEquals(SourceOverrideRules.OVERRIDE_VERSION, p.version, "覆盖层版本号必须保留")
        assertEquals(2, p.list.size, "旧字节里两条覆盖")
        assertEquals("ah_wencai", p.list[0].key)
        assertFalse(p.list[0].enabled, "ah_wencai 旧值 = 关闭")
        assertEquals(1700000001111L, p.list[0].updatedAt)
        assertEquals("ah_duboku", p.list[1].key)
        assertTrue(p.list[1].enabled, "ah_duboku 旧值 = 开启")
        assertEquals(1700000002222L, p.list[1].updatedAt)
    }

    @Test
    fun replay_old_override_payload_through_envelope() {
        val env = StoreEnvelope.decodePayload(Golden.text("old_override_envelope"))
        assertEquals(StoreEnvelope.Kind.Ok, env.kind)

        val p = SourceOverrideCodec.normalizePayload(env.payload)
        assertEquals(2, p.list.size)
        assertEquals("ah_wencai", p.list[0].key)
        assertFalse(p.list[0].enabled)
    }

    @Test
    fun new_envelope_roundtrips_through_decode() {
        val payload = Golden.text("old_favorites_payload")
        val encoded = StoreEnvelope.encodePayload(payload)
        val d = StoreEnvelope.decodePayload(encoded)

        assertEquals(StoreEnvelope.Kind.Ok, d.kind)
        assertEquals(1, d.version)
        assertEquals(payload, d.payload, "新写出的信封必须能原样读回内层")
    }

    @Test
    fun new_envelope_keys_are_in_insertion_order() {
        val encoded = StoreEnvelope.encodePayload("[]")
        assertTrue(
            encoded.startsWith("{\"version\":1,\"payload\":"),
            "新实现的键序为插入序（version, payload），旧实现是 HashMap 序；实际：$encoded",
        )
    }
}

package com.dengying.player.data.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 跨平台 JSON 取值工具，以 `org.json` 宽松取值语义封装 `kotlinx.serialization.json`。
 *
 * 所有取值函数对 `null` 及 [JsonNull] 安全且不抛异常；[parseObject] 与 [parseArray] 解析失败时统一返回 `null`。
 */
object JsonX {

    /** 共享 `Json` 解析配置，启用宽松语法与未知字段忽略以兼容源站响应，同时保留默认类型转换与严格尾逗号、注释校验。 */
    val json: Json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        coerceInputValues = false
    }

    /** 将 JSON 文本解析为 [JsonObject]；输入为空、格式无效或顶层非对象时返回 `null`，不抛异常。 */
    fun parseObject(text: String?): JsonObject? {
        if (text.isNullOrEmpty()) return null
        return try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    /** 将 JSON 文本解析为 [JsonArray]；输入为空、格式无效或顶层非数组时返回 `null`，不抛异常。 */
    fun parseArray(text: String?): JsonArray? {
        if (text.isNullOrEmpty()) return null
        return try {
            json.parseToJsonElement(text) as? JsonArray
        } catch (e: Exception) {
            null
        }
    }

    /** 将 JSON 文本解析为任意 [JsonElement]（支持对象或数组）；输入为空或解析失败时返回 `null`。 */
    fun parseAny(text: String?): JsonElement? {
        if (text.isNullOrEmpty()) return null
        return try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            null
        }
    }

    /** 是否为「可当作对象看」的元素；`null`/`JsonNull` 返回 `null` */
    fun obj(e: JsonElement?): JsonObject? = e as? JsonObject

    /** 是否为数组；其余返回 `null` */
    fun arr(e: JsonElement?): JsonArray? = e as? JsonArray

    /** 是否为 `null` 字面量（含 Kotlin `null`） */
    fun isNull(e: JsonElement?): Boolean = e == null || e is JsonNull

    /** 判断元素是否为字符串类型的 [JsonPrimitive]（区分于数字、布尔或复合结构）。 */
    fun isString(e: JsonElement?): Boolean =
        e is JsonPrimitive && e.isString

    /** 是否有该字段（`org.json` 的 `has`：字段存在即真，值可以是 null） */
    fun has(o: JsonObject?, key: String): Boolean = o?.containsKey(key) == true

    /** 数组长度（`org.json` 的 `length()`） */
    fun len(a: JsonArray?): Int = a?.size ?: 0

    /** `optJSONObject(key)`：不是对象就返回 `null` */
    fun optObject(o: JsonObject?, key: String): JsonObject? = o?.get(key) as? JsonObject

    /** `optJSONArray(key)`：不是数组就返回 `null` */
    fun optArray(o: JsonObject?, key: String): JsonArray? = o?.get(key) as? JsonArray

    /** `arr.optJSONObject(i)`：越界或元素不是对象返回null` */
    fun optObjectAt(a: JsonArray?, i: Int): JsonObject? {
        if (a == null || i < 0 || i >= a.size) return null
        return a[i] as? JsonObject
    }

    /** `arr.optJSONArray(i)` */
    fun optArrayAt(a: JsonArray?, i: Int): JsonArray? {
        if (a == null || i < 0 || i >= a.size) return null
        return a[i] as? JsonArray
    }

    /**
     * 按 `org.json` `optString` 语义读取字符串字段，不抛异常。
     *
     * 字段缺失或值为 `null` 字面量时返回 [fallback]，数字与布尔值转换为文本，对象与数组返回其 JSON 文本。
     */
    fun str(o: JsonObject?, key: String, fallback: String = ""): String {
        val e = o?.get(key) ?: return fallback
        return textOf(e, fallback)
    }

    /** `arr.optString(i)`越界返回 [fallback] */
    fun strAt(a: JsonArray?, i: Int, fallback: String = ""): String {
        if (a == null || i < 0 || i >= a.size) return fallback
        return textOf(a[i], fallback)
    }

    /**
     * 元素 → 文本，规则同 [str]。
     *
     * 注意这里****递归处理嵌套：对象/数组直接给 JSON 文本，与 `org.json` 一致。
     */
    fun textOf(e: JsonElement?, fallback: String = ""): String {
        if (e == null || e is JsonNull) return fallback
        return when (e) {
            is JsonPrimitive -> e.content
            else -> e.toString()
        }
    }

    /** 按 `org.json` `optInt` 语义读取整型字段，支持数字字符串及小数截断，布尔值与无法解析的值返回 [fallback]。 */
    fun int(o: JsonObject?, key: String, fallback: Int = 0): Int {
        val e = o?.get(key) ?: return fallback
        return intOf(e, fallback)
    }

    /** 元素 → Int，规则同 [int] */
    fun intOf(e: JsonElement?, fallback: Int = 0): Int {
        if (e == null || e is JsonNull) return fallback
        val p = e as? JsonPrimitive ?: return fallback
        p.longOrNull?.let { return it.toInt() }
        val d = p.doubleOrNull ?: p.content.trim().toDoubleOrNull() ?: return fallback
        return d.toInt()
    }

    /** 按 `org.json` `optLong` 语义读取长整型字段，规则与 [int] 一致但不做 32 位截断；无法解析时返回 [fallback]。 */
    fun long(o: JsonObject?, key: String, fallback: Long = 0L): Long {
        val e = o?.get(key) ?: return fallback
        return longOf(e, fallback)
    }

    /** 元素 → Long，规则同 [long] */
    fun longOf(e: JsonElement?, fallback: Long = 0L): Long {
        if (e == null || e is JsonNull) return fallback
        val p = e as? JsonPrimitive ?: return fallback
        p.longOrNull?.let { return it }
        val d = p.doubleOrNull ?: p.content.trim().toDoubleOrNull() ?: return fallback
        return d.toLong()
    }

    /** `optDouble(key)` */
    fun double(o: JsonObject?, key: String, fallback: Double = 0.0): Double {
        val e = o?.get(key) ?: return fallback
        return doubleOf(e, fallback)
    }

    /** 元素 → Double，规则同 [double] */
    fun doubleOf(e: JsonElement?, fallback: Double = 0.0): Double {
        if (e == null || e is JsonNull) return fallback
        val p = e as? JsonPrimitive ?: return fallback
        return p.doubleOrNull ?: p.content.trim().toDoubleOrNull() ?: fallback
    }

    /**
     * 按 `org.json` `optBoolean` 语义读取布尔字段，大小写不敏感匹配 `\"true\"` 与 `\"false\"`，其余情况返回 [fallback]。
     */
    fun bool(o: JsonObject?, key: String, fallback: Boolean = false): Boolean {
        val e = o?.get(key) ?: return fallback
        return boolOf(e, fallback)
    }

    /** 元素 → Boolean，规则同 [bool] */
    fun boolOf(e: JsonElement?, fallback: Boolean = false): Boolean {
        if (e == null || e is JsonNull) return fallback
        val p = e as? JsonPrimitive ?: return fallback
        p.booleanOrNull?.let { return it }
        return when (p.content.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> fallback
        }
    }

    /** 按顺序检查 [keys]，返回首个经 [str] 读取后的非空字符串，均缺失或为空时返回空串。 */
    fun firstStr(o: JsonObject?, vararg keys: String): String {
        for (k in keys) {
            val s = str(o, k, "")
            if (s.isNotEmpty()) return s
        }
        return ""
    }

    /** 「取第一个能解析成正数的数字字段」—— 用于 `vod_id ?: id` 这类兜底 */
    fun firstLong(o: JsonObject?, vararg keys: String): Long {
        for (k in keys) {
            val v = longOf(o?.get(k), 0L)
            if (v != 0L) return v
        }
        return 0L
    }

    /** 返回对象所有字段名的快照列表，输入为 `null` 时返回空列表，避免遍历时受底层变更影响。 */
    fun keys(o: JsonObject?): List<String> = o?.keys?.toList() ?: emptyList()

    /** 把 Kotlin 值包成 `JsonElement`；`null` 转 `JsonNull` */
    fun value(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is JsonElement -> v
        is String -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Int -> JsonPrimitive(v)
        is Long -> JsonPrimitive(v)
        is Double -> JsonPrimitive(v)
        is Float -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    /** 按顺序构造对象（保持插入顺序，便于稳定输出与快照比对） */
    fun buildObject(vararg pairs: Pair<String, Any?>): JsonObject {
        val m = LinkedHashMap<String, JsonElement>(pairs.size)
        for ((k, v) in pairs) m[k] = value(v)
        return JsonObject(m)
    }

    /** 构造数组 */
    fun buildArray(items: List<Any?>): JsonArray = JsonArray(items.map { value(it) })
}

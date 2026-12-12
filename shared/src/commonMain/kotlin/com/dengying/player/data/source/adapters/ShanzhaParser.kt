package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.source.crypto.Rsa
import kotlinx.serialization.json.JsonElement

/**
 * 山楂4k纯解析层，负责请求体构造、RSA 加密封装与多候选字段容错解析，不含 HTTP 调用。
 *
 * 从 `data.list`、`data.records`、`data.rows` 或顶层 `list` 依次回退提取列表，并通过 [JsonX.longOf] 与 [JsonX.textOf] 按候选优先级匹配首个有效字段。
 */
object ShanzhaParser {

    /** 组装搜索请求体：`{"condition":{"value":"<kw>"},"pageNum":1,"pageSize":40}` */
    fun searchBody(keyword: String): String = JsonX.buildObject(
        "condition" to JsonX.buildObject("value" to keyword),
        "pageNum" to 1,
        "pageSize" to 40,
    ).toString()

    /** 使用请求公钥对明文 JSON 进行 RSA-PKCS1 分块（117 字节）加密，并封装为 `{"key":"<Base64>"}` 请求体。 */
    fun encryptedBody(plainJson: String): String {
        val pem = Rsa.wrapPem(SourceSecrets.SHANZHA_REQUEST_PUBLIC_KEY, "PUBLIC KEY")
        val b64 = Rsa.encryptToBase64(pem, plainJson, 117)
        return JsonX.buildObject("key" to b64).toString()
    }

    /** 响应解密用的私钥 PEM（2048 位，256B 分块） */
    fun responseKeyPem(): String =
        Rsa.wrapPem(SourceSecrets.SHANZHA_RESPONSE_PRIVATE_KEY, "PRIVATE KEY")

    fun failed(
        source: CmsSource,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ) = FetchResult(outcome = outcome, page = 1, sourceName = source.name, err = err)

    /** 从候选元素中按顺序返回第一个大于 `0` 的长整型数值；值为 `0` 或非正数时继续向后匹配，全无匹配则返回 `0L`。 */
    private fun pickNumber(vararg candidates: JsonElement?): Long {
        for (c in candidates) {
            val n = JsonX.longOf(c, 0L)
            if (n > 0L) return n
        }
        return 0L
    }

    /** 取候选里第一个非空文本（`null` 与 `JsonNull` 都跳过） */
    private fun pickString(vararg candidates: JsonElement?): String {
        for (c in candidates) {
            if (JsonX.isNull(c)) continue
            val s = JsonX.textOf(c)
            if (s.isNotEmpty()) return s
        }
        return ""
    }

    /**
     * 解析搜索响应 JSON 为 [FetchResult]。
     *
     * 按 `data.list`、`data.records`、`data.rows`、顶层 `list` 的顺序提取列表；`total` 取自 `data.total`，缺失时回落为条目总数。
     */
    fun parseSearch(source: CmsSource, body: String?): FetchResult {
        val raw = JsonX.parseObject(body) ?: return failed(source, "响应非 JSON")

        val data = JsonX.optObject(raw, "data")
        val rows = JsonX.optArray(data, "list")
            ?: JsonX.optArray(data, "records")
            ?: JsonX.optArray(data, "rows")
            ?: JsonX.optArray(raw, "list")

        val items = ArrayList<VideoItem>(JsonX.len(rows))
        for (i in 0 until JsonX.len(rows)) {
            val row = JsonX.optObjectAt(rows, i) ?: continue
            val id = pickNumber(row["id"], row["vodId"], row["movieId"])
            val name = pickString(row["name"], row["vodName"], row["title"])
            if (id <= 0L || name.isEmpty()) continue
            items += VideoItem(
                vod_id = id,
                vod_name = name,
                vod_pic = pickString(row["pic"], row["cover"], row["vodPic"]),
                vod_remarks = pickString(row["remarks"], row["state"], row["score"]),
                _source = source.key,
            )
        }

        val outcome =
            if (items.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
        return FetchResult(
            outcome = outcome, items = items, page = 1, pageCount = 1,
            total = if (data != null) JsonX.int(data, "total", items.size) else items.size,
            sourceName = source.name,
        )
    }

    /** 从换链接口响应中提取字符串类型的 `url` 字段，非字符串或缺失时返回空字符串。 */
    fun playUrl(body: String?): String {
        val raw = JsonX.parseObject(body) ?: return ""
        val direct = raw["url"] ?: return ""
        return if (JsonX.isString(direct)) JsonX.textOf(direct) else ""
    }
}

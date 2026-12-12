package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.source.crypto.Aes
import com.dengying.player.data.source.crypto.Digest
import com.dengying.player.data.source.crypto.Rsa
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 瓜皮影视（WexGuaZi）纯逻辑层，负责 AES + RSA + MD5 三级签名加解密编排与响应解析。
 *
 * 请求侧依次执行 AES-128-CBC 加密生成 `request_key`、RSA 加密生成 `keys` 与 MD5 拼接签名；响应侧通过 RSA 解出会话密钥后再以 AES-CBC 解密业务 JSON，不包含任何网络或平台态逻辑。
 */
object GuapiParser {

    /** 响应里的 `code` 判定成功值（`resp_code` 缺失时也当成功，与 org.json 旧实现一致） */
    const val OK_CODE = 200

    /** 将业务 JSON 明文经 AES-128-CBC/PKCS7 加密并编码为大写 HEX（`request_key`），该大写串直接参与后续 MD5 签名。 */
    fun requestKey(bizJson: String): String {
        val encBytes = Aes.cbcEncrypt(
            "AES128",
            Digest.utf8Bytes(SourceSecrets.GUAPI_AES_KEY),
            Digest.utf8Bytes(SourceSecrets.GUAPI_AES_IV),
            Digest.utf8Bytes(bizJson),
        )
        return Digest.toHex(encBytes).uppercase()
    }

    /**
     * `keys` 字段：RSA(请求公钥, PKCS1) 加密 `{"iv":..,"key":..}` → Base64。
     *
     * 把 AES 的 key/iv 再用 RSA 包一层，是这类接口防止中间人直接拿到对称密钥的常见做法。
     */
    fun keysField(): String {
        val pem = Rsa.wrapPem(SourceSecrets.GUAPI_REQUEST_PUBLIC_KEY, "PUBLIC KEY")
        val inner = "{\"iv\":\"${SourceSecrets.GUAPI_AES_IV}\",\"key\":\"${SourceSecrets.GUAPI_AES_KEY}\"}"
        return Digest.base64Encode(Rsa.encrypt(pem, Digest.utf8Bytes(inner)))
    }

    /** 按协议固定字段顺序拼接签名原文；最终 `signature` 为 `MD5(core + secret)` 的大写 hex。 */
    fun signatureCore(
        tokenId: String,
        token: String,
        ts: String,
        requestKey: String,
        keys: String,
    ): String = "token_id=$tokenId,token=$token,phone_type=1," +
        "request_key=$requestKey,app_id=1,time=$ts,keys=$keys"

    /** `signature` = 大写 MD5(签名原文 + 密钥) */
    fun signature(core: String): String =
        Digest.md5Hex(core + SourceSecrets.GUAPI_SIGNATURE_SECRET).uppercase()

    /**
     * 解密加密响应信封：先以 RSA 私钥解出 `data.keys` 中的密钥与 IV，再通过 AES-CBC 解密 `data.response_key`。
     *
     * @param body 原始未解密的响应文本
     * @return 解密后的业务 JSON 文本；任一环节失败时返回 `""`（不抛异常）
     */
    fun decryptResponse(body: String): String {
        val resp = JsonX.parseObject(body) ?: return ""
        val d = JsonX.optObject(resp, "data") ?: return ""
        return decryptData(d)
    }

    /**
     * 剥离响应信封并提取业务明文 JSON，任一环节失败返回 `""` 且不抛异常。
     *
     * 处理四类结构：`code` 存在且不为 `200` 时直接返回 `""`；`data` 含密钥段时执行解密；`data` 无密钥段时序列化 `data`；无 `data` 但顶层含业务键时原样返回。
     */
    fun unwrapEnvelope(body: String): String {
        val env = JsonX.parseObject(body) ?: return ""
        if (JsonX.has(env, "code") && JsonX.int(env, "code", -1) != OK_CODE) return ""
        val d = JsonX.optObject(env, "data")
        if (d == null) {
            val plain = JsonX.has(env, "list") || JsonX.has(env, "vodInfo") ||
                JsonX.has(env, "url") || JsonX.has(env, "token")
            return if (plain) body else ""
        }
        val keys = JsonX.str(d, "keys", "")
        val responseKey = JsonX.str(d, "response_key", "")
        if (keys.isEmpty() || responseKey.isEmpty()) return d.toString()
        return decryptData(d)
    }

    /** 信封 `data` 对象 → 业务明文；无密钥段或解密失败为 `""` */
    private fun decryptData(d: kotlinx.serialization.json.JsonObject): String {
        val keys = JsonX.str(d, "keys", "")
        val responseKey = JsonX.str(d, "response_key", "")
        if (keys.isEmpty() || responseKey.isEmpty()) return ""

        val keyIvText = tryDecryptKeys(keys)
        if (keyIvText.isEmpty()) return ""
        val parsed = JsonX.parseObject(keyIvText) ?: return ""
        val key = JsonX.str(parsed, "key", "")
        val iv = JsonX.str(parsed, "iv", "")
        if (key.isEmpty() || iv.isEmpty()) return ""

        val cipherBytes = Aes.hexToBytesSafe(responseKey)
        if (cipherBytes.isEmpty()) return ""
        return try {
            Digest.utf8String(
                Aes.cbcDecrypt(
                    "AES128",
                    Digest.utf8Bytes(key),
                    Digest.utf8Bytes(iv),
                    cipherBytes,
                )
            )
        } catch (e: Exception) {
            ""
        }
    }

    /** `data.keys`（Base64 的 RSA 密文）→ 明文 `{"key":..,"iv":..}`；失败为 `""` */
    private fun tryDecryptKeys(keys: String): String {
        val privPem = Rsa.wrapPem(SourceSecrets.GUAPI_RESPONSE_PRIVATE_KEY, "PRIVATE KEY")
        return try {
            Digest.utf8String(Rsa.decrypt(privPem, Digest.base64DecodeBytes(keys)))
        } catch (e: Exception) {
            ""
        }
    }

    /** 将线路 `param` 串按 `k=v` 键值对平铺展开为全字符串值的 JSON 对象文本，丢弃不含 `=` 的片段。 */
    fun expandParam(param: String): String {
        val pairs = ArrayList<Pair<String, String>>()
        for (kv in param.split('&')) {
            if (kv.isEmpty()) continue
            val i = kv.indexOf('=')
            if (i <= 0) continue
            pairs += kv.substring(0, i) to kv.substring(i + 1)
        }
        return JsonX.buildObject(*pairs.toTypedArray()).toString()
    }

    fun failed(
        source: CmsSource,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ) = FetchResult(outcome = outcome, page = 1, sourceName = source.name, err = err)

    /**
     * 解析已解密的搜索业务 JSON。
     *
     * 通过 [idOf] 兼容数字、数字字符串与 `null` 三态的 `vod_id`，解析为 `0` 的无效条目将被跳过。
     */
    fun parseSearch(source: CmsSource, text: String): FetchResult {
        if (text.isEmpty()) return failed(source, "无响应或解密失败")
        val data = JsonX.parseObject(text)
            ?: return failed(source, "响应结构非预期", RequestOutcome.ParseFailed)

        val rows = JsonX.optArray(data, "list")
        val items = ArrayList<VideoItem>()
        if (rows != null) {
            for (i in 0 until JsonX.len(rows)) {
                val row = JsonX.optObjectAt(rows, i) ?: continue
                val id = idOf(row["vod_id"])
                if (id <= 0) continue
                items += VideoItem(
                    vod_id = id,
                    vod_name = JsonX.str(row, "vod_name", ""),
                    vod_pic = JsonX.str(row, "vod_pic", ""),
                    vod_remarks = JsonX.str(row, "vod_remarks", ""),
                    _source = source.key,
                )
            }
        }
        val outcome =
            if (items.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
        return FetchResult(
            outcome = outcome,
            items = items,
            page = 1,
            pageCount = 1,
            total = JsonX.int(data, "total", items.size),
            sourceName = source.name,
        )
    }

    /** `vod_id` 三态取值：`null`/缺失 → 0；数字 → `toLong()`；其它 → `toString().toLongOrNull() ?: 0` */
    fun idOf(e: JsonElement?): Long {
        if (e == null || JsonX.isNull(e)) return 0L
        val p = e as? JsonPrimitive
        if (p != null) {
            if (p.isString) return p.content.toLongOrNull() ?: 0L
            return p.content.toDoubleOrNull()?.toLong() ?: 0L
        }
        return JsonX.textOf(e, "").toLongOrNull() ?: 0L
    }

    /** 解析详情响应（**已解密**的业务 JSON）；失败为 `null` */
    fun parseDetail(source: CmsSource, text: String, vodId: Long): VideoItem? {
        if (text.isEmpty()) return null
        val parsed = JsonX.parseObject(text) ?: return null
        val vi = JsonX.optObject(parsed, "vodInfo") ?: parsed
        return VideoItem(
            vod_id = vodId,
            vod_name = JsonX.str(vi, "vod_name", "").ifEmpty { JsonX.str(vi, "vod_title", "") },
            vod_pic = JsonX.str(vi, "vod_pic", ""),
            vod_content = stripHtml(
                JsonX.str(vi, "vod_content", "").ifEmpty { JsonX.str(vi, "vod_use_content", "") }
            ),
            _source = source.key,
        )
    }

    /** 表示试看或锁定状态的不可播条目 `show_type` 值（此时 `param` 为空）。 */
    const val SHOW_TYPE_LOCKED = "2"

    /**
     * 将 `Vurl/show` 明文响应解析为详情条目，以清晰度键名作为线路名、`param` 作为分集令牌。
     *
     * 跳过 `show_type == "2"` 或 `param` 为空的条目，保留线路首次出现序与接口原始集序；无可用线路时返回 `null`。
     */
    fun parseVurl(
        source: CmsSource,
        text: String,
        vodId: Long,
        name: String,
        pic: String,
    ): VideoItem? {
        if (text.isEmpty()) return null
        val parsed = JsonX.parseObject(text) ?: return null
        val rows = JsonX.optArray(parsed, "list") ?: return null

        val lineNames = ArrayList<String>()
        val lineEps = LinkedHashMap<String, MutableList<String>>()
        for (i in 0 until JsonX.len(rows)) {
            val row = JsonX.optObjectAt(rows, i) ?: continue
            val title = JsonX.str(row, "title", "").ifEmpty { "第${i + 1}集" }
            val play = JsonX.optObject(row, "play") ?: continue
            for (k in play.keys) {
                val sd = JsonX.optObject(play, k) ?: continue
                if (JsonX.str(sd, "show_type", "") == SHOW_TYPE_LOCKED) continue
                val param = JsonX.str(sd, "param", "")
                if (param.isEmpty()) continue
                if (!lineEps.containsKey(k)) {
                    lineNames += k
                    lineEps[k] = ArrayList()
                }
                lineEps[k]!!.add("$title\$$param")
            }
        }
        if (lineNames.isEmpty()) return null
        return VideoItem(
            vod_id = vodId,
            vod_name = name,
            vod_pic = pic,
            vod_play_from = lineNames.joinToString("$$$"),
            vod_play_url = lineNames.map { (lineEps[it] ?: emptyList()).joinToString("#") }
                .joinToString("$$$"),
            _source = source.key,
        )
    }

    /** 解析换链响应（**已解密**的业务 JSON）：`{"url":..}`；失败为空结果 */
    fun parsePlay(text: String): PlayResolveResult {
        if (text.isEmpty()) return PlayResolveResult()
        val parsed = JsonX.parseObject(text) ?: return PlayResolveResult()
        return PlayResolveResult(url = JsonX.str(parsed, "url", ""), headers = "")
    }

    /** 简介去 HTML（与文才同形态：接口返回带标签的正文） */
    fun stripHtml(value: String): String = value
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]*>"), "")
        .replace(Regex("&nbsp;", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("&amp;", RegexOption.IGNORE_CASE), "&")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

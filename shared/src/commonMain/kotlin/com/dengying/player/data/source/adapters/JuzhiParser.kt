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
import com.dengying.player.data.source.crypto.Protobuf
import com.dengying.player.data.source.crypto.Rsa
import kotlin.random.Random

/**
 * 桔子（橘汁）纯协议层，不发起网络请求。
 *
 * 负责构造设备参数与 `publicParams` 请求头、编解码一级/二级公钥与业务加密信封（protobuf + AES + RSA），以及提取搜索、详情与换链响应字段。
 */
object JuzhiParser {

    private const val ALNUM =
        "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    /** 设备参数里的 `appName`（`URLEncoder.encode("橘汁","UTF-8")` 的固定结果）。 */
    private const val APP_NAME_ENCODED = "%E6%A9%98%E6%B1%81"

    /** `vApp` 常量，参与 RSA 签名。 */
    const val V_APP = "3023"

    /** 随机字母数字串（长度 n）。原实现用 `kotlin.random.Random`，跨平台可用。 */
    fun rnd(n: Int): String {
        val sb = StringBuilder(n)
        repeat(n) { sb.append(ALNUM[Random.nextInt(ALNUM.length)]) }
        return sb.toString()
    }

    /** 32 位小写十六进制 uuid（原实现同样用 Random，未用 `java.util.UUID`）。 */
    fun newUuid(): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder(32)
        repeat(32) { sb.append(hex[Random.nextInt(16)]) }
        return sb.toString()
    }

    /**
     * 按固定字段顺序手工拼接设备参数 JSON，以满足服务端按序验签要求。
     *
     * @param uuid 同时用于 `uuid`、`udid` 与 `androidID` 三个字段的设备标识
     */
    fun deviceParamsJson(
        ts: Long,
        randomStr: String,
        aesSign: String,
        sig: String,
        vApp: String,
        uuid: String,
    ): String = buildString(1400) {
        append("{\"country\":\"CN\"")
        append(",\"vName\":\"3.0.2.3\"")
        append(",\"cpuId\":\"MT6893Z%2FCZA\"")
        append(",\"young\":0")
        append(",\"facturer\":\"Xiaomi\"")
        append(",\"pkg\":\"com.mxj.wylcjbxyx\"")
        append(",\"uuid\":\"").append(uuid).append('"')
        append(",\"resolution\":\"1080x2272\"")
        append(",\"mac\":\"02%3A00%3A00%3A00%3A00\"")
        append(",\"abid\":\"397\"")
        append(",\"model\":\"M2102J20SG\"")
        append(",\"plat\":\"android\"")
        append(",\"udid\":\"").append(uuid).append('"')
        append(",\"dpi\":\"440\"")
        append(",\"net\":\"1\"")
        append(",\"lang\":\"zh\"")
        append(",\"brand\":\"Xiaomi\"")
        append(",\"density\":\"2.75\"")
        append(",\"appName\":\"").append(APP_NAME_ENCODED).append('"')
        append(",\"cpu\":\"arm64-v8a\"")
        append(",\"chid\":\"10000\"")
        append(",\"carrier\":\"%E8%81%94%E9%80%9A\"")
        append(",\"_vOsCode\":35")
        append(",\"vOs\":\"14\"")
        append(",\"v\":1")
        append(",\"tenantId\":\"\"")
        append(",\"vApp\":\"").append(vApp).append('"')
        append(",\"device\":0")
        append(",\"androidID\":\"").append(uuid).append('"')
        append(",\"timestamp\":").append(ts)
        append(",\"random_str\":\"").append(randomStr).append('"')
        append(",\"sig\":\"").append(sig).append('"')
        append(",\"sig2\":\"").append(aesSign.substring(0, 8)).append('"')
        append(",\"sig3\":\"").append(aesSign.substring(8)).append('"')
        append('}')
    }

    /**
     * 构造 v5 接口请求头，包含基于 [SourceSecrets.JUZHI_KEY_2] 的 `aesSign`、二级公钥 RSA 签名的 `sig` 及经 AES-128-CBC 加密的 `paramsData`。
     */
    fun v5Headers(
        secondLevelPublic: String,
        ts: Long,
        randomStr: String,
        uuid: String,
    ): Map<String, String> {
        val vApp = V_APP

        val aesSign = Digest.base64Encode(
            Aes.ecbEncrypt(
                "AES256",
                Digest.utf8Bytes(SourceSecrets.JUZHI_KEY_2),
                Digest.utf8Bytes("$ts$randomStr"),
            )
        )
        val pem = if (secondLevelPublic.startsWith("-----BEGIN")) {
            secondLevelPublic
        } else {
            Rsa.wrapPem(secondLevelPublic, "PUBLIC KEY")
        }
        val sig = Digest.base64Encode(
            Rsa.encrypt(pem, Digest.utf8Bytes("$ts$randomStr$vApp"))
        )
        val paramsJson = deviceParamsJson(ts, randomStr, aesSign, sig, vApp, uuid)
        val cbc = Aes.cbcEncrypt(
            "AES128",
            Digest.utf8Bytes(SourceSecrets.JUZHI_PUBLIC_PARAMS_KEY),
            Digest.utf8Bytes(SourceSecrets.JUZHI_PUBLIC_PARAMS_KEY),
            Digest.utf8Bytes(paramsJson),
        )
        return mapOf(
            "User-Agent" to SourceSecrets.JUZHI_UA,
            "Accept" to "application/x-protobuf",
            "Content-Type" to "application/x-protobuf",
            "publicParams" to JsonX.buildObject("paramsData" to Digest.toHex(cbc)).toString(),
        )
    }

    /**
     * 构造一级公钥请求体（`RSARequestProto`），其中 `f1` 为时间戳、`f2` 为 RSA 密文的 Base64 UTF-8 字节、`f3`/`f5` 为 16 位随机串、`f4` 为 `randomStr`。
     */
    fun zoneRequestBytes(ts: Long, randomStr: String): ByteArray {
        val w = Protobuf.Writer()
        w.varintField(1, ts)
        val pem = Rsa.wrapPem(SourceSecrets.JUZHI_PRIMARY_PUBLIC_KEY, "PUBLIC KEY")
        val sign = Rsa.encrypt(pem, Digest.utf8Bytes("$ts$randomStr"))
        w.bytesField(2, Digest.utf8Bytes(Digest.base64Encode(sign)))
        w.bytesField(3, Digest.utf8Bytes(rnd(16)))
        w.bytesField(4, Digest.utf8Bytes(randomStr))
        w.bytesField(5, Digest.utf8Bytes(rnd(16)))
        return w.toBytes()
    }

    /**
     * 解析 `zone` 响应中的二级公钥 PEM 主体。
     *
     * 校验 `ApiResult.f1 == 200` 后，按顺序拼接 `data` 内 `f2..f5` 文本（跳过 `f1`）；失败时返回空串且不抛异常。
     */
    fun zoneKeyOf(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val result = Protobuf.readFields(bytes)
        if (Protobuf.varintOf(result, 1) != 200L) return ""
        val parts = Protobuf.readFields(Protobuf.bytesOf(result, 3))
        val sb = StringBuilder()
        for (i in 2..5) {
            sb.append(Digest.utf8String(Protobuf.bytesOf(parts, i)))
        }
        return sb.toString()
    }

    /**
     * 构造业务加密请求体（`SecureRequestProto`）。
     *
     * 将非空字段以 `&` 拼接并追加 `ts` 后经 AES-256-ECB（[SourceSecrets.JUZHI_KEY_1]）加密，前置 `random8` 后按第 20 字符切分为 `f1` 与 `f2`。
     */
    fun requestBodyBytes(fields: Map<String, String>, ts: Long, random8: String): ByteArray {
        val pairs = fields.entries
            .filter { it.value.isNotEmpty() }
            .joinToString("&") { "${it.key}=${it.value}" }

        val encRaw = Aes.ecbEncrypt(
            "AES256",
            Digest.utf8Bytes(SourceSecrets.JUZHI_KEY_1),
            Digest.utf8Bytes(pairs + ts),
        )
        val encB64 = Digest.base64Encode(encRaw)
        val mixed = random8 + encB64

        val w = Protobuf.Writer()
        w.bytesField(1, Digest.utf8Bytes(mixed.substring(0, minOf(20, mixed.length))))
        w.bytesField(2, Digest.utf8Bytes(if (mixed.length > 20) mixed.substring(20) else ""))
        w.bytesField(3, Digest.utf8Bytes(rnd(20)))
        w.varintField(4, ts)
        w.bytesField(5, Digest.utf8Bytes(random8))
        return w.toBytes()
    }

    /**
     * 解析业务响应 `ApiResult`：f1 = code，f3 = data。
     *
     * code != 200 返回 null（调用方据此判断「二级公钥需轮换重试」）。
     */
    fun apiDataOf(bytes: ByteArray): ByteArray? {
        if (bytes.isEmpty()) return null
        val parsed = Protobuf.readFields(bytes)
        if (Protobuf.varintOf(parsed, 1) != 200L) return null
        return Protobuf.bytesOf(parsed, 3)
    }

    fun failed(
        source: CmsSource,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ): FetchResult = FetchResult(outcome = outcome, page = 1, sourceName = source.name, err = err)

    /** 剧集 id：真实响应里 DramaItem.f3 是 varint（规则误记为字符串），f3 取不到再按文本兜底。 */
    fun idOf(fields: List<Protobuf.Field>): Long {
        val n = Protobuf.varintOf(fields, 3)
        if (n > 0) return n
        val t = Protobuf.textOf(fields, 3)
        return t.trim().toLongOrNull() ?: 0L
    }

    /** 是否直接是媒体地址（决定详情里存原地址还是存 Base64 token）。 */
    fun isMediaUrl(v: String): Boolean =
        Regex("\\.(?:mp4|m3u8|flv|mkv|avi|ts|mov|mpd|m4a|wmv)(?:[?#].*)?$", RegexOption.IGNORE_CASE)
            .containsMatchIn(v)

    /** 按图片对象取封面：f1 优先，f2 兜底。 */
    fun picOf(coverBytes: ByteArray): String {
        if (coverBytes.isEmpty()) return ""
        val cover = Protobuf.readFields(coverBytes)
        return Protobuf.textOf(cover, 1).ifEmpty { Protobuf.textOf(cover, 2) }
    }

    /**
     * 解析搜索响应（`DramaSearchPage`）：`f1` 为 `Drama` 列表，提取 `f5` 名称、`f3` ID（varint）、`f2` 图片、`f13` 备注与 `f14` 状态码（`-1` 视为空）。
     */
    fun parseSearch(source: CmsSource, data: ByteArray): FetchResult {
        if (data.isEmpty()) return failed(source, "响应为空")
        val page = Protobuf.readFields(data)
        val items = ArrayList<VideoItem>()
        for (f in page) {
            if (f.fieldNo != 1 || f.wireType != 2) continue
            val it = Protobuf.readFields(f.bytes)
            val name = Protobuf.textOf(it, 5)
            val id = idOf(it)
            if (id <= 0 || name.isEmpty()) continue
            val pic = picOf(Protobuf.bytesOf(it, 2))
            items += VideoItem(
                vod_id = id,
                vod_name = name,
                vod_pic = pic,
                vod_remarks = "${Protobuf.textOf(it, 13)} ${Protobuf.varintOf(it, 14)}"
                    .replace("-1", "").trim(),
                _source = source.key,
            )
        }
        val outcome =
            if (items.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
        return FetchResult(
            outcome = outcome, items = items, page = 1, pageCount = 1,
            total = items.size, sourceName = source.name,
        )
    }

    /**
     * 解析详情响应（`Drama`）：提取 `f9` 名称、`f2` 图片、`f25` 演员、`f26` 备注、`f18` 年份、`f7`/`f6` 简介及 `f29` 分集列表。
     *
     * 线路以换链所需的机器标识 `Video.f9` 分组、展示名取 `f10`（缺失时回退 `f9`）；分集地址若非直链则编码为 Base64(`{"vodPlayFrom":f9,"playUrl":f4}`) 供播放时换链。
     */
    fun parseDetail(source: CmsSource, data: ByteArray, vodId: Long): VideoItem? {
        if (data.isEmpty()) return null
        val d = Protobuf.readFields(data)
        val name = Protobuf.textOf(d, 9)
        if (name.isEmpty()) return null
        val pic = picOf(Protobuf.bytesOf(d, 2))

        val lineNames = ArrayList<String>()
        val lineEps = ArrayList<MutableList<String>>()
        val lineIndex = HashMap<String, Int>()

        for (f in d) {
            if (f.fieldNo != 29 || f.wireType != 2) continue
            val v = Protobuf.readFields(f.bytes)
            val path = Protobuf.textOf(v, 4)
            if (path.isEmpty()) continue
            val srcId = Protobuf.textOf(v, 9)
            val srcCn = Protobuf.textOf(v, 10)
            val key = srcId.ifEmpty { srcCn }
            if (key.isEmpty()) continue

            var idx = lineIndex[key] ?: -1
            if (idx < 0) {
                idx = lineNames.size
                lineIndex[key] = idx
                lineNames += srcCn.ifEmpty { srcId }
                lineEps.add(ArrayList())
            }
            val title = Protobuf.textOf(v, 2).ifEmpty { Protobuf.textOf(v, 3) }
            val label = title.ifEmpty { "第${lineEps[idx].size + 1}集" }
            val token = if (isMediaUrl(path)) {
                path
            } else {
                Digest.base64Encode(
                    Digest.utf8Bytes(
                        JsonX.buildObject("vodPlayFrom" to key, "playUrl" to path).toString()
                    )
                )
            }
            lineEps[idx].add("$label\$$token")
        }

        val year = Protobuf.varintOf(d, 18)
        return VideoItem(
            vod_id = vodId,
            vod_name = name,
            vod_pic = pic,
            vod_actor = Protobuf.textOf(d, 25),
            vod_remarks = Protobuf.textOf(d, 26),
            vod_year = if (year > 0) "$year" else "",
            vod_content = Protobuf.textOf(d, 7).ifEmpty { Protobuf.textOf(d, 6) },
            vod_play_from = if (lineNames.isNotEmpty()) lineNames.joinToString("$$$") else "",
            vod_play_url = lineEps.joinToString("$$$") { it.joinToString("#") },
            _source = source.key,
        )
    }

    /** 换链 token 解码结果（[playUrl] / [vodPlayFrom] 均已套用调用方给的兜底值）。 */
    data class PlayParams(val playUrl: String, val vodPlayFrom: String)

    /**
     * 解码换链令牌中的 `playUrl` 与 `vodPlayFrom` 参数。
     *
     * 键缺失时分别回落到入参 `token` 与 `from`；若 `token` 不是合法的 Base64 JSON 则返回 `null`。
     */
    fun playParamsOf(token: String, from: String): PlayParams? {
        val raw = runCatching { Digest.base64DecodeString(token) }.getOrNull() ?: return null
        val o = JsonX.parseObject(raw) ?: return null
        return PlayParams(
            playUrl = JsonX.str(o, "playUrl", token),
            vodPlayFrom = JsonX.str(o, "vodPlayFrom", from),
        )
    }

    /**
     * 解析换链响应的 Protobuf 载荷（`f1` 为播放地址，`f6` 为自定义请求头列表，`f9` 为失败原因）。
     *
     * `f9` 非空时视为换链失败并返回空结果，避免将服务端回显的令牌当作有效播放地址。
     */
    fun parsePlay(data: ByteArray): PlayResolveResult {
        if (data.isEmpty()) return PlayResolveResult()
        val bean = Protobuf.readFields(data)
        val reason = Protobuf.textOf(bean, 9)
        if (reason.isNotEmpty()) return PlayResolveResult()

        val url = Protobuf.textOf(bean, 1)
        if (!url.startsWith("http")) return PlayResolveResult()

        val pairs = ArrayList<Pair<String, Any?>>()
        for (f in bean) {
            if (f.fieldNo != 6 || f.wireType != 2) continue
            val entry = Protobuf.readFields(f.bytes)
            val k = Protobuf.textOf(entry, 1)
            val v = Protobuf.textOf(entry, 2)
            if (k.isNotEmpty()) pairs += k to v
        }
        val headers = JsonX.buildObject(*pairs.toTypedArray()).toString()
        return PlayResolveResult(url = url, headers = headers)
    }
}

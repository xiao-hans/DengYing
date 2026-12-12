package com.dengying.player.data.source.adapters

import com.dengying.player.data.source.crypto.Digest
import com.dengying.player.platform.Hash
import com.dengying.player.platform.HashAlg
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 提供两个BT播放链的纯 Kotlin 签名与 URL 构造算法。
 *
 * 按固定规则计算 `k = Base64(userlink XOR "nbmovie2024secretkey")` 与 `s = HMAC-SHA256(key = v, msg = "$p:$t:$v")` 前 32 位小写 hex，并拼装 `/video/play` 请求路径；清晰度 `q` 仅将 `"4k"` 归一为 `"1"` 且不参与签名，`userlink` 缺失时回退为 `"0"`。
 */
object BttwoSign {

    /** 计算访问令牌 `k` 所用的循环异或密钥。 */
    private const val XOR_KEY = "nbmovie2024secretkey"

    /** 播放接口路径模板（wasm 数据段偏移 1048804 处的常量） */
    private const val PLAY_PATH = "/video/play"

    /**
     * 计算播放请求访问令牌 `k`。
     *
     * @param userlink 播放页下发的访客标识；为空时回退为 `"0"`
     * @return 标准 Base64 编码的令牌文本
     */
    @OptIn(ExperimentalEncodingApi::class)
    fun token(userlink: String): String {
        val link = userlink.ifEmpty { "0" }
        val raw = link.encodeToByteArray()
        val out = ByteArray(raw.size)
        for (i in raw.indices) {
            val k = XOR_KEY[i % XOR_KEY.length].code.toByte()
            out[i] = (raw[i].toInt() xor k.toInt()).toByte()
        }
        return Base64.encode(out)
    }

    /**
     * 计算播放请求签名 `s`，取 `HMAC-SHA256(key = v, msg = "$dataId:$timestamp:$v")` 的小写 hex 前 32 位。
     *
     * @param dataId 剧集 `dataid`
     * @param timestamp 毫秒时间戳（`t` 参数）
     * @param v 播放页路径末段，同时作为 HMAC 密钥与消息末段
     */
    fun sign(dataId: String, timestamp: String, v: String): String =
        hmacSha256Hex(v.encodeToByteArray(), "$dataId:$timestamp:$v".encodeToByteArray()).take(32)

    /**
     * 计算 `POST /api/login` 请求的 `client_sign` 登录签名。
     *
     * 按 Java 32 位 `hashCode` 算法对签名串求值并格式化为 8 位小写 hex，其中用户名会先执行 `trim` 与转小写。
     */
    fun clientSign(username: String, password: String, clientTs: Long, nonce: String): String =
        javaHashCode("nbmv_login_v1|$clientTs|${username.trim().lowercase()}|$password|$nonce")

    /** Java `String.hashCode` 的 32 位折叠，转 8 位小写 hex。 */
    fun javaHashCode(s: String): String {
        var h = 0L
        for (c in s) h = ((h shl 5) - h + c.code) and 0xFFFFFFFFL
        return h.toString(16).padStart(8, '0')
    }

    /**
     * 拼装完整的播放请求 URL。
     *
     * @param host 站点根域，为空时返回纯路径
     * @param dataId 剧集 `dataid`
     * @param v 播放页路径末段
     * @param quality 清晰度，`4k` 会被归一为 `1`
     * @param timestamp 毫秒时间戳
     * @param userlink 播放页下发的访客标识
     */
    fun playUrl(
        host: String,
        dataId: String,
        v: String,
        quality: String,
        timestamp: Long,
        userlink: String,
    ): String {
        val q = if (quality == "4k") "1" else quality
        val t = timestamp.toString()
        val s = sign(dataId, t, v)
        val k = token(userlink)
        return "$host$PLAY_PATH?p=$dataId&v=$v&q=$q&s=$s&t=$t&k=$k"
    }

    /**
     * 基于 [Hash] 按 RFC 2104 计算 HMAC-SHA256 并返回小写 hex。
     *
     * 分组块长固定为 64 字节，密钥长度超过块长时先执行一次 SHA-256 摘要。
     */
    private fun hmacSha256Hex(key: ByteArray, message: ByteArray): String {
        val blockSize = 64
        val k = if (key.size > blockSize) Hash.digest(HashAlg.Sha256, key) else key
        val ipad = ByteArray(blockSize)
        val opad = ByteArray(blockSize)
        for (i in 0 until blockSize) {
            val kb = if (i < k.size) k[i].toInt() else 0
            ipad[i] = (kb xor 0x36).toByte()
            opad[i] = (kb xor 0x5c).toByte()
        }
        val inner = Hash.digest(HashAlg.Sha256, ipad + message)
        val outer = Hash.digest(HashAlg.Sha256, opad + inner)
        return Digest.toHex(outer)
    }
}

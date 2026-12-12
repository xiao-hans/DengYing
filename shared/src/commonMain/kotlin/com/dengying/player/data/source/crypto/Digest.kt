package com.dengying.player.data.source.crypto

import com.dengying.player.platform.Hash
import com.dengying.player.platform.HashAlg
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 摘要与编码工具（MD5 / SHA1 / SHA256 / Hex / Base64）。
 *
 * 提供跨平台编码转换与源混淆解码能力，底层摘要计算委托给平台 `Hash` 实现，无第三方密码学库依赖。
 */
object Digest {

    /** UTF-8 编码 */
    fun utf8Bytes(text: String): ByteArray = text.encodeToByteArray()

    /** UTF-8 解码 */
    fun utf8String(bytes: ByteArray): String = bytes.decodeToString()

    /** 将字节数组编码为小写十六进制字符串。 */
    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 16) sb.append('0')
            sb.append(v.toString(16))
        }
        return sb.toString()
    }

    /** 将十六进制字符串解码为字节数组；若长度为奇数或包含非法字符则返回空数组。 */
    fun fromHex(hex: String): ByteArray {
        val clean = hex.trim()
        if (clean.isEmpty() || clean.length % 2 != 0) return ByteArray(0)
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = hexDigit(clean[i * 2])
            val lo = hexDigit(clean[i * 2 + 1])
            if (hi < 0 || lo < 0) return ByteArray(0)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** 单个 hex 字符 → 数值；非法返回 -1（等价于 `Character.digit(c, 16)`） */
    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    /** MD5 摘要（小写 hex） */
    fun md5Hex(text: String): String = toHex(Hash.digest(HashAlg.Md5, utf8Bytes(text)))

    /** SHA1 摘要（小写 hex） */
    fun sha1Hex(text: String): String = toHex(Hash.digest(HashAlg.Sha1, utf8Bytes(text)))

    /** SHA256 摘要（小写 hex） */
    fun sha256Hex(text: String): String = toHex(Hash.digest(HashAlg.Sha256, utf8Bytes(text)))

    /** 将字节数组编码为标准 Base64 字符串（含 `=` 填充）。 */
    @OptIn(ExperimentalEncodingApi::class)
    fun base64Encode(bytes: ByteArray): String = Base64.encode(bytes)

    /**
     * 将 Base64 字符串解码为字节数组，非法输入返回空数组。
     *
     * 解码前先校验字符集与长度，避免直接忽略非法字符而产出残缺字节。
     */
    @OptIn(ExperimentalEncodingApi::class)
    fun base64DecodeBytes(text: String): ByteArray {
        if (text.isEmpty()) return ByteArray(0)
        for (c in text) {
            val ok = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '='
            if (!ok) return ByteArray(0)
        }
        return try {
            Base64.decode(text)
        } catch (e: IllegalArgumentException) {
            ByteArray(0)
        }
    }

    /** Base64 解码为 UTF-8 字符串（非法输入返回空串） */
    fun base64DecodeString(text: String): String {
        val b = base64DecodeBytes(text)
        return if (b.isEmpty()) "" else utf8String(b)
    }

    /** Base64 编码（URL 安全：+ → -、/ → _、去掉 =） */
    fun base64UrlNoPad(bytes: ByteArray): String =
        base64Encode(bytes).replace('+', '-').replace('/', '_').trimEnd('=')

    /** 独播库专用混淆解码：按每 10 个字符切块并逐块反转，再将 `.` 还原为 `=` 后执行 Base64 解码。 */
    fun dubokuUnscramble(encoded: String): String {
        if (encoded.isEmpty()) return ""
        val sb = StringBuilder(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val end = minOf(i + 10, encoded.length)
            sb.append(encoded.substring(i, end).reversed())
            i += 10
        }
        var b64 = sb.toString().replace('.', '=')
        while (b64.length % 4 != 0) {
            b64 += "="
        }
        return base64DecodeString(b64)
    }
}

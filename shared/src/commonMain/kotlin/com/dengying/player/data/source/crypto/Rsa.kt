package com.dengying.player.data.source.crypto

import com.dengying.player.platform.RsaCipher

/**
 * 非对称加密工具（RSA · PKCS#1 v1.5），负责 PEM 包装剥离、Base64/DER 转换与分块拼接。
 *
 * 底层加解密委托给 `RsaCipher`，支持无 PEM 头的 DER Base64 密钥（X.509 公钥与 PKCS#8 私钥）。
 */
object Rsa {

    /** 把 base64 密钥体包成标准 PEM（每 64 字符换行） */
    fun wrapPem(base64Body: String, kind: String): String {
        val body = base64Body.replace(Regex("[\\r\\n\\s]"), "")
        val sb = StringBuilder(body.length + 64)
        var i = 0
        while (i < body.length) {
            sb.append(body, i, minOf(i + 64, body.length))
            if (i + 64 < body.length) sb.append('\n')
            i += 64
        }
        return "-----BEGIN $kind-----\n$sb\n-----END $kind-----"
    }

    /** 去掉 PEM 头尾与所有空白，得到裸 base64 体 */
    private fun stripPem(text: String): String =
        text.replace(Regex("-----[^-]+-----"), "")
            .replace(Regex("[\\r\\n\\s]"), "")
            .trim()

    /** PEM（或裸 base64）→ DER 字节 */
    private fun derOf(pemOrBase64: String): ByteArray =
        Digest.base64DecodeBytes(stripPem(pemOrBase64))

    /** 使用 RSA 公钥按 PKCS#1 v1.5 填充加密明文。 */
    fun encrypt(pemOrBase64: String, plain: ByteArray): ByteArray =
        RsaCipher.encrypt(derOf(pemOrBase64), plain)

    /** 使用 RSA 私钥按 PKCS#1 v1.5 填充解密密文。 */
    fun decrypt(pemOrBase64: String, cipherBytes: ByteArray): ByteArray =
        RsaCipher.decrypt(derOf(pemOrBase64), cipherBytes)

    /**
     * 当明文超过单块上限时按 [chunk] 大小分段加密并拼接密文。
     *
     * PKCS#1 v1.5 单块上限通常为密钥模长减 11 字节（如 RSA-1024 为 117 字节、RSA-2048 为 245 字节），可通过 [RsaCipher.maxPlainChunk] 计算。
     */
    fun encryptChunked(pemOrBase64: String, plain: ByteArray, chunk: Int): ByteArray {
        if (plain.size <= chunk) return encrypt(pemOrBase64, plain)
        val parts = ArrayList<ByteArray>()
        var total = 0
        var i = 0
        while (i < plain.size) {
            val end = minOf(i + chunk, plain.size)
            val part = encrypt(pemOrBase64, plain.copyOfRange(i, end))
            parts += part
            total += part.size
            i += chunk
        }
        return concat(parts, total)
    }

    /** 密文按块独立解密后拼接（响应体形态） */
    fun decryptChunked(pemOrBase64: String, cipherBytes: ByteArray, blockSize: Int): ByteArray {
        if (cipherBytes.size <= blockSize) return decrypt(pemOrBase64, cipherBytes)
        val parts = ArrayList<ByteArray>()
        var total = 0
        var i = 0
        while (i < cipherBytes.size) {
            val end = minOf(i + blockSize, cipherBytes.size)
            val part = decrypt(pemOrBase64, cipherBytes.copyOfRange(i, end))
            parts += part
            total += part.size
            i += blockSize
        }
        return concat(parts, total)
    }

    /** RSA 加密 → Base64（表单/字段形态） */
    fun encryptToBase64(pemOrBase64: String, plainText: String, chunk: Int): String =
        Digest.base64Encode(encryptChunked(pemOrBase64, Digest.utf8Bytes(plainText), chunk))

    /** 按总长度 [total] 预分配数组并顺序拼接多段字节数据。 */
    private fun concat(parts: List<ByteArray>, total: Int): ByteArray {
        val out = ByteArray(total)
        var pos = 0
        for (p in parts) {
            p.copyInto(out, pos)
            pos += p.size
        }
        return out
    }
}

package com.dengying.player.data.source.crypto

import com.dengying.player.platform.AesCipher

/**
 * 对称加密工具（AES-128/256 · CBC/ECB · PKCS7）。
 *
 * 将协议算法字面量（`'AES128'` / `'AES256'`）映射为密钥位数并提供十六进制便捷方法，实际加解密委托给 `AesCipher`。
 */
object Aes {

    /** 'AES128' → 128 位，'AES256' → 256 位（取 '256' 子串判定） */
    private fun bitsOf(alg: String): Int = if (alg.contains("256")) 256 else 128

    /** AES-CBC 加密 → 字节 */
    fun cbcEncrypt(alg: String, keyBytes: ByteArray, ivBytes: ByteArray, plain: ByteArray): ByteArray =
        AesCipher.cbcEncrypt(bitsOf(alg), keyBytes, ivBytes, plain)

    /** AES-CBC 解密 → 字节 */
    fun cbcDecrypt(alg: String, keyBytes: ByteArray, ivBytes: ByteArray, cipherBytes: ByteArray): ByteArray =
        AesCipher.cbcDecrypt(bitsOf(alg), keyBytes, ivBytes, cipherBytes)

    /** AES-ECB 加密 → 字节 */
    fun ecbEncrypt(alg: String, keyBytes: ByteArray, plain: ByteArray): ByteArray =
        AesCipher.ecbEncrypt(bitsOf(alg), keyBytes, plain)

    /** AES-ECB 解密 → 字节 */
    fun ecbDecrypt(alg: String, keyBytes: ByteArray, cipherBytes: ByteArray): ByteArray =
        AesCipher.ecbDecrypt(bitsOf(alg), keyBytes, cipherBytes)

    /** AES-CBC 加密 → 小写 hex（桔子 publicParams 头用的形态） */
    fun cbcHex(alg: String, keyText: String, ivText: String, plainText: String): String =
        Digest.toHex(
            cbcEncrypt(
                alg,
                Digest.utf8Bytes(keyText),
                Digest.utf8Bytes(ivText),
                Digest.utf8Bytes(plainText),
            )
        )

    /** 小写 hex → 字节（失败返回空数组） */
    fun hexToBytesSafe(hex: String): ByteArray = Digest.fromHex(hex)
}

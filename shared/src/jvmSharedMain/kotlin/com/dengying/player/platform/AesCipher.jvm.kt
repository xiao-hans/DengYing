package com.dengying.player.platform

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [AesCipher] 的 JVM 与 Android 共用实现，固定使用 `AES/{CBC,ECB}/PKCS5Padding` 模式。
 *
 * 密钥按 [bits] 截断为 16 或 32 字节，长度不足时抛出 `IllegalArgumentException`。
 */
actual object AesCipher {

    private fun keySpec(bits: Int, keyBytes: ByteArray): SecretKeySpec {
        val need = bits / 8
        require(keyBytes.size >= need) {
            "AES-$bits 需要至少 $need 字节密钥，实际 ${keyBytes.size}"
        }
        val trimmed = if (keyBytes.size == need) keyBytes else keyBytes.copyOfRange(0, need)
        return SecretKeySpec(trimmed, "AES")
    }

    actual fun cbcEncrypt(
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        plain: ByteArray,
    ): ByteArray {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, keySpec(keyBits, keyBytes), IvParameterSpec(ivBytes))
        return c.doFinal(plain)
    }

    actual fun cbcDecrypt(
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        cipherBytes: ByteArray,
    ): ByteArray {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, keySpec(keyBits, keyBytes), IvParameterSpec(ivBytes))
        return c.doFinal(cipherBytes)
    }

    actual fun ecbEncrypt(keyBits: Int, keyBytes: ByteArray, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/ECB/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, keySpec(keyBits, keyBytes))
        return c.doFinal(plain)
    }

    actual fun ecbDecrypt(keyBits: Int, keyBytes: ByteArray, cipherBytes: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/ECB/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, keySpec(keyBits, keyBytes))
        return c.doFinal(cipherBytes)
    }
}

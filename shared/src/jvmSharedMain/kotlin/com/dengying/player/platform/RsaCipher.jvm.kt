package com.dengying.player.platform

import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * [RsaCipher] 的 JVM 与 Android 共用实现，通过 `KeyFactory` 读取 X.509 公钥与 PKCS#8 私钥，并固定使用 `RSA/ECB/PKCS1Padding` 进行加解密。
 */
actual object RsaCipher {

    private const val TRANSFORMATION = "RSA/ECB/PKCS1Padding"

    actual fun encrypt(publicKeyDer: ByteArray, plain: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKeyDer))
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key)
        return c.doFinal(plain)
    }

    actual fun decrypt(privateKeyDer: ByteArray, cipherBytes: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privateKeyDer))
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key)
        return c.doFinal(cipherBytes)
    }

    /** 根据公钥模长动态计算 PKCS#1 v1.5 单次加密的明文最大字节数（密钥字节数减去 11 字节填充开销）。 */
    actual fun maxPlainChunk(publicKeyDer: ByteArray): Int {
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKeyDer))
        val rsa = key as? RSAPublicKey
            ?: error("maxPlainChunk 需要 RSA 公钥，实际是 ${key.algorithm}")
        val keyBytes = (rsa.modulus.bitLength() + 7) / 8
        return keyBytes - 11
    }
}

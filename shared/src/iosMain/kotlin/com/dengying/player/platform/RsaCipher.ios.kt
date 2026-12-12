package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.Security.SecKeyCreateDecryptedData
import platform.Security.SecKeyCreateEncryptedData
import platform.Security.SecKeyCreateWithData
import platform.Security.SecKeyGetBlockSize
import platform.Security.SecKeyRef
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPrivate
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeRSA
import platform.Security.kSecKeyAlgorithmRSAEncryptionPKCS1

/**
 * [RsaCipher] 的 iOS 实现，基于 `Security` 框架提供 PKCS#1 v1.5（`kSecPaddingPKCS1`）RSA 加解密。
 *
 * 通过 [extractPkcs1] 从 X.509 SPKI 或 PKCS#8 DER 中剥离外层容器以适配 `SecKeyCreateWithData`；属性字典键值均为全局常量，建钥或加解密失败时返回空数组或 `0`。
 */
@OptIn(ExperimentalForeignApi::class)
actual object RsaCipher {

    /** PKCS#1 v1.5 加密填充占用的固定字节开销（`0x00 || 0x02 || PS(>=8) || 0x00`，共 11 字节）。 */
    private const val PKCS1_OVERHEAD = 11

    actual fun encrypt(publicKeyDer: ByteArray, plain: ByteArray): ByteArray {
        val key = createKey(publicKeyDer, public = true) ?: return ByteArray(0)
        try {
            val data = plain.toCFData() ?: return ByteArray(0)
            val out = SecKeyCreateEncryptedData(key, kSecKeyAlgorithmRSAEncryptionPKCS1, data, null)
            cfRelease(data)
            val result = cfDataToByteArray(out)
            cfRelease(out)
            return result
        } finally {
            cfRelease(key)
        }
    }

    actual fun decrypt(privateKeyDer: ByteArray, cipherBytes: ByteArray): ByteArray {
        val key = createKey(privateKeyDer, public = false) ?: return ByteArray(0)
        try {
            val data = cipherBytes.toCFData() ?: return ByteArray(0)
            val out = SecKeyCreateDecryptedData(key, kSecKeyAlgorithmRSAEncryptionPKCS1, data, null)
            cfRelease(data)
            val result = cfDataToByteArray(out)
            cfRelease(out)
            return result
        } finally {
            cfRelease(key)
        }
    }

    actual fun maxPlainChunk(publicKeyDer: ByteArray): Int {
        val key = createKey(publicKeyDer, public = true) ?: return 0
        try {
            return (SecKeyGetBlockSize(key).toInt() - PKCS1_OVERHEAD).coerceAtLeast(0)
        } finally {
            cfRelease(key)
        }
    }

    private fun createKey(der: ByteArray, public: Boolean): SecKeyRef? {
        val pkcs1 = extractPkcs1(der, public) ?: return null
        val cfData = pkcs1.toCFData() ?: return null
        val attrs = CFDictionaryCreateMutable(null, 2, null, null)
        if (attrs == null) {
            cfRelease(cfData)
            return null
        }
        CFDictionaryAddValue(attrs, kSecAttrKeyType, kSecAttrKeyTypeRSA)
        CFDictionaryAddValue(
            attrs,
            kSecAttrKeyClass,
            if (public) kSecAttrKeyClassPublic else kSecAttrKeyClassPrivate,
        )
        val key = SecKeyCreateWithData(cfData, attrs as CFDictionaryRef, null)
        cfRelease(cfData)
        cfRelease(attrs)
        return key
    }

    /**
     * 从 SPKI 或 PKCS#8 DER 数据中剥离外层容器，返回包含 `SEQ` 头的完整 PKCS#1 DER 字节。
     *
     * 按 TLV 结构跳过外层包装而不校验 OID，非法密钥由后续 `SecKeyCreateWithData` 拦截。
     */
    internal fun extractPkcs1(der: ByteArray, public: Boolean): ByteArray? {
        val outer = tlvAt(der, 0) ?: return null
        if (outer.tag != TAG_SEQUENCE) return null
        var pos = outer.contentStart
        val end = outer.contentStart + outer.length
        if (!public) {
            val version = tlvAt(der, pos) ?: return null
            pos = version.contentStart + version.length
            val alg = tlvAt(der, pos) ?: return null
            pos = alg.contentStart + alg.length
            val octet = tlvAt(der, pos) ?: return null
            if (octet.tag != TAG_OCTET_STRING) return null
            return der.copyOfRange(octet.contentStart, octet.contentStart + octet.length)
        }
        val alg = tlvAt(der, pos) ?: return null
        pos = alg.contentStart + alg.length
        val bits = tlvAt(der, pos) ?: return null
        if (bits.tag != TAG_BIT_STRING) return null
        val start = bits.contentStart + 1
        val len = bits.length - 1
        if (len <= 0 || start + len > end || start + len > der.size) return null
        return der.copyOfRange(start, start + len)
    }

    private class Tlv(val tag: Int, val contentStart: Int, val length: Int)

    /** 读一个 DER TLV 头。长度支持短形式（<128）与长形式（1~3 字节）。 */
    private fun tlvAt(b: ByteArray, at: Int): Tlv? {
        if (at + 2 > b.size) return null
        val tag = b[at].toInt() and 0xFF
        var p = at + 1
        val first = b[p].toInt() and 0xFF
        p++
        val len: Int
        if (first < 0x80) {
            len = first
        } else {
            val n = first and 0x7F
            if (n == 0 || n > 3 || p + n > b.size) return null
            var v = 0
            for (i in 0 until n) {
                v = (v shl 8) or (b[p + i].toInt() and 0xFF)
            }
            p += n
            len = v
        }
        if (p + len > b.size) return null
        return Tlv(tag, p, len)
    }

    private const val TAG_SEQUENCE = 0x30
    private const val TAG_OCTET_STRING = 0x04
    private const val TAG_BIT_STRING = 0x03
}

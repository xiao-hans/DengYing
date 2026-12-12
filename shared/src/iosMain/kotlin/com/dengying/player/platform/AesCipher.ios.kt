package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess

/**
 * [AesCipher] 的 iOS 平台实现，基于 `CommonCrypto` 的 `CCCrypt` 支持 AES-CBC 与 AES-ECB 加解密。
 *
 * 使用 `kCCOptionPKCS7Padding` 对齐 16 字节块填充，密钥按 `keyBits / 8` 截断且长度不足时抛 `IllegalArgumentException`，ECB 模式不传 IV，输出缓冲按输入长度加 16 字节分配。
 */
@OptIn(ExperimentalForeignApi::class)
actual object AesCipher {

    private const val BLOCK = 16

    actual fun cbcEncrypt(
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        plain: ByteArray,
    ): ByteArray = crypt(encrypt = true, ecb = false, keyBits, keyBytes, ivBytes, plain)

    actual fun cbcDecrypt(
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        cipherBytes: ByteArray,
    ): ByteArray = crypt(encrypt = false, ecb = false, keyBits, keyBytes, ivBytes, cipherBytes)

    actual fun ecbEncrypt(keyBits: Int, keyBytes: ByteArray, plain: ByteArray): ByteArray =
        crypt(encrypt = true, ecb = true, keyBits, keyBytes, ByteArray(0), plain)

    actual fun ecbDecrypt(keyBits: Int, keyBytes: ByteArray, cipherBytes: ByteArray): ByteArray =
        crypt(encrypt = false, ecb = true, keyBits, keyBytes, ByteArray(0), cipherBytes)

    private fun crypt(
        encrypt: Boolean,
        ecb: Boolean,
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        input: ByteArray,
    ): ByteArray {
        val need = keyBits / 8
        require(keyBytes.size >= need) {
            "AES-$keyBits 需要至少 $need 字节密钥，实际 ${keyBytes.size}"
        }
        val key = if (keyBytes.size == need) keyBytes else keyBytes.copyOfRange(0, need)
        if (!ecb) {
            require(ivBytes.size == BLOCK) { "AES-CBC 的 IV 必须 $BLOCK 字节，实际 ${ivBytes.size}" }
        }
        val outCap = input.size + BLOCK

        return memScoped {
            val out = allocArray<UByteVar>(outCap)
            val moved = alloc<ULongVar>()
            moved.value = 0uL
            val iv = if (ecb) {
                null
            } else {
                allocArray<UByteVar>(BLOCK).also { arr ->
                    for (i in 0 until BLOCK) arr[i] = ivBytes[i].toUByte()
                }
            }
            val op = if (encrypt) kCCEncrypt else kCCDecrypt
            val options = if (ecb) {
                kCCOptionPKCS7Padding or kCCOptionECBMode
            } else {
                kCCOptionPKCS7Padding
            }

            val status: Int = key.usePinned { keyPin ->
                val keyPtr = keyPin.addressOf(0)
                val keyLen = key.size.toULong()
                if (input.isEmpty()) {
                    CCCrypt(
                        op.toUInt(), kCCAlgorithmAES.toUInt(), options.toUInt(),
                        keyPtr, keyLen, iv,
                        null, 0u,
                        out, outCap.toULong(), moved.ptr,
                    )
                } else {
                    input.usePinned { inPin ->
                        CCCrypt(
                            op.toUInt(), kCCAlgorithmAES.toUInt(), options.toUInt(),
                            keyPtr, keyLen, iv,
                            inPin.addressOf(0), input.size.toULong(),
                            out, outCap.toULong(), moved.ptr,
                        )
                    }
                }
            }

            require(status == kCCSuccess.toInt()) { "AES 运算失败，CCCrypt status=$status" }
            ByteArray(moved.value.toInt()) { out[it].toByte() }
        }
    }
}

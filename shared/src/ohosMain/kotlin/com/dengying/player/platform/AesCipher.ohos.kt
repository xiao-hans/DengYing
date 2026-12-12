package com.dengying.player.platform

import cnames.structs.OH_CryptoSymCipher
import cnames.structs.OH_CryptoSymCipherParams
import cnames.structs.OH_CryptoSymKey
import cnames.structs.OH_CryptoSymKeyGenerator
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pin
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CryptoArchitectureKit.CryptoCommonApi.CRYPTO_DECRYPT_MODE
import platform.CryptoArchitectureKit.CryptoCommonApi.CRYPTO_ENCRYPT_MODE
import platform.CryptoArchitectureKit.CryptoCommonApi.Crypto_DataBlob
import platform.CryptoArchitectureKit.CryptoSymCipherApi.CRYPTO_IV_DATABLOB
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipher_Create
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipher_Destroy
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipher_Final
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipher_Init
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipherParams_Create
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipherParams_Destroy
import platform.CryptoArchitectureKit.CryptoSymCipherApi.OH_CryptoSymCipherParams_SetParam
import platform.CryptoArchitectureKit.CryptoSymKeyApi.OH_CryptoSymKeyGenerator_Convert
import platform.CryptoArchitectureKit.CryptoSymKeyApi.OH_CryptoSymKeyGenerator_Create
import platform.CryptoArchitectureKit.CryptoSymKeyApi.OH_CryptoSymKeyGenerator_Destroy
import platform.CryptoArchitectureKit.CryptoSymKeyApi.OH_CryptoSymKey_Destroy

/**
 * [AesCipher] 的 OHOS 实现，基于 `CryptoArchitectureKit` 的 `OH_CryptoSymCipher` 完成对称加解密。
 *
 * 通过 [prepKey] 校验密钥长度不足时抛出 `IllegalArgumentException` 并按需截断，`PKCS7` 填充与 AES 16 字节块下的 `PKCS5Padding` 等价；加解密步骤失败时返回空数组。
 */
@OptIn(ExperimentalForeignApi::class)
actual object AesCipher {

    private fun prepKey(bits: Int, keyBytes: ByteArray): ByteArray {
        val need = bits / 8
        require(keyBytes.size >= need) {
            "AES-$bits 需要至少 $need 字节密钥，实际 ${keyBytes.size}"
        }
        return if (keyBytes.size == need) keyBytes else keyBytes.copyOf(need)
    }

    private fun algoName(bits: Int) = if (bits >= 256) "AES256" else "AES128"

    actual fun cbcEncrypt(
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        plain: ByteArray,
    ): ByteArray = run(CRYPTO_ENCRYPT_MODE, algoName(keyBits) + "|CBC|PKCS7",
        prepKey(keyBits, keyBytes), ivBytes, plain)

    actual fun cbcDecrypt(
        keyBits: Int,
        keyBytes: ByteArray,
        ivBytes: ByteArray,
        cipherBytes: ByteArray,
    ): ByteArray = run(CRYPTO_DECRYPT_MODE, algoName(keyBits) + "|CBC|PKCS7",
        prepKey(keyBits, keyBytes), ivBytes, cipherBytes)

    actual fun ecbEncrypt(keyBits: Int, keyBytes: ByteArray, plain: ByteArray): ByteArray =
        run(CRYPTO_ENCRYPT_MODE, algoName(keyBits) + "|ECB|PKCS7",
            prepKey(keyBits, keyBytes), null, plain)

    actual fun ecbDecrypt(keyBits: Int, keyBytes: ByteArray, cipherBytes: ByteArray): ByteArray =
        run(CRYPTO_DECRYPT_MODE, algoName(keyBits) + "|ECB|PKCS7",
            prepKey(keyBits, keyBytes), null, cipherBytes)

    private fun run(
        mode: platform.CryptoArchitectureKit.CryptoCommonApi.Crypto_CipherMode,
        algo: String,
        key: ByteArray,
        iv: ByteArray?,
        data: ByteArray,
    ): ByteArray = memScoped {
        val genVar = alloc<CPointerVar<OH_CryptoSymKeyGenerator>>()
        if (OH_CryptoSymKeyGenerator_Create(algo.substringBefore("|"), genVar.ptr) != 0u) {
            return@memScoped ByteArray(0)
        }
        val generator = genVar.value ?: return@memScoped ByteArray(0)
        val symKey: kotlinx.cinterop.CPointer<OH_CryptoSymKey>?
        try {
            val keyBlob = alloc<Crypto_DataBlob>()
            keyBlob.data = key.pin().addressOf(0).reinterpret()
            keyBlob.len = key.size.convert()
            val keyVar = alloc<CPointerVar<OH_CryptoSymKey>>()
            if (OH_CryptoSymKeyGenerator_Convert(generator, keyBlob.ptr, keyVar.ptr) != 0u) {
                return@memScoped ByteArray(0)
            }
            symKey = keyVar.value ?: return@memScoped ByteArray(0)
        } finally {
            OH_CryptoSymKeyGenerator_Destroy(generator)
        }
        try {
            val paramsVar = alloc<CPointerVar<OH_CryptoSymCipherParams>>()
            if (OH_CryptoSymCipherParams_Create(paramsVar.ptr) != 0u) return@memScoped ByteArray(0)
            val params = paramsVar.value ?: return@memScoped ByteArray(0)
            try {
                if (iv != null) {
                    val ivBlob = alloc<Crypto_DataBlob>()
                    ivBlob.data = iv.pin().addressOf(0).reinterpret()
                    ivBlob.len = iv.size.convert()
                    OH_CryptoSymCipherParams_SetParam(params, CRYPTO_IV_DATABLOB, ivBlob.ptr)
                }
                val cipherVar = alloc<CPointerVar<OH_CryptoSymCipher>>()
                if (OH_CryptoSymCipher_Create(algo, cipherVar.ptr) != 0u) return@memScoped ByteArray(0)
                val cipher = cipherVar.value ?: return@memScoped ByteArray(0)
                try {
                    OH_CryptoSymCipher_Init(cipher, mode, symKey, params)
                    val inBlob = alloc<Crypto_DataBlob>()
                    inBlob.data = data.pin().addressOf(0).reinterpret()
                    inBlob.len = data.size.convert()
                    val outBlob = alloc<Crypto_DataBlob>()
                    OH_CryptoSymCipher_Final(cipher, inBlob.ptr, outBlob.ptr)
                    val n = outBlob.len.toInt()
                    val src = outBlob.data
                    if (src == null || n == 0) ByteArray(0)
                    else ByteArray(n) { i -> src.reinterpret<ByteVar>().get(i) }
                } finally {
                    OH_CryptoSymCipher_Destroy(cipher)
                }
            } finally {
                OH_CryptoSymCipherParams_Destroy(params)
            }
        } finally {
            OH_CryptoSymKey_Destroy(symKey)
        }
    }
}

package com.dengying.player.platform

/**
 * `[RsaCipher]` 的 OHOS 占位实现，当前 `encrypt` 未实现。
 *
 * 系统 `OH_CryptoAsymCipher_Init` 要求完整密钥对且最低 API 高于当前目标版本（API 12），无法直接导入外部 DER 公钥加密。
 */
actual object RsaCipher {

    actual fun encrypt(publicKeyDer: ByteArray, plain: ByteArray): ByteArray {
        throw IllegalStateException(
            "RsaCipher.encrypt 在 OHOS 上未实现：OH_CryptoAsymCipher_Init 需要 " +
                "OH_CryptoKeyPair（无法从外部 DER 公钥导入），且该 API 要求 API 20+ " +
                "（壳工程当前 compatibleSdkVersion = 5.0.0(12)）。详见本文件 Kdoc。"
        )
    }

    actual fun decrypt(privateKeyDer: ByteArray, cipherBytes: ByteArray): ByteArray {
        throw IllegalStateException(
            "RsaCipher.decrypt 在 OHOS 上未实现：同 encrypt，见本文件 Kdoc。"
        )
    }

    /**
     * 计算 PKCS#1 v1.5 加密单块明文上限（模长字节数减 11）。
     *
     * 通过解析 X.509 `SubjectPublicKeyInfo` DER 结构中的模长得到，解析失败返回 `0`。
     */
    actual fun maxPlainChunk(publicKeyDer: ByteArray): Int {
        val modulusBytes = modulusByteLength(publicKeyDer)
        return if (modulusBytes > 0) modulusBytes - 11 else 0
    }

    /**
     * 从 X.509 `SubjectPublicKeyInfo` DER 数据中读取 RSA 模长字节数。
     *
     * 仅按 TLV 结构读取长度而不校验密钥内容，结构不符时返回 `0`。
     */
    private fun modulusByteLength(der: ByteArray): Int {
        var i = 0
        fun readLen(): Int {
            if (i >= der.size) return -1
            val first = der[i++].toInt() and 0xFF
            if (first < 0x80) return first
            val n = first and 0x7F
            if (n == 0 || n > 4 || i + n > der.size) return -1
            var v = 0
            repeat(n) { v = (v shl 8) or (der[i++].toInt() and 0xFF) }
            return v
        }
        if (i >= der.size || der[i++].toInt() and 0xFF != 0x30) return 0
        readLen()
        if (i >= der.size || der[i++].toInt() and 0xFF != 0x30) return 0
        val algLen = readLen()
        if (algLen < 0) return 0
        i += algLen
        if (i >= der.size || der[i++].toInt() and 0xFF != 0x03) return 0
        val bitLen = readLen()
        if (bitLen < 0) return 0
        i += 1
        if (i >= der.size || der[i++].toInt() and 0xFF != 0x30) return 0
        readLen()
        if (i >= der.size || der[i++].toInt() and 0xFF != 0x02) return 0
        val modLen = readLen()
        if (modLen <= 0) return 0
        return modLen
    }
}

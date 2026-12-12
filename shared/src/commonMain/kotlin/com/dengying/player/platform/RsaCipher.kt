package com.dengying.player.platform

/**
 * 跨平台 RSA 非对称加解密与签名门面，固定使用 PKCS#1 v1.5 填充。
 *
 * 仅接收与输出 DER 格式密钥字节（X.509 公钥 / PKCS#8 私钥），PEM 头尾剥离与拼接由 [PemUtil] 负责。
 */
expect object RsaCipher {

    /** 使用 PKCS#1 v1.5 执行 RSA 公钥加密；[publicKeyDer] 须为 DER 字节而非 PEM 文本。 */
    fun encrypt(publicKeyDer: ByteArray, plain: ByteArray): ByteArray

    /** 使用 PKCS#1 v1.5 执行 RSA 私钥解密；[privateKeyDer] 须为 DER 字节而非 PEM 文本。 */
    fun decrypt(privateKeyDer: ByteArray, cipherBytes: ByteArray): ByteArray

    /** 返回单次 PKCS#1 v1.5 加密可容纳的最大明文字节数（密钥字节数 - 11），用于上层分块加密步长计算。 */
    fun maxPlainChunk(publicKeyDer: ByteArray): Int
}

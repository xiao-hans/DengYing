package com.dengying.player.platform

/** 跨平台 AES 对称加解密门面，提供 CBC 与 ECB 模式及 PKCS5/PKCS7 填充（16 字节块上等价）。 */
expect object AesCipher {

    /**
     * 执行 AES-CBC 加密。
     *
     * @param keyBytes 密钥字节；长度超出时按 [keyBits] 截取前 N 字节（128 位取 16 字节，256 位取 32 字节）
     * @param ivBytes 初始向量，长度必须等于块长 16 字节
     */
    fun cbcEncrypt(keyBits: Int, keyBytes: ByteArray, ivBytes: ByteArray, plain: ByteArray): ByteArray

    /** AES-CBC 解密，参数含义同 [cbcEncrypt] */
    fun cbcDecrypt(keyBits: Int, keyBytes: ByteArray, ivBytes: ByteArray, cipherBytes: ByteArray): ByteArray

    /** AES-ECB 加密（无 IV） */
    fun ecbEncrypt(keyBits: Int, keyBytes: ByteArray, plain: ByteArray): ByteArray

    /** AES-ECB 解密（无 IV） */
    fun ecbDecrypt(keyBits: Int, keyBytes: ByteArray, cipherBytes: ByteArray): ByteArray
}

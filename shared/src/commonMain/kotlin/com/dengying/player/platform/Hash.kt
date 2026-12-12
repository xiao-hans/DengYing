package com.dengying.player.platform

/** 摘要算法枚举 */
enum class HashAlg { Md5, Sha1, Sha256 }

/** 跨平台消息摘要门面，封装各平台原生实现以提供源站协议所需的 MD5、SHA-1 与 SHA-256 计算。 */
expect object Hash {

    /**
     * 取摘要。
     *
     * @return 原始摘要字节（长度：MD5 16、SHA-1 20、SHA-256 32）
     */
    fun digest(alg: HashAlg, bytes: ByteArray): ByteArray
}

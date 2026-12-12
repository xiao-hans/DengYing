package com.dengying.player.platform

import java.security.MessageDigest

/** [Hash] 的 JVM 与 Android 共用实现，基于 `java.security.MessageDigest` 计算摘要。 */
actual object Hash {

    actual fun digest(alg: HashAlg, bytes: ByteArray): ByteArray {
        val name = when (alg) {
            HashAlg.Md5 -> "MD5"
            HashAlg.Sha1 -> "SHA-1"
            HashAlg.Sha256 -> "SHA-256"
        }
        return MessageDigest.getInstance(name).digest(bytes)
    }
}

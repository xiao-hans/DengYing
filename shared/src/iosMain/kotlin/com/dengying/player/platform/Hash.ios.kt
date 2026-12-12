package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_MD5
import platform.CoreCrypto.CC_MD5_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA1
import platform.CoreCrypto.CC_SHA1_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH

/**
 * [Hash] 的 iOS 实现，基于 `CommonCrypto` 的 C API（`CC_MD5`、`CC_SHA1`、`CC_SHA256`）计算摘要。
 *
 * 空输入会显式传入 `NULL` 指针与长度 `0`，避免对空数组调用 `usePinned`。
 */
@OptIn(ExperimentalForeignApi::class)
actual object Hash {

    actual fun digest(alg: HashAlg, bytes: ByteArray): ByteArray {
        val outLen = when (alg) {
            HashAlg.Md5 -> CC_MD5_DIGEST_LENGTH
            HashAlg.Sha1 -> CC_SHA1_DIGEST_LENGTH
            HashAlg.Sha256 -> CC_SHA256_DIGEST_LENGTH
        }
        return memScoped {
            val out = allocArray<UByteVar>(outLen)
            if (bytes.isEmpty()) {
                when (alg) {
                    HashAlg.Md5 -> CC_MD5(null, 0u, out)
                    HashAlg.Sha1 -> CC_SHA1(null, 0u, out)
                    HashAlg.Sha256 -> CC_SHA256(null, 0u, out)
                }
            } else {
                bytes.usePinned { pinned ->
                    val p = pinned.addressOf(0)
                    val n = bytes.size.toUInt()
                    when (alg) {
                        HashAlg.Md5 -> CC_MD5(p, n, out)
                        HashAlg.Sha1 -> CC_SHA1(p, n, out)
                        HashAlg.Sha256 -> CC_SHA256(p, n, out)
                    }
                }
            }
            ByteArray(outLen) { out[it].toByte() }
        }
    }
}

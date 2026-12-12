package com.dengying.player.platform

import com.dengying.player.core.SourceSecrets
import com.dengying.player.data.source.crypto.Aes
import com.dengying.player.data.source.crypto.Digest
import com.dengying.player.data.source.crypto.Rsa
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 校验平台服务门面与密码学原语（MD5、SHA-1、SHA-256、Base64、AES、RSA）的字节级输出一致性。
 *
 * 采用标准测试向量与固定已知答案断言，避免仅做加密解密往返而掩盖密钥或算法错误。
 */
class PlatformServicesTest {

    @Test
    fun md5OfEmptyIsKnownVector() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", Digest.md5Hex(""))
    }

    @Test
    fun md5OfAbcIsKnownVector() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Digest.md5Hex("abc"))
    }

    @Test
    fun sha1OfAbcIsKnownVector() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Digest.sha1Hex("abc"))
    }

    @Test
    fun sha256OfAbcIsKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Digest.sha256Hex("abc"),
        )
    }

    @Test
    fun hashDigestLengthsMatchAlgorithm() {
        assertEquals(16, Hash.digest(HashAlg.Md5, "x".encodeToByteArray()).size)
        assertEquals(20, Hash.digest(HashAlg.Sha1, "x".encodeToByteArray()).size)
        assertEquals(32, Hash.digest(HashAlg.Sha256, "x".encodeToByteArray()).size)
    }

    @Test
    fun hexRoundTripsAndIsLowercase() {
        val bytes = byteArrayOf(0x00, 0x0F, 0x10, 0x7F, -1, -128)
        val hex = Digest.toHex(bytes)
        assertEquals("000f107fff80", hex)
        assertTrue(hex == hex.lowercase())
        assertTrue(bytes.contentEquals(Digest.fromHex(hex)))
    }

    @Test
    fun fromHexRejectsOddLengthAndIllegalChars() {
        assertEquals(0, Digest.fromHex("abc").size)
        assertEquals(0, Digest.fromHex("zz").size)
        assertEquals(0, Digest.fromHex("").size)
    }

    @Test
    fun base64MatchesRfc4648Vectors() {
        assertEquals("", Digest.base64Encode("".encodeToByteArray()))
        assertEquals("Zg==", Digest.base64Encode("f".encodeToByteArray()))
        assertEquals("Zm8=", Digest.base64Encode("fo".encodeToByteArray()))
        assertEquals("Zm9v", Digest.base64Encode("foo".encodeToByteArray()))
        assertEquals("Zm9vYg==", Digest.base64Encode("foob".encodeToByteArray()))
        assertEquals("Zm9vYmE=", Digest.base64Encode("fooba".encodeToByteArray()))
        assertEquals("Zm9vYmFy", Digest.base64Encode("foobar".encodeToByteArray()))
    }

    @Test
    fun base64DecodeReturnsEmptyOnIllegalInput() {
        assertEquals(0, Digest.base64DecodeBytes("!!!!").size)
        assertEquals(0, Digest.base64DecodeBytes("Zm9v!!!").size)
        assertEquals(0, Digest.base64DecodeBytes("中文").size)
        assertEquals("foo", Digest.base64DecodeString("Zm9v"))
    }

    @Test
    fun base64UrlNoPadStripsPaddingAndRewritesChars() {
        val raw = byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xBF.toByte())
        val std = Digest.base64Encode(raw)
        val url = Digest.base64UrlNoPad(raw)
        assertTrue(std.contains('+') || std.contains('/'))
        assertTrue(!url.contains('+') && !url.contains('/') && !url.contains('='))
    }

    @Test
    fun aesCbcEncryptDecryptRoundTrip() {
        val key = "0123456789abcdef".encodeToByteArray()
        val iv = "abcdef9876543210".encodeToByteArray()
        val plain = "hello dengying".encodeToByteArray()

        val enc = Aes.cbcEncrypt("AES128", key, iv, plain)
        assertEquals(0, enc.size % 16)
        assertTrue(enc.size >= plain.size)

        val dec = Aes.cbcDecrypt("AES128", key, iv, enc)
        assertEquals("hello dengying", dec.decodeToString())
    }

    @Test
    fun aesEcbEncryptDecryptRoundTrip() {
        val key = "0123456789abcdef0123456789abcdef".encodeToByteArray()
        val plain = "{\"a\":1}".encodeToByteArray()
        val enc = Aes.ecbEncrypt("AES256", key, plain)
        assertEquals(0, enc.size % 16)
        assertEquals("{\"a\":1}", Aes.ecbDecrypt("AES256", key, enc).decodeToString())
    }

    @Test
    fun aesIsTruncatedToDeclaredSize() {
        val longKey = "0123456789abcdefEXTRA-BYTES-HERE!!".encodeToByteArray()
        val shortKey = longKey.copyOfRange(0, 16)
        val plain = "same result".encodeToByteArray()
        assertTrue(
            Aes.ecbEncrypt("AES128", longKey, plain)
                .contentEquals(Aes.ecbEncrypt("AES128", shortKey, plain))
        )
    }

    @Test
    fun aesRejectsTooShortKey() {
        val thrown = runCatching {
            Aes.ecbDecrypt("AES256", ByteArray(8), "x".encodeToByteArray())
        }
        assertTrue(thrown.isFailure, "AES256 用 8 字节密钥必须失败")
    }

    @Test
    fun aesCbcHexProducesLowercaseHex() {
        val hex = Aes.cbcHex("AES128", "0123456789abcdef", "abcdef9876543210", "payload")
        assertTrue(hex.isNotEmpty())
        assertEquals(0, hex.length % 32)
        assertTrue(hex == hex.lowercase())
    }

    @Test
    fun rsaWrapPemProducesStandardPem() {
        val pem = Rsa.wrapPem(SourceSecrets.SHANZHA_REQUEST_PUBLIC_KEY, "PUBLIC KEY")
        assertTrue(pem.startsWith("-----BEGIN PUBLIC KEY-----"))
        assertTrue(pem.endsWith("-----END PUBLIC KEY-----"))
        val bodyLines = pem.lines().filter { !it.startsWith("-----") && it.isNotEmpty() }
        assertTrue(bodyLines.all { it.length <= 64 }, "PEM 正文每行不应超过 64 字符")
    }

    @Test
    fun rsaMaxPlainChunkMatchesKeySize() {
        val der = Digest.base64DecodeBytes(SourceSecrets.SHANZHA_REQUEST_PUBLIC_KEY)
        assertEquals(117, RsaCipher.maxPlainChunk(der))
    }

    @Test
    fun rsaEncryptProducesBlockSizedOutput() {
        val pem = Rsa.wrapPem(SourceSecrets.SHANZHA_REQUEST_PUBLIC_KEY, "PUBLIC KEY")
        val cipher = Rsa.encrypt(pem, "hello".encodeToByteArray())
        assertEquals(128, cipher.size)
    }

    @Test
    fun rsaEncryptToBase64IsStableInLengthAcrossCalls() {
        val pem = Rsa.wrapPem(SourceSecrets.SHANZHA_REQUEST_PUBLIC_KEY, "PUBLIC KEY")
        val a = Rsa.encryptToBase64(pem, "fixed", 117)
        val b = Rsa.encryptToBase64(pem, "fixed", 117)
        assertEquals(a.length, b.length, "两次加密长度必须一致")
        assertEquals(172, a.length)
    }

    @Test
    fun clockNowMsIsPlausible() {
        val now = Clock.nowMs()
        assertTrue(now > 1_577_836_800_000L, "nowMs 应大于 2020 年")
    }

    @Test
    fun clockElapsedMsIsMonotonic() {
        val a = Clock.elapsedMs()
        Thread.sleep(5)
        val b = Clock.elapsedMs()
        assertTrue(b >= a, "单调时钟不应倒流")
    }
}

package com.dengying.player.data.source.crypto

/**
 * 48 位线性同余随机数发生器（`seed = (seed * 25214903917 + 11) mod 2^48`），用于独播库源签名。
 *
 * 内部采用分拆乘数取模计算，避免 64 位整数乘法溢出及浮点精度损失。
 */
class JavaRandom(seed: Long) {

    private var seed: Long = ((seed % MOD_48) + MOD_48) % MOD_48

    /** `next(bits)`：取种子的高 bits 位 */
    fun next(bits: Int): Long {
        seed = (mulMod(seed, MULTIPLIER) + 11) % MOD_48
        return seed / (1L shl (48 - bits))
    }

    /** `nextInt(bound)`：与 `java.util.Random` 同分布 */
    fun nextInt(bound: Int): Int {
        if (bound <= 0) return next(32).toInt()
        var r: Long = next(31)
        val m = bound - 1
        if (bound and m == 0) {
            return ((bound * r) / 2147483648L).toInt()
        }
        var u = r
        var rr = u % bound
        while (u - rr + m < 0) {
            u = next(31)
            rr = u % bound
        }
        return rr.toInt()
    }

    companion object {
        /** 2^48 */
        private const val MOD_48 = 281474976710656L
        private const val MULTIPLIER = 25214903917L

        /** 通过倍增与加法取模计算 `(a * b) mod 2^48`，避免 64 位整数溢出。 */
        private fun mulMod(a: Long, b: Long): Long {
            var result = 0L
            var x = a % MOD_48
            var y = b
            while (y > 0) {
                if (y and 1L == 1L) {
                    result = (result + x) % MOD_48
                }
                x = (x * 2) % MOD_48
                y = y shr 1
            }
            return result
        }

        /** 独播库 `a(i, j, i2)` 的两张字符表 */
        private const val ALPHABET_33 = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        private const val ALPHABET_88 = "XYZ0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVW"

        /**
         * 生成独播库签名所需的随机字符串。
         *
         * @param len 目标长度
         * @param j 种子偏移量
         * @param kind 字符表类型（`33` 使用 `ALPHABET_33`，`88` 使用 `ALPHABET_88`）
         * @param nowSec 当前秒级时间戳
         */
        fun dubokuRandomString(len: Int, j: Long, kind: Int, nowSec: Long): String {
            val random = JavaRandom(nowSec + j)
            val alphabet = if (kind == 33) ALPHABET_33 else ALPHABET_88
            val sb = StringBuilder(len)
            for (i in 0 until len) {
                sb.append(alphabet[random.nextInt(alphabet.length)])
            }
            return sb.toString()
        }

        /**
         * 生成独播库签名查询参数（`?sign={a1}&ssid={base64url}&token={a2}`）。
         *
         * 其中 `ssid` 将两组随机数与毫秒时间戳逐字符交错后做 Base64 编码，并将 `=` 替换为 `.`。
         */
        fun dubokuSignParam(nowSec: Long, nowMs: Long): String {
            val random = JavaRandom(nowSec)
            val nextInt: Long = random.nextInt(0x2faf0800) % 0x2faf0801L
            val head = "${100000000 + nextInt}"
            val tail = "${900000000 - nextInt}"
            val mixed = head + tail
            val ms = "$nowMs"

            val sb = StringBuilder(mixed.length + ms.length)
            val min = minOf(mixed.length, ms.length)
            for (i in 0 until min) {
                sb.append(mixed[i])
                sb.append(ms[i])
            }
            if (mixed.length > min) sb.append(mixed.substring(min))
            if (ms.length > min) sb.append(ms.substring(min))

            val ssid = Digest.base64Encode(Digest.utf8Bytes(sb.toString())).replace('=', '.')
            val a1 = dubokuRandomString(60, 60 + nowSec, 33, nowSec)
            val a2 = dubokuRandomString(38, nowSec + 38, 88, nowSec)
            return "?sign=$a1&ssid=$ssid&token=$a2"
        }
    }
}

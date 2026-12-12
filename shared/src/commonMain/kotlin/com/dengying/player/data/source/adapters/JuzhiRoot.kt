package com.dengying.player.data.source.adapters

import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.Clock
import com.dengying.player.platform.Log

/**
 * 管理桔子源业务根域的动态下发与本地缓存。
 *
 * 请求失败、响应异常或 `enabled == false` 时回退到默认根域且不抛出异常；成功结果缓存 [TTL_MS]，`enabled == false` 时不缓存。
 */
object JuzhiRoot {

    /** 根域动态下发配置文件地址。 */
    private const val ROSS_URL =
        "https://oss-1372779881.cos.ap-guangzhou.myqcloud.com/ross.txt"

    private const val CONNECT_MS = 5000
    private const val READ_MS = 5000

    /** 缓存时长：15 分钟。根域轮换不频繁，但也不能缓存太久——换域后旧域会开始 502 */
    private const val TTL_MS = 15 * 60 * 1000L

    private const val TAG = "DY/JuzhiRoot"

    private var cachedBase: String = ""
    private var cachedAt: Long = 0

    /**
     * 获取当前可用的业务根域。
     *
     * @param defaultBase 下发失败时的兜底根域（通常为 `source.api`）
     * @return 非空且不含尾斜杠的可用根域
     */
    suspend fun resolve(defaultBase: String): String {
        val now = Clock.nowMs()
        if (cachedBase.isNotEmpty() && (now - cachedAt) < TTL_MS) return cachedBase

        val resolved = fetch()
        if (resolved.isEmpty()) return defaultBase

        cachedBase = resolved
        cachedAt = now
        return resolved
    }

    /** 强制下一次 [resolve] 重新读下发文件（供自检与换域后重试用） */
    fun invalidate() {
        cachedBase = ""
        cachedAt = 0
    }

    /** 读下发文件并解析；任何一步不成立返回空串 */
    private suspend fun fetch(): String {
        val r = HttpClient.get(
            ROSS_URL,
            mapOf("User-Agent" to HttpClient.UA_SYSTEM, "Accept" to "application/json, */*"),
            CONNECT_MS, READ_MS,
        )
        if (r.status != 200) {
            Log.w(TAG, "ross.txt HTTP ${r.status}，回退默认根域")
            return ""
        }

        val domain = parseRoss(r.body)
        if (domain.isEmpty()) {
            Log.w(TAG, "ross.txt 不可用，回退默认根域")
        }
        return domain
    }

    /**
     * 解析下发文件正文并提取可用根域，不可用时返回空字符串。
     *
     * 要求顶层为 JSON 对象、`enabled` 不为 `false`（缺省按 `true` 处理），且 `domain` 非空并以 `http` 开头；返回前会移除尾斜杠。
     */
    internal fun parseRoss(body: String): String {
        val o = JsonX.parseObject(body) ?: return ""
        if (!JsonX.bool(o, "enabled", true)) return ""
        val domain = JsonX.str(o, "domain").trim().trimEnd('/')
        if (domain.isEmpty() || !domain.startsWith("http")) return ""
        return domain
    }
}

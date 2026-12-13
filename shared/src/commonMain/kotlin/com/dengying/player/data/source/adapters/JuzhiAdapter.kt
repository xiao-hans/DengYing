package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.Clock
import com.dengying.player.platform.PlatformLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * 桔子（橘汁 JuZhi）网络适配器，负责 `zone`/搜索/详情/换链端点的 HTTP 收发、6 小时二级公钥缓存与经 [JuzhiRoot.resolve] 获取的动态根域调度。
 *
 * 协议编码、加密与字段解析均委托给 [JuzhiParser]；注意搜索结果 `id`（`DramaItem.f3`）为 varint、换链 `vodPlayFrom` 须传机器标识 `Video.f9`，且 `Drama.f10`（wire type 5）需由 [Protobuf.readFields] 跳过。
 */
object JuzhiAdapter {

    private const val CONNECT_MS = 8000
    private const val READ_MS = 10000
    private const val SECOND_KEY_TTL = 6 * 60 * 60 * 1000L
    private const val NEGATIVE_TTL_MS = 60_000L

    private var cachedSecondKey: String = ""
    private var cachedSecondAt: Long = 0
    private var cachedUuid: String = ""
    private var secondKeyFailAt: Long = 0L
    private val lock = PlatformLock()

    /** 仅测试注入：固定当前时刻，生产为 null */
    internal var nowMsForTest: (() -> Long)? = null

    private fun now(): Long = nowMsForTest?.invoke() ?: Clock.nowMs()

    /** 清空二级公钥、设备标识与负缓存，供单测隔离进程级 object 状态 */
    internal fun resetForTest() {
        lock.withLock {
            cachedSecondKey = ""
            cachedSecondAt = 0L
            cachedUuid = ""
            secondKeyFailAt = 0L
        }
        nowMsForTest = null
    }

    private fun deviceUuid(): String {
        lock.withLock { cachedUuid }.takeIf { it.isNotEmpty() }?.let { return it }
        val created = JuzhiParser.newUuid()
        return lock.withLock {
            if (cachedUuid.isEmpty()) cachedUuid = created
            cachedUuid
        }
    }

    /** 构造 v5 请求头 */
    private fun v5Headers(secondLevelPublic: String): Map<String, String> =
        JuzhiParser.v5Headers(
            secondLevelPublic = secondLevelPublic,
            ts = now(),
            randomStr = JuzhiParser.rnd(16),
            uuid = deviceUuid(),
        )

    /**
     * 取当前业务根域（动态下发 + 写死兜底）。
     *
     * 所有业务请求都从这里出发，不直接用 `source.api`——后者只是兜底值。
     */
    private suspend fun base(source: CmsSource): String = JuzhiRoot.resolve(source.api)

    /** 取二级公钥（缓存 6 小时） */
    private suspend fun secondLevelKey(base: String, force: Boolean): String {
        val now = now()
        val cached = lock.withLock {
            if (force) {
                cachedSecondKey = ""
                cachedSecondAt = 0
            }
            val failedRecently =
                secondKeyFailAt != 0L && now - secondKeyFailAt < NEGATIVE_TTL_MS
            when {
                failedRecently -> ""
                cachedSecondKey.isNotEmpty() && (now - cachedSecondAt) < SECOND_KEY_TTL -> cachedSecondKey
                else -> null
            }
        }
        if (cached != null) return cached
        if (!currentCoroutineContext().isActive) return ""

        val randomStr = JuzhiParser.rnd(16)
        val body = JuzhiParser.zoneRequestBytes(now, randomStr)

        val headers = v5Headers(com.dengying.player.core.SourceSecrets.JUZHI_PRIMARY_PUBLIC_KEY)
        val r = HttpClient.postBinary(
            "$base/api/v5/find/app/zone", body, headers, CONNECT_MS, READ_MS,
        )
        if (r.status != 200) {
            val droppedAtGate = r.status == 0 && r.elapsedMs == 0L
            if (!droppedAtGate && currentCoroutineContext().isActive) {
                lock.withLock { secondKeyFailAt = now() }
            }
            return ""
        }

        val second = JuzhiParser.zoneKeyOf(r.bytes)
        if (second.isNotEmpty()) {
            lock.withLock {
                cachedSecondKey = second
                cachedSecondAt = now
                secondKeyFailAt = 0L
            }
        }
        return second
    }

    /** 业务请求：构造 SecureRequestProto 并解析 ApiResult.data */
    private suspend fun v5Request(
        base: String,
        path: String,
        fields: Map<String, String>,
    ): ByteArray? {
        val second = secondLevelKey(base, false)
        if (second.isEmpty()) return null

        val ts = Clock.nowMs()
        val body = JuzhiParser.requestBodyBytes(fields, ts, JuzhiParser.rnd(8))
        val headers = v5Headers(second)
        val r = HttpClient.postBinary("$base$path", body, headers, CONNECT_MS, READ_MS)

        if (r.status == 200) {
            val data = JuzhiParser.apiDataOf(r.bytes)
            if (data != null) return data
            if (!currentCoroutineContext().isActive) return null
            val refreshed = secondLevelKey(base, true)
            if (refreshed.isEmpty() || refreshed == second) return null
            val r2 = HttpClient.postBinary(
                "$base$path", body, v5Headers(refreshed), CONNECT_MS, READ_MS,
            )
            if (r2.status != 200) return null
            return JuzhiParser.apiDataOf(r2.bytes)
        }

        return null
    }

    /** 搜索 */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val data = v5Request(
            base(source), "/api/proto/v5/drama/search",
            mapOf("searchKeys" to keyword, "page" to "1", "pagesize" to "21"),
        )
            ?: return JuzhiParser.failed(source, "桔子请求失败（二级公钥或签名未通过）")

        return JuzhiParser.parseSearch(source, data)
    }

    /** 详情：按线路分组，每集 token = Base64({vodPlayFrom: 机器标识, playUrl: path}) */
    suspend fun detail(source: CmsSource, vodId: Long): VideoItem? {
        val data = v5Request(
            base(source), "/api/proto/v5/drama/getDetail", mapOf("id" to "$vodId"),
        ) ?: return null

        return JuzhiParser.parseDetail(source, data, vodId)
    }

    /** 换链：videoUsableUrl → ParsePlayUrlBean（f1=地址，f6=自定义头） */
    suspend fun resolvePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        if (token.isEmpty()) return PlayResolveResult()
        if (JuzhiParser.isMediaUrl(token)) return PlayResolveResult(url = token, headers = "")

        var playUrl = token
        var from2 = from
        JuzhiParser.playParamsOf(token, from)?.let { p ->
            playUrl = p.playUrl
            from2 = p.vodPlayFrom
        }
        if (JuzhiParser.isMediaUrl(playUrl) && playUrl.startsWith("http")) {
            return PlayResolveResult(url = playUrl, headers = "")
        }

        val data = v5Request(
            base(source), "/api/proto/v5/videoUsableUrl",
            mapOf("vodPlayFrom" to from2, "playUrl" to playUrl),
        ) ?: return PlayResolveResult()

        return JuzhiParser.parsePlay(data)
    }

    /** 自检入口：仅用于本地探测二级公钥是否可下发（不参与聚合链路） */
    suspend fun probeZone(source: CmsSource): Boolean =
        secondLevelKey(base(source), true).isNotEmpty()
}

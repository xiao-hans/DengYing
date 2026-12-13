package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.Clock
import com.dengying.player.platform.PlatformLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonPrimitive
import com.dengying.player.platform.UrlCodec
import kotlin.random.Random

/**
 * 瓜皮影视（WexGuaZi）网络适配器，负责设备登录注册、会话管理与各业务端点的 HTTP 编排，加解密与解析由 [GuapiParser] 承担。
 *
 * 请求需携带完整协议头；表单与签名中的 `token_id` 恒为空串，`app_user_id` 仅写入业务 JSON，分集列表取自 `Vurl/show`，换链参数平铺展开至 `VurlDetail/showOne`。
 */
object GuapiAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000
    private const val NEGATIVE_TTL_MS = 60_000L

    /** 设备身份（内存态；登录成功后可由上层落盘复用） */
    data class Session(
        val deviceId: String,
        val deviceKey: String,
        val token: String,
        /** 会话用户标识（`app_user_id`），仅写入业务 JSON，不参与表单与签名中的 `token_id`。 */
        val tokenId: String,
    )

    private data class PostOutcome(val body: String, val droppedAtGate: Boolean)

    private var session: Session? = null
    private val loginFailAt = HashMap<String, Long>()
    private val lock = PlatformLock()

    /** 仅测试注入：固定当前时刻，生产为 null */
    internal var nowMsForTest: (() -> Long)? = null

    private fun now(): Long = nowMsForTest?.invoke() ?: Clock.nowMs()

    /** 清空会话与负缓存，供单测隔离进程级 object 状态 */
    internal fun resetForTest() {
        lock.withLock {
            session = null
            loginFailAt.clear()
            pinnedBase = ""
        }
        nowMsForTest = null
    }

    /** 已验证可用的根域（5 个 base 历史上 DNS 反复横跳，首个成功者钉住，失败按序回退） */
    private var pinnedBase: String = ""

    private fun enc(s: String): String = UrlCodec.encodeForm(s)

    private fun randomHex(len: Int): String {
        val sb = StringBuilder(len)
        val chars = "0123456789ABCDEF"
        repeat(len) { sb.append(chars[Random.nextInt(16)]) }
        return sb.toString()
    }

    /** 生成设备号（固定前缀 + 4 位补零随机） */
    private fun newDeviceId(): String {
        val tail = Random.nextInt(10000)
        return SourceSecrets.GUAPI_DEVICE_PREFIX + tail.toString().padStart(4, '0')
    }

    /** 构造服务端校验所需的完整协议请求头，缺项将触发异常分支。 */
    private fun headers(base: String, deviceId: String): Map<String, String> = mapOf(
        "Content-Type" to "application/x-www-form-urlencoded",
        "User-Agent" to SourceSecrets.GUAPI_UA,
        "Ver" to SourceSecrets.GUAPI_VERSION_NAME,
        "api-ver" to SourceSecrets.GUAPI_VERSION_NAME,
        "Version" to SourceSecrets.GUAPI_VERSION_CODE,
        "PackageName" to SourceSecrets.GUAPI_PACKAGE,
        "code" to SourceSecrets.GUAPI_CHANNEL,
        "deviceId" to deviceId,
        "lang" to "zh_cn",
        "Cache-Control" to "no-cache",
        "Referer" to base,
    )

    /**组装签名表单（**字段顺序即协议，不可调换**；`token_id` 恒空串） */
    private fun buildForm(bizJson: String, sess: Session): String {
        val ts = (Clock.nowMs() / 1000).toString()
        val requestKey = GuapiParser.requestKey(bizJson)
        val keys = GuapiParser.keysField()
        val core = GuapiParser.signatureCore("", sess.token, ts, requestKey, keys)
        val signature = GuapiParser.signature(core)

        return listOf(
            "token_id=",
            "token=${enc(sess.token)}",
            "phone_type=1",
            "request_key=${enc(requestKey)}",
            "app_id=1",
            "time=$ts",
            "keys=${enc(keys)}",
            "signature=$signature",
            "phone_model=${enc(SourceSecrets.GUAPI_PHONE_MODEL)}",
            "ad_version=1",
        ).joinToString("&")
    }

    /**
     * 发一次 POST（签名表单 + 协议头全集），按钉住根域优先、失败按序回退；
     * 返回**原始信封**文本（信封可解析即视为该根域可用并钉住），全败返回空串。
     */
    private suspend fun post(
        source: CmsSource,
        path: String,
        bizJson: String,
        sess: Session,
    ): PostOutcome {
        val bases = buildList {
            val pinned = lock.withLock { pinnedBase }
            if (pinned.isNotEmpty()) add(pinned)
            add(source.api)
            addAll(source.mirrors)
        }.distinct()
        for (b in bases) {
            if (!currentCoroutineContext().isActive) return PostOutcome("", false)
            val r = HttpClient.post(
                "$b$path", buildForm(bizJson, sess), headers(b, sess.deviceId), CONNECT_MS, READ_MS,
            )
            if (r.status == 0 && r.elapsedMs == 0L) {
                return PostOutcome("", true)
            }
            if (r.status in 400..499) break
            if (r.status != 200 || r.body.isEmpty()) continue
            if (JsonX.parseObject(r.body) != null) {
                lock.withLock { pinnedBase = b }
                return PostOutcome(r.body, false)
            }
        }
        return PostOutcome("", false)
    }

    private suspend fun rememberLoginFailure(source: CmsSource) {
        if (!currentCoroutineContext().isActive) return
        val at = now()
        lock.withLock { loginFailAt[source.key] = at }
    }

    /** 请求并剥信封；业务码错误 / 解密失败 / 全根域失败都返回空串 */
    private suspend fun callRaw(
        source: CmsSource,
        path: String,
        bizJson: String,
        sess: Session,
    ): PostOutcome {
        val outcome = post(source, path, bizJson, sess)
        if (outcome.body.isEmpty()) return outcome
        return PostOutcome(GuapiParser.unwrapEnvelope(outcome.body), outcome.droppedAtGate)
    }

    /**
     * 登录或自动注册设备以获取会话令牌，失败时返回 `null`。
     *
     * 优先尝试 `signIn`，未注册设备返回 403 时自动以随机 40 位大写 hex 作为 `new_key` 调用 `signUp` 完成注册。
     */
    suspend fun login(source: CmsSource): Session? {
        lock.withLock { session }?.let { if (it.token.isNotEmpty()) return it }
        val recentlyFailed = lock.withLock {
            val at = loginFailAt[source.key] ?: 0L
            at != 0L && now() - at < NEGATIVE_TTL_MS
        }
        if (recentlyFailed) return null

        val sess = Session(
            deviceId = newDeviceId(),
            deviceKey = randomHex(40),
            token = "",
            tokenId = "",
        )
        val signInBody = JsonX.buildObject(
            "new_key" to sess.deviceKey,
            "old_key" to SourceSecrets.GUAPI_OLD_KEY,
        ).toString()
        val signIn = callRaw(source, "/App/Authentication/Device/signIn", signInBody, sess)
        if (signIn.droppedAtGate || !currentCoroutineContext().isActive) return null
        var text = signIn.body
        if (text.isEmpty()) {
            val signUpBody = JsonX.buildObject(
                "new_key" to sess.deviceKey,
                "old_key" to SourceSecrets.GUAPI_OLD_KEY,
                "phone_type" to 1,
                "code" to "",
            ).toString()
            val signUp = callRaw(source, "/App/Authentication/Device/signUp", signUpBody, sess)
            if (signUp.droppedAtGate || !currentCoroutineContext().isActive) return null
            text = signUp.body
        }
        if (text.isEmpty()) {
            rememberLoginFailure(source)
            return null
        }

        val parsed = JsonX.parseObject(text)
        if (parsed == null) {
            rememberLoginFailure(source)
            return null
        }
        val token = JsonX.str(parsed, "token", "")
        if (token.isEmpty()) {
            rememberLoginFailure(source)
            return null
        }
        val out = Session(sess.deviceId, sess.deviceKey, token, appUserIdOf(parsed["app_user_id"]))
        lock.withLock {
            session = out
            loginFailAt.remove(source.key)
        }
        return out
    }

    /** 转换 `app_user_id` 三态值：缺失或 `null` 返回 `""`，数值类型转为整型字符串，其余类型保留原始文本。 */
    private fun appUserIdOf(e: kotlinx.serialization.json.JsonElement?): String {
        if (e == null || JsonX.isNull(e)) return ""
        val p = e as? JsonPrimitive ?: return JsonX.textOf(e, "")
        if (p.isString) return p.content
        return p.content.toDoubleOrNull()?.toLong()?.toString() ?: p.content
    }

    /** 搜索 */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val sess = login(source)
            ?: return GuapiParser.failed(source, "设备登录未通过（signIn/signUp 均失败，见注释）")

        val biz = JsonX.buildObject(
            "keywords" to keyword,
            "ns" to "",
            "nt" to (Clock.nowMs() / 1000).toString(),
            "order_val" to "1",
        ).toString()

        val text = callRaw(source, "/App/Index/findMoreVod", biz, sess).body
        return GuapiParser.parseSearch(source, text)
    }

    /**
     * 组合 `playInfo`（影片基础信息）与 `Vurl/show`（分集与线路令牌）获取详情。
     *
     * `Vurl/show` 失败时仍回落返回裸 `playInfo` 条目，不整体失败。
     */
    suspend fun detail(source: CmsSource, vodId: Long): VideoItem? {
        val sess = login(source) ?: return null
        val infoBiz = JsonX.buildObject(
            "token_id" to sess.tokenId,
            "vod_id" to vodId.toString(),
            "mobile_time" to (Clock.nowMs() / 1000).toString(),
            "token" to sess.token,
        ).toString()

        val info = GuapiParser.parseDetail(
            source, callRaw(source, "/App/IndexPlay/playInfo", infoBiz, sess).body, vodId,
        ) ?: return null

        val vurlBiz = JsonX.buildObject(
            "vurl_cloud_id" to "2",
            "vod_d_id" to vodId.toString(),
        ).toString()
        val vurlText = callRaw(source, "/App/Resource/Vurl/show", vurlBiz, sess).body
        if (vurlText.isEmpty()) return info
        return GuapiParser.parseVurl(source, vurlText, vodId, info.vod_name, info.vod_pic) ?: info
    }

    /** 播放换链：线路 param 串 → showOne（业务体 = param 平铺展开）→ data.url */
    suspend fun resolvePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        val sess = login(source) ?: return PlayResolveResult()
        if (token.isEmpty()) return PlayResolveResult()

        val text =
            callRaw(source, "/App/Resource/VurlDetail/showOne", GuapiParser.expandParam(token), sess)
                .body
        val r = GuapiParser.parsePlay(text)
        if (r.url.isEmpty()) return r
        return PlayResolveResult(
            url = r.url,
            headers = JsonX.buildObject(
                "User-Agent" to SourceSecrets.GUAPI_UA,
                "Referer" to SourceSecrets.GUAPI_STREAM_REFERER,
            ).toString(),
        )
    }
}

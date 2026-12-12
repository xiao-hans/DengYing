package com.dengying.player.domain.ui

/**
 * 待播放 URL 的安全校验工具，不发起网络请求。
 *
 * 仅接受 `http` / `https` 协议并拒绝内网、回环及链路本地地址以防范 SSRF；命中来源清单的主机直接放行，未命中的公网主机（如 CDN）放行并标记 `offList` 供上层决策。
 */
object UrlGuard {

    /** 拒绝文案（要能行动：告诉用户该怎么办） */
    const val NOTICE_BAD_SCHEME = "播放地址协议不受支持，只允许 http/https"
    const val NOTICE_PRIVATE = "播放地址指向本机或内网，已拒绝"
    const val NOTICE_EMPTY = "播放地址为空"

    /** 校验结论 */
    enum class Verdict { Ok, OkOffList, RejectScheme, RejectPrivate, RejectEmpty }

    data class Result(
        val verdict: Verdict,
        /** 是否允许进入网络层 */
        val allowed: Boolean,
        /** 是否未命中来源清单（放行但需可观测） */
        val offList: Boolean,
        /** 拒绝时的可行动提示；放行时为空串 */
        val notice: String,
    )

    /** 取 URL 的协议（小写）；无协议返回空串 */
    fun schemeOf(url: String): String {
        val i = url.indexOf("://")
        if (i <= 0) return ""
        return url.substring(0, i).lowercase()
    }

    /**
     * 取主机名（小写，去除端口与用户信息）。
     *
     * 解析失败返回空串——调用方据此判 `RejectEmpty`/`RejectPrivate`。
     */
    fun hostOf(url: String): String {
        val s = schemeOf(url)
        if (s.isEmpty()) return ""
        var rest = url.substring(s.length + 3)

        val slash = rest.indexOf('/').let { if (it < 0) rest.length else it }
        val query = rest.indexOf('?').let { if (it < 0) rest.length else it }
        val frag = rest.indexOf('#').let { if (it < 0) rest.length else it }
        val end = minOf(slash, query, frag)
        rest = rest.substring(0, end)

        val at = rest.lastIndexOf('@')
        if (at >= 0) rest = rest.substring(at + 1)

        val close = rest.lastIndexOf(']')
        val colon = rest.lastIndexOf(':')
        if (colon > close) rest = rest.substring(0, colon)

        if (rest.startsWith("[") && rest.endsWith("]")) {
            rest = rest.substring(1, rest.length - 1)
        }
        return rest.lowercase()
    }

    /** 是否 IPv4 字面量 */
    private fun isIpv4(h: String): Boolean {
        val parts = h.split('.')
        if (parts.size != 4) return false
        for (p in parts) {
            if (p.isEmpty() || p.length > 3) return false
            if (!p.all { it in '0'..'9' }) return false
            val n = p.toIntOrNull() ?: return false
            if (n < 0 || n > 255) return false
        }
        return true
    }

    /** 是否 IPv6 字面量（粗判：含冒号且只由十六进制与冒号组成） */
    private fun isIpv6(h: String): Boolean {
        if (!h.contains(':')) return false
        return h.all { c ->
            val l = c.lowercaseChar()
            (l in '0'..'9') || (l in 'a'..'f') || l == ':'
        }
    }

    /**
     * 判断主机名或 IP 是否属于内网、回环或链路本地地址。
     *
     * 覆盖回环（`127/8`、`::1`）、私有网段（`10/8`、`172.16/12`、`192.168/16`、`fc00::/7`）、链路本地（`169.254/16`、`fe80::/10`）、`0.0.0.0/8` 及 `localhost` 等本地名称。
     */
    fun isPrivateHost(h: String): Boolean {
        if (h.isEmpty()) return true
        if (h == "localhost" || h.endsWith(".localhost") || h == "local") return true

        if (isIpv4(h)) {
            val p = h.split('.')
            val a = p[0].toInt()
            val b = p[1].toInt()
            if (a == 127) return true
            if (a == 10) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
            if (a == 169 && b == 254) return true
            if (a == 0) return true
            return false
        }

        if (isIpv6(h)) {
            val l = h.lowercase()
            if (l == "::1" || l == "::") return true
            if (l.startsWith("fe80")) return true
            if (l.isNotEmpty() && l[0] == 'f' && l.length > 1 && (l[1] == 'c' || l[1] == 'd')) {
                return true
            }
            return false
        }
        return false
    }

    /**
     * 校验待播放地址的协议合法性与主机安全性。
     *
     * @param url 路由参数或适配器解析出的播放地址
     * @param knownHosts 来源清单的主机集合（小写），命中时直接放行
     */
    fun checkPlayUrl(url: String?, knownHosts: List<String>): Result {
        val raw = url ?: ""
        if (raw.trim().isEmpty()) {
            return Result(Verdict.RejectEmpty, false, false, NOTICE_EMPTY)
        }
        val s = schemeOf(raw)
        if (s != "http" && s != "https") {
            return Result(Verdict.RejectScheme, false, false, NOTICE_BAD_SCHEME)
        }
        val h = hostOf(raw)
        if (h.isEmpty() || isPrivateHost(h)) {
            return Result(Verdict.RejectPrivate, false, false, NOTICE_PRIVATE)
        }
        for (k in knownHosts) {
            if (k.isNotEmpty() && k == h) {
                return Result(Verdict.Ok, true, false, "")
            }
        }
        return Result(Verdict.OkOffList, true, true, "")
    }

    /** 从一组源地址里提取主机集合（供 [checkPlayUrl] 使用） */
    fun hostsOf(apis: List<String>): List<String> {
        val out = ArrayList<String>(apis.size)
        for (a in apis) {
            val h = hostOf(a)
            if (h.isNotEmpty() && !out.contains(h)) out += h
        }
        return out
    }
}

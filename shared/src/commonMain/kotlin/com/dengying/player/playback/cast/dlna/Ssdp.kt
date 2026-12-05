package com.dengying.player.playback.cast.dlna

/**
 * SSDP 报文构造与响应解析 —— 纯字符串处理，不碰 socket。
 *
 * ## 为什么单独抽出来
 *
 * 发现阶段最容易出错的两件事都发生在字符串层面：M-SEARCH 报文的头顺序、
 * 响应里 `LOCATION` 大小写不统一。把这些放进 `:app` 会和 socket、线程、
 * 主线程回调缠在一起，只能靠真机试；抽到 `commonMain` 后可以直接进
 * commonTest（NFR-009 口径：判定类逻辑必须可离线验证）。
 *
 * socket 的收发在 `:app` 的 `DlnaDiscovery`，本对象只负责「造报文 / 认报文」。
 */
object Ssdp {

    /** SSDP 固定组播地址与端口（UPnP 1.1 §1.3.2）。 */
    const val GROUP = "239.255.255.250"
    const val PORT = 1900

    /** 只找「能放视频的设备」——路由器、打印机也会应答 ssdp:all，不能全信。 */
    const val ST_MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"

    /** 兜底发现：部分国产电视只应答 ssdp:all，不应答具体设备类型。 */
    const val ST_ALL = "ssdp:all"

    /** 设备发现响应。只留后续流程真正用得上的四个字段。 */
    data class Response(
        /** 设备描述 XML 的绝对地址，后续抓 friendlyName 与 AVTransport 控制地址都靠它 */
        val location: String,
        val st: String,
        val usn: String,
        val server: String,
    )

    /**
     * 造一条 M-SEARCH 请求。
     *
     * `MX` 是接收端随机延迟上界（秒）：给 3 秒，客厅里的设备才不会在同一毫秒
     * 把包全砸回来。`MAN` 必须带双引号，少了引号多数接收端直接不应答。
     */
    fun searchRequest(st: String, mx: Int = 3): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: ").append(GROUP).append(':').append(PORT).append("\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: ").append(mx).append("\r\n")
        append("ST: ").append(st).append("\r\n")
        // 部分接收端（尤其老款盒子）按 UA 判断客户端类型，空 UA 会被忽略。
        append("USER-AGENT: DengYing/1.4 Android UPnP/1.1\r\n")
        append("\r\n")
    }

    /**
     * 解析一条发现响应。
     *
     * 宽松策略：首行必须是 200，但头名大小写不敏感、行尾允许 `\n`（个别设备
     * 不守 CRLF）。缺 `LOCATION` 的响应对本功能没有意义，直接返回 null 丢弃。
     */
    fun parseResponse(raw: String): Response? {
        val lines = raw.split("\r\n", "\n").filter { it.isNotEmpty() }
        val statusLine = lines.firstOrNull() ?: return null
        if (!statusLine.contains("200")) return null
        var location = ""
        var st = ""
        var usn = ""
        var server = ""
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when (key) {
                "location" -> location = value
                "st" -> st = value
                "usn" -> usn = value
                "server" -> server = value
            }
        }
        if (location.isEmpty()) return null
        if (!location.startsWith("http://", ignoreCase = true) &&
            !location.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return Response(location = location, st = st, usn = usn, server = server)
    }

    /**
     * 这条响应值不值得继续抓设备描述。
     *
     * `ssdp:all` 的应答里 ST 五花八门：`upnp:rootdevice`、`uuid:xxx`、
     * `urn:...:device:xxx:1`、`urn:...:service:xxx:1` 都可能出现。
     * 只放行前两种设备级 ST —— 服务级 ST 会让我们对同一台设备重复抓描述，
     * 却被后面的 AVTransport 校验判掉，纯属浪费一次 HTTP。
     */
    fun isCandidateResponse(st: String): Boolean {
        val s = st.trim()
        if (s.isEmpty()) return false
        if (s.equals("upnp:rootdevice", ignoreCase = true)) return true
        return s.contains(":device:", ignoreCase = true)
    }

    /**
     * 按 `LOCATION` 去重。
     *
     * 同一台电视应答 ssdp:all 时会回 2~4 条（rootdevice / uuid / device），
     * LOCATION 完全相同。去重键用 LOCATION 而不是 USN，因为后续真正要抓的是
     * 那个 XML，同址多份描述没有意义。
     */
    fun dedupe(responses: List<Response>): List<Response> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Response>()
        for (r in responses) {
            if (seen.add(r.location)) out += r
        }
        return out
    }
}

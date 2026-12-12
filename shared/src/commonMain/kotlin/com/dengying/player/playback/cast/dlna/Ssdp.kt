package com.dengying.player.playback.cast.dlna

/** SSDP 报文构造与响应解析，仅处理纯字符串，不涉及 socket 收发。 */
object Ssdp {

    /** SSDP 固定组播地址与端口。 */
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
     * 构造 SSDP M-SEARCH 发现请求报文。
     *
     * 请求头 `MAN` 必须包含双引号，否则多数接收端不会应答。
     *
     * @param mx 接收端随机延迟响应的上界（秒）
     */
    fun searchRequest(st: String, mx: Int = 3): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: ").append(GROUP).append(':').append(PORT).append("\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: ").append(mx).append("\r\n")
        append("ST: ").append(st).append("\r\n")
        append("USER-AGENT: DengYing/1.4 Android UPnP/1.1\r\n")
        append("\r\n")
    }

    /**
     * 解析单条 SSDP 发现响应报文。
     *
     * 要求状态行必须为 200，头字段名大小写不敏感并兼容 `\n` 与 `\r\n` 换行；缺少 `LOCATION` 时返回 `null`。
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
     * 判断响应的 ST 类型是否值得继续抓取设备描述。
     *
     * 仅放行设备级 ST，过滤服务级 ST 以避免对同一设备重复发起 HTTP 描述请求。
     */
    fun isCandidateResponse(st: String): Boolean {
        val s = st.trim()
        if (s.isEmpty()) return false
        if (s.equals("upnp:rootdevice", ignoreCase = true)) return true
        return s.contains(":device:", ignoreCase = true)
    }

    /**
     * 按 `LOCATION` 对发现响应去重。
     *
     * 使用描述文件地址而非 `USN` 作为去重键，避免对同一设备的多个子类型应答重复抓取 XML。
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

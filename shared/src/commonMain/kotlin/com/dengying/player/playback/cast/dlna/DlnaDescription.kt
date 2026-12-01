package com.dengying.player.playback.cast.dlna

/**
 * 设备描述（Device Description）解析 —— 从 SSDP 给的 LOCATION 里挖出两样东西：
 * 电视的显示名，以及 AVTransport 服务的控制地址。
 *
 * ## 为什么不用现成解析器
 *
 * `commonMain` 不能出现 `javax.xml` / `org.w3c`（Kotlin/Native 没有），而设备描述
 * 的结构在 UPnP 里是固定的 `<device><friendlyName>` +
 * `<serviceList><service><serviceType><controlURL>`。为这点结构引一个 XML 库
 * 或写 expect/actual，成本远大于收益。故这里用「按本地名取标签」的最小实现，
 * 并且在 `commonTest` 里用真实厂商的报文片段覆盖命名空间前缀、单双引号、
 * 相对 controlURL 这几种变体。
 *
 * ## 为什么要校验 AVTransport
 *
 * 只应答 `MediaRenderer` 不等于能投 —— 有的音箱/相框只带 RenderingControl，
 * 没有 AVTransport。抓到描述后必须确认 AVTransport 的控制地址存在，否则
 * 用户选中后必然在 `SetAVTransportURI` 阶段失败。
 */
object DlnaDescription {

    /**
     * 一台可投设备的关键信息。
     *
     * [controlUrl] 必须是**绝对**地址：接收端给的多半是相对路径（`/AVTransport/control`），
     * 拼错的后果是 SOAP 请求发到本机而不是电视，表现为「点了没反应」。
     */
    data class Device(
        val friendlyName: String,
        val modelName: String,
        val controlUrl: String,
        /**
         * 设备自报的 AVTransport 服务类型，例如 `urn:schemas-upnp-org:service:AVTransport:2`。
         *
         * 【为什么必须原样留着】`SOAPACTION` 头里的服务类型要和设备描述逐字一致。
         * 恒用 `:1` 时，只声明 `:2` 的设备（部分索尼/松下机型）会回
         * `UPnPError 401 Invalid Action`，表现为「设备能搜到、点了投不上去」。
         */
        val serviceType: String,
    )

    /** 一个 AVTransport 服务地址 + 它的服务类型，两者必须来自同一个 service 块。 */
    data class AvTransportService(val controlUrl: String, val serviceType: String)

    /** AVTransport 服务类型前缀；版本号 1 是通用口径，个别设备回 2 也要认。 */
    private const val AV_TRANSPORT = "AVTransport"

    private val SERVICE_BLOCK = Regex(
        "<(?:[A-Za-z0-9_.-]+:)?service\\b[^>]*>([\\s\\S]*?)</(?:[A-Za-z0-9_.-]+:)?service>",
    )

    /**
     * 解析设备描述。
     *
     * @param xml LOCATION 返回的 XML 原文
     * @param location 该 XML 的地址，相对 controlURL 以它为基准
     * @return 缺 friendlyName 或缺 AVTransport 控制地址时返回 null —— 宁可不出现在
     *         设备列表里，也不要给用户一个必然失败的入口
     */
    fun parse(xml: String, location: String): Device? {
        val name = text(xml, "friendlyName")?.takeIf { it.isNotBlank() } ?: return null
        val model = text(xml, "modelName").orEmpty()
        val service = findAvTransportService(xml, location) ?: return null
        return Device(
            friendlyName = name,
            modelName = model,
            controlUrl = service.controlUrl,
            serviceType = service.serviceType,
        )
    }

    /**
     * 取出 AVTransport 的控制地址与**它自己的服务类型**。
     *
     * 必须「同一个 service 块内」同时匹配 serviceType 与 controlURL：设备描述里
     * 常有多个服务（ConnectionManager / RenderingControl / AVTransport），
     * 跨块取值会拼出一个不存在的地址，服务版本号也会张冠李戴。
     */
    fun findAvTransportService(xml: String, location: String): AvTransportService? {
        for (match in SERVICE_BLOCK.findAll(xml)) {
            val block = match.groupValues[1]
            val type = text(block, "serviceType")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!type.contains(AV_TRANSPORT, ignoreCase = true)) continue
            val raw = text(block, "controlURL")?.takeIf { it.isNotBlank() } ?: continue
            return AvTransportService(
                controlUrl = resolveUrl(location, raw),
                // 少数老设备的 serviceType 不带 urn 前缀，这种报文按通用口径兜底。
                serviceType = type.takeIf { it.startsWith("urn:", ignoreCase = true) }
                    ?: DlnaSoap.AV_TRANSPORT_SERVICE,
            )
        }
        return null
    }

    /** 只要控制地址时的便捷入口；保留原签名，避免调用方各自拼解析逻辑。 */
    fun findAvTransportControlUrl(xml: String, location: String): String? =
        findAvTransportService(xml, location)?.controlUrl

    /** 取第一个同名标签的文本（允许命名空间前缀，如 `<upnp:friendlyName>`）。 */
    fun text(xml: String, localName: String): String? {
        val re = Regex(
            "<(?:[A-Za-z0-9_.-]+:)?$localName\\b[^>]*>([\\s\\S]*?)</(?:[A-Za-z0-9_.-]+:)?$localName>",
            RegexOption.IGNORE_CASE,
        )
        val raw = re.find(xml)?.groupValues?.get(1) ?: return null
        return unescape(raw.trim())
    }

    /**
     * 把接收端给的相对地址解析成绝对地址（RFC 3986 的够用子集）。
     *
     * 覆盖 4 种实际会遇到的形态：
     *  - 绝对：`http://192.168.1.5:8080/x` 直接用；
     *  - 协议相对：`//192.168.1.5/x` 补协议；
     *  - 根相对：`/AVTransport/control` 补协议+主机；
     *  - 路径相对：`AVTransport/control` 以 LOCATION 所在目录为基准。
     */
    fun resolveUrl(base: String, ref: String): String {
        val r = ref.trim()
        if (r.isEmpty()) return base
        if (r.startsWith("http://", ignoreCase = true) || r.startsWith("https://", ignoreCase = true)) {
            return r
        }
        val schemeEnd = base.indexOf("://")
        val scheme = if (schemeEnd > 0) base.substring(0, schemeEnd) else "http"
        val rest = if (schemeEnd > 0) base.substring(schemeEnd + 3) else base
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val basePath = if (slash >= 0) rest.substring(slash) else "/"
        return when {
            r.startsWith("//") -> "$scheme:$r"
            r.startsWith("/") -> "$scheme://$authority${normalizePath(r)}"
            else -> {
                val dir = basePath.substringBeforeLast('/', "")
                "$scheme://$authority${normalizePath("$dir/$r")}"
            }
        }
    }

    /** 消掉 `.` 与 `..`；空段（连续 `//`）也一并收紧，否则拼出的地址里会多出空目录。 */
    fun normalizePath(path: String): String {
        val absolute = path.startsWith("/")
        val segs = path.split('/')
        val out = mutableListOf<String>()
        for (seg in segs) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out += seg
            }
        }
        val body = out.joinToString("/")
        return if (absolute) "/$body" else body
    }

    /** 只解设备描述里会出现的 5 个实体与数字引用，够用且不引入依赖。 */
    fun unescape(s: String): String {
        if ('&' !in s) return s
        return buildString {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '&') {
                    append(c)
                    i++
                    continue
                }
                val semi = s.indexOf(';', i)
                if (semi < 0) {
                    append(c)
                    i++
                    continue
                }
                val entity = s.substring(i + 1, semi)
                val decoded = when {
                    entity == "amp" -> "&"
                    entity == "lt" -> "<"
                    entity == "gt" -> ">"
                    entity == "quot" -> "\""
                    entity == "apos" -> "'"
                    entity.startsWith("#x", ignoreCase = true) ->
                        entity.drop(2).toIntOrNull(16)?.let { code -> codePointToString(code) }
                    entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let { codePointToString(it) }
                    else -> null
                }
                if (decoded == null) {
                    append(c)
                    i++
                } else {
                    append(decoded)
                    i = semi + 1
                }
            }
        }
    }

    /**
     * 数字实体转字符。
     *
     * 【为什么要处理辅助平面】`&#x1F600;` 这类超过 U+FFFF 的码点不能直接
     * `toChar()`——那会被截成半个代理项，拼出来的片名是乱码。
     * 必须按 UTF-16 规则拆成高低代理两个 char。
     */
    private fun codePointToString(code: Int): String? {
        if (code !in 0..0x10FFFF) return null
        if (code <= 0xFFFF) return code.toChar().toString()
        val offset = code - 0x10000
        val high = (0xD800 + (offset shr 10)).toChar()
        val low = (0xDC00 + (offset and 0x3FF)).toChar()
        return "$high$low"
    }
}

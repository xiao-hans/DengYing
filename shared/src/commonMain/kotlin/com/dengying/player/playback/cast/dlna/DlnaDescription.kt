package com.dengying.player.playback.cast.dlna

/**
 * UPnP/DLNA 设备描述 XML 解析器，用于从设备描述中提取显示名称及 `AVTransport` 服务控制地址。
 *
 * 在跨平台层按标签本地名轻量解析，不依赖 JVM XML 库，并强制校验 `AVTransport` 控制地址存在以过滤不支持投屏的渲染器。
 */
object DlnaDescription {

    /** 解析后的可投屏 DLNA 设备信息；其中的 [controlUrl] 须为已解析的绝对控制地址。 */
    data class Device(
        val friendlyName: String,
        val modelName: String,
        val controlUrl: String,
        /**
         * 设备声明的 `AVTransport` 服务类型（如 `urn:schemas-upnp-org:service:AVTransport:2`）；后续 `SOAPACTION` 请求头须原样使用该值而非硬编码版本。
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
     * 解析 DLNA 设备描述 XML。
     *
     * @param xml 设备 `LOCATION` 返回的 XML 原文
     * @param location 设备描述文档地址，用作相对 `controlURL` 的解析基准
     * @return 缺少 `friendlyName` 或有效 `AVTransport` 控制地址时返回 null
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

    /** 在设备描述 XML 中查找 `AVTransport` 服务，在同一 `<service>` 块内同时提取服务类型与控制地址，避免与其他服务混用。 */
    fun findAvTransportService(xml: String, location: String): AvTransportService? {
        for (match in SERVICE_BLOCK.findAll(xml)) {
            val block = match.groupValues[1]
            val type = text(block, "serviceType")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!type.contains(AV_TRANSPORT, ignoreCase = true)) continue
            val raw = text(block, "controlURL")?.takeIf { it.isNotBlank() } ?: continue
            return AvTransportService(
                controlUrl = resolveUrl(location, raw),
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

    /** 基于基准 URL 将设备描述中的控制路径解析为绝对 URL，支持绝对地址、协议相对、根相对与路径相对四种形式。 */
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

    /** 将 Unicode 码点转换为字符串；对超过 `U+FFFF` 的辅助平面码点按 UTF-16 规则拆分为高低代理对。 */
    private fun codePointToString(code: Int): String? {
        if (code !in 0..0x10FFFF) return null
        if (code <= 0xFFFF) return code.toChar().toString()
        val offset = code - 0x10000
        val high = (0xD800 + (offset shr 10)).toChar()
        val low = (0xDC00 + (offset and 0x3FF)).toChar()
        return "$high$low"
    }
}

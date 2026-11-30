package com.dengying.player.playback.cast.dlna

/**
 * DIDL-Lite 元数据与 AVTransport SOAP 报文 —— 投屏下发阶段的两份「信封」。
 *
 * ## 为什么要带元数据
 *
 * `SetAVTransportURI` 只给 URL 时，多数电视会把它当「未知媒体」——能播但不显示
 * 片名，个别机型直接拒绝。带上 DIDL-Lite 后电视上显示的是片名而不是一串 URL，
 * 这也是各家用投屏 App 的实际口径。
 *
 * ## 为什么要两层转义
 *
 * DIDL-Lite 是一段 XML，却要塞进 SOAP 的 `<CurrentURIMetaData>` 文本节点里，
 * 所以先按 XML 规则转义一次，再由 SOAP 外壳统一转义一次。片名里出现 `&`
 * （例如「A&B 合集」）时，少这一层就会让电视端解析报 402 错误。
 *
 * 纯字符串逻辑，全部可进 commonTest；收发在 `:app` 的 `DlnaCastController`。
 */
object DlnaSoap {

    /** AVTransport 服务类型；个别设备回 `:2`，下发时按收到的类型原样拼回去。 */
    const val AV_TRANSPORT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"

    /** 投屏成功后电视的状态；用于判断「还在播」还是「已被用户从电视端退出」。 */
    enum class TransportState {
        Playing,
        Paused,
        Stopped,
        Transitioning,
        Unknown,
    }

    /** SOAP 动作名，与 `SOAPACTION` 头里 `#` 后面那一段必须逐字一致。 */
    enum class Action(val raw: String) {
        SetAvTransportUri("SetAVTransportURI"),
        Play("Play"),
        Pause("Pause"),
        Stop("Stop"),
        Seek("Seek"),
        GetTransportInfo("GetTransportInfo"),
    }

    /** `SOAPACTION` 头的值，带引号；不带引号部分设备回 500。 */
    fun soapActionHeader(action: Action, serviceType: String = AV_TRANSPORT_SERVICE): String =
        "\"$serviceType#${action.raw}\""

    /** 造 DIDL-Lite 元数据。 */
    fun didlLite(title: String, url: String, contentType: String): String {
        val mime = contentType.ifEmpty { mimeFromUrl(url) }
        return buildString {
            append("<DIDL-Lite ")
            append("xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
            append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
            append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"1\">")
            append("<dc:title>").append(escape(title)).append("</dc:title>")
            append("<upnp:class>object.item.videoItem</upnp:class>")
            append("<res protocolInfo=\"http-get:*:").append(escape(mime)).append(":*\">")
            append(escape(url))
            append("</res>")
            append("</item>")
            append("</DIDL-Lite>")
        }
    }

    /** 指定播放地址。`metadata` 为已经转义好的 DIDL-Lite 原文。 */
    fun setAvTransportUri(url: String, metadata: String, serviceType: String = AV_TRANSPORT_SERVICE): String =
        envelope(
            action = Action.SetAvTransportUri,
            serviceType = serviceType,
            args = listOf(
                "InstanceID" to "0",
                "CurrentURI" to escape(url),
                "CurrentURIMetaData" to escape(metadata),
            ),
        )

    fun play(serviceType: String = AV_TRANSPORT_SERVICE): String =
        envelope(Action.Play, serviceType, listOf("InstanceID" to "0", "Speed" to "1"))

    fun pause(serviceType: String = AV_TRANSPORT_SERVICE): String =
        envelope(Action.Pause, serviceType, listOf("InstanceID" to "0"))

    fun stop(serviceType: String = AV_TRANSPORT_SERVICE): String =
        envelope(Action.Stop, serviceType, listOf("InstanceID" to "0"))

    /** 跳到指定位置起播：断开投屏后本机续播的进度要对得上，不能从 0 开始。 */
    fun seek(positionMs: Long, serviceType: String = AV_TRANSPORT_SERVICE): String =
        envelope(
            Action.Seek,
            serviceType,
            listOf(
                "InstanceID" to "0",
                "Unit" to "REL_TIME",
                "Target" to formatRelTime(positionMs),
            ),
        )

    fun getTransportInfo(serviceType: String = AV_TRANSPORT_SERVICE): String =
        envelope(Action.GetTransportInfo, serviceType, listOf("InstanceID" to "0"))

    /** SOAP 外壳：`s:` 前缀必带，缺命名空间的报文设备会当非法 XML 拒掉。 */
    fun envelope(
        action: Action,
        serviceType: String,
        args: List<Pair<String, String>>,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<s:Envelope s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\" ")
        append("xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">")
        append("<s:Body>")
        append("<u:").append(action.raw).append(" xmlns:u=\"").append(serviceType).append("\">")
        for ((key, value) in args) {
            append("<").append(key).append(">").append(value).append("</").append(key).append(">")
        }
        append("</u:").append(action.raw).append(">")
        append("</s:Body>")
        append("</s:Envelope>")
    }

    /** 从 `GetTransportInfo` 的响应里取 `CurrentTransportState`。 */
    fun parseTransportState(responseXml: String): TransportState {
        val raw = DlnaDescription.text(responseXml, "CurrentTransportState") ?: return TransportState.Unknown
        return when (raw.trim().uppercase()) {
            "PLAYING" -> TransportState.Playing
            "PAUSED_PLAYBACK", "PAUSED_RECORDING", "PAUSED" -> TransportState.Paused
            "STOPPED", "NO_MEDIA_PRESENT" -> TransportState.Stopped
            "TRANSITIONING", "RECORDING" -> TransportState.Transitioning
            else -> TransportState.Unknown
        }
    }

    /**
     * SOAP 故障判定。
     *
     * 设备返回 500 + `<s:Fault>` 是「命令被拒」；返回 200 但缺动作响应字段，
     * 也算失败——这种情况在老款电视上出现过，只看状态码会把失败当成功。
     */
    fun isFault(statusCode: Int, body: String): Boolean {
        if (statusCode !in 200..299) return true
        return SOAP_FAULT.containsMatchIn(body)
    }

    /**
     * 故障元素带命名空间前缀（实际抓到的都是 `<s:Fault>` 或 `<SOAP-ENV:Fault>`），
     * 所以不能只匹配字面 `<Fault` —— 前缀一出现就会漏判，把失败当成功。
     */
    private val SOAP_FAULT = Regex("<(?:[A-Za-z0-9_.-]+:)?Fault\\b", RegexOption.IGNORE_CASE)

    /** `REL_TIME` 的格式固定 `HH:MM:SS`，毫秒要截断而不是四舍五入（避免往前跳 1 秒）。 */
    fun formatRelTime(positionMs: Long): String {
        val total = (if (positionMs > 0) positionMs else 0L) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return "${pad2(h)}:${pad2(m)}:${pad2(s)}"
    }

    /** 按扩展名猜 MIME；猜不出时返回 video 通配类型，交给接收端自己嗅探。 */
    fun mimeFromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") -> "application/x-mpegURL"
            path.endsWith(".mpd") -> "application/dash+xml"
            path.endsWith(".mp4") || path.endsWith(".m4v") -> "video/mp4"
            path.endsWith(".mkv") -> "video/x-matroska"
            path.endsWith(".ts") -> "video/mp2t"
            path.endsWith(".flv") -> "video/x-flv"
            path.endsWith(".avi") -> "video/x-msvideo"
            else -> "video/*"
        }
    }

    /** XML 文本节点转义；顺序必须是 `&` 最先，否则会把后面几步的产物再转一次。 */
    fun escape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    private fun pad2(v: Long): String = if (v < 10) "0$v" else v.toString()
}

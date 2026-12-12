package com.dengying.player.domain.playback

/**
 * HLS 主列表变体解析与清晰度选择纯函数集合。
 *
 * 仅处理文本解析与档位匹配，不发起网络请求；存在多码率时默认优先高带宽或用户会话偏好。
 */
object HlsVariants {

    /** 一个变体（码率档位） */
    data class Variant(
        /** 声明带宽（bps）；缺失为 0 */
        val bandwidth: Int,
        /** 分辨率「宽x高」；缺失为空串 */
        val resolution: String,
        /** 垂直像素（用于显示与排序兜底）；缺失为 0 */
        val height: Int,
        /** 解析并补全后的绝对地址 */
        val url: String,
    )

    /** 带宽为 0（未声明）时用于兜底的排序权重 */
    private const val NO_BANDWIDTH = -1

    /** 从 `RESOLUTION=1920x1080` 里取高度 */
    private fun heightOf(resolution: String): Int {
        val i = resolution.lowercase().indexOf('x')
        if (i < 0) return 0
        val h = resolution.substring(i + 1)
        if (h.isEmpty() || !h.all { it in '0'..'9' }) return 0
        return h.toIntOrNull() ?: 0
    }

    /** 解析 attribute list（`A=1,B=2`） */
    private fun attrOf(attrs: String, key: String): String {
        val prefix = "$key="
        for (p in attrs.split(',')) {
            val t = p.trim()
            if (t.startsWith(prefix)) {
                var v = t.substring(prefix.length).trim()
                if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                    v = v.substring(1, v.length - 1)
                }
                return v
            }
        }
        return ""
    }

    /**
     * 将变体地址解析为绝对地址，支持协议相对、根相对及路径相对格式。
     *
     * 处理路径相对地址时仅在 origin 之后查找目录分隔符，避免误截断协议头的 `://`。
     */
    fun resolveVariantUrl(base: String, raw: String): String {
        val v = raw.trim()
        if (v.isEmpty()) return ""
        if (v.startsWith("http://") || v.startsWith("https://")) return v

        val schemeEnd = base.indexOf("://")
        if (schemeEnd < 0) return v
        val afterScheme = base.substring(schemeEnd + 3)
        val slash = afterScheme.indexOf('/')
        val origin =
            if (slash < 0) base
            else base.substring(0, schemeEnd + 3 + slash)

        if (v.startsWith("//")) {
            return base.substring(0, schemeEnd + 1) + v
        }
        if (v.startsWith("/")) {
            return origin + v
        }

        val q = base.indexOf('?')
        val clean = if (q < 0) base else base.substring(0, q)
        val pathStart = clean.indexOf('/', schemeEnd + 3)
        if (pathStart < 0) {
            return "$clean/$v"
        }
        val lastSlash = clean.lastIndexOf('/')
        val dir =
            if (lastSlash < pathStart) clean.substring(0, pathStart + 1)
            else clean.substring(0, lastSlash + 1)
        return dir + v
    }

    /**
     * 解析主列表文本并返回按带宽降序排列的所有变体；非主列表（不含 `#EXT-X-STREAM-INF`）返回空列表。
     *
     * @param text 主列表（master playlist）文本
     * @param baseUrl 该 m3u8 列表的地址，用于补全相对路径
     */
    fun parseVariants(text: String, baseUrl: String): List<Variant> {
        if (text.isEmpty() || !text.contains("#EXT-X-STREAM-INF")) return emptyList()

        val out = ArrayList<Variant>()
        var pending = ""
        for (rawLine in text.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pending = line.substring("#EXT-X-STREAM-INF:".length)
                continue
            }
            if (line.startsWith("#")) {
                continue
            }
            if (pending.isNotEmpty()) {
                val bw = attrOf(pending, "BANDWIDTH")
                val res = attrOf(pending, "RESOLUTION")
                val url = resolveVariantUrl(baseUrl, line)
                if (url.isNotEmpty()) {
                    out += Variant(
                        bandwidth = if (bw.isNotEmpty() && bw.all { it in '0'..'9' }) (bw.toIntOrNull() ?: 0) else 0,
                        resolution = res,
                        height = heightOf(res),
                        url = url,
                    )
                }
                pending = ""
            }
        }
        return sortVariants(out)
    }

    /**
     * 按清晰度降序排序：先比带宽（缺失视为最低），带宽相同比垂直像素。
     * 顺序确定，故可用例断言。
     */
    fun sortVariants(list: List<Variant>): List<Variant> =
        list.sortedWith(
            compareByDescending<Variant> { if (it.bandwidth > 0) it.bandwidth else NO_BANDWIDTH }
                .thenByDescending { it.height }
                .thenBy { it.url }
        )

    /**
     * 默认变体：**最高带宽**（需求原文）。列表为空返回 null——
     * 调用方据此走原路径（直接播放输入的地址）。
     */
    fun pickDefault(variants: List<Variant>): Variant? = sortVariants(variants).firstOrNull()

    /**
     * 判断是否应显示清晰度选择入口。
     *
     * 仅当存在至少 2 个变体且在码率或分辨率上实际可区分时返回 `true`。
     */
    fun shouldShowPicker(variants: List<Variant>): Boolean {
        if (variants.size < 2) return false
        val first = variants[0]
        return variants.any { it.bandwidth != first.bandwidth || it.height != first.height }
    }

    /**
     * 判断当前播放地址是否需要拉取 HLS 变体清单。
     *
     * @param url 已解析的播放地址
     * @param fromSource 是否来自源适配器换链（换链地址可能无 `.m3u8` 后缀但仍为主列表）
     */
    fun wantsVariants(url: String, fromSource: Boolean): Boolean =
        fromSource || url.substringBefore('?').lowercase().endsWith(".m3u8")

    /** 判断异步拉取的变体清单是否已作废；当请求地址与当前播放地址不一致时视为过期。 */
    fun isStale(requestUrl: String, currentUrl: String): Boolean = requestUrl != currentUrl

    /** 单个变体的显示标签，如「1080P」「1080P · 5.0M」 */
    fun variantLabel(v: Variant): String {
        val parts = ArrayList<String>(2)
        if (v.height > 0) parts += "${v.height}P"
        if (v.bandwidth > 0) {
            val tenths = kotlin.math.round(v.bandwidth / 100_000.0).toLong()
            parts += "${tenths / 10}.${tenths % 10}M"
        }
        if (parts.isEmpty()) {
            return "未知档位"
        }
        return parts.joinToString(" · ")
    }

    /**
     * 按指定地址从变体列表中匹配目标档位。
     *
     * @param wantUrl 会话记录的变体地址，空串表示尚未选择
     * @return 匹配的变体；列表为空返回 `null`，未命中时回落默认档位
     */
    fun pickByUrl(variants: List<Variant>, wantUrl: String): Variant? {
        if (variants.isEmpty()) return null
        if (wantUrl.isNotEmpty()) {
            variants.firstOrNull { it.url == wantUrl }?.let { return it }
        }
        return pickDefault(variants)
    }
}

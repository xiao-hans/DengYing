package com.dengying.player.domain.search
import com.dengying.player.core.VideoItem

/**
 * 跨源结果折叠与分页去重使用的标题规范化键生成工具。
 *
 * 按「去首尾空白 → 折叠空白 → 剥除书名号与引号 → 半角归一 → 小写」顺序规范化，并结合年份区分子条目；仅用于显示层去重，不可替代 `ContentKey` 作为持久化身份。
 */
object TitleKey {

    /** 需要剥除的书名号与引号（含中英文与角标变体） */
    private const val QUOTE_CHARS = "《》〈〉「」『』“”\"''`"

    /** 判断字符是否为空白或不可见字符（含半角空格、制表符、换行、回车、全角空格及不间断空格），保持跨端一致的空白折叠语义。 */
    private fun isSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u3000' || c == '\u00A0'

    private fun isQuote(c: Char): Boolean = QUOTE_CHARS.indexOf(c) >= 0

    private val ongoingNumberedSuffix = Regex("年番\\s*\\p{Nd}+\\s*(?:\\)|）|\\]|】)?\\s*$")
    private val ongoingWrappedNumberedSuffix = Regex("(?:\\(|（|\\[|【)\\s*年番\\s*\\p{Nd}+\\s*(?:\\)|）|\\]|】)\\s*$")
    private val ongoingWrappedSuffix = Regex("(?:\\(|（|\\[|【)\\s*年番\\s*(?:\\)|）|\\]|】)\\s*$")
    private val ongoingBareSuffix = Regex("[\\s·・:：_/|（）()【】\\[\\]《》「」\"'\\-]年番\\s*$")
    private val trailingYearPattern = Regex("(?:19|20)\\d{2}$")
    private val nonAlphaNum = Regex("[^\\p{L}\\p{N}]+")
    private val trailingSeasonWord = Regex("(?:第)?[一二三四五六七八九十百]+季$|(?:第)?\\d+季$")

    /**
     * 剥除片名末尾的年番更新后缀，季号与年份留待调用方按需处理。
     *
     * 带数字后缀的年番直接剥除，裸「年番」需带括号或前置分隔符才剥除，以免误伤「少年番」等正常片名。
     */
    private fun stripOngoingSuffix(input: String): String {
        val wrappedNumberedMatch = ongoingWrappedNumberedSuffix.find(input)
        if (wrappedNumberedMatch != null) {
            return strippedOngoingPrefix(input, wrappedNumberedMatch.range) ?: input
        }
        val numberedMatch = ongoingNumberedSuffix.find(input)
        if (numberedMatch != null) {
            return strippedOngoingPrefix(input, numberedMatch.range) ?: input
        }
        val match = ongoingWrappedSuffix.find(input) ?: ongoingBareSuffix.find(input) ?: return input
        return strippedOngoingPrefix(input, match.range) ?: input
    }

    private fun strippedOngoingPrefix(input: String, range: IntRange): String? {
        val stripped = input.removeRange(range)
            .trimEnd()
            .trimEnd(' ', '\u3000', '·', '・', ':', '：', '-', '_', '/', '|')
        return if (stripped.length < 2) null else stripped
    }

    /** 首页卡进详情时的搜索词：只剥年番后缀，保留季号与年份。 */
    fun searchKeyword(title: String?): String {
        if (title.isNullOrBlank()) return ""
        val trimmed = title.trim()
        val stripped = stripOngoingSuffix(trimmed).trim()
        return if (stripped.length < 2) trimmed else stripped
    }

    /** 标题兜底优先键：规范化后去尾年份与非字母数字，不剥季号或年番。 */
    fun bridgeBaseKey(title: String?): String {
        val normalized = normalizeTitle(title)
        val withoutYear = trailingYearPattern.find(normalized)
            ?.let { normalized.removeRange(it.range) }
            ?: normalized
        return nonAlphaNum.replace(withoutYear, "")
    }

    /** 将字符串中的全角 ASCII 可打印字符及全角空格归一为半角字符，保持跨端逐字符行为一致。 */
    fun toHalfWidth(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when {
                c.code in 0xFF01..0xFF5E -> sb.append((c.code - 0xFEE0).toChar())
                c.code == 0x3000 -> sb.append(' ')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /**
     * 按预定顺序对标题执行空白折叠、去标点、全半角归一及小写化处理。
     *
     * 连续空白会折叠为单个半角空格而非直接删除，以保留词间分隔语义。
     */
    fun normalizeTitle(title: String?): String {
        if (title.isNullOrEmpty()) return ""

        val sb = StringBuilder(title.length)
        var lastWasSpace = false
        for (c in title) {
            if (isSpace(c)) {
                if (sb.isNotEmpty() && !lastWasSpace) {
                    sb.append(' ')
                    lastWasSpace = true
                }
                continue
            }
            if (isQuote(c)) {
                continue
            }
            sb.append(c)
            lastWasSpace = false
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        val half = toHalfWidth(sb.toString())
        return half.lowercase()
    }

    /**
     * 从年份字符串开头提取连续四位数字年份；提取失败或缺失时返回 `0`。
     *
     * 遇到非数字字符即停止解析（如 `2019-09-29` 解析为 `2019`）。
     */
    fun parseYear(yearText: String?): Int {
        if (yearText.isNullOrEmpty()) return 0
        val s = yearText.trim()
        if (s.isEmpty()) return 0

        val digits = StringBuilder(4)
        for (c in s) {
            if (c in '0'..'9') {
                digits.append(c)
                if (digits.length == 4) break
            } else if (digits.isNotEmpty()) {
                break
            }
        }
        if (digits.isEmpty()) return 0
        val n = digits.toString().toIntOrNull() ?: return 0
        return if (n > 0) n else 0
    }

    /**
     * 构造由规范化标题与年份组成的折叠键。
     *
     * 不包含分类以避免不同源的分类体系差异导致同片无法折叠；使用不可见分隔符连接各段，避免标题含下划线时产生拼接歧义。
     */
    fun of(title: String?, year: Int?): String {
        val t = normalizeTitle(title)
        val y = if (year != null && year > 0) year.toString() else "-"
        return "$t\u0001$y"
    }

    /** 折叠键：年份以**字符串**给出（CMS 协议的原样形态） */
    fun ofRaw(title: String?, yearText: String?): String = of(title, parseYear(yearText))
    /** 从条目字段读取年份：先取 CMS 的 `vod_year`，缺失时回落到豆瓣卡副标题首段。 */
    fun yearOf(item: VideoItem): Int {
        val explicit = parseYear(item.vod_year)
        if (explicit > 0) return explicit
        val subtitleYear = parseYear(item.vod_subtitle.split('/').firstOrNull())
        return if (subtitleYear > 0) subtitleYear else 0
    }

    /**
     * 生成用于跨源桥接的片名键，忽略标点符号、季号及片名末尾年份差异。
     *
     * 展示层折叠、分页去重与历史续播应使用 [of]，不得混用本规则。
     */
    fun bridgeKey(title: String?, year: Int? = null): String {
        var normalized = normalizeTitle(title)
        val trailingYear = trailingYearPattern.find(normalized)?.value?.toIntOrNull()
        val effectiveYear = trailingYear ?: year?.takeIf { it > 0 }
        if (trailingYear != null) normalized = normalized.removeSuffix(trailingYear.toString()).trim()
        normalized = stripOngoingSuffix(normalized)
        val seasonWord = Regex("第[一二三四五六七八九十百]+季|[一二三四五六七八九十百]+季|第\\d+季|\\d+季$")
            .find(normalized)?.value
        if (seasonWord != null) normalized = normalized.replace(seasonWord, "")
        normalized = stripOngoingSuffix(normalized)
        normalized = nonAlphaNum.replace(normalized, "")
        normalized = trailingSeasonWord.replace(normalized, "")
        val y = effectiveYear?.takeIf { it > 0 }?.toString() ?: "-"
        return "$normalized\u0001$y"
    }
}

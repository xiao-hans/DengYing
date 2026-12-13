package com.dengying.player.domain.search
import com.dengying.player.core.VideoItem

/**
 * 跨源结果折叠与分页去重使用的标题规范化键生成工具。
 *
 * 按「去首尾空白 → 折叠空白 → 剥除书名号与引号 → 半角归一 → 小写」顺序规范化，并结合年份区分子条目；仅用于显示层去重，不可替代 `ContentKey` 作为持久化身份。
 */
object TitleKey {

    /** 单源最多探测的查询条数（与 [altQueryPlan] 上限一致）。 */
    const val ALT_MAX_PROBES_PER_SOURCE = 5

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

    // ---- altSources 统一标题模型（匹配归一化 / 请求词 / 季解析 / 准入） ----

    private fun isCjk(c: Char): Boolean =
        c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF ||
            c.code in 0x3040..0x30FF || c.code in 0xAC00..0xD7AF ||
            c.code in 0xF900..0xFAFF

    /** 括号组：全角/半角圆括号、方括号、中文方头括号，非贪婪匹配内容。 */
    private val bracketedGroup = Regex("[（(【\\[][^）)】\\]]*[）)】\\]]")

    private fun stripBracketed(s: String): String = bracketedGroup.replace(s, "").trim()

    /** 匹配归一化删除集：空白、分隔标点、引号、连接符。保留字母/数字/汉字/假名/谚文。 */
    private val matchDrop = Regex(
        "[\\s·・!！:：、,，.。;；?？\\-—_/|'\"“”‘’《》〈〉「」『』]"
    )

    /** 请求词删除集：CJK 标点与冒号；保留拉丁词内的 . - ' 与单词间空格。 */
    private val queryDrop = Regex("[、，。；：？！·・「」『』《》〈〉]")
    private val queryColon = Regex(":")

    /** 匹配归一化：剥括号与年番后缀 → 去全部空白/标点 → 小写。 */
    fun compact(s: String): String {
        val cleaned = stripOngoingSuffix(stripBracketed(toHalfWidth(s)))
        return matchDrop.replace(cleaned, "").lowercase()
    }

    /**
     * 请求词归一化：剥括号与年番后缀；折叠空白；
     * - 空格两侧只要有一侧是 CJK，删除该空格；
     * - 空格两侧都是拉丁/ASCII，保留单个空格；
     * - 删除 `:` 与 CJK 标点；保留 `- . '`。
     */
    fun queryCompact(s: String): String {
        var t = stripOngoingSuffix(stripBracketed(toHalfWidth(s.trim())))
        t = t.replace(Regex("\\s+"), " ").trim()
        t = queryColon.replace(t, "")
        t = queryDrop.replace(t, "")
        val sb = StringBuilder(t.length)
        for (i in t.indices) {
            val c = t[i]
            if (c == ' ') {
                val prev = sb.lastOrNull()
                val next = t.getOrNull(i + 1)
                if (prev != null && next != null && !isCjk(prev) && !isCjk(next)) sb.append(' ')
            } else {
                sb.append(c)
            }
        }
        return sb.toString().trim()
    }

    private val cnDigits = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )

    private fun parseSeasonNumber(token: String): Int? {
        if (token.isEmpty()) return null
        if (token.all { it in '0'..'9' }) return token.toIntOrNull()?.takeIf { it in 1..999 }
        var total = 0
        var current = 0
        for (c in token) {
            when (c) {
                '百' -> {
                    current = if (current == 0) 1 else current
                    total += current * 100
                    current = 0
                }
                '十' -> {
                    current = if (current == 0) 1 else current
                    total += current * 10
                    current = 0
                }
                else -> current = cnDigits[c] ?: return null
            }
        }
        return (total + current).takeIf { it in 1..999 }
    }

    private data class SeasonHit(
        val number: Int,
        val numberText: String,
        val word: String,
        val start: Int,
        val endExclusive: Int,
    )

    /**
     * 顺序即优先级，第一个命中的模式胜出：
     * 1) 第<N>季 / 第<N>部（N 支持中文与阿拉伯数字）
     * 2) Season <N>（ASCII 边界）
     * 3) S<N>（ASCII 边界，避免 iOS3 之类误伤）
     * 4) 末尾 <N>季（N 支持中文与阿拉伯数字）
     * 裸尾数字（`沙丘2`、`庆余年2`）不是季号。
     */
    private val seasonPatterns = listOf(
        Regex("第\\s*([一二三四五六七八九十百零〇两]+|\\d{1,3})\\s*([季部])"),
        Regex("(?i)(?:^|[\\s·・:：\\-])season\\s*(\\d{1,2})(?=$|[\\s·・:：\\-])"),
        Regex("(?i)(?:^|[\\s·・:：\\-])S\\s*(\\d{1,2})(?=$|[\\s·:：\\-])"),
        Regex("([一二三四五六七八九十百零〇两]+|\\d{1,3})\\s*季$"),
    )

    private fun findSeason(text: String): SeasonHit? {
        for ((index, p) in seasonPatterns.withIndex()) {
            val m = p.find(text) ?: continue
            val token = m.groupValues[1]
            val n = parseSeasonNumber(token) ?: continue
            val word = when (index) {
                0 -> m.groupValues[2]
                1 -> "Season"
                2 -> "S"
                else -> "季"
            }
            return SeasonHit(n, token, word, m.range.first, m.range.last + 1)
        }
        return null
    }

    data class Season(val number: Int, val explicit: Boolean)

    data class AltTitle(
        val raw: String,
        val compact: String,
        val base: String,
        val compactBase: String,
        val season: Season,
        val seasonWord: String?,
        val seasonNumberText: String?,
        val year: Int,
        val bracketed: Boolean,
        val ongoing: Boolean,
    ) {
        val decorated: Boolean get() = bracketed || ongoing
        val trailerLike: Boolean get() = looksLikeTrailer(raw)
    }

    private fun seasonPhrase(numberText: String, word: String): String =
        when (word) {
            "季", "部" -> "第$numberText$word"
            else -> "第${numberText}季"
        }

    fun altTitle(title: String?, year: Int = 0): AltTitle {
        val raw = title?.trim().orEmpty()
        if (raw.isEmpty()) {
            return AltTitle("", "", "", "", Season(1, false), null, null, year, false, false)
        }
        val half = toHalfWidth(raw)
        val bracketedText = stripBracketed(half)
        val hadBrackets = bracketedText != half
        val text = stripOngoingSuffix(bracketedText)

        // 整串就是季词（如片名《四季》《第一季》）时不当季号，避免基名为空。
        val inText = findSeason(text)?.takeIf { it.start > 0 || text.length > it.endExclusive }
        // 季词可能只写在括号里，如 `X（第三季）`：只取季号，基名已由剥括号得到。
        val bracketOnly = if (inText == null) {
            findSeason(half)?.takeIf { it.start > 0 || half.length > it.endExclusive }
        } else null
        val hit = inText ?: bracketOnly

        val baseRaw = when {
            inText == null -> text
            inText.start == 0 -> text.substring(inText.endExclusive).trim()
            else -> text.substring(0, inText.start).trim()
        }
        // 季词后可能残留裸「年番」：`凡人修仙传 年番第四季` → base `凡人修仙传 年番` → `凡人修仙传`
        val base = stripOngoingSuffix(baseRaw).trim()
        val hadOngoing = text != bracketedText || base != baseRaw
        val number = hit?.number
        return AltTitle(
            raw = raw,
            compact = compact(text),
            base = base,
            compactBase = compact(base),
            season = if (number == null) Season(1, false) else Season(number, true),
            seasonWord = hit?.word,
            seasonNumberText = hit?.numberText,
            year = year,
            bracketed = hadBrackets,
            ongoing = hadOngoing,
        )
    }

    /** 空/纯标点基名返回 null，调用方直接跳过，空标题永不共享航班。 */
    fun altIdentity(title: String?, year: Int = 0): String? {
        val t = altTitle(title, year)
        if (t.compactBase.isEmpty()) return null
        return t.compactBase + "\u0001" + t.season.number
    }

    fun altBucket(year: Int): String = if (year > 0) "y$year" else "y0"

    fun altFlightKey(identity: String, year: Int): String =
        identity + "\u0001" + altBucket(year)

    enum class AltQueryKind {
        ORIGINAL, COMPACT, COMPACT_ARABIC, ALTERNATE_COUNTER, BASE_WITH_SEASON, BASE,
    }

    data class AltQuery(val text: String, val kind: AltQueryKind, val title: AltTitle)

    /** 把文本中已有的季词替换为指定数字/词；文本里找不到季词（只写在括号里）时追加在基名后。 */
    private fun withSeason(text: String, numberText: String, word: String): String {
        val cleaned = stripBracketed(toHalfWidth(text))
        val hit = findSeason(cleaned)
        val phrase = seasonPhrase(numberText, word)
        return if (hit != null) {
            cleaned.substring(0, hit.start) + phrase + cleaned.substring(hit.endExclusive)
        } else {
            "$cleaned $phrase".trim()
        }
    }

    /**
     * 有序查询计划，去重后最长 5 项。
     * - 无季词：只生成 1 项 `queryCompact(raw)`。
     * - 有季词：全名 / 阿拉伯季号 / 季部互换 / 基名+季 / 基名。
     */
    fun altQueryPlan(title: String?, year: Int = 0): List<AltQuery> {
        val t = altTitle(title, year)
        if (t.compactBase.isEmpty()) return emptyList()
        if (!t.season.explicit) {
            val text = queryCompact(t.raw)
            return if (text.isEmpty()) emptyList()
            else listOf(AltQuery(text, AltQueryKind.ORIGINAL, t))
        }
        val n = t.season.number
        val numberText = t.seasonNumberText ?: n.toString()
        val word = t.seasonWord ?: "季"
        val rawHasSeason = findSeason(stripBracketed(toHalfWidth(t.raw))) != null
        val first = if (rawHasSeason) queryCompact(t.raw)
        else queryCompact(withSeason(t.raw, numberText, word))
        val altWord = if (word == "季") "部" else "季"

        val out = ArrayList<AltQuery>(5)
        fun add(kind: AltQueryKind, text: String) {
            val v = text.trim()
            if (v.isNotEmpty() && out.none { it.text == v }) out += AltQuery(v, kind, t)
        }
        add(AltQueryKind.COMPACT, first)
        add(AltQueryKind.COMPACT_ARABIC, queryCompact(withSeason(t.raw, n.toString(), word)))
        add(AltQueryKind.ALTERNATE_COUNTER, queryCompact(withSeason(t.raw, n.toString(), altWord)))
        add(AltQueryKind.BASE_WITH_SEASON, queryCompact("${t.base} ${seasonPhrase(n.toString(), word)}"))
        add(AltQueryKind.BASE, queryCompact(t.base))
        return out
    }

    fun yearCompatible(a: Int, b: Int): Boolean =
        a <= 0 || b <= 0 || kotlin.math.abs(a - b) <= 1

    /**
     * 返回 null = 拒绝；0 = 精确且无装饰；1 = 同类写法变体/带装饰；
     * 2 = 候选无季词、以年份证据接受为同季（需要调用方已知年份或 S1）。
     */
    fun matchRank(q: AltQuery, candidateName: String, candidateYear: Int): Int? {
        val qTitle = q.title
        if (!yearCompatible(qTitle.year, candidateYear)) return null // 规则 0

        val c = altTitle(candidateName, candidateYear)
        if (c.compactBase.isEmpty() || qTitle.compactBase.isEmpty()) return null
        if (c.compactBase != qTitle.compactBase) return null // 规则 1

        if (c.compact == qTitle.compact) { // 规则 2
            val sameYear = qTitle.year <= 0 || candidateYear <= 0 || qTitle.year == candidateYear
            return if (c.decorated || !sameYear) 1 else 0
        }

        if (!c.season.explicit) { // 规则 3
            return when {
                qTitle.season.number == 1 -> 2
                qTitle.year > 0 && candidateYear > 0 -> 2
                else -> null
            }
        }

        if (c.season.number != qTitle.season.number) return null // 规则 4
        return 1 // 规则 5
    }

    /** 桥接回落专用年份容差：源站年份噪声大；0 放行；差值 > 5 视为不同重拍。 */
    fun bridgeYearCompatible(a: Int, b: Int): Boolean =
        a <= 0 || b <= 0 || kotlin.math.abs(a - b) <= 5

    /** 桥接基名：compactBase 去掉末尾四位年份（`信息与职责 2024` → `信息与职责`）。 */
    private val trailingFourDigitYear = Regex("(?:19|20)\\d{2}$")
    private fun bridgeCompactBaseKey(s: String): String = trailingFourDigitYear.replace(s, "")

    /**
     * 桥接候选分级：
     *   0 = 严格；1 = 同季写法变体；2 = 隐式季回落；null = 拒绝。
     * 括号装饰候选一律拒绝；年番后缀候选允许；显式错季候选一律拒绝。
     *
     * 显式 S2+ 查询的 rank 2 只接受「查询年与候选年都已知且 ±1 兼容」的隐式候选，
     * 年番标题按宽松的 bridgeYearCompatible 处理（保留 2020 总集条目 × 2025 年番的既有回落契约）。
     */
    fun bridgeHitRank(title: String?, year: Int, hitName: String?, hitYear: Int): Int? {
        if (looksLikeTrailer(hitName)) return null
        val t = altTitle(title, year)
        val c = altTitle(hitName, hitYear)
        if (t.compactBase.isEmpty() || c.compactBase.isEmpty()) return null
        if (c.bracketed) return null // `X（国语）` 等括号装饰不作为桥接入口；年番后缀允许
        if (t.ongoing && !c.ongoing) {
            // 查询标题自带年番后缀时，裸标题只能作为低优先级回落，不能凭归一化后的同键抢到精确位。
            if (bridgeCompactBaseKey(c.compactBase) != bridgeCompactBaseKey(t.compactBase)) return null
            return if (bridgeYearCompatible(t.year, c.year)) 2 else null
        }
        val q = AltQuery(t.raw, AltQueryKind.ORIGINAL, t)
        val rank = matchRank(q, hitName ?: "", hitYear)
        if (rank != null && rank <= 1) return rank
        if (c.season.explicit) return null
        if (bridgeCompactBaseKey(c.compactBase) != bridgeCompactBaseKey(t.compactBase)) return null
        val strictSeasonYears =
            t.season.explicit && t.season.number >= 2 && !t.ongoing && !c.ongoing
        val yearOk =
            if (strictSeasonYears && c.year > 0) {
                // 候选年份已知时必须双侧已知且 ±1 兼容；年份未知的裸条目保留既有回落契约。
                t.year > 0 && yearCompatible(t.year, c.year)
            } else {
                bridgeYearCompatible(t.year, c.year)
            }
        return if (yearOk) 2 else null
    }

    fun isBridgeHitStrict(title: String?, year: Int, hitName: String?, hitYear: Int): Boolean =
        bridgeHitRank(title, year, hitName, hitYear) == 0

    /** 预告/花絮等非正片条目判定；查询标题本身是预告时调用方不做反向过滤。 */
    fun looksLikeTrailer(title: String?): Boolean {
        if (title == null) return false
        return listOf(
            "预告", "花絮", "特辑", "解说", "片段", "抢先版", "枪版",
            "幕后", "彩蛋", "番外", "短片", "第0集", "0集",
        ).any(title::contains)
    }
}

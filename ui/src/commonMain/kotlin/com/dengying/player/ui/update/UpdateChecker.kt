package com.dengying.player.ui.update

import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * 应用内更新检查器，复用全局唯一 [HttpClient] 请求编译期固定的仓库 `releases/latest` 接口。
 *
 * 境内优先检查 Gitee Releases，不可用时回退至 GitHub Releases；版本解析与比较均为纯函数，不引入外部更新 SDK 或动态检查地址。
 */
object UpdateChecker {

    const val GITHUB_RELEASES_LATEST_URL =
        "https://api.github.com/repos/xiao-hans/DengYing/releases/latest"

    const val GITEE_RELEASES_LATEST_URL =
        "https://gitee.com/api/v5/repos/han-xiaos-whisper/DengYing/releases/latest"

    private const val ACCEPT = "Accept"
    private const val GITHUB_ACCEPT = "application/vnd.github+json"
    private const val JSON_ACCEPT = "application/json"
    private const val GITHUB_RELEASES_PREFIX = "https://github.com/xiao-hans/DengYing/releases"
    private const val GITEE_RELEASES_PREFIX =
        "https://gitee.com/han-xiaos-whisper/DengYing/releases"
    private val RELEASE_TAG_RE = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,63}""")
    private val VERSION_RE = Regex("""(\d+)\.(\d+)\.(\d+)""")
    private val HTML_TAG_RE = Regex("<[^>]*>")

    /**
     * 生成 GitHub Release 的 APK 直链。
     *
     * 因 Gitee 对 `.apk` 附件返回 `application/zip` MIME 类型会导致浏览器重命名后缀，下载直链统一指向返回 `application/vnd.android.package-archive` 的 GitHub。
     */
    internal fun githubApkUrl(version: String): String? {
        if (!VERSION_RE.matches(version)) return null
        return "$GITHUB_RELEASES_PREFIX/download/v$version/app-release.apk"
    }

    internal data class SemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
    ) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            val majorDiff = major.compareTo(other.major)
            if (majorDiff != 0) return majorDiff
            val minorDiff = minor.compareTo(other.minor)
            if (minorDiff != 0) return minorDiff
            return patch.compareTo(other.patch)
        }

        override fun toString(): String = "$major.$minor.$patch"
    }

    /** 从版本字符串（如 `v1.3.14` 或 `1.3.14-beta`）中解析三段式语义版本号，解析失败返回 null。 */
    internal fun parseVersion(raw: String): SemVer? {
        val match = VERSION_RE.find(raw.trim()) ?: return null
        val (major, minor, patch) = match.destructured
        return SemVer(
            major = major.toIntOrNull() ?: return null,
            minor = minor.toIntOrNull() ?: return null,
            patch = patch.toIntOrNull() ?: return null,
        )
    }

    /**
     * 解析可用于更新检查的当前版本号。
     *
     * `0.0.0` 与空串均视为未注入真实版本，返回 `null` 以禁用自动检查。
     */
    internal fun parseCheckableVersion(raw: String): SemVer? =
        parseVersion(raw)?.takeIf { it.major != 0 || it.minor != 0 || it.patch != 0 }

    /** 只接受本仓库 GitHub / Gitee Releases 的 HTTPS 页面。 */
    internal fun isAllowedReleaseUrl(url: String): Boolean {
        if (url.any { it.isWhitespace() || it.code < 0x20 }) return false
        return listOf(GITHUB_RELEASES_PREFIX, GITEE_RELEASES_PREFIX).any { prefix ->
            url == prefix || url.startsWith("$prefix/") || url.startsWith("$prefix?")
        }
    }

    /**
     * 将 release 正文格式化为最多三行的纯文本。
     *
     * 去除 Markdown 格式仅保留可读文本，超出三行时以省略号截断。
     */
    internal fun formatNotes(body: String): String {
        val lines = body
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { line ->
                line
                    .replace(HTML_TAG_RE, "")
                    .replace("**", "")
                    .replace("__", "")
                    .replace("`", "")
                    .trim()
                    .trimStart('#', '>', '-', '*', ' ')
                    .trim()
            }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""
        val shown = lines.take(3)
        if (lines.size > 3) {
            return shown.dropLast(1).plus("${shown.last()}…").joinToString("\n")
        }
        return shown.joinToString("\n")
    }

    /** 把 `published_at` / `created_at` 压成 `yyyy-MM-dd`；无效值返回空串。 */
    internal fun publishedDate(raw: String): String {
        val match = Regex("""(\d{4})[-/](\d{2})[-/](\d{2})""").find(raw.trim()) ?: return ""
        val (year, month, day) = match.destructured
        return "$year-$month-$day"
    }

    /**
     * 解析 release JSON 文本并计算更新检查结果。
     *
     * 当前版本无法解析或无效时返回 [UpdateCheckResult.Disabled]，避免误报更新。
     */
    internal fun parseLatest(text: String, currentVersion: String): UpdateCheckResult {
        val current = parseCheckableVersion(currentVersion) ?: return UpdateCheckResult.Disabled
        val json = HttpClient.safeJson(text) ?: return UpdateCheckResult.Failed
        return parseGithubRelease(json, current)
    }

    /** 解析 Gitee JSON；字段名与 GitHub 略有差异，释放源仍固定。 */
    internal fun parseGiteeLatest(text: String, currentVersion: String): UpdateCheckResult {
        val current = parseCheckableVersion(currentVersion) ?: return UpdateCheckResult.Disabled
        val json = HttpClient.safeJson(text) ?: return UpdateCheckResult.Failed
        return parseGiteeRelease(json, current)
    }

    internal fun parseGithubRelease(json: JsonObject, current: SemVer): UpdateCheckResult {
        val tag = JsonX.str(json, "tag_name").trim()
        val url = JsonX.str(json, "html_url").trim()
        return releaseResult(
            tag = tag,
            publishedAt = JsonX.str(json, "published_at"),
            body = JsonX.str(json, "body"),
            url = url,
            current = current,
        )
    }

    internal fun parseGiteeRelease(json: JsonObject, current: SemVer): UpdateCheckResult {
        val tag = JsonX.str(json, "tag_name").trim()
        if (!RELEASE_TAG_RE.matches(tag)) return UpdateCheckResult.Failed
        return releaseResult(
            tag = tag,
            publishedAt = JsonX.str(json, "created_at"),
            body = JsonX.str(json, "body"),
            url = "$GITEE_RELEASES_PREFIX/tag/$tag",
            current = current,
        )
    }

    private fun releaseResult(
        tag: String,
        publishedAt: String,
        body: String,
        url: String,
        current: SemVer,
    ): UpdateCheckResult {
        val latest = parseVersion(tag) ?: return UpdateCheckResult.Failed
        if (latest <= current) return UpdateCheckResult.UpToDate
        if (!isAllowedReleaseUrl(url)) return UpdateCheckResult.Failed

        return UpdateCheckResult.Available(
            UpdateInfo(
                tag = tag,
                version = latest.toString(),
                publishedDate = publishedDate(publishedAt),
                notes = formatNotes(body),
                url = url,
            ),
        )
    }

    /**
     * 并行请求 Gitee 与 GitHub 并返回两者中较新的版本检查结果。
     *
     * 任一源成功即可返回，网络异常或非 200 状态均收敛为 [UpdateCheckResult.Failed] 而不抛出异常。
     */
    suspend fun fetchLatest(currentVersion: String): UpdateCheckResult {
        if (parseCheckableVersion(currentVersion) == null) return UpdateCheckResult.Disabled
        return try {
            withContext(ioDispatcher) {
                coroutineScope {
                    val gitee = async { fetchGitee(currentVersion) }
                    val github = async { fetchGithub(currentVersion) }
                    pickNewer(gitee.await(), github.await())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            UpdateCheckResult.Failed
        }
    }

    /**
     * 从两个更新源的检查结果中选出较新的一个。
     *
     * 两个结果均为 [UpdateCheckResult.Available] 时比较版本号取较大者，仅一个可用时直接返回该结果。
     */
    internal fun pickNewer(first: UpdateCheckResult, second: UpdateCheckResult): UpdateCheckResult {
        val firstVersion = (first as? UpdateCheckResult.Available)?.let { parseVersion(it.info.version) }
        val secondVersion = (second as? UpdateCheckResult.Available)?.let { parseVersion(it.info.version) }
        return when {
            firstVersion != null && secondVersion != null ->
                if (firstVersion >= secondVersion) first else second
            firstVersion != null -> first
            secondVersion != null -> second
            first == UpdateCheckResult.UpToDate || second == UpdateCheckResult.UpToDate ->
                UpdateCheckResult.UpToDate
            first == UpdateCheckResult.Disabled && second == UpdateCheckResult.Disabled ->
                UpdateCheckResult.Disabled
            else -> UpdateCheckResult.Failed
        }
    }

    private suspend fun fetchGitee(currentVersion: String): UpdateCheckResult = fetch(
        url = GITEE_RELEASES_LATEST_URL,
        accept = JSON_ACCEPT,
    ) { body -> parseGiteeLatest(body, currentVersion) }

    private suspend fun fetchGithub(currentVersion: String): UpdateCheckResult = fetch(
        url = GITHUB_RELEASES_LATEST_URL,
        accept = GITHUB_ACCEPT,
    ) { body -> parseLatest(body, currentVersion) }

    private suspend fun fetch(
        url: String,
        accept: String,
        parse: (String) -> UpdateCheckResult,
    ): UpdateCheckResult {
        val result = HttpClient.get(url, headers = mapOf(ACCEPT to accept))
        return if (result.status != 200) UpdateCheckResult.Failed else parse(result.body)
    }
}

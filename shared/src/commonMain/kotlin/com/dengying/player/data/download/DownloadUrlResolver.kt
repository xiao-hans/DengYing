package com.dengying.player.data.download

import com.dengying.player.core.CmsSources
import com.dengying.player.core.capsOf
import com.dengying.player.core.parsePlayLines
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.net.HlsUtil
import com.dengying.player.data.source.SourceRepository

/** 短效播放地址重解析结果。 */
data class ResolvedPlayTarget(val url: String, val headers: Map<String, String> = emptyMap())

/** 平台壳在初始化时注入；每个下载任务生命周期最多调用一次。 */
typealias PlayUrlResolver = suspend (
    source: String,
    vodId: Long,
    episodeIndex: Int,
    rawEpisodeUrl: String,
) -> ResolvedPlayTarget?

/**
 * 用 `SourceRepository` + `HlsUtil` 构造跨平台重解析器。
 *
 * 口径与详情页 `DetailViewModel.resolveDownloadUrl` 对齐：token 源先换签名地址，
 * 换不到或地址无效时再取详情重读剧集地址。
 */
object DownloadUrlResolver {
    fun create(repo: SourceRepository): PlayUrlResolver = createResolver@{ source, vodId, episodeIndex, rawEpisodeUrl ->
        val src = CmsSources.byKey(source)
        if (src == null) {
            PlaybackProbeDownload.noteResolve(source, episodeIndex, "source-missing")
            return@createResolver null
        }
        var url = rawEpisodeUrl
        var headers = emptyMap<String, String>()
        if (capsOf(src).token && url.isNotEmpty()) {
            val result = repo.resolveSourcePlay(src, vodId, url, "")
            if (result.url.isNotEmpty()) {
                url = result.url
                headers = parseHeaders(result.headers)
            }
        }
        if (url.isEmpty()) {
            url = episodeUrlFromDetail(repo, source, vodId, episodeIndex)
        }
        if (headers.isEmpty()) {
            val outcome = HlsUtil.resolvePlayUrlOrFail(url)
            if (!outcome.resolved || outcome.url.isEmpty()) {
                val fallback = episodeUrlFromDetail(repo, source, vodId, episodeIndex)
                val retry = if (fallback.isEmpty()) outcome else HlsUtil.resolvePlayUrlOrFail(fallback)
                if (!retry.resolved || retry.url.isEmpty()) {
                    PlaybackProbeDownload.noteResolve(source, episodeIndex, "unresolved")
                    return@createResolver null
                }
                url = retry.url
            } else {
                url = outcome.url
            }
        }
        PlaybackProbeDownload.noteResolve(source, episodeIndex, "ok")
        ResolvedPlayTarget(url, headers)
    }

    private suspend fun episodeUrlFromDetail(
        repo: SourceRepository,
        source: String,
        vodId: Long,
        episodeIndex: Int,
    ): String {
        val src = CmsSources.byKey(source) ?: return ""
        val detail = runCatching { repo.fetchDetail(src, vodId, "") }.getOrNull() ?: return ""
        val line = parsePlayLines(detail.vod_play_from ?: "", detail.vod_play_url ?: "")
            .maxByOrNull { it.episodes.size } ?: return ""
        return line.episodes.getOrNull(episodeIndex)?.url.orEmpty()
    }

    private fun parseHeaders(json: String): Map<String, String> {
        if (json.isBlank()) return emptyMap()
        val o = JsonX.parseObject(json) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in JsonX.keys(o)) {
            val value = JsonX.str(o, key, "")
            if (value.isNotEmpty()) out[key] = value
        }
        return out
    }
}

private object PlaybackProbeDownload {
    fun noteResolve(source: String, episodeIndex: Int, reason: String) {
        com.dengying.player.player.PlaybackProbe.note(
            "dload-url-refresh",
            "src=$source ep=$episodeIndex reason=$reason",
        )
    }
}

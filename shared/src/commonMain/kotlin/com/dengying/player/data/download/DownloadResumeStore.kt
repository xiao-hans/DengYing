package com.dengying.player.data.download

import com.dengying.player.data.json.JsonX

/** 直链任务私有续传元数据，落在任务目录的 `resume.json`。 */
internal data class DownloadResumeMeta(
    val resolvedUrl: String,
    val headers: Map<String, String> = emptyMap(),
    val etag: String = "",
    val lastModified: String = "",
    val expectedTotalBytes: Long = -1L,
)

/** 直链多 Range 并发分块持久化状态，落在任务目录的 `chunks.json`。 */
internal data class DownloadChunkState(
    val index: Int,
    val start: Long,
    val end: Long,
    val written: Long = 0L,
) {
    val length: Long get() = end - start + 1L
    val done: Boolean get() = written >= length
}

internal data class DownloadMultiRangePlan(
    val resolvedUrl: String,
    val headers: Map<String, String> = emptyMap(),
    val etag: String = "",
    val lastModified: String = "",
    val totalBytes: Long,
    val chunks: List<DownloadChunkState>,
)

/** HLS 任务持久化分片清单，落在任务目录的 `hls_plan.json`。 */
internal data class DownloadHlsResource(
    val localName: String,
    val url: String,
    val durationSec: Double = 0.0,
)

internal data class DownloadHlsPlanData(
    val variantUrl: String,
    val localPlaylist: String,
    val resources: List<DownloadHlsResource>,
) {
    /** 资源名与时长序列；短效 URL 刷新后据此判断能否保留已完成分片。 */
    fun structureKey(): String =
        resources.joinToString("|") { "${it.localName}:${it.durationSec}" }

    fun withUrls(next: List<DownloadHlsResource>): DownloadHlsPlanData =
        copy(resources = next.mapIndexed { index, resource ->
            resource.copy(
                localName = resources.getOrNull(index)?.localName ?: resource.localName,
                durationSec = resources.getOrNull(index)?.durationSec ?: resource.durationSec,
            )
        })
}

/** 任务目录下的续传元数据读写；只使用 `DownloadStorage` 的沙盒相对路径。 */
internal object DownloadResumeStore {
    private const val MAX_JSON_BYTES = 4 * 1024 * 1024

    fun readResume(dir: String): DownloadResumeMeta? {
        val raw = DownloadStorage.readHead("$dir/resume.json", MAX_JSON_BYTES)?.decodeToString()
            ?: return null
        val o = JsonX.parseObject(raw) ?: return null
        return DownloadResumeMeta(
            resolvedUrl = JsonX.str(o, "resolvedUrl", ""),
            headers = readHeaders(JsonX.optObject(o, "headers")),
            etag = JsonX.str(o, "etag", ""),
            lastModified = JsonX.str(o, "lastModified", ""),
            expectedTotalBytes = JsonX.long(o, "expectedTotalBytes", -1L),
        ).takeIf { it.resolvedUrl.isNotEmpty() }
    }

    fun writeResume(dir: String, meta: DownloadResumeMeta): Boolean {
        val headerObject = JsonX.buildObject(*meta.headers.map { it.key to it.value as Any? }.toTypedArray())
        val json = JsonX.buildObject(
            "resolvedUrl" to meta.resolvedUrl,
            "headers" to headerObject,
            "etag" to meta.etag,
            "lastModified" to meta.lastModified,
            "expectedTotalBytes" to meta.expectedTotalBytes,
        )
        return DownloadStorage.writeText("$dir/resume.json", json.toString())
    }

    fun readHlsPlan(dir: String): DownloadHlsPlanData? {
        val raw = DownloadStorage.readHead("$dir/hls_plan.json", MAX_JSON_BYTES)?.decodeToString()
            ?: return null
        val o = JsonX.parseObject(raw) ?: return null
        val resources = JsonX.optArray(o, "resources") ?: return null
        val out = ArrayList<DownloadHlsResource>(JsonX.len(resources))
        for (index in 0 until JsonX.len(resources)) {
            val item = JsonX.optObjectAt(resources, index) ?: continue
            val localName = JsonX.str(item, "localName", "")
            val url = JsonX.str(item, "url", "")
            if (localName.isEmpty() || url.isEmpty()) continue
            out += DownloadHlsResource(
                localName = localName,
                url = url,
                durationSec = JsonX.double(item, "durationSec", 0.0),
            )
        }
        val variantUrl = JsonX.str(o, "variantUrl", "")
        if (out.isEmpty() || variantUrl.isEmpty()) return null
        return DownloadHlsPlanData(variantUrl, JsonX.str(o, "localPlaylist", ""), out)
    }

    fun writeHlsPlan(dir: String, plan: DownloadHlsPlanData): Boolean {
        val resources = JsonX.buildArray(plan.resources.map {
            JsonX.buildObject(
                "localName" to it.localName,
                "url" to it.url,
                "durationSec" to it.durationSec,
            )
        })
        val json = JsonX.buildObject(
            "variantUrl" to plan.variantUrl,
            "localPlaylist" to plan.localPlaylist,
            "resources" to resources,
        )
        return DownloadStorage.writeText("$dir/hls_plan.json", json.toString())
    }

    fun readMultiRange(dir: String): DownloadMultiRangePlan? {
        val raw = DownloadStorage.readHead("$dir/chunks.json", MAX_JSON_BYTES)?.decodeToString()
            ?: return null
        val o = JsonX.parseObject(raw) ?: return null
        val resolvedUrl = JsonX.str(o, "resolvedUrl", "")
        val totalBytes = JsonX.long(o, "totalBytes", -1L)
        val arr = JsonX.optArray(o, "chunks") ?: return null
        if (resolvedUrl.isEmpty() || totalBytes <= 0L) return null
        val chunks = ArrayList<DownloadChunkState>(JsonX.len(arr))
        for (i in 0 until JsonX.len(arr)) {
            val item = JsonX.optObjectAt(arr, i) ?: return null
            val index = JsonX.int(item, "index", -1)
            val start = JsonX.long(item, "start", -1L)
            val end = JsonX.long(item, "end", -1L)
            val written = JsonX.long(item, "written", 0L).coerceAtLeast(0L)
            if (index < 0 || start < 0L || end < start) return null
            chunks += DownloadChunkState(index, start, end, minOf(written, end - start + 1L))
        }
        if (chunks.isEmpty()) return null
        return DownloadMultiRangePlan(
            resolvedUrl = resolvedUrl,
            headers = readHeaders(JsonX.optObject(o, "headers")),
            etag = JsonX.str(o, "etag", ""),
            lastModified = JsonX.str(o, "lastModified", ""),
            totalBytes = totalBytes,
            chunks = chunks,
        )
    }

    fun writeMultiRange(dir: String, plan: DownloadMultiRangePlan): Boolean {
        val headerObject = JsonX.buildObject(*plan.headers.map { it.key to it.value as Any? }.toTypedArray())
        val chunksArray = JsonX.buildArray(plan.chunks.map {
            JsonX.buildObject(
                "index" to it.index,
                "start" to it.start,
                "end" to it.end,
                "written" to it.written,
            )
        })
        val json = JsonX.buildObject(
            "resolvedUrl" to plan.resolvedUrl,
            "headers" to headerObject,
            "etag" to plan.etag,
            "lastModified" to plan.lastModified,
            "totalBytes" to plan.totalBytes,
            "chunks" to chunksArray,
        )
        return DownloadStorage.writeText("$dir/chunks.json", json.toString())
    }

    fun deleteMultiRange(dir: String): Boolean = DownloadStorage.delete("$dir/chunks.json")

    private fun readHeaders(o: kotlinx.serialization.json.JsonObject?): Map<String, String> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in JsonX.keys(o)) {
            val value = JsonX.str(o, key, "")
            if (value.isNotEmpty()) out[key] = value
        }
        return out
    }
}

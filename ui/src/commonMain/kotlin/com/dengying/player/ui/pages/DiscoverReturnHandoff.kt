package com.dengying.player.ui.pages

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal data class DiscoverReturnPayload(
    val seq: Long,
    val originVodId: Long,
    val originSource: String,
    val source: String,
    val vodId: Long,
    val resolvedUrl: String,
    val headers: String,
    val positionMs: Long,
    val episodeIndex: Int,
    val wasPlaying: Boolean,
    val keptPlaying: Boolean,
    val previewOnly: Boolean,
    val hasMedia: Boolean,
)

internal object DiscoverReturnHandoff {
    private var nextSeq: Long = 0L
    private val _payload = MutableStateFlow<DiscoverReturnPayload?>(null)
    val payload: StateFlow<DiscoverReturnPayload?> = _payload

    private var awaitingVodId: Long = 0L
    private var awaitingSource: String = ""
    private var awaitingIdx: Int = -1

    /** 发现卡片点击后、进入详情前登记等待来源，并清掉上一次残留载荷。 */
    fun armAwaiting(originVodId: Long, originSource: String, idx: Int) {
        awaitingVodId = originVodId
        awaitingSource = originSource
        awaitingIdx = idx
        _payload.value = null
    }

    fun isAwaiting(originVodId: Long, originSource: String): Boolean =
        awaitingVodId != 0L && awaitingVodId == originVodId && awaitingSource == originSource

    fun awaitingIdxFor(originVodId: Long, originSource: String): Int =
        if (isAwaiting(originVodId, originSource)) awaitingIdx else -1

    fun clearAwaiting() {
        awaitingVodId = 0L
        awaitingSource = ""
        awaitingIdx = -1
    }

    fun clearAwaiting(originVodId: Long, originSource: String) {
        if (isAwaiting(originVodId, originSource)) clearAwaiting()
    }

    fun publish(
        originVodId: Long,
        originSource: String,
        source: String,
        vodId: Long,
        resolvedUrl: String,
        headers: String,
        positionMs: Long,
        episodeIndex: Int,
        wasPlaying: Boolean,
        keptPlaying: Boolean,
        previewOnly: Boolean,
        hasMedia: Boolean,
    ): DiscoverReturnPayload {
        val p = DiscoverReturnPayload(
            seq = ++nextSeq,
            originVodId = originVodId,
            originSource = originSource,
            source = source,
            vodId = vodId,
            resolvedUrl = resolvedUrl,
            headers = headers,
            positionMs = positionMs.coerceAtLeast(0L),
            episodeIndex = episodeIndex,
            wasPlaying = wasPlaying,
            keptPlaying = keptPlaying,
            previewOnly = previewOnly,
            hasMedia = hasMedia,
        )
        _payload.value = p
        return p
    }

    /** 仅当当前载荷仍是 [seq] 对应版本时清空，避免误清更新的快照。 */
    fun consume(seq: Long) {
        if (_payload.value?.seq == seq) _payload.value = null
    }

    fun clear() {
        _payload.value = null
    }

    internal fun resetForTest() {
        nextSeq = 0L
        _payload.value = null
        clearAwaiting()
    }
}

/** 发现页卡片点击后记录的一次待决详情返回（跨 DiscoverPane 组合销毁存活，带 token 防旧超时误取消）。 */
internal data class PendingDetailReturn(
    val token: Long,
    val originVodId: Long,
    val originSource: String,
    val idx: Int,
    val feedKey: Long,
)

internal class DiscoverReturnController {
    /** 待决返回；Compose state 供 DiscoverPane 作为 effect key 观察。 */
    var pending by mutableStateOf<PendingDetailReturn?>(null)
        private set

    private var nextToken: Long = 0L

    fun begin(originVodId: Long, originSource: String, idx: Int, feedKey: Long): PendingDetailReturn {
        val p = PendingDetailReturn(++nextToken, originVodId, originSource, idx, feedKey)
        pending = p
        DiscoverReturnHandoff.armAwaiting(originVodId, originSource, idx)
        return p
    }

    /** 当前来源是否正在等待详情页返回交接。 */
    fun isAwaiting(vodId: Long, source: String): Boolean {
        if (DiscoverReturnHandoff.isAwaiting(vodId, source)) return true
        val p = pending ?: return false
        return p.originVodId == vodId && p.originSource == source
    }

    /** 取消待决返回并清理 awaiting 登记；带上 [resume] 时推进该下标代际使在途解析失效。 */
    fun cancelPending(resume: DiscoverResume? = null): Boolean {
        val p = pending
        pending = null
        DiscoverReturnHandoff.clearAwaiting()
        if (p != null) resume?.bumpGeneration(p.idx)
        return p != null
    }

    /**
     * 应用反向交接；返回 null 表示没有匹配的 pending 或下标无法定位。
     * 纯状态迁移，不触碰引擎，供 DiscoverPane 和单测共用。
     */
    fun apply(
        payload: DiscoverReturnPayload,
        feed: List<DiscoverEntry>,
        feedKey: Long,
        resume: DiscoverResume,
        /** 调用方判定：引擎当前装的就是 [payload] 的这条流（未被 stop/换片）。 */
        engineHoldsMedia: Boolean = false,
    ): ReturnApply? {
        val p = pending ?: run {
            DiscoverReturnHandoff.consume(payload.seq)
            DiscoverReturnHandoff.clearAwaiting(payload.originVodId, payload.originSource)
            return null
        }
        if (p.originVodId != payload.originVodId || p.originSource != payload.originSource) {
            DiscoverReturnHandoff.consume(payload.seq)
            return null
        }
        DiscoverReturnHandoff.consume(payload.seq)
        pending = null
        DiscoverReturnHandoff.clearAwaiting()
        val idx = feed.indexOfFirst {
            val v = it.vod
            (v._source ?: "") == payload.originSource && v.vod_id == payload.originVodId
        }.takeIf { it >= 0 }
            ?: p.idx.takeIf { it in feed.indices && p.feedKey == feedKey }
            ?: return null
        val action = DiscoverPlaybackRules.decideReturnHandoff(
            hasMedia = payload.hasMedia,
            episodeIndex = payload.episodeIndex,
            wasPlaying = payload.wasPlaying,
        )
        resume.bumpGeneration(idx)
        when (action) {
            DiscoverReturnAction.CANCELED -> {
                resume.heldPausedIdx.intValue = -1
                resume.suppressPlayIdx.intValue = -1
                resume.keptPlayingIdx.intValue = -1
            }
            DiscoverReturnAction.IGNORE_OTHER_EPISODE -> {
                resume.heldPausedIdx.intValue = -1
                resume.suppressPlayIdx.intValue = idx
                resume.keptPlayingIdx.intValue = -1
                resume.playingIdx.intValue = idx
                if (resume.startedIdx.intValue == idx) resume.startedIdx.intValue = -1
            }
            DiscoverReturnAction.INHERIT_PLAY,
            DiscoverReturnAction.INHERIT_PAUSED -> {
                val vod = feed[idx].vod
                val originSource = vod._source ?: ""
                resume.resolved[idx] = Triple(payload.resolvedUrl, payload.headers, payload.previewOnly)
                resume.paused[idx] = payload.positionMs.coerceAtLeast(0L)
                resume.heldPausedIdx.intValue =
                    if (action == DiscoverReturnAction.INHERIT_PAUSED) idx else -1
                resume.suppressPlayIdx.intValue = -1
                resume.keptPlayingIdx.intValue = if (payload.keptPlaying) idx else -1
                // 引擎里装的就是本卡这条流时，中心卡必须认为「本卡已起播」，否则会 SET_MEDIA 重载
                if (payload.keptPlaying || engineHoldsMedia) {
                    resume.startedIdx.intValue = idx
                    resume.loadedHeaders[idx] = payload.headers
                }
                resume.playingIdx.intValue = idx
                DiscoverUrlCache.put(
                    DiscoverUrlCache.key(originSource, vod.vod_id, 0),
                    payload.resolvedUrl,
                    payload.headers,
                    payload.previewOnly,
                )
            }
        }
        return ReturnApply(idx = idx, action = action, keptPlaying = payload.keptPlaying)
    }
}

internal data class ReturnApply(
    val idx: Int,
    val action: DiscoverReturnAction,
    val keptPlaying: Boolean,
)

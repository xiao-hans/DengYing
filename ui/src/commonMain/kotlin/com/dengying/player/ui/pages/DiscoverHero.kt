package com.dengying.player.ui.pages

import com.dengying.player.player.PlaybackProbe

/**
 * 发现页卡片画面平移进入详情页内嵌位的一次性几何坐标交接器。
 *
 * 因原生视频视图无法由 Compose 共享元素直接形变，记录 16:9 卡片窗口矩形供详情页做等比缩放与平移动画；媒体地址交接由 [DiscoverHandoff] 独立管理。
 */
internal object DiscoverHero {

    /** 点击瞬间卡片的窗口坐标（px）：left, top, width, height。 */
    private var rect: IntArray? = null

    fun record(left: Int, top: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        rect = intArrayOf(left, top, width, height)
    }

    /** 当前是否有待消费的发现页几何交接（供 NavGraph 切换入场编排，不消费矩形）。 */
    fun isPending(): Boolean = rect != null

    /** 取走交接矩形；地址负载由 [DiscoverHandoff] 独立消费，不受动画影响。 */
    fun take(): IntArray? = rect.also { rect = null }

    /** 没有交接（非发现页进入）时清掉，防止旧矩形串到别的入口。 */
    fun clear() {
        rect = null
        DiscoverHandoff.clear()
    }
}

/**
 * 发现页到详情页的一次性播放地址与预览会话交接器。
 *
 * 携带 `vodId` 与 `source` 做归属校验以防串片，使详情页在首集起播时可直接复用已解析地址与预览流而无需重新建链。
 */
internal object DiscoverHandoff {

    /** 一次交接的内容。url 为空表示只是几何交接，没有地址可用。 */
    internal data class Payload(
        val url: String,
        val headers: String,
        val positionMs: Long,
        val vodId: Long,
        val source: String,
        /** 生成该 url 的那张卡自己的直链；必须与 [url] 相同。 */
        val originResolvedUrl: String,
    )

    private var payload: Payload? = null

    fun record(payload: Payload) {
        if (payload.url.isBlank()) return
        if (payload.originResolvedUrl.isBlank() || payload.originResolvedUrl != payload.url) {
            PlaybackProbe.note("handoff-reject", "origin-mismatch len=${payload.url.length}")
            return
        }
        this.payload = payload
    }

    /** 取走交接内容（取一次即清空，避免返回后重复使用）。 */
    fun take(): Payload? = payload.also { payload = null }

    fun clear() {
        payload = null
    }
}

package com.dengying.player.ui.pages

internal object SearchResultViewportRules {

    /**
     * 判断后续批次到达时是否将视口拉回新首位。
     *
     * 依据 `topChanged` 与 `!userScrolledAway` 判定，而非 `firstVisibleItemIndex`，避免按 key 锚定的列表因旧首项被顶下而误判用户已主动下滑。
     */
    fun shouldFollowTopChange(topChanged: Boolean, userScrolledAway: Boolean): Boolean =
        topChanged && !userScrolledAway
}

package com.dengying.player.domain.playback

/**
 * 观看记录点击后的续播直达判定纯函数集合。
 *
 * 根据当前详情页拉取的线路与集数校验目标集号是否有效：就绪且存在则直达播放，线路为空或集号越界则停留在详情页并提示切换线路。
 */
object ResumeDecide {

    /** 直达判定的结局 */
    enum class Verdict {
        /** 线路就绪且该集存在 → 直达播放 */
        Play,

        /** 拿不到线路（或非直达入口）→ 停在详情 */
        StayNoLines,

        /** 集序号越界 → 停在详情，**不静默播别的集** */
        StayEpMissing,
    }

    data class Decision(
        val verdict: Verdict,
        /** 直达播放时的真实集序号；其余情形为 -1 */
        val episodeIndex: Int,
        /** 停在详情页时要展示给用户的提示；直达时为空串 */
        val notice: String,
    )

    /** 停在详情页的提示文案（要能行动：换线路） */
    const val NOTICE_NEED_OTHER_LINE = "该集地址已失效，请换一条线路再试"
    const val NOTICE_NO_LINE = "暂时拿不到播放线路，请换一条线路或稍后重试"

    /**
     * 判定从观看记录进入详情页后的续播处理策略。
     *
     * @param autoPlay 本次进入是否由观看记录触发自动起播
     * @param episodeCount 详情页当前线路的总集数
     * @param resumeEpisode 上次观看的集号索引，`-1` 表示无记录
     */
    fun decideResume(autoPlay: Boolean, episodeCount: Int, resumeEpisode: Int): Decision {
        fun stay(v: Verdict, n: String) = Decision(v, -1, n)

        if (!autoPlay) return stay(Verdict.StayNoLines, "")
        if (resumeEpisode < 0) return stay(Verdict.StayNoLines, "")
        if (episodeCount <= 0) return stay(Verdict.StayNoLines, NOTICE_NO_LINE)
        if (resumeEpisode >= episodeCount) {
            return stay(Verdict.StayEpMissing, NOTICE_NEED_OTHER_LINE)
        }
        return Decision(Verdict.Play, resumeEpisode, "")
    }
}

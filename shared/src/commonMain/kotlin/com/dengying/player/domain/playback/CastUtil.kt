package com.dengying.player.domain.playback

/**
 * 提供纯函数的源可投屏性判定与投屏失败分类逻辑。
 *
 * 接收端直接拉取媒体地址且不支持透传自定义请求头，因此需提前拦截需要请求头的源；本对象不发起网络请求或读取播放器状态。
 */
object CastUtil {

    /** 可投性结论 */
    enum class CastabilityKind {
        /** 可投：地址即最终媒体流，接收端直拉即可 */
        Castable,

        /** 不可投：播放依赖自定义请求头，或地址尚不可用 */
        NotCastable,

        /** 可试：地址来自源适配器换链，形态未定，不预先剥夺 */
        Trial,
    }

    /** 不可投屏的具体原因枚举，供页面层映射提示文案。 */
    enum class BlockReason {
        None,

        /** 该源需要专属请求头 */
        NeedsHeaders,

        /** 地址为空或非 http(s) */
        AddressNotReady,
    }

    data class Castability(val kind: CastabilityKind, val reason: BlockReason)

    /** 地址是否为可直接交给接收端的 http(s) 地址 */
    fun isCastableUrl(url: String): Boolean {
        if (url.isEmpty()) return false
        val lower = url.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    /**
     * 按「地址可用性 → 自定义请求头需求 → 换链来源」的优先级判定媒体是否可投屏。
     *
     * @param mediaUrl 解析后的媒体地址（仅校验协议，不解析内容）
     * @param requiresHeaders 播放该地址是否需要自定义请求头
     * @param fromSourceChain 地址是否来自源适配器换链结果
     */
    fun decideCastability(
        mediaUrl: String,
        requiresHeaders: Boolean,
        fromSourceChain: Boolean,
    ): Castability {
        if (!isCastableUrl(mediaUrl)) {
            return Castability(CastabilityKind.NotCastable, BlockReason.AddressNotReady)
        }
        if (requiresHeaders) {
            return Castability(CastabilityKind.NotCastable, BlockReason.NeedsHeaders)
        }
        if (fromSourceChain) {
            return Castability(CastabilityKind.Trial, BlockReason.None)
        }
        return Castability(CastabilityKind.Castable, BlockReason.None)
    }

    /** 入口是否可点：可投与可试都放行，不可投禁用 */
    fun isCastEntryEnabled(c: Castability): Boolean = c.kind != CastabilityKind.NotCastable

    /** 不可投时的理由文案（用户可读；可投/可试返回空串，不占用界面） */
    fun castBlockText(reason: BlockReason): String = when (reason) {
        BlockReason.NeedsHeaders -> "该源需要专属请求头，电视无法直接播放"
        BlockReason.AddressNotReady -> "播放地址未就绪，稍后再试"
        BlockReason.None -> ""
    }

    /**
     * 投屏失败的三类。分类的意义是让用户知道下一步做什么：
     * 是去检查网络，是换一条线路，还是重新解析地址。
     */
    enum class FailureKind {
        /** 接收端不可达：连接没建立，或建立后又断开 */
        DeviceUnreachable,

        /** 接收端拉流失败：命令下发了，但远端拉不到或解不开 */
        RemotePullFail,

        /** 地址失效：还没下发就发现地址不可用 */
        AddressGone,
    }

    /** 失败发生的位置 */
    enum class Stage {
        /** 下发前 */
        Precheck,

        /** 连接阶段 */
        Link,

        /** 下发阶段 */
        Handoff,

        /** 远端播放阶段 */
        Remote,
    }

    /**
     * 对投屏失败进行分类，优先判定地址失效，其次判定链路问题。
     *
     * @param hasAddress 当前是否持有可用于下发的媒体地址
     */
    fun classifyCastFailure(stage: Stage, hasAddress: Boolean): FailureKind {
        if (!hasAddress) return FailureKind.AddressGone
        if (stage == Stage.Precheck || stage == Stage.Link) return FailureKind.DeviceUnreachable
        return FailureKind.RemotePullFail
    }

    /** 三类失败各自的界面文案。三者互不相同——用户据此判断下一步动作不同 */
    fun castFailureText(kind: FailureKind): String = when (kind) {
        FailureKind.DeviceUnreachable -> "未连接到投屏设备，请检查电视与手机是否在同一网络"
        FailureKind.RemotePullFail -> "电视无法播放该地址，可换线路或在本机播放"
        FailureKind.AddressGone -> "播放地址已失效，请返回重进该集"
    }
}

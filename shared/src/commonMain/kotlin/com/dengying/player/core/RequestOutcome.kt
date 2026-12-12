package com.dengying.player.core

/**
 * 源请求结果的四态分类，用于区分正常无数据与请求或解析异常。
 *
 * `SuccessWithData` 与 `SuccessNoData` 均表示请求成功，不触发故障转移且不扣减健康分；`ParseFailed` 与 `RequestFailed` 触发故障转移并扣减健康分。
 */
enum class RequestOutcome {
    /** 请求成功且有数据 */
    SuccessWithData,

    /** 请求成功但零条目：该源没有这部片，**不是源的错** */
    SuccessNoData,

    /** 拿到响应但解析不出结构（站点改版、网关劫持页） */
    ParseFailed,

    /** 未拿到可用响应（网络层失败、非 2xx） */
    RequestFailed,
}

/** 判定输入：适配器能提供的最小事实集 */
data class OutcomeFacts(
    /** HTTP 状态码；0 表示未拿到响应（网络层异常） */
    val status: Int,
    /** 响应体是否可解析为预期结构（JSON 能解出 list / HTML 匹配到条目容器） */
    val parsed: Boolean,
    /** 解析出的条目数 */
    val itemCount: Int,
)

/**
 * 根据请求最小事实集 [OutcomeFacts] 判定 [RequestOutcome] 四态。
 *
 * 判定依次检查 HTTP 状态码（`status == 0` 表示 `HttpClient` 未拿到响应或发生异常）、响应是否可解析以及结果集是否非空。
 */
fun classifyOutcome(facts: OutcomeFacts): RequestOutcome {
    if (facts.status == 0) return RequestOutcome.RequestFailed
    if (facts.status < 200 || facts.status >= 300) return RequestOutcome.RequestFailed
    if (!facts.parsed) return RequestOutcome.ParseFailed
    if (facts.itemCount <= 0) return RequestOutcome.SuccessNoData
    return RequestOutcome.SuccessWithData
}

/** 是否算"源本身是好的"（用于是否扣健康分、是否触发故障转移） */
fun RequestOutcome.isSourceHealthy(): Boolean =
    this == RequestOutcome.SuccessWithData || this == RequestOutcome.SuccessNoData

/** 判断当前结果是否应触发向后续源的故障转移；仅请求失败或解析失败返回 `true`，`SuccessNoData` 不触发。 */
fun RequestOutcome.shouldFailover(): Boolean =
    this == RequestOutcome.RequestFailed || this == RequestOutcome.ParseFailed

/** 源请求结果映射到健康度评分的三态信号。 */
enum class HealthSignal { Ok, SuccessNoData, Failed }

/** 将 [RequestOutcome] 转换为对应的健康度评分信号 [HealthSignal]。 */
fun RequestOutcome.toHealthSignal(): HealthSignal = when (this) {
    RequestOutcome.SuccessWithData -> HealthSignal.Ok
    RequestOutcome.SuccessNoData -> HealthSignal.SuccessNoData
    RequestOutcome.RequestFailed, RequestOutcome.ParseFailed -> HealthSignal.Failed
}

/** 只给结论 + 下一步，不暴露内部概念 */
object OutcomeMessages {
    const val NO_NETWORK = "网络不可用，请检查连接后重试"
    const val ALL_SOURCES_FAILED = "所有来源都请求失败，请检查网络或稍后重试"
    const val NO_SOURCE_HAS_IT = "已搜索全部来源，都没有这部片"
}

/**
 * 根据所有参与源的请求结果汇总用户提示文案。
 *
 * @param outcomes 参与本次请求的各源结果列表
 * @return 提示文案；有源成功返回数据时返回空串
 */
fun aggregateNotice(outcomes: List<RequestOutcome>): String {
    if (outcomes.isEmpty()) return ""

    var withData = 0
    var noData = 0
    var failed = 0
    for (o in outcomes) {
        when (o) {
            RequestOutcome.SuccessWithData -> withData++
            RequestOutcome.SuccessNoData -> noData++
            else -> failed++
        }
    }
    if (withData > 0) return ""
    if (failed == outcomes.size) return OutcomeMessages.ALL_SOURCES_FAILED
    if (noData > 0) return OutcomeMessages.NO_SOURCE_HAS_IT
    return OutcomeMessages.ALL_SOURCES_FAILED
}

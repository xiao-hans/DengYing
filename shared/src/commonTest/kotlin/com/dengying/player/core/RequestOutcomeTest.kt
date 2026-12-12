package com.dengying.player.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.Test

/** 请求结果四态判定的契约测试，验证「请求失败」与「请求成功但无数据」两种 `ok = false` 状态严格可区分。 */
class RequestOutcomeTest {

    @Test
    fun `未拿到响应判请求失败`() {
        assertEquals(
            RequestOutcome.RequestFailed,
            classifyOutcome(OutcomeFacts(status = 0, parsed = false, itemCount = 0)),
        )
    }

    @Test
    fun `非 2xx 判请求失败`() {
        for (code in listOf(301, 400, 403, 404, 500, 502, 503)) {
            assertEquals(
                RequestOutcome.RequestFailed,
                classifyOutcome(OutcomeFacts(status = code, parsed = true, itemCount = 10)),
                "HTTP $code 应判请求失败",
            )
        }
    }

    @Test
    fun `2xx 但解析不出结构判解析失败`() {
        assertEquals(
            RequestOutcome.ParseFailed,
            classifyOutcome(OutcomeFacts(status = 200, parsed = false, itemCount = 0)),
        )
    }

    @Test
    fun `2xx 解析成功但零条目判无数据`() {
        assertEquals(
            RequestOutcome.SuccessNoData,
            classifyOutcome(OutcomeFacts(status = 200, parsed = true, itemCount = 0)),
        )
    }

    @Test
    fun `2xx 解析成功且有条目判成功`() {
        assertEquals(
            RequestOutcome.SuccessWithData,
            classifyOutcome(OutcomeFacts(status = 200, parsed = true, itemCount = 1)),
        )
    }

    @Test
    fun `无数据不触发故障转移`() {
        assertFalse(RequestOutcome.SuccessNoData.shouldFailover())
    }

    @Test
    fun `请求失败与解析失败都触发故障转移`() {
        assertTrue(RequestOutcome.RequestFailed.shouldFailover())
        assertTrue(RequestOutcome.ParseFailed.shouldFailover())
    }

    @Test
    fun `成功不触发故障转移`() {
        assertFalse(RequestOutcome.SuccessWithData.shouldFailover())
    }

    @Test
    fun `无数据的健康分信号不是失败`() {
        assertEquals(HealthSignal.SuccessNoData, RequestOutcome.SuccessNoData.toHealthSignal())
        assertNotEquals(HealthSignal.Failed, RequestOutcome.SuccessNoData.toHealthSignal())
    }

    @Test
    fun `源是否健康的判定与扣分口径一致`() {
        assertTrue(RequestOutcome.SuccessWithData.isSourceHealthy())
        assertTrue(RequestOutcome.SuccessNoData.isSourceHealthy())
        assertFalse(RequestOutcome.RequestFailed.isSourceHealthy())
        assertFalse(RequestOutcome.ParseFailed.isSourceHealthy())
    }

    @Test
    fun `全部失败提示含网络字样`() {
        val notice = aggregateNotice(listOf(RequestOutcome.RequestFailed, RequestOutcome.ParseFailed))
        assertEquals(OutcomeMessages.ALL_SOURCES_FAILED, notice)
        assertTrue(notice.contains("网络"), "全部失败应提示检查网络")
    }

    @Test
    fun `全部无数据提示不含网络字样`() {
        val notice = aggregateNotice(listOf(RequestOutcome.SuccessNoData, RequestOutcome.SuccessNoData))
        assertEquals(OutcomeMessages.NO_SOURCE_HAS_IT, notice)
        assertFalse(notice.contains("网络"), "「都没这部片」不应提网络")
    }

    @Test
    fun `两条提示确实不同`() {
        assertNotEquals(
            aggregateNotice(listOf(RequestOutcome.RequestFailed)),
            aggregateNotice(listOf(RequestOutcome.SuccessNoData)),
        )
    }

    @Test
    fun `有源拿到数据时不提示`() {
        assertEquals(
            aggregateNotice(
                listOf(
                    RequestOutcome.RequestFailed,
                    RequestOutcome.SuccessNoData,
                    RequestOutcome.SuccessWithData,
                )
            ),
            "",
)
    }

    @Test
    fun `无参与源时不提示`() {
        assertEquals(aggregateNotice(emptyList()), "")
    }

    @Test
    fun `混合失败与无数据时按原工程口径报「都没有这部片」`() {
        assertEquals(
            OutcomeMessages.NO_SOURCE_HAS_IT,
            aggregateNotice(listOf(RequestOutcome.RequestFailed, RequestOutcome.SuccessNoData)),
        )
    }
}

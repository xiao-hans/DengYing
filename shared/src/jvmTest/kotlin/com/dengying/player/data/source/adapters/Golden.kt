package com.dengying.player.data.source.adapters

import com.dengying.player.core.RequestOutcome

/**
 * `:shared` 测试侧金样本读取助手，从 `shared/src/jvmTest/resources/golden/` 加载固定响应样本。
 *
 * 采用固定字节样本而非现场请求，以隔离实现变更与上游接口波动；因依赖 JVM `Class.getResourceAsStream` 而置于 `jvmTest`。
 */
object Golden {

    /** 通过类路径读取指定金样本文本，并移除尾部空白字符以消除换行对字符串断言的干扰。 */
    fun text(name: String): String {
        val stream = Golden::class.java.getResourceAsStream("/golden/$name.txt")
            ?: error("金样本缺失: /golden/$name.txt")
        return stream.use { it.readBytes().decodeToString() }.trimEnd()
    }
}

/**
 * 校验 `RequestOutcome` 状态与数据条目数之间的一致性。
 *
 * 遵循 `core/RequestOutcome` 约定：`SuccessWithData` 须包含条目，`SuccessNoData` 及失败状态不得包含条目。
 */
fun assertOutcomeConsistent(outcome: RequestOutcome, itemCount: Int, where: String) {
    when (outcome) {
        RequestOutcome.SuccessWithData -> require(itemCount > 0) {
            "$where：判定 SuccessWithData 但 items 为空"
        }
        RequestOutcome.SuccessNoData -> require(itemCount == 0) {
            "$where：判定 SuccessNoData 但 items 有 $itemCount 条"
        }
        RequestOutcome.ParseFailed, RequestOutcome.RequestFailed -> require(itemCount == 0) {
            "$where：判定 $outcome 却带出了 $itemCount 条结果"
        }
    }
}

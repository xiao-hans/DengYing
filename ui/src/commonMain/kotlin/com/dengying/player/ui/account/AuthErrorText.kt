package com.dengying.player.ui.account

/** release 上登录通道还没接通时的统一提示。 */
const val AUTH_UNAVAILABLE_TEXT: String = "登录暂不可用"

/** 将 [AhAuth.Outcome.Error] 的内部错误消息转换为面向用户的简明提示，仅保留输入有误、网络不可用与登录暂时不可用三类语义。 */
fun authErrorMessage(raw: String): String {
    val m = raw.trim()
    return when {
        m.isEmpty() -> AUTH_UNAVAILABLE_TEXT
        m.contains("网络") -> "网络不可用，稍后再试"
        m.contains("注册次数") -> "注册太频繁，稍后再试"
        m.contains("app_auth_token", ignoreCase = true) ||
            m.contains("令牌") ||
            m.contains("HTTP") ||
            m.contains("服务端") ||
            m.contains("接口") ||
            m.contains("/auth/") ||
            m.contains("appid") -> AUTH_UNAVAILABLE_TEXT
        m.startsWith("请输入") ||
            m.contains("密码长度") ||
            m.contains("账号只能是") ||
            m.contains("不一致") -> m
        else -> "账号或密码不对"
    }
}

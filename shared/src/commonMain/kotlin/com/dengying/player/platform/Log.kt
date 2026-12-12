package com.dengying.player.platform

/** 跨平台日志门面，统一封装失败路径的 warning 级别日志输出。 */
expect object Log {

    /**
     * 输出一条 warning 级别日志。
     *
     * @param tag 日志标签（Android 平台实现会自动截断至 23 字符限制，调用方按业务语义传入即可）
     */
    fun w(tag: String, message: String)

    /**
     * 输出一条附带异常信息的 warning 级别日志，由各平台原生实现负责格式化堆栈。
     *
     * @param error 要随日志一起输出的异常对象
     */
    fun w(tag: String, message: String, error: Throwable)
}

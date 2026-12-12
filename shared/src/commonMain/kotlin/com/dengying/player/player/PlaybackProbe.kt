package com.dengying.player.player

/**
 * 播放链路的跨平台状态观测门面，用于将关键状态迁移异步追加写入私有日志。
 *
 * 仅记录状态名、布尔值与长度等脱敏信息，禁止写入完整媒体地址。
 */
expect object PlaybackProbe {

    /**
     * 注入平台侧的日志落盘根目录。
     *
     * 未调用本方法初始化前，[note] 为空操作。
     *
     * @param dir 应用私有存储根目录路径
     */
    fun init(dir: String)

    fun note(tag: String, detail: String = "")

    fun reset()

    /**
     * 将分享页原始 HTML 转储至私有文件 `files/sharepage.html`，仅供开发期分析地址提取规则。
     *
     * 仅应在 Debug 构建中调用，避免站点页面内容留存于 Release 产物。
     */
    fun dumpSharePage(url: String)
}

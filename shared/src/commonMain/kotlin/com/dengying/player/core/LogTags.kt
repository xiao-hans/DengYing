package com.dengying.player.core

/**
 * 日志标签的单一常量定义，按业务上下文划分标签，不依赖平台框架。
 *
 * 所有标签通过 [tag] 统一附加前缀，便于按应用维度整组过滤日志。
 */
object LogTags {

    /** 统一附加到各上下文日志标签前的全局前缀，用于整组过滤本应用日志。 */
    const val PREFIX = "DY"

    /**
     * Android 的 tag 上限是 23 字符（`Log.isLoggable` 的约定，超长会被截断）。
     * 本对象用 [isValidTag] 在单测层把这条约束固定住，而不是等运行期截断。
     */
    const val TAG_MAX_LEN = 23

    /** 拼出最终 tag：`DY/Player` */
    fun tag(name: String): String = "$PREFIX/$name"

    /** 应用生命周期 */
    const val APP = "App"

    /** 聚合入口：搜索、分类、详情的编排与收口 */
    const val CMS_API = "CmsApi"

    /** 桔子源适配器（protobuf 协议） */
    const val JUZHI = "Juzhi"

    /** 网站型源的正则抓取适配器 */
    const val WEB = "Web"

    /** 详情页 */
    const val DETAIL = "Detail"

    /** 首页（分类浏览与分页） */
    const val INDEX = "Index"

    /** 搜索页 */
    const val SEARCH = "Search"

    /** 播放页（状态机、绑定、换线、全屏） */
    const val PLAYER = "Player"

    /** 地址解析与可达性探测 */
    const val HLS = "Hls"

    /** 本地存储与个人资产 */
    const val STORE = "Store"

    /** 投屏端口与状态 */
    const val CAST = "Cast"

    /** 破坏性操作确认弹窗 */
    const val CONFIRM = "Confirm"

    /** 提示浮层 */
    const val TOAST = "Toast"

    /** 收藏与观看记录页 */
    const val FAVORITES = "Favorites"

    /** 观看历史页 */
    const val HISTORY = "History"

    /** HTTP 客户端与并发闸门 */
    const val HTTP = "Http"

    /** 返回全部已登记的日志标签列表，供去重与格式合规校验使用。 */
    fun allTags(): List<String> = listOf(
        APP, CMS_API, JUZHI, WEB, DETAIL, INDEX,
        SEARCH, PLAYER, HLS, STORE, CAST, CONFIRM,
        TOAST, FAVORITES, HISTORY, HTTP,
    )

    /** 全部登记标签的**最终形态**（含前缀），供单测核对长度 */
    fun allFinalTags(): List<String> = allTags().map { tag(it) }

    /** 判断标签名是否合法：要求非空、附加前缀后不超长度上限且不含空白字符或逗号。 */
    fun isValidTag(name: String): Boolean {
        if (name.isEmpty()) return false
        if (tag(name).length > TAG_MAX_LEN) return false
        for (c in name) {
            if (c == ' ' || c == '\t' || c == '\n' || c == ',') return false
        }
        return true
    }
}

package com.dengying.player.core

/**
 * 服务端编排首页（`jsondata`）的通用领域契约，由数据层产出、界面层消费。
 *
 * 纯类型定义，不依赖平台或网络层，与 [VideoItem] 处于同一抽象层级。
 */
/**
 * 首页导航标签（对应 `jsondata` 中的 `tabs[]`）。
 *
 * 外链跳转型标签在解析层过滤，本模型仅保留站内版块标签。
 */
data class HomeTab(
    val name: String,
    /** 该 tab 的版块数据地址（tv189：jsondata path，`/clt4/...`） */
    val path: String,
)
/** 单个首页版块：一个标题 + 一排可进详情的卡片（横滑栏目） */
data class HomeSection(
    val title: String,
    val items: List<VideoItem>,
)

/** 首屏热播版块的固定标题，供数据层合成与界面层识别 Banner 及双列宫格布局时共用。 */
const val HOME_HOT_TITLE = "热播推荐"

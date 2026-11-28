package me.bmax.apatch.dsh.userscripts

import android.content.Context

/**
 * 脚本市场的**来源**抽象。
 *
 * ## 为什么要抽象
 *
 * 原来 [ScriptMarket] 把 GreasyFork 的 API 路径、locale 规则、字段名全写死在内部。
 * 结果是"换源"这件事根本做不到 —— 而 GreasyFork 在国内直连基本不通，
 * 用户看到的是"脚本市场永远加载失败"。
 *
 * 抽成接口之后，每个来源只负责三件事：拼搜索 URL、把 JSON 解析成 [ScriptMarket.Hit]、
 * 把脚本页链接规范化成可下载地址。HTTP、大小上限、错误分类仍由 [ScriptMarket] 统一做 ——
 * 那些是"怎么取"，与"从哪取"无关。
 */
interface ScriptSource {

    /** 稳定 id（存进 prefs，不能改）。 */
    val id: String

    /** 界面上显示的来源名。 */
    val label: String

    /**
     * 搜索一页。
     *
     * @param page 从 1 起
     * @return 原始 JSON 文本，交给 [parse] 解析
     */
    fun searchUrl(ctx: Context, query: String, page: Int): String

    /** 把搜索响应的 JSON 解析成结果列表。解析失败抛 [ScriptMarket.MarketException]。 */
    fun parse(json: String): List<ScriptMarket.Hit>

    /**
     * 把"脚本详情页链接"规范化成"可直接取到 .user.js 正文的地址"。
     *
     * 用户可能贴的是网页地址（`https://scriptcat.org/zh-CN/script-show-page/367`），
     * 而安装需要的是 `https://scriptcat.org/scripts/code/367/x.user.js`。
     * 认不出就原样返回（让上层按"不是本源的链接"处理）。
     */
    fun normalizeInstallUrl(url: String): String

    /** 这个 URL 是否属于本源（用于决定用哪个解析器 / 是否信任）。 */
    fun owns(url: String): Boolean
}
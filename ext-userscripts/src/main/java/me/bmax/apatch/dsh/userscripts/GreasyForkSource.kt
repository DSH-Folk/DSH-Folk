package me.bmax.apatch.dsh.userscripts

import android.content.Context
import java.net.URLEncoder

/**
 * GreasyFork 来源。
 *
 * 这是**原来的唯一来源**，逻辑原样保留（含 locale 规则与两段式 URL 归一）。
 * 抽成 [ScriptSource] 只是为了让它能被切换掉 —— 国内直连 `api.greasyfork.org` 基本不通，
 * 而它曾经是默认源，于是"脚本市场永远加载失败"。
 *
 * 保留它而不是删掉：它的脚本数量仍是最多的，能连上的用户应该能用。
 */
object GreasyForkSource : ScriptSource {

    private const val API = "https://api.greasyfork.org"

    /** 脚本正文的规范地址前缀。 */
    private const val UPDATE_BASE = "https://update.greasyfork.org"

    override val id: String = "greasyfork"
    override val label: String = "GreasyFork"

    override fun searchUrl(ctx: Context, query: String, page: Int): String =
        "$API/" + ScriptMarket.localePath(ctx) + "/scripts.json?q=" +
            URLEncoder.encode(query, "UTF-8") +
            "&page=" + page.coerceAtLeast(1) +
            "&per_page=" + ScriptMarket.PER_PAGE

    /**
     * 热门一页：同一个 `scripts.json` 外壳，加 `sort=total_installs`。
     *
     * **不能带空的 `q=`**。曾经这里写的是 `?q=&sort=total_installs&…`，注释还写着
     * "q 留空是有意的，服务端把它当 `term:"*"`" —— 那是想当然：实测（2026-11）
     * 空 `q=` 直接 **HTTP 400**，而**完全省略** `q` 才返回 200。
     *
     * 实测对照（zh-CN / page=1 / per_page=20）：
     *  - `?q=&sort=total_installs`      → 400（这就是"直接打开市场热门列表必然失败"的原因）
     *  - `?q=*&sort=total_installs`    → 200，但没必要给服务端一个通配符让它去解析
     *  - `?sort=total_installs`         → 200，与 `q=*` 的 id/安装量序列**逐条相同**
     *
     * 所以这里**只发 sort**：省略 q 就是"不限关键词"，语义与原来想要的 `term:"*"` 一致。
     * 返回仍是 `order.total_installs = desc`，形状与搜索**完全一样**，共用一份解析。
     */
    fun popularUrl(ctx: Context, page: Int): String =
        "$API/" + ScriptMarket.localePath(ctx) + "/scripts.json?sort=total_installs" +
            "&page=" + page.coerceAtLeast(1) +
            "&per_page=" + ScriptMarket.PER_PAGE

    override fun parse(json: String): List<ScriptMarket.Hit> = ScriptMarket.parseHits(json)

    /** `https://update.greasyfork.org/scripts/<id>/<name>.user.js`（name 里不含 `/`）。 */
    private val CODE_URL_RE = Regex(
        "^https://update\\.greasyfork\\.org/scripts/\\d+/[^/?#]+\\.user\\.js$",
    )

    /** 脚本页：`greasyfork.org[/<locale>]/scripts/<id>[-<slug>][?query][#frag]`。 */
    private val PAGE_URL_RE = Regex(
        "^https?://greasyfork\\.org/(?:[A-Za-z][A-Za-z0-9-]*/)?scripts/(\\d+)(?:-[^/?#]*)?/?(?:[?#][^\\s]*)?$",
    )

    /**
     * 把用户粘贴的 greasyfork 链接归一成**可直接取正文**的地址；认不出返回原串。
     *
     * 收两种形状（都实测过）：
     *  - 脚本页 `greasyfork.org/scripts/<id>-<slug>`（也认带 locale 的 `/zh-CN/scripts/…`）
     *    → `https://update.greasyfork.org/scripts/<id>/script.user.js`；
     *  - 正文地址 → 原样返回。
     *
     * 为什么脚本页那条敢自己拼：服务端**忽略** URL 里的 slug/文件名 —— 实测把名字换成 `x`
     * 照样回同一段正文。
     */
    override fun normalizeInstallUrl(url: String): String {
        val s = url.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return s
        if (CODE_URL_RE.matches(s)) return s
        val id = PAGE_URL_RE.matchEntire(s)?.groupValues?.get(1) ?: return s
        return "$UPDATE_BASE/scripts/$id/script.user.js"
    }

    override fun owns(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "greasyfork.org" || host.endsWith(".greasyfork.org")
    }
}
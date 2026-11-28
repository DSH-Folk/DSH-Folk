package me.bmax.apatch.dsh.userscripts

import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder

/**
 * ScriptCat（脚本猫）来源。
 *
 * ## 为什么把它设成默认
 *
 * GreasyFork 的 `api.greasyfork.org` 在国内直连基本不通，用户看到的是"市场永远加载失败"。
 * ScriptCat 是国内的脚本站，直连可用，脚本数量也够用（实测 `total` 4500+）。
 *
 * ## 接口实测结论（2026-11 验证）
 *
 * - 列表：`GET /api/v2/scripts?page=1&pageSize=20&keyword=xxx&sort=total_download`
 *   → `{"code":0,"data":{"list":[...],"total":N}}`
 * - 搜索参数是 **keyword**（不是 q / kw / search）。`/api/v2/scripts/search` 是 404，
 *   那条路径只认 `/api/v2/scripts/{id}`。
 * - `sort` 的合法值（服务端报错里给出的完整清单）：
 *   `today_update today_download total_download score createtime updatetime trending long_tail`
 * - 字段映射：`id` / `name` / `description` / `username`(作者) / `total_install`(安装数) /
 *   `updatetime`(**秒级**时间戳，不是 ISO 串) / `script.version`
 *
 * ## 一个必须记住的坑：`data.content` 不是源码
 *
 * 详情接口 `GET /api/v2/scripts/{id}` 返回的 `data.content` 只有 964 字符，
 * 内容是 **Markdown 格式的 README**（图片、表格、外链），既不含 `==UserScript==`
 * 也不含 `@name`。真正的脚本正文在 `/scripts/code/{id}/xxx.user.js`（实测 984KB）。
 *
 * 所以下载**只能**走 code 路径，并且必须校验 `==UserScript==` —— 拿 content 当源码
 * 会把一段 README 当脚本装进去，运行期报的错与真实原因完全无关。
 */
object ScriptCatSource : ScriptSource {

    private const val API = "https://scriptcat.org/api/v2/scripts"
    private const val SITE = "https://scriptcat.org"

    override val id: String = "scriptcat"
    override val label: String = "ScriptCat"

    /**
     * 默认排序：总安装量。
     *
     * 不用 updatetime：按更新时间排会把一堆刚发布、没人验证过的脚本顶上来，
     * 而脚本市场的首要问题是"这个能不能用"。安装量是最粗糙也最有效的质量代理。
     */
    private const val DEFAULT_SORT = "total_download"

    override fun searchUrl(ctx: Context, query: String, page: Int): String {
        val sb = StringBuilder(API)
        sb.append("?page=").append(page.coerceAtLeast(1))
        sb.append("&pageSize=").append(ScriptMarket.PER_PAGE)
        sb.append("&sort=").append(DEFAULT_SORT)
        // 空查询表示"浏览"：不带 keyword 时接口返回全部（按 sort 排序），
        // 这正是首页该显示的东西。带空串反而可能被当成"搜索空词"。
        if (query.isNotBlank()) {
            sb.append("&keyword=").append(URLEncoder.encode(query, "UTF-8"))
        }
        return sb.toString()
    }

    override fun parse(json: String): List<ScriptMarket.Hit> {
        val root = runCatching { JSONObject(json.removePrefix("\uFEFF").trim()) }
            .getOrElse { throw ScriptMarket.MarketException(ScriptMarket.Fail.CONTENT) }
        // code != 0 是服务端明确的业务错误（参数错、被限流），与"解析失败"要分开，
        // 否则界面会把"参数写错了"显示成"市场内容异常"。
        if (root.optInt("code", -1) != 0) {
            throw ScriptMarket.MarketException(ScriptMarket.Fail.SERVER)
        }
        val arr = root.optJSONObject("data")?.optJSONArray("list")
            ?: throw ScriptMarket.MarketException(ScriptMarket.Fail.CONTENT)
        val out = ArrayList<ScriptMarket.Hit>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sid = o.optLong("id", 0L)
            val name = o.optString("name").trim()
            if (sid <= 0L || name.isEmpty()) continue
            out.add(
                ScriptMarket.Hit(
                    id = sid,
                    name = name,
                    description = o.optString("description").trim(),
                    version = o.optJSONObject("script")?.optString("version").orEmpty(),
                    author = o.optString("username").trim(),
                    installs = o.optLong("total_install", 0L),
                    updated = epochSecondsToDate(o.optLong("updatetime", 0L)),
                    codeUrl = codeUrl(sid),
                    pageUrl = SITE + "/script-show-page/" + sid,
                ),
            )
        }
        return out
    }

    /**
     * 脚本正文地址。
     *
     * 路径末段那个文件名是**装饰**：实测传任意名字（甚至 `x.user.js`）都返回同一份正文，
     * 服务端只按 id 取。用 `script.user.js` 只是让日志/缓存看起来正常。
     */
    private fun codeUrl(id: Long): String = SITE + "/scripts/code/" + id + "/script.user.js"

    /**
     * 秒级时间戳 → `YYYY-MM-DD`。
     *
     * ScriptCat 给的是 Unix 秒（实测 `1795601319`），不是 GreasyFork 那种 ISO 串。
     * 直接当 ISO 解析会得到 1970 年，界面上显示"更新于 1970-01-01"——
     * 那种错误很容易被当成"数据源坏了"而放弃整个来源。
     */
    private fun epochSecondsToDate(sec: Long): String {
        if (sec <= 0L) return ""
        return runCatching {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
            fmt.format(java.util.Date(sec * 1000L))
        }.getOrDefault("")
    }

    override fun normalizeInstallUrl(url: String): String {
        val trimmed = url.trim()
        // 已经是 code 地址就直接用
        if (trimmed.contains("/scripts/code/")) return trimmed
        // 从详情页链接里抠 id：/script-show-page/{id} 或 /zh-CN/script-show-page/{id}
        val m = Regex("/script-show-page/(\\d+)").find(trimmed)
        if (m != null) return codeUrl(m.groupValues[1].toLong())
        return trimmed
    }

    override fun owns(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "scriptcat.org" || host.endsWith(".scriptcat.org")
    }
}
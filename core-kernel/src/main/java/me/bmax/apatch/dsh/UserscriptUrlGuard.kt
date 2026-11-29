package me.bmax.apatch.dsh

import java.net.InetAddress
import java.net.URI

/**
 * 用户脚本 `GM_xmlhttpRequest` 的**出站**目标守卫。
 *
 * ## 为什么要有这一层
 *
 * `GM_xmlhttpRequest` 让页面脚本能代理任意 HTTP 请求。JS 侧做不到这件事（受同源策略约束），
 * 所以它必须走宿主的原生桥 —— 而桥一旦存在，"能代理任意 URL"就等于**内网探测工具**：
 * 脚本可以扫 `192.168.x.x`、读路由器管理页、甚至打云厂商的元数据端点。
 *
 * 用户脚本来自第三方（脚本市场里谁都能传），不该有这种能力。
 *
 * ## 为什么校验必须在 Java 侧
 *
 * 注入体里的 JS 与脚本共享同一个 `window`：它能把 `window.DshFolkFetch` 换掉、
 * 能把校验函数重写、能直接调桥。所以**任何写在 JS 里的校验都等于没写**。
 * 这里做的每一条判断都在 Java 侧，脚本改不到。
 *
 * ## 三道关
 *
 * 1. **协议**：只放行 http/https。`file://`（读本地文件）、`content://`（读其他应用数据）、
 *    `javascript:`/`data:`（本身不是网络请求）一律拒绝。
 * 2. **地址**：拒绝回环、私有网段、链路本地、以及"解析出来是这些"的域名。
 *    回环是**硬拒绝、不做例外** —— dsh 自己就跑在 `127.0.0.1` 上，脚本能代理回环
 *    就能读 dsh 的本地 API（带 token 甚至能操作容器）。
 * 3. **重定向**：跟随重定向时**每一跳都重新过一遍第 1、2 关**。
 *    只查初始 URL 是挡不住的：公网地址 302 到 `127.0.0.1` 是 SSRF 的经典绕过。
 *
 * ## 为什么不做"域名白名单"
 *
 * 用户脚本要访问的第三方 API 无法预先枚举（每个人装的脚本不同）。做白名单等于让功能
 * 形同虚设；做黑名单才是这里正确的方向 —— 默认放行公网，只挡住"脚本不该碰的地方"。
 */
object UserscriptUrlGuard {

    /** 判定结果。拒绝时带上**人话理由**：它会回给脚本的 `onerror`，也进日志。 */
    sealed interface Verdict {
        data object Allow : Verdict
        data class Deny(val reason: String) : Verdict
    }

    /**
     * 校验一个出站 URL。
     *
     * `resolveHost = true` 时会做 DNS 解析再判一次地址 —— 挡住
     * 「公网域名解析到 127.0.0.1」这种绕过（`127.0.0.1.nip.io` 之类）。
     *
     * 解析失败时**放行**：那说明域名根本不存在，真正的请求会失败，
     * 没必要在这里替它报一个"被拒绝"。反过来（解析失败就拒绝）会让离线/
     * DNS 抖动时的正常请求被误杀。
     */
    /**
     * 只做**字面量**判断（不解析域名）：拒绝时返回理由，放行返回 null。
     *
     * 给 `@require` 这类「抓库文件」的场景用：目标通常是 CDN，解析一次要几十毫秒
     * 且可能被网络环境卡住；而它的攻击面比 `GM_xmlhttpRequest` 窄 ——
     * 响应不会读给脚本，只是被拼进代码执行。字面量网段照样拦（那是最常见的写法）。
     */
    fun literal(url: String): String? = when (val v = check(url, resolveHost = false)) {
        is Verdict.Deny -> v.reason
        Verdict.Allow -> null
    }

    fun check(url: String, resolveHost: Boolean = true): Verdict {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
            ?: return Verdict.Deny("不是合法 URL")

        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return Verdict.Deny("只允许 http/https，收到 " + (scheme.ifEmpty { "(空)" }))
        }

        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return Verdict.Deny("URL 里没有主机名")

        // ① 字面量地址：直接按网段判（不做 DNS）
        denyLiteral(host)?.let { return it }

        // ② 域名：解析后再判一次。
        //    `127.0.0.1.nip.io` / `localtest.me` 这类「公网域名指向内网」的服务
        //    光看字面量是挡不住的，必须解析。
        if (resolveHost) {
            val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            if (resolved != null) {
                for (addr in resolved) {
                    denyAddress(addr.hostAddress.orEmpty())?.let { return it }
                }
            }
        }
        return Verdict.Allow
    }

    /**
     * 字面量主机名的网段判定（含 IPv6 的几种写法）。
     *
     * 单独拆出来是为了让 IPv6 也能走同一条逻辑：`URI("http://[::1]/")` 的 host
     * 是 `[::1]`（带方括号），要先剥掉再判。
     */
    private fun denyLiteral(host: String): Verdict.Deny? {
        val bare = host.removePrefix("[").removeSuffix("]")
        return denyAddress(bare)
    }

    /**
     * 单个 IP 字面量的网段判定。
     *
     * 拒绝清单（每一条都有具体理由，不是"看起来像内网就拒"）：
     *
     * | 网段 | 为什么拒绝 |
     * |---|---|
     * | `127.0.0.0/8` | 回环。**dsh 自己在这里**，硬拒绝无例外 |
     * | `0.0.0.0/8` | 在部分系统上等同回环 |
     * | `10.0.0.0/8` | 私有网段 |
     * | `172.16.0.0/12` | 私有网段（常被漏，`172.16`~`172.31`） |
     * | `192.168.0.0/16` | 私有网段（家用路由器管理页） |
     * | `169.254.0.0/16` | 链路本地。**云元数据 `169.254.169.254` 在这里** |
     * | `100.64.0.0/10` | 运营商级 NAT（Tailscale 等也用它） |
     * | `::1` / `fc00::/7` / `fe80::/10` | IPv6 的回环、私有、链路本地 |
     */
    private fun denyAddress(ip: String): Verdict.Deny? {
        val h = ip.trim().lowercase()
        if (h.isEmpty()) return null

        // ── IPv6 ──
        if (h.contains(':')) {
            if (h == "::1" || h == "0:0:0:0:0:0:0:1") return Verdict.Deny("回环地址（IPv6）")
            if (h == "::" || h == "0:0:0:0:0:0:0:0") return Verdict.Deny("未指定地址（IPv6）")
            // fc00::/7 = 唯一本地地址；fe80::/10 = 链路本地
            if (h.startsWith("fc") || h.startsWith("fd")) return Verdict.Deny("IPv6 私有地址")
            if (h.startsWith("fe8") || h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb")) {
                return Verdict.Deny("IPv6 链路本地地址")
            }
            // IPv4-mapped（::ffff:127.0.0.1）要拆出来按 IPv4 再判一次
            val mapped = h.substringAfter("::ffff:", "")
            if (mapped.isNotEmpty()) return denyAddress(mapped)
            return null
        }

        // ── IPv4 ──
        val parts = h.split(".")
        if (parts.size != 4) return null // 不是字面量 IP（或解析失败的域名），交给调用方
        val a = parts[0].toIntOrNull() ?: return null
        val b = parts[1].toIntOrNull() ?: return null

        return when {
            a == 127 -> Verdict.Deny("回环地址")
            a == 0 -> Verdict.Deny("0.0.0.0/8（部分系统上等同回环）")
            a == 10 -> Verdict.Deny("私有网段 10.0.0.0/8")
            a == 172 && b in 16..31 -> Verdict.Deny("私有网段 172.16.0.0/12")
            a == 192 && b == 168 -> Verdict.Deny("私有网段 192.168.0.0/16")
            a == 169 && b == 254 -> Verdict.Deny("链路本地 169.254.0.0/16（云元数据端点在此）")
            a == 100 && b in 64..127 -> Verdict.Deny("运营商级 NAT 100.64.0.0/10")
            else -> null
        }
    }
}
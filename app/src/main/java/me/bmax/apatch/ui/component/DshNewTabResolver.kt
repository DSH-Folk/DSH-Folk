package me.bmax.apatch.ui.component

/**
 * 把新标签页里用户输入的一行文字，判定成「要访问的网址」还是「要搜索的词」。
 *
 * ## 为什么单独抽成纯函数
 *
 * 这个判定的错法都很隐蔽：把 `node.js` 当网址会打开一个不存在的域，把
 * `localhost:3080` 当搜索词会跑去搜它。而这类错**不会崩**，用户只会觉得"浏览器坏了"。
 * 抽成纯函数之后每条规则都能在 JVM 上单测，不必开 WebView。
 *
 * ## 判定顺序（有讲究）
 *
 * 1. **已有协议**（`http://` / `https://` / `about:` / `file:` …）→ 原样用。
 *    先判它是因为协议一旦写出来，用户的意图就是明确的，不该被后面的规则改写。
 * 2. **看起来像主机**（含点且点后有字母 / `localhost` / 带端口 / IP）→ 补 `https://`。
 * 3. 其余 → 走搜索引擎。
 *
 * 为什么补 `https` 而不是 `http`：现在绝大多数站点都有 https，而 http 首访会被
 * 明文劫持。真有纯 http 站点时浏览器会自己回退或用户会看到明确错误，
 * 比默认明文安全。
 */
object DshNewTabResolver {

    /** 判定结果：要么是完整 URL，要么是搜索词。 */
    sealed interface Target {
        data class Url(val url: String) : Target
        data class Search(val query: String) : Target
    }

    /**
     * 已知协议。
     *
     * 只收真正会让 WebView 导航的那些；`javascript:` 故意**不收**（用户粘贴一段脚本
     * 不该被执行），它落到搜索分支。
     */
    private val SCHEMES = listOf(
        "http://", "https://", "about:", "file://", "content://", "data:", "blob:",
    )

    /**
     * 常见顶级域。
     *
     * 不是白名单（那样会漏掉新后缀），而是"含这些后缀就一定当网址"的加速判断。
     * 真正的兜底是下面的"点号 + 点后是字母"规则。
     */
    private val TLDS = setOf(
        "com", "cn", "net", "org", "io", "dev", "app", "me", "co", "top", "xyz",
        "info", "site", "online", "tech", "ai", "so", "sh", "tv", "cc", "edu", "gov",
    )

    /** 本机/内网地址：这些**没有点号也**要当网址（`localhost:3080` 是真实场景）。 */
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "0.0.0.0", "::1")

    /**
     * 判定。
     *
     * @param engine 搜索引擎模板，`%s` 会被替换成 URL 编码后的词
     */
    fun resolve(raw: String, engine: String = "https://www.bing.com/search?q=%s"): Target {
        val text = raw.trim()
        if (text.isEmpty()) return Target.Search("")

        // 1) 已有协议：原样用。大小写不敏感（用户可能写 HTTPS://）。
        val lower = text.lowercase()
        if (SCHEMES.any { lower.startsWith(it) }) {
            // javascript: 这类危险协议不在 SCHEMES 里，但用户可能写 "JavaScript:"
            // —— 小写后不以任何已知协议开头，于是落到搜索分支，正好。
            return Target.Url(text)
        }

        // 2) 像主机：补 https
        if (looksLikeHost(text)) return Target.Url("https://" + text)

        // 3) 搜索
        val encoded = runCatching {
            java.net.URLEncoder.encode(text, "UTF-8")
        }.getOrDefault(text)
        return Target.Search(engine.replace("%s", encoded))
    }

    /**
     * 这段文字看起来是不是一个主机名。
     *
     * 判定项（任一命中即可）：
     *  - 含空格 → **不是**（搜索词几乎总含空格，网址不含）
     *  - `localhost` / IP / `[::1]` → 是
     *  - 带端口（`host:1234`）→ 是
     *  - 含点且点后面是 2 个以上字母 → 是（`example.com`、`a.io`）
     */
    internal fun looksLikeHost(text: String): Boolean {
        if (text.isEmpty()) return false
        // 空格是搜索词最强的信号。中文搜索词可能不含空格（"天气预报"），
        // 但它也不含点，会被下面的规则排除。
        if (text.any { it.isWhitespace() }) return false

        val hostPart = text.substringBefore("/").substringBefore("?").substringBefore("#")
        if (hostPart.isEmpty()) return false

        val bare = hostPart.substringBefore(":")
        if (bare.lowercase() in LOCAL_HOSTS) return true
        // [::1]:3080 这种 IPv6 写法
        if (hostPart.startsWith("[")) return true
        // 纯 IPv4
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?$").matches(hostPart)) return true
        // 带端口：host:1234（且 host 不含点也算，例如 localhost:3080 已被上面接住）
        if (Regex("^[A-Za-z0-9-]+:\\d+$").matches(hostPart)) return true

        // 含点且点后是字母：example.com / docs.example.co.uk
        val dot = hostPart.lastIndexOf('.')
        if (dot <= 0 || dot == hostPart.length - 1) return false
        val tld = hostPart.substring(dot + 1).lowercase()
        if (!tld.all { it.isLetter() }) return false
        if (tld.length < 2) return false
        // 常见后缀直接认；少见后缀也认（用户可能访问 .museum），
        // 只要点号两侧都有内容且像域名。
        if (tld in TLDS) return true
        // 兜底：点号前必须是"像域名的一段"（字母数字与连字符），
        // 且不含中文字符 —— "3.14" 或 "第1.章" 不该被当网址。
        val label = hostPart.substring(0, dot)
        return label.isNotEmpty() && label.all { it.isLetterOrDigit() || it == '-' || it == '.' } &&
            label.all { it.code < 128 }
    }
}
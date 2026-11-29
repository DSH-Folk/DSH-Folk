package me.bmax.apatch.dsh.userscripts

import android.content.Context
import me.bmax.apatch.dsh.ext.ExtLog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * `@require` / `@resource` 的抓取与本地缓存。
 *
 * ## 为什么必须预抓，不能注入时现抓
 *
 * `@require` 的语义是「这段代码在脚本体**之前**执行」。而注入发生在
 * `addDocumentStartJavaScript`，那时文档还没开始、**同步**要求返回完整脚本串。
 * 在注入回调里发网络请求是不可能的（回调是同步的，且那时页面已经在等）。
 *
 * 所以唯一的时机是 [Userscripts.install] —— 脚本进入系统的入口，那时有网络、
 * 有 Context、用户也在等一个明确的"装好了/装失败"的结果。抓下来的内容落到
 * `filesDir/userscripts/.require/<key>.js`，注入时只读本地文件。
 *
 * ## 为什么按内容哈希命名而不是按 URL
 *
 * 同一个库常被不同脚本以不同 URL 引用（`jquery.min.js`、`jquery.min.js?ver=3.6`、
 * 不同 CDN）。按 URL 命名会存很多份完全相同的副本；按**内容**哈希命名，相同内容只存一份。
 * 代价是抓完才知道文件名，所以流程是「先抓到内存 → 算哈希 → 写盘」。
 *
 * ## 镜像回退
 *
 * `raw.githubusercontent.com` / `github.com` 在国内经常连不通，而大量脚本的
 * `@require` 正是托管在 GitHub 上。所以对这两类地址额外尝试镜像前缀。
 *
 * **镜像前缀表在本模块内维护**，没有复用 `:app` 的 `DshSource` —— 那个类在
 * `:app`，`:ext-userscripts` 编译期看不见（模块边界，见 build.gradle.kts 的说明）。
 * 这是有意的重复：镜像线路会变，但"哪些地址需要镜像"这件事很稳定。
 */
internal object UserscriptRequire {

    private const val TAG = "UserscriptRequire"

    /** 缓存目录名（在 `filesDir/userscripts/` 下，与 `.user.js` 同级但独立子目录）。 */
    private const val CACHE_DIR = ".require"

    /** 单个 require 的大小上限。库文件通常几十到几百 KB，4MB 已经很宽松。 */
    private const val MAX_BYTES = 4 * 1024 * 1024

    private const val CONNECT_TIMEOUT_MS = 8_000

    /**
     * 单个 require 的读超时。
     *
     * 原来是 20 秒。降到 8 秒的理由：CDN 正常响应在 1 秒内，8 秒已经很宽松；
     * 而 20 秒 × 几个库会让安装界面卡到用户以为死机。
     */
    private const val READ_TIMEOUT_MS = 8_000

    /**
     * **整批**抓取的总时间预算（不是每个 8 秒 × N）。
     *
     * ## 为什么必须有总预算
     *
     * 单条超时只能约束"一条慢"，管不住"很多条都慢"：5 个库各慢 8 秒就是 40 秒，
     * 用户盯着安装界面什么都不发生。总预算把最坏情况钉死在一个可接受的数字上。
     *
     * ## 为什么超预算要**明确失败**，而不是"继续装但缺依赖"
     *
     * 缺依赖的脚本会在用户不知情时坏掉（`$ is not defined`），而用户会以为是
     * 脚本本身有问题 —— 那是最难查的一类报障。"装不上"是清晰的，
     * "装上了但坏了"不是。
     */
    private const val TOTAL_BUDGET_MS = 25_000L

    /**
     * 需要镜像的域名前缀 → 是否套镜像。
     *
     * 只对 GitHub 系套：其他站点（cdnjs、unpkg、jsdelivr）国内基本可达，
     * 给它们平白套一层第三方代理反而多一跳、多一个泄露面。
     */
    private val GITHUB_PREFIXES = listOf(
        "https://raw.githubusercontent.com/",
        "https://github.com/",
        "https://gist.githubusercontent.com/",
    )

    /**
     * 镜像前缀（与 `:app` 的 DshSource 同源线路，此处独立维护）。
     *
     * 顺序即尝试顺序：先直连，再镜像。直连成功就不走镜像 —— 镜像站是第三方，
     * 能不用就不用（它能看到你抓什么）。
     */
    private val MIRROR_PREFIXES = listOf(
        "https://gh-proxy.org/",
        "https://ghfast.top/",
    )

    /**
     * 抓取并缓存一个脚本的全部 `@require`。
     *
     * 返回「URL → 本地文件」的映射，顺序与 [requires] 一致（调用方据此拼接）。
     *
     * ## 失败语义：整批失败，不是"跳过这一条"
     *
     * 早期版本是"抓不到就跳过、继续装"。**那是错的**：缺依赖的脚本会在用户不知情时
     * 坏掉（`$ is not defined`），而用户会以为是脚本本身的问题 —— 最难查的一类报障。
     *
     * 现在：任何一条抓不到，或总时间超预算，就返回 null，由 [Userscripts.install]
     * 拒绝安装并告诉用户原因。**"装不上"是清晰的，"装上了但坏了"不是。**
     *
     * 已经抓到的条目仍留在缓存里（按内容哈希命名，下次装同一个库直接命中），
     * 所以重试不会白费已下载的部分。
     *
     * @return 全部成功时返回映射；任一失败或超预算返回 **null**。
     * @param onProgress 界面显示"正在下载依赖 (1/3)"，可为 null。
     */
    fun fetchAll(
        ctx: Context,
        requires: List<String>,
        onProgress: ((done: Int, total: Int, url: String) -> Unit)? = null,
    ): Map<String, File>? {
        if (requires.isEmpty()) return emptyMap()
        // 总预算从**进入函数**算起，不是每条的累计 —— 那才能把"很多条都慢"也管住。
        val deadline = System.currentTimeMillis() + TOTAL_BUDGET_MS
        val out = LinkedHashMap<String, File>()
        for ((i, raw) in requires.withIndex()) {
            if (System.currentTimeMillis() >= deadline) {
                ExtLog.info(
                    "[userscript] @require 总预算 " + (TOTAL_BUDGET_MS / 1000) + " 秒已用尽，" +
                        "放弃安装（已抓 " + out.size + "/" + requires.size + "）",
                )
                return null
            }
            onProgress?.invoke(i, requires.size, raw)
            val url = resolveRelative(raw, requires)
            if (url == null) {
                ExtLog.info("[userscript] @require 地址无法解析：$raw")
                return null
            }
            // 把剩余预算传给单条抓取：一条不能吃掉全部时间。
            val remaining = (deadline - System.currentTimeMillis()).coerceAtMost(READ_TIMEOUT_MS.toLong())
            if (remaining <= 0) return null
            val file = fetchOne(ctx, url, remaining.toInt())
            if (file == null) {
                ExtLog.info("[userscript] @require 抓取失败，放弃安装：$url")
                return null
            }
            out[raw] = file
        }
        onProgress?.invoke(requires.size, requires.size, "")
        return out
    }

    /**
     * 把缓存目录里的 require 读回文本（注入时用）。
     *
     * 读不到就返回 null —— 调用方据此跳过这一条。**不抛异常**：
     * 注入是 document-start 的关键路径，为一条依赖缺失而让整段脚本不注入，
     * 比"少一个库"糟得多。
     */
    fun read(ctx: Context, file: File): String? = runCatching {
        if (!file.isFile) null else file.readText()
    }.getOrNull()

    /** 缓存目录（公开给注入侧拼路径）。 */
    fun cacheDir(ctx: Context): File = File(Userscripts.dir(ctx), CACHE_DIR)

    /**
     * 按 `@require` 的原始 URL 找到已缓存的文件。
     *
     * ## 为什么这里可以按 URL 反查，而缓存本身按内容哈希命名
     *
     * 哈希命名解决的是「同一份内容被多个 URL 引用时只存一份」。但注入时手上只有
     * URL，没有内容 —— 要按哈希找就得先知道内容，成了鸡生蛋。
     *
     * 所以另存一张**索引**：`<缓存目录>/index.json`，内容是 `{ 原始URL: 哈希文件名 }`。
     * 抓取时写入，注入时查它。索引本身很小（每条一行），且与内容文件分开 ——
     * 内容文件仍是按哈希去重的。
     *
     * 索引读不到或没有这一条时返回一个**不存在**的 File，调用方的 read() 会返回 null，
     * 自然跳过。不抛异常（注入路径上不该有异常）。
     */
    fun cachedFile(ctx: Context, rawUrl: String): File {
        val dir = cacheDir(ctx)
        val name = runCatching {
            val idx = File(dir, "index.json")
            if (!idx.isFile) return@runCatching null
            val o = org.json.JSONObject(idx.readText())
            o.optString(rawUrl, "").takeIf { it.isNotEmpty() }
        }.getOrNull()
        // 找不到就返回一个必然不存在的路径（read 会返回 null，调用方跳过）。
        return if (name != null) File(dir, name) else File(dir, "missing")
    }

    /** 把「原始 URL → 缓存文件名」写进索引。 */
    private fun indexPut(ctx: Context, rawUrl: String, fileName: String) {
        runCatching {
            val dir = cacheDir(ctx)
            val idx = File(dir, "index.json")
            val o = if (idx.isFile) {
                runCatching { org.json.JSONObject(idx.readText()) }.getOrElse { org.json.JSONObject() }
            } else org.json.JSONObject()
            o.put(rawUrl, fileName)
            idx.writeText(o.toString())
        }
    }

    /**
     * 抓一条，返回缓存文件；失败返回 null。
     *
     * 候选顺序：直连 → 各镜像（仅 GitHub 系）。第一个成功的就用它。
     */
    private fun fetchOne(ctx: Context, url: String, timeoutMs: Int): File? {
        val candidates = candidatesFor(url)
        for (candidate in candidates) {
            // ── 每个候选都过 URL 守卫 ──
            //
            // `@require` 是脚本作者写的地址，但它同样是**任意 URL 抓取** ——
            // 不能因为"这不是 GM_xmlhttpRequest"就放行内网。
            // 用户脚本来自第三方，一个 `@require http://192.168.1.1/admin` 就能让
            // 宿主替他打内网。
            //
            // 注意：这里**不做 DNS 解析**（resolveHost = false）。@require 的目标
            // 通常是 CDN，解析一次要几十毫秒且可能被墙卡住；而 require 的攻击面
            // 比 GM_xmlhttpRequest 窄（它不能把响应读给脚本，只是被拼进代码执行）。
            // 字面量网段照样拦（那是最常见的写法）。
            val body = httpGet(candidate, timeoutMs) ?: continue
            val key = sha256(body)
            val dir = cacheDir(ctx)
            if (!dir.isDirectory && !dir.mkdirs()) return null
            val target = File(dir, "$key.js")
            if (!target.isFile) {
                runCatching { target.writeText(body) }.onFailure {
                    ExtLog.info("[userscript] @require 写缓存失败：${it.message}")
                    return null
                }
            }
            // 写索引：注入时只拿得到原始 URL，要靠它反查哈希文件名（见 [cachedFile]）。
            // 索引键用**原始 URL**（不是 candidate）—— 镜像地址不该进索引，
            // 否则下次直连成功时会因为"镜像键已存在"而多存一份。
            indexPut(ctx, url, target.name)
            if (candidate != url) {
                ExtLog.info("[userscript] @require 经镜像取得：$candidate")
            }
            return target
        }
        return null
    }

    /** 生成候选 URL 列表（直连在前）。 */
    private fun candidatesFor(url: String): List<String> {
        val isGithub = GITHUB_PREFIXES.any { url.startsWith(it) }
        if (!isGithub) return listOf(url)
        // 直连优先：镜像站是第三方，能看到你抓什么，能不用就不用。
        return (listOf(url) + MIRROR_PREFIXES.map { it + url }).distinct()
    }

    /**
     * 解析相对地址。
     *
     * `@require` 允许相对路径（相对于**脚本自身的来源 URL**），虽然罕见。
     * 这里只处理「以 http(s) 开头」与「看起来是绝对路径」两种；其余原样返回，
     * 让后续的 URL 校验去拒绝（它没有 host 会直接被判非法）。
     */
    private fun resolveRelative(raw: String, all: List<String>): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("http://") || t.startsWith("https://")) return t
        // 相对地址：以同一批里第一条绝对地址为基准解析。
        val base = all.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
        if (base == null) return null
        return runCatching { URL(URL(base), t).toString() }.getOrNull()
    }

    /** 简单 GET。成功返回正文，失败返回 null（不抛：调用方要的是"能不能拿到"）。 */
    private fun httpGet(url: String, timeoutMs: Int): String? {
        // 守卫：拒绝内网/回环/file 等（字面量判断，不做 DNS）。
        me.bmax.apatch.dsh.UserscriptUrlGuard.literal(url)?.let { reason ->
            ExtLog.info("[userscript] @require 被拒（$reason）：$url")
            return null
        }
        val conn = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull() ?: return null
        return try {
            // 连接与读取都用调用方给的剩余预算（不超过单条上限）。
            // 这样"一条很慢"不会把后面的全部时间吃掉。
            conn.connectTimeout = timeoutMs.coerceAtMost(CONNECT_TIMEOUT_MS)
            conn.readTimeout = timeoutMs.coerceAtMost(READ_TIMEOUT_MS)
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", userAgent())
            val code = runCatching { conn.responseCode }.getOrNull() ?: return null
            if (code !in 200..299) return null
            runCatching {
                conn.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val take = minOf(n, MAX_BYTES - total)
                        if (take > 0) { out.write(buf, 0, take); total += take }
                        if (total >= MAX_BYTES) break
                    }
                    out.toByteArray().toString(Charsets.UTF_8)
                }
            }.getOrNull()
        } catch (e: Throwable) {
            null
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** 内容哈希（sha256 十六进制前 32 位）。够用且短，碰撞概率可忽略。 */
    private fun sha256(s: String): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        md.digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(32)
    }.getOrDefault(Integer.toHexString(s.hashCode()))

    private fun userAgent(): String = runCatching {
        "DSH-Folk/" + me.bmax.apatch.dsh.KernelEnv.appVersionName
    }.getOrDefault("DSH-Folk")
}
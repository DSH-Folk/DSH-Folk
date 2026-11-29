package me.bmax.apatch.dsh

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL

/**
 * `GM_xmlhttpRequest` 的原生执行端。
 *
 * ## 为什么单独一个类，而不是塞进 Activity
 *
 * 这段逻辑要能被**单测**：重定向逐跳校验是 SSRF 防护的关键，靠真机点几下验不出来。
 * 放进 Activity 就只能靠仪器测试。拆出来之后，[execute] 是纯函数式的（输入请求、
 * 输出结果），可以脱离 Android 跑。
 *
 * ## 重定向为什么必须逐跳校验
 *
 * 只查初始 URL 挡不住这类绕过：
 *
 * ```
 * GM_xmlhttpRequest({ url: "https://evil.example/redir" })
 * // evil.example 返回 302 Location: http://127.0.0.1:<dsh-port>/api/...
 * ```
 *
 * 初始 URL 是合法的公网 https 地址，校验通过；真正的请求却打到了回环。
 * 这是 SSRF 的经典手法，所以**每一跳都要重新过 [UserscriptUrlGuard]**。
 *
 * ## 为什么不直接用 HttpURLConnection 的自动重定向
 *
 * 因为自动重定向**不给我们拦截的机会**：它自己跟到底，我们只看到最终响应。
 * 所以这里 `instanceFollowRedirects = false`，自己跟、自己判、自己数跳数。
 */
internal object UserscriptHttp {

    private const val TAG = "UserscriptHttp"

    /** 最多跟几跳。与浏览器常见的 20 跳上限相比取小值：脚本场景不需要那么多。 */
    private const val MAX_REDIRECTS = 5

    /** 响应体上限。脚本要的是 JSON/文本，不是大文件；超限直接截断并标记。 */
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024

    /** 默认超时。`details.timeout` 可以覆盖，但设上下限防止脚本写 0 或超大值。 */
    private const val DEFAULT_TIMEOUT_MS = 15_000
    private const val MIN_TIMEOUT_MS = 1_000
    private const val MAX_TIMEOUT_MS = 60_000

    /**
     * 一次请求的结果。
     *
     * [error] 为 null 表示 HTTP 层拿到了响应（**哪怕是 404**）—— 那是"请求成功、
     * 服务端说没有"，与"请求根本没发出去"是两回事，脚本要靠这个区分 `onload` 与 `onerror`。
     */
    data class Result(
        val ok: Boolean,
        val status: Int,
        val body: String,
        val error: String?,
    )

    /**
     * 执行一次出站请求。
     *
     * 全程同步（调用方在 IO 线程上调）。重定向在这里循环处理，每一跳都重新校验。
     */
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Int,
    ): Result {
        val timeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
            .let { if (timeoutMs <= 0) DEFAULT_TIMEOUT_MS else it }

        var currentUrl = url
        var currentMethod = method.uppercase()
        var currentBody = body
        var redirects = 0

        while (true) {
            // ── 每一跳都校验（第一跳也走这里，不是特例）──
            when (val v = UserscriptUrlGuard.check(currentUrl)) {
                is UserscriptUrlGuard.Verdict.Deny -> {
                    Log.w(TAG, "blocked outbound request: " + v.reason + " <- " + redact(currentUrl))
                    return Result(false, 0, "", "blocked: " + v.reason)
                }
                UserscriptUrlGuard.Verdict.Allow -> Unit
            }

            val conn = runCatching { URL(currentUrl).openConnection() as HttpURLConnection }
                .getOrElse { return Result(false, 0, "", "bad-url: " + (it.message ?: "open failed")) }

            try {
                conn.requestMethod = currentMethod
                conn.connectTimeout = timeout
                conn.readTimeout = timeout
                // 关键：不自动跟随重定向，否则我们没机会逐跳校验（见类头说明）。
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", userAgent())
                headers.forEach { (k, v) ->
                    // 宿主自己的 UA 不允许被覆盖：它是服务端识别"这是谁发的"的依据，
                    // 脚本改它等于伪造身份。
                    if (!k.equals("User-Agent", ignoreCase = true)) {
                        runCatching { conn.setRequestProperty(k, v) }
                    }
                }
                if (currentBody != null && currentMethod != "GET" && currentMethod != "HEAD") {
                    conn.doOutput = true
                    runCatching {
                        conn.outputStream.use { it.write(currentBody.toByteArray(Charsets.UTF_8)) }
                    }.onFailure { return Result(false, 0, "", "write-failed: " + (it.message ?: "")) }
                }

                val code = runCatching { conn.responseCode }
                    .getOrElse { return Result(false, 0, "", describe(it)) }

                // ── 重定向：自己跟，逐跳校验 ──
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) {
                        // 3xx 但没有 Location：不是可跟的重定向，按普通响应返回。
                        return Result(true, code, "", null)
                    }
                    redirects++
                    if (redirects > MAX_REDIRECTS) {
                        return Result(false, code, "", "too-many-redirects")
                    }
                    // Location 可能是相对路径，要按当前 URL 解析成绝对地址 ——
                    // 否则 UserscriptUrlGuard 拿到 "/api/x" 会因"没有主机名"而误判。
                    currentUrl = runCatching { URL(URL(currentUrl), location).toString() }
                        .getOrElse { return Result(false, code, "", "bad-redirect: " + location) }
                    // 303 语义上要改成 GET；301/302 对 POST 的浏览器实际行为也是改 GET。
                    // 307/308 才保持原方法。脚本场景不区分这么细反而更安全（少发一次 POST）。
                    if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                        currentMethod = "GET"
                        currentBody = null
                    }
                    continue
                }

                // ── 正常响应 ──
                val stream = runCatching {
                    if (code >= 400) conn.errorStream else conn.inputStream
                }.getOrNull()
                val text = stream?.let { readCapped(it) }.orEmpty()
                return Result(true, code, text, null)
            } catch (e: Throwable) {
                // 超时要单独标出来：脚本的 ontimeout 与 onerror 是两条不同回调。
                val msg = if (isTimeout(e)) "timeout" else describe(e)
                return Result(false, 0, "", msg)
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }

    /** 读响应体，超过上限就截断（不报错：脚本拿到半截数据比拿不到好）。 */
    private fun readCapped(stream: java.io.InputStream): String = runCatching {
        stream.use { input ->
            val buf = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                val take = minOf(n, MAX_BODY_BYTES - total)
                if (take > 0) {
                    out.write(buf, 0, take)
                    total += take
                }
                if (total >= MAX_BODY_BYTES) break
            }
            out.toByteArray().toString(Charsets.UTF_8)
        }
    }.getOrDefault("")

    private fun isTimeout(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) {
            if (t is java.net.SocketTimeoutException) return true
            // HttpURLConnection 在部分实现里把超时包成 IOException("timeout")
            if (t is java.io.IOException && t.message?.contains("timeout", ignoreCase = true) == true) return true
            t = t.cause
        }
        return false
    }

    private fun describe(e: Throwable): String =
        (e::class.java.simpleName + ": " + (e.message ?: "")).take(200)

    /**
     * 日志里只留 host，不留完整 URL —— 脚本可能把 token 拼在查询串里，
     * 那不该出现在 dsh.log 里。
     */
    private fun redact(url: String): String = runCatching {
        val u = URL(url)
        u.protocol + "://" + u.host + (if (u.port > 0) ":" + u.port else "") + "/..."
    }.getOrDefault("(unparsable)")

    private fun userAgent(): String = runCatching {
        "DSH-Folk/" + KernelEnv.appVersionName
    }.getOrDefault("DSH-Folk")
}
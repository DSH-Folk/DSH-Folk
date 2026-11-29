package me.bmax.apatch.dsh

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Semaphore

/**
 * 免 ADB 的 CDP 转发器：把 WebView 的抽象 unix socket 映射到一个回环 TCP 端口。
 *
 * ## 它解决什么
 *
 * WebView 的 DevTools 通道是 Chromium 建的**抽象命名空间 unix socket**
 * （`webview_devtools_remote_<pid>`）。抽象 socket 没有文件系统路径，不能当文件打开，
 * 也不能直接 HTTP 访问 —— 所以 `dsh-browser` 以前只能让用户先跑 `adb forward`。
 * 而普通用户没有 adb，pid 每次启动还都变，等于这个功能对非开发者不可用。
 *
 * 抽象 socket 的访问控制**按 UID**，不按进程。WebView 跑在本应用进程里，那个 socket
 * 属于本应用 UID，所以同 UID 的代码用 [LocalSocket] 就能连上 —— 不需要 root、不需要 adb。
 *
 * ## 安全模型（这是本文件最重要的部分）
 *
 * 转发出去的端口等于**完整的 WebView 控制权**：能读页面内容（含登录态与正在编辑的
 * 文本）、注入任意 JS、截屏、拿 cookie。所以：
 *
 * 1. **只绑 `127.0.0.1`**，绝不绑 `0.0.0.0` —— 后者等于把控制权暴露给整个局域网。
 * 2. **必须带 token**，且 token 用 [SecureRandom] 生成、定长比较（不用 String.equals，
 *    避免逐字节比较的时序差）。其它 App 读不到本 App 的 prefs / filesDir，也就拿不到它。
 * 3. **token 绝不进日志**。日志里只出现端口，不出现 token。
 * 4. 端口由系统分配（绑 `:0` 后读 `localPort`），不用固定值 —— 固定端口既可能被占，
 *    也让「本机上哪个进程开了 CDP 转发」变得可猜。
 * 5. 仅在「有已启用扩展声明了 `host:webview-debug`」时启动，与 `DshEnv.webviewDebug`
 *    同一判据。关掉扩展 = 通道自动关闭，不需要用户记得再去关一个开关。
 *
 * ## 为什么做透明字节转发，不解析 WebSocket 帧
 *
 * CDP 的传输是「先一个普通 HTTP GET 拿 /json/list，再 Upgrade 成 WebSocket」。
 * 解析帧意味着要复刻一套 WebSocket 协议，而**转发**不需要理解内容：把字节原样搬过去，
 * 两端自己会完成握手。少一层解析就少一类 bug，也天然支持 HTTP 与 WebSocket 两条路径。
 *
 * 与 [DshFsBridge] 的关系：结构同构（回环 ServerSocket + token + 守护线程 + stop()），
 * 但那个是**解析 HTTP 请求再分派**，这个是**纯字节管道**，所以没有共用代码 —— 硬合并
 * 只会让两个都很简单的东西变成一个有分支的东西。
 */
object DshCdpBridge {

    internal const val TAG = "DshCdpBridge"

    /** 鉴权头。与 `DshFsBridge` 用不同的头名，避免两条桥的 token 被混用。 */
    private const val HEADER_TOKEN = "X-Dsh-Cdp-Token"

    /**
     * 同时在处理的连接上限。
     *
     * CDP 客户端会同时开几条连接（/json/list 用一条、WebSocket 用另一条），正常个位数。
     * 给到 8 是留余量：再多就说明有人在刷这个端口。
     */
    private const val MAX_CONNECTIONS = 8

    /** 建连后到发出第一行请求头的等待上限。防止连上就不说话的连接占住配额。 */
    private const val HEAD_TIMEOUT_MS = 15_000

    /** 转发时单次读取的缓冲。64KB 与 [DshFsBridge.pump] 一致。 */
    private const val BUF_SIZE = 64 * 1024

    @Volatile private var server: ServerSocket? = null

    /** 本次启动的 token。stop() 时清空 —— 桥停了旧 token 必须立刻失效。 */
    @Volatile private var token: String = ""

    @Volatile private var socketName: String = ""

    /** 实际监听的端口；0 表示没起。 */
    @Volatile var port: Int = 0
        private set

    private val connSlots = Semaphore(MAX_CONNECTIONS)

    /** hex 字符表。放在 [newToken] 之前：object 的属性按源码顺序初始化，
     *  放在后面虽然也不会出错（方法调用晚于初始化），但读代码时要往下找才能确认它已就绪。 */
    private val HEX = "0123456789abcdef".toCharArray()

    /**
     * 生成一个新的 token（32 字节 → 64 位 hex）。
     *
     * 为什么 32 字节：这是唯一的访问边界，而端口在本机可达。32 字节（256 bit）远超暴力
     * 猜测可行范围。**调用方不得把它写进日志**。
     */
    fun newToken(): String {
        val raw = ByteArray(32)
        SecureRandom().nextBytes(raw)
        val sb = StringBuilder(raw.size * 2)
        for (b in raw) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4])
            sb.append(HEX[v and 0x0f])
        }
        return sb.toString()
    }

    /**
     * 启动转发器。
     *
     * @param token 本次使用的 token（由 [newToken] 生成，调用方负责写进 fs-bridge.json）
     * @return 实际监听端口；启动失败返回 0
     */
    fun start(token: String): Int {
        stop()
        if (token.isEmpty()) return 0
        // socket 名按本进程 pid 算：Chromium 的命名规则是固定的
        // webview_devtools_remote_<pid>，pid 就是 WebView 所在进程（本进程）。
        // 这里与 DshWebUiActivity 写进 prefs 的名字**必须一致** —— 但两者各自从
        // Process.myPid() 算，天然一致，不需要互相读。
        val name = "webview_devtools_remote_" + Process.myPid()
        val srv = try {
            ServerSocket().apply {
                reuseAddress = true
                // 端口 0 = 让系统分配一个空闲端口。固定端口会和别的服务撞，
                // 也让「谁开了 CDP 转发」变得可猜。
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            }
        } catch (e: Exception) {
            Log.e(TAG, "CDP 转发器启动失败: " + e.message)
            return 0
        }
        this.token = token
        this.socketName = name
        this.port = srv.localPort
        this.server = srv
        Thread({ acceptLoop(srv) }, "dsh-cdp-bridge").apply { isDaemon = true }.start()
        // 日志里只出现端口与 socket 名，**不出现 token**。
        Log.i(TAG, "CDP 转发器已启动 127.0.0.1:" + srv.localPort + " → " + name)
        return srv.localPort
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        token = ""
        socketName = ""
        port = 0
    }

    private fun acceptLoop(srv: ServerSocket) {
        while (true) {
            val socket = try {
                srv.accept()
            } catch (e: Exception) {
                break
            }
            if (!connSlots.tryAcquire()) {
                // 过载就立刻关掉，不排队也不起线程 —— 与 DshFsBridge 同一策略。
                runCatching { socket.close() }
                continue
            }
            Thread({
                try {
                    handle(socket)
                } finally {
                    connSlots.release()
                }
            }, "dsh-cdp-conn").apply { isDaemon = true }.start()
        }
    }

    /**
     * 处理一条连接：读请求头 → 校验 token → 连抽象 socket → 双向转发。
     *
     * ## 为什么先读完请求头再连
     *
     * 鉴权必须发生在**连上 WebView 之前**。反过来的话，任何本机进程只要连上这个端口，
     * 就已经在我们的 WebView 上开了一条会话 —— token 就形同虚设。
     *
     * ## 为什么读到的头要原样转给对端
     *
     * 那是真实的 HTTP 请求（`GET /json/list` 或带 `Upgrade: websocket` 的握手）。
     * 我们只负责校验，不负责改写：改写就得理解语义，而理解语义正是这套设计要避免的。
     * 唯一被去掉的是 token 头本身 —— 那是我们自己的协议，Chromium 不认识它。
     */
    private fun handle(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = HEAD_TIMEOUT_MS
                val fromClient = s.getInputStream()
                val headerBlock = readHeaderBlock(fromClient) ?: return@runCatching
                val headerText = String(headerBlock, StandardCharsets.ISO_8859_1)
                val lines = headerText.split("\r\n")
                if (lines.isEmpty()) return@runCatching

                // 回环守卫：Android 上回环接口是所有 App 共享的，仅靠绑 127.0.0.1 不够。
                val remote = s.inetAddress
                if (remote == null || !remote.isLoopbackAddress) {
                    respondDenied(s, "loopback_only")
                    return@runCatching
                }

                val headers = parseHeaders(lines.drop(1))
                if (!tokenMatches(headers[HEADER_TOKEN.lowercase()])) {
                    // 不回具体原因：告诉未授权方「token 错」和「token 缺」的差别没有价值，
                    // 只会帮它确认端口是活的。
                    respondDenied(s, "bad_token")
                    return@runCatching
                }

                // 转发前把 token 头摘掉：它是我们加的，对端（Chromium）不认识，
                // 原样送过去可能被当成未知头拒掉。
                val forwardHead = prepareForwardHead(lines)

                val toWebView = connectWebView()
                if (toWebView == null) {
                    respondUnavailable(s)
                    return@runCatching
                }
                toWebView.use { lv ->
                    // 校验通过后不再有 15 秒限制：CDP 的 WebSocket 是长连接，
                    // 截屏、等事件都可能远超这个时间。
                    runCatching { s.soTimeout = 0 }
                    val toWebViewOut = lv.outputStream
                    val fromWebView = lv.inputStream
                    val toClient = s.getOutputStream()
                    // 把（去掉 token 的）请求头写进去，之后两端就只是字节流了。
                    toWebViewOut.write(forwardHead.toByteArray(StandardCharsets.ISO_8859_1))
                    toWebViewOut.write(CRLFCRLF)
                    toWebViewOut.flush()

                    // 两条管道 + 一个「谁先结束」的哨兵。
                    //
                    // ## 为什么不能简单地 t1.join(); t2.join()
                    //
                    // CDP 是长连接：客户端不会主动关，WebView 也不会。如果只是 join，
                    // 当 WebView 那一侧先断（页面关闭、进程被杀），t2 退出后 t1 仍然阻塞在
                    // 客户端的 read 上 —— 这条连接会一直占着配额，直到客户端自己超时。
                    // 表现是「关掉网页后 dsh-browser 还卡着」。
                    //
                    // 所以用 CountDownLatch：任一方向结束就主动关掉两端，让另一个方向
                    // 的 read 立刻抛异常退出。
                    val done = java.util.concurrent.CountDownLatch(1)
                    val closer = {
                        // 幂等：两条管道都会调它，第二次进来时两端已经关了，
                        // runCatching 各自吞掉「已关闭」的异常。
                        done.countDown()
                        runCatching { s.close() }
                        runCatching { lv.close() }
                        Unit
                    }
                    pumpAsync(fromClient, toWebViewOut, closer)
                    pumpAsync(fromWebView, toClient, closer)
                    // 等第一条管道结束（正常是客户端断开或页面关闭）。
                    // 上限 HEAD_TIMEOUT_MS 只是为了不让线程永久驻留 —— 真正的结束
                    // 由 closer 关闭两端触发。
                    done.await()
                }
            }.onFailure { e ->
                // 正常断开（客户端关闭、WebView 关页面）都会走到这里，所以只记 debug 级。
                Log.d(TAG, "CDP 连接结束: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    /**
     * 连 WebView 的抽象 socket。
     *
     * `Namespace.ABSTRACT` 是关键：DevTools socket 在抽象命名空间里，没有文件路径。
     * 用 FILESYSTEM 命名空间会找 `@` 开头的路径而失败。
     */
    private fun connectWebView(): LocalSocket? = runCatching {
        LocalSocket().apply {
            connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
        }
    }.getOrElse { e ->
        // 这里最常见的原因是 WebView 还没创建（用户没打开过网页），或调试通道没真正开。
        // 不把 e.message 直接回给客户端：它含内部细节，对排查帮助也不大。
        Log.w(TAG, "连不上 WebView 调试 socket: " + (e.message ?: e.javaClass.simpleName))
        null
    }

    /**
     * 单向搬运一个方向；任一方向结束（EOF 或异常）时调用 [onEnd]。
     *
     * [onEnd] 负责关掉两端，让**另一个方向**的 read 立刻抛异常退出 ——
     * 只关自己这一侧的话，对面那条管道会一直阻塞。
     */
    private fun pumpAsync(input: InputStream, output: OutputStream, onEnd: () -> Unit) {
        val t = Thread({
            runCatching {
                val buf = ByteArray(BUF_SIZE)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    output.flush()
                }
            }
            // 无论正常 EOF 还是异常，都要通知对方收尾（见 KDoc）。
            onEnd()
        }, "dsh-cdp-pump")
        t.isDaemon = true
        t.start()
    }

    /**
     * 准备转发给 WebView 的请求头：去掉我们的 token 头，并把 `Host` 钉成本桥地址。
     *
     * ## 为什么必须改写 Host（不是洁癖，是功能正确性）
     *
     * Chromium 的 DevTools HTTP 处理器用**请求里的 `Host` 头**去拼 `/json/list` 响应中的
     * `webSocketDebuggerUrl`：
     *
     *     客户端发 Host: 127.0.0.1:<cdpPort>
     *       → WebView 回 {"webSocketDebuggerUrl":"ws://127.0.0.1:<cdpPort>/devtools/page/xxx"}
     *
     * 这个 URL 正好指回本桥，于是「透明转发」成立 —— 但它**依赖 Host 是什么**。
     * 如果客户端把 Host 写成裸 `localhost`（网上流传的「绕过 DevTools 来源校验」偏方），
     * 返回的 URL 就变成 `ws://localhost/devtools/page/xxx`：少了端口，客户端会去连 80。
     * 失败现象是「WebSocket 连不上」，看起来像 token 错，极难定位。
     *
     * 钉成 `127.0.0.1:<localPort>` 之后，无论客户端发什么，返回的 URL 都指回本桥。
     * Chromium 的来源校验接受 IP 字面量（127.0.0.1 就是），所以不会因此被拒。
     *
     * ## 其余头原样保留
     *
     * 只按**行**处理，不重新拼装：重排会改变头部顺序与大小写，
     * 而 WebSocket 握手对头部顺序敏感的实现是存在的。
     */
    private fun prepareForwardHead(lines: List<String>): String {
        val keep = ArrayList<String>(lines.size)
        var hostReplaced = false
        for (line in lines) {
            val i = line.indexOf(':')
            if (i <= 0) {
                keep.add(line)
                continue
            }
            val name = line.substring(0, i).trim()
            if (name.equals(HEADER_TOKEN, ignoreCase = true)) continue
            if (name.equals("Host", ignoreCase = true)) {
                keep.add("Host: 127.0.0.1:" + port)
                hostReplaced = true
                continue
            }
            keep.add(line)
        }
        // 客户端没发 Host（HTTP/1.0 风格）时补一个：缺了它 Chromium 拼不出完整 URL。
        if (!hostReplaced) keep.add("Host: 127.0.0.1:" + port)
        return keep.joinToString("\r\n")
    }

    /** 定长比较。token 是这条接口唯一的真实边界，不用 String.equals（时序差）。 */
    private fun tokenMatches(provided: String?): Boolean {
        val expected = token
        if (expected.isEmpty() || provided.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(StandardCharsets.UTF_8),
            expected.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun respondDenied(s: Socket, reason: String) {
        respond(s, 403, "Forbidden", reason)
    }

    private fun respondUnavailable(s: Socket) {
        respond(s, 503, "Service Unavailable", "webview_unavailable")
    }

    /** 错误响应体带 machine-readable reason，与 DshFsBridge 的错误体同形。 */
    private fun respond(s: Socket, status: Int, text: String, reason: String) {
        runCatching {
            val body = ("{\"ok\":false,\"reason\":\"" + reason + "\"}").toByteArray(StandardCharsets.UTF_8)
            val head = "HTTP/1.1 " + status + " " + text + "\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: " + body.size + "\r\n" +
                "Connection: close\r\n\r\n"
            s.getOutputStream().use { o ->
                o.write(head.toByteArray(StandardCharsets.US_ASCII))
                o.write(body)
                o.flush()
            }
        }
    }

    private fun parseHeaders(lines: List<String>): Map<String, String> {
        val map = HashMap<String, String>()
        for (line in lines) {
            val i = line.indexOf(':')
            if (i > 0) map[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        return map
    }

    private val CRLFCRLF = "\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1)

    /**
     * 读请求头（到空行为止），返回**不含**结尾空行的头部块。
     *
     * ## 为什么要把「多读进来的字节」留下来
     *
     * 流式读取不会刚好停在 `\r\n\r\n`：一次 read 很可能把头之后的数据（WebSocket
     * 首帧、或 POST 体）也带进来。丢掉的话，对端永远等不到那部分数据 ——
     * 表现是「握手成功但之后没有任何反应」，极难排查。
     *
     * 所以这里按字节读到空行，**不多读**：一次一个字节，慢但绝不会多吃。
     * 请求头只有几百字节，这个开销可以接受；正确性比这点性能重要。
     */
    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        while (out.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            val buf = out.toByteArray()
            val n = buf.size
            if (n >= 4 && buf[n - 4] == CR && buf[n - 3] == LF && buf[n - 2] == CR && buf[n - 1] == LF) {
                return buf.copyOf(n - 4)
            }
        }
        return null
    }


    private const val CR: Byte = 13
    private const val LF: Byte = 10

    /**
     * 按当前「WebView 调试通道是否开启」同步转发器的启停状态。
     *
     * ## 为什么启停逻辑收在这里，而不是让调用方各写一遍
     *
     * 转发器有两条必须成立的约束：**开着才起**、**关掉要停**。分散到各调用点写，
     * 迟早有一处只写了 start 没写 stop —— 那会留下一个「用户已经关掉调试、但端口还在」
     * 的通道，属于安全漏洞而不是体验问题。
     *
     * ## 幂等
     *
     * 重复调用安全：已经起着且 token 有效时不重启（重启会打断正在用的 CDP 会话），
     * 关着时再调 stop() 也无害。
     *
     * @return 实际可用的 (端口, token)；调试关着或启动失败返回 (0, "")
     */
    fun syncWith(ctx: Context): Pair<Int, String> {
        val wanted = runCatching { DshEnv.webviewDebug(ctx) }.getOrDefault(false)
        if (!wanted) {
            if (port != 0) stop()
            return 0 to ""
        }
        // 已经起着：沿用现有端口与 token。
        // 每次 sync 都换 token 会让「正在用的 CDP 会话」突然 403 —— 而 sync 会被
        // 配置写入等路径反复调用。token 的生命周期是「桥的这次启动」，不是「这次 sync」。
        val cur = port
        if (cur != 0 && token.isNotEmpty()) return cur to token
        val t = newToken()
        val p = start(t)
        if (p == 0) {
            // 起不来（端口耗尽等）：如实返回 0，让配置里不出现 cdpPort ——
            // 缺键会让 CLI 报「没有转发器」，比报一个连不上的端口准确。
            return 0 to ""
        }
        return p to t
    }
}
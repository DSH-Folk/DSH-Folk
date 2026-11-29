package me.bmax.apatch.dsh.userscripts

import me.bmax.apatch.dsh.ext.ExtLog
import me.bmax.apatch.dsh.ext.ExtensionHookRegistry

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import me.bmax.apatch.dsh.DshEnv
import me.bmax.apatch.dsh.compareVersions

/**
 * 用户脚本：油猴 `.user.js` 的一个**够用子集**，只作用于本应用自己的那个页面。
 *
 * ## 为什么只服务自己那一页
 *
 * WebView 只加载本机 dsh web（`127.0.0.1:<port>`，见 `DshWebUiActivity`），所以油猴里最有
 * 分量的那部分 —— 跨站 `@match`、`GM_xmlhttpRequest` 绕 CORS、地址栏导航 —— 现在都用不上。
 * 真正有用的是另一半：**在页面脚本之前跑一段自己的 JS**，用来改我们自己的界面。应用内置的
 * 那几段（兼容/内边距/回车/无障碍名字/blob 下载，见 [WebScripts]）现在也正是这份脚本管道里的
 * 前五项 —— 同一处注入、同一套 origin 规则、同一个包装；这一档的区别只在于把"贴一段试试"
 * 的门槛降到**不用发版**。
 *
 * ## 与"插件 client bundle"的关系
 *
 * dsh 插件本来就能带客户端包（`./lib/client.cjs`），那是"装成插件"的正规路（有版本、可更新、
 * 可卸载）；用户脚本是**不打包**的那一档。两者粒度不同，不是替代。
 *
 * ## 边界（先说清楚，省得当成 bug）
 *
 * - 元数据块按油猴的写法必须用 `//` 行注释：块注释里认不出来。
 * - `@run-at` 支持 start / end / idle；**SPA 路由变化不会重跑**（脚本要盯自己用
 *   MutationObserver）。
 * - 一个脚本语法错只毁**它自己**：每个脚本是**独立的一段注入**（见 [injections]），
 *   WebView 分别编译，互不牵连；报错会经 `onConsoleMessage` 进应用日志。
 * - 备份目前带走 `audit/` 与 prefs，**不带** `filesDir/userscripts/`（已记在案，未做）。
 */
object Userscripts {

    /** 脚本目录：`filesDir/userscripts/<id>.user.js`。与 `audit/` 同一个惯例。 */
    private const val DIR = "userscripts"

    /** 一段元数据；认不出来的一律留空，由调用方兜底（绝不因为元数据缺失而拒绝安装）。 */
    data class Meta(
        val title: String = "",
        val version: String = "",
        val description: String = "",
        /** start / end / idle（油猴的 document-start / -end / -idle）。 */
        val runAt: String = "end",
        val matches: List<String> = emptyList(),
        /** `@exclude`：命中就不跑（空 = 不排除）。 */
        val excludes: List<String> = emptyList(),
        /**
         * 声明了哪些 `@grant`（规范名，如 `GM_setValue`）。
         *
         * **与「没写 @grant」不是同一件事**：本字段为空时，还要看 [grantNone] 才知道是哪种。
         * 只用「集合是否为空」区分不了这两者 —— 那正是这一版之前的坑，见 [grantNone]。
         */
        val grants: Set<String> = emptySet(),
        /**
         * 显式声明了 `@grant none`：**一个 GM 能力都不给**。
         *
         * ## 为什么必须单独一个布尔位
         *
         * `@grant none` 与「根本没写 `@grant`」在字符串层面都是「没有 grant 列表」，
         * 但语义**正好相反**：
         *  - `@grant none` = 明确要求「我是纯页面脚本，别给我任何特权」——必须严格遵守，
         *    给了就是安全语义错误（用户明确拒绝了特权）；
         *  - 没写 `@grant` = 历史脚本（占存量多数），按 Tampermonkey 的严格语义会让它们
         *    集体失效，而用户看到的只是「我的脚本突然不工作了」。
         *
         * 所以用 `grants.isEmpty() && !grantNone` 表示「未声明」，走兼容模式（全给 + 记一条日志）。
         * 三态判据见 [grantedCaps]。
         */
        val grantNone: Boolean = false,
        /**
         * `@require`：脚本依赖的外部 JS，按声明顺序拼接在脚本体**之前**执行。
         *
         * 存的是**原始 URL**（可能带 `?ver=` 之类的查询串）；缓存文件名用 [requireKey] 归一。
         */
        val requires: List<String> = emptyList(),
        /**
         * `@updateURL`：脚本自己声明的「去哪查新版本」。
         *
         * 与 [downloadUrl] 的区别（Tampermonkey 语义）：
         *  - `@updateURL` 指向一份 **.user.js 元数据**（只要头部，用于比对版本）
         *  - `@downloadURL` 指向**完整正文**（真正要装的东西）
         *
         * 很多脚本只写后者。所以 [updateChannelOf] 的判据是「前者优先、缺则回退后者」。
         *
         * ## 为什么这两个字段让「任意来源的脚本」都能更新
         *
         * 在此之前只有「装它时记下的来源 URL」（[Script.source]）能用于更新 ——
         * 从文件导入的脚本没有来源，于是永远「无法更新」，哪怕脚本自己写了 `@updateURL`。
         * 这两个字段让脚本自带更新能力，与它怎么装进来的无关。
         */
        val updateUrl: String = "",
        /** `@downloadURL`：脚本自己声明的正文地址。见 [updateUrl]。 */
        val downloadUrl: String = "",
        /**
         * `@resource`：脚本用的静态资源（图片、CSS、JSON 之类），通过
         * `GM_getResourceText` / `GM_getResourceURL` 取。
         *
         * 与 [requires] 的区别：require 是**代码**（会执行），resource 是**数据**
         * （只存不跑）。所以两者的缓存与注入路径都不同。
         *
         * ## 当前状态：**只解析，不提供**
         *
         * 这里只把 `@resource` 的声明读进来，**没有**下载，也**没有**实现
         * `GM_getResourceText` / `GM_getResourceURL` —— 两个函数在全仓零实现，
         * 也不在 [GM_CAPABILITIES] 里。
         *
         * 所以声明了 `@resource` 的脚本**拿不到资源**。这是已知缺口，不是疏忽：
         * 实现 `getResourceURL` 需要给页面一个可访问的 URL，而我们没有面向页面的本地
         * HTTP 服务（转 `data:` URL 对二进制会膨胀 33%，转 `blob:` 又要页面先拿到内容）。
         * 那条路要么等内建 CDP 转发器（见 docs/h3-cdp-bridge-feasibility.md），
         * 要么明确不做。
         *
         * 写清这一段是因为：原先的 KDoc 写着「通过 GM_getResourceText / GM_getResourceURL 取」，
         * 而那两个函数并不存在 —— 声明了 `@resource` 的脚本作者会照文档写，然后静默失败，
         * 且完全找不到原因。
         */
        val resources: List<String> = emptyList(),
    )

    /** 管理页要显示的一条（文件即"已安装"，[enabled] 来自 prefs）。 */
    data class Script(
        val id: String,
        val title: String,
        val version: String,
        val runAt: String,
        val matches: List<String>,
        val description: String,
        val enabled: Boolean,
        val bytes: Long,
        /**
         * 装它时记下来的来源 URL（市场条目取正文那个地址）；null = 没记（从文件导入、或由
         * 没有来源功能的旧版本装的）。有了它，[update] 才能真的去拉一份新的。
         */
        val source: String? = null,
    )

    fun dir(ctx: Context): File = File(ctx.filesDir, DIR)

    /**
     * 脚本集合的**变更信号**：装 / 卸 / 更新 / 拨开关之后自增，界面收到就重读列表。
     *
     * ## 为什么需要它
     *
     * 同一份列表现在有**两处**在显示（设置 → 用户脚本、插件首页的「用户脚本」组），
     * 而装脚本的入口还有第三处（脚本市场页）。原来每处各自在动作之后手动 reload 自己那份
     * —— 于是「在 A 处装完，切到 B 处还是旧列表」，用户必须切走再切回来才看得到。
     * 信号化之后，谁改了谁自增，所有在看着的列表各自重读，不需要知道对方存在。
     *
     * ## 为什么用 StateFlow 而不是 LiveData / 回调列表
     *
     * 这是 :ext-userscripts 模块，**没有** lifecycle 依赖；而且 [Userscripts] 是 object，
     * 它的生命周期是整个进程，比任何 Activity 都长。StateFlow 正好：
     *  - 只是内存里的一个值，没有 Activity / Context 时**持有完全安全**（不需要注册/反注册，
     *    也就没有「忘了注销导致泄漏」这条路径）；
     *  - 订阅方随自己的协程作用域消失，object 这边不留任何引用；
     *  - 新订阅者立刻拿到当前值，界面第一次挂上时不会漏掉「刚刚发生过」的那次变更。
     *
     * 值本身没有意义（只表示"变过了"），所以给单调自增的 Long 而不是某个快照 ——
     * 快照会诱使订阅方直接用它当数据源，而真正的数据源永远是 [list]（磁盘 + prefs）。
     */
    private val _changes = MutableStateFlow(0L)

    /** 供界面 collect 的变更信号（见 [_changes] 的说明）。 */
    val changes: StateFlow<Long> get() = _changes.asStateFlow()

    /**
     * 自增变更信号。所有**真的改动了落盘状态**的地方都要调它（[install] / [remove] /
     * [setEnabled] 三处原语），上层组合动作（[update] / [commit]）由它们自然触发，
     * 不必再各写一遍 —— 多写一遍就多一处可能漏的地方。
     */
    private fun bump() {
        _changes.value = _changes.value + 1L
    }

    /**
     * 来源 URL 存在 prefs 里的键前缀：`userscript_source_<id>` → url。
     *
     * 为什么不写进脚本正文（比如加一行 `// @source`）：正文是用户的东西，往里塞字段等于改
     * 用户文件；而 id 本身含正文哈希（见 [idOf]），正文一改 id 就变，所以来源必须挂在 prefs
     * 上，并且**更新时跟着 id 一起搬**（见 [update]）。
     */
    private const val KEY_SOURCE_PREFIX = "userscript_source_"

    fun sourceOf(ctx: Context, id: String): String? =
        prefs(ctx).getString(KEY_SOURCE_PREFIX + id, null)?.takeIf { it.isNotBlank() }

    private fun setSource(ctx: Context, id: String, url: String?) {
        val e = prefs(ctx).edit()
        if (url.isNullOrBlank()) e.remove(KEY_SOURCE_PREFIX + id) else e.putString(KEY_SOURCE_PREFIX + id, url)
        e.apply()
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(DshEnv.PREF, Context.MODE_PRIVATE)

    private fun enabledIds(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(DshEnv.KEY_USERSCRIPTS_ENABLED, emptySet()) ?: emptySet()

    fun setEnabled(ctx: Context, id: String, on: Boolean) {
        // 内置条目的 id 带保留前缀：用户脚本不可能把它关掉（那是「界面补丁别跟着消失」的前提，
        // 见 WebScripts 的类 KDoc）。管理页也不会给出这种 id，这里是兜底。
        if (id.startsWith(WebScripts.BUILTIN_PREFIX)) return
        val next = HashSet(enabledIds(ctx))
        if (on) next.add(id) else next.remove(id)
        prefs(ctx).edit().putStringSet(DshEnv.KEY_USERSCRIPTS_ENABLED, next).apply()
        bump()
    }

    /** 装了哪些脚本。顺序**稳定**（按 id 排序）：注入顺序因此可复现，排查时不必猜。 */
    fun list(ctx: Context): List<Script> {
        val on = enabledIds(ctx)
        return (dir(ctx).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".user.js") }
            .sortedBy { it.name }
            .map { f ->
                val text = runCatching { f.readText() }.getOrDefault("")
                val meta = parse(text)
                val id = f.name.removeSuffix(".user.js")
                Script(
                    id = id,
                    title = meta.title.ifBlank { id },
                    version = meta.version,
                    runAt = meta.runAt,
                    matches = meta.matches,
                    description = meta.description,
                    enabled = id in on,
                    bytes = f.length(),
                    source = sourceOf(ctx, id),
                )
            }
    }

    /**
     * 装一个脚本；返回 id（失败返回 null）。
     *
     * 幂等：同一个标题 + 同一份正文 = 同一个 id = 同一个文件（重装即覆盖）。标题故意进
     * 文件名（还有一小段正文哈希），这样在文件管理器里也认得出是谁。
     *
     * [source] 只在「从市场装」时给：它是 [update] 唯一的依据，也让管理页知道这条能更新。
     */
    fun install(ctx: Context, text: String, fallbackTitle: String? = null, source: String? = null): String? {
        if (text.isBlank()) return null
        val meta = parse(text)
        val title = meta.title.ifBlank { fallbackTitle?.trim().orEmpty().ifBlank { "userscript" } }
        val id = idOf(title, text)
        val wrote = runCatching {
            val d = dir(ctx)
            if (!d.isDirectory && !d.mkdirs()) return null
            File(d, "$id.user.js").writeText(text)
            true
        }.getOrDefault(false)
        if (!wrote) return null
        // ── 预抓 @require ──
        //
        // **必须在这里抓**：注入发生在 document-start，回调是同步的，
        // 那时不可能发网络请求。install 是脚本进入系统的唯一入口，
        // 也是唯一有网络上下文、且用户正在等一个明确结果的时机。
        // 详见 [UserscriptRequire] 的类注释。
        //
        // 依赖没抓齐就**不装**（早期版本是"跳过继续装"，那是错的 ——
        // 缺依赖的脚本会在用户不知情时坏掉，用户会以为是脚本本身的问题）。
        // 详见 [UserscriptRequire.fetchAll] 的失败语义说明。
        if (meta.requires.isNotEmpty()) {
            val fetched = runCatching { UserscriptRequire.fetchAll(ctx, meta.requires) }
                .onFailure { ExtLog.info("[userscript] @require 预抓异常：${it.message}") }
                .getOrNull()
            if (fetched == null) {
                // 把刚写下的文件删掉：留着它会让管理页显示一个装了一半的脚本，
                // 而它永远不会正常工作。
                runCatching { File(dir(ctx), "$id.user.js").delete() }
                ExtLog.info("[userscript] @require 未抓齐，安装已取消：$id")
                return null
            }
        }
        // setEnabled 里已经 bump 过一次；这里再 bump 是**故意**的冗余 ——
        // 信号是单调自增的，"变了"这件事重复说两次没有副作用，而漏说一次就是
        // "装完列表不刷新"。宁可重复。
        bump()
        setEnabled(ctx, id, true)
        // 只有"知道来源"时才记：从文件导入的没有来源，不能把上一次的来源留在同名 id 上。
        if (!source.isNullOrBlank()) setSource(ctx, id, source)
        return id
    }

    fun remove(ctx: Context, id: String) {
        runCatching { File(dir(ctx), "$id.user.js").delete() }
        setEnabled(ctx, id, false)
        setSource(ctx, id, null)
        bump()
    }

    /** 某个脚本的正文（详情页要预览它）；读不到返回 null。 */
    fun code(ctx: Context, id: String): String? =
        runCatching { File(dir(ctx), "$id.user.js").readText() }.getOrNull()

    /** 一次「更新」的结果：界面照这个翻文案，不猜。 */
    enum class UpdateOutcome { NO_SOURCE, FETCH_FAILED, UP_TO_DATE, UPDATED }

    /**
     * 用记下来的来源重新拉一次正文，替换本机上那一份。
     *
     * 为什么要把旧的那份删掉：文件名是「标题 + **正文哈希**」（见 [idOf]），正文一改 id 就变
     * —— 只把新的装进去会留下两份、页面里注入两遍。所以这里把旧的删掉，并把开关状态搬过去。
     * 正文一字未改时直接回 [UpdateOutcome.UP_TO_DATE]，不动任何文件。
     *
     * 阻塞（HTTP + 落盘）：调用方必须在 IO 线程上调，与市场页同一条规矩。
     */
    fun update(ctx: Context, id: String): UpdateOutcome {
        // 先拿脚本正文解析 meta —— 更新通道可能来自脚本自带的 @updateURL / @downloadURL，
        // 而不只是「装它时记下的来源」。这一步不能省：从文件导入的脚本没有 source，
        // 但完全可能有 @updateURL，省了它那类脚本就永远无法更新。
        val old = code(ctx, id) ?: return UpdateOutcome.FETCH_FAILED
        val meta = runCatching { parse(old) }.getOrNull()
        val url = updateChannelOf(meta ?: Meta(), sourceOf(ctx, id))
            ?: return UpdateOutcome.NO_SOURCE
        val text = runCatching { ScriptMarket.fetch(ctx, url) }.getOrNull()
            ?: return UpdateOutcome.FETCH_FAILED
        if (text == old) return UpdateOutcome.UP_TO_DATE
        val wasOn = id in enabledIds(ctx)
        val newId = install(ctx, text, source = url) ?: return UpdateOutcome.FETCH_FAILED
        // 新 id 已经记好了来源；删旧的只会清掉旧 id 那个键，搬不走新的。
        if (newId != id) remove(ctx, id)
        setEnabled(ctx, newId, wasOn)
        return UpdateOutcome.UPDATED
    }

    /** 从 `content://`（文件选择器）读一段正文；读不到返回 null。 */
    fun read(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
    }.getOrNull()

    // ── 安装前的「先看清要装什么」────────────────────────────────────────────────────────
    //
    // 用户要的流程：先查有没有同名的已装脚本 → 有就比版本、问一句升级还是降级，并把两版正文的
    // 差异摆出来；没有就直接确认安装。
    //
    // 为什么非做不可：文件名是「标题 + **正文哈希**」（见 [idOf]），所以同一个脚本换个版本就是
    // 另一个 id —— 直接装会在列表里留下两条（一条旧的、一条新的），页面里注入两遍。
    // [commit] 就是冲着这个来的：装新的、删同名的旧的、开关状态搬过去（与 [update] 同一套）。

    /** 这次安装与已装那份的关系。界面照它翻文案，不自己比版本。 */
    enum class Change { INSTALL, UPGRADE, DOWNGRADE, SAME }

    /** 差异的一行：相同 / 只在新版 / 只在旧版。 */
    data class DiffLine(val kind: Kind, val text: String) {
        enum class Kind { SAME, ADD, DEL }
    }

    /** 一次**待确认**的安装：要装的正文、它跟已装那份的关系、以及两版正文的逐行差异。 */
    class Pending(
        val text: String,
        val source: String?,
        val title: String,
        val version: String,
        /** 同名的已装脚本；null = 新装。 */
        val existing: Script?,
        val change: Change,
        /** 逐行差异；[change] 为 [Change.INSTALL] 时为空（没有可比的旧版）。 */
        val diff: List<DiffLine>,
    )

    /** 同名的已装脚本（不区分大小写）。 */
    fun findByTitle(ctx: Context, title: String): Script? =
        list(ctx).firstOrNull { it.title.equals(title, ignoreCase = true) }

    /**
     * 算清「这次要装的是什么、跟已装的差在哪」，交给界面弹确认框；正文为空返回 null。
     *
     * [source] 只在有来源时给（从链接 / 市场装）：它决定装完之后「更新」能不能找到新版本。
     */
    fun prepare(ctx: Context, text: String, fallbackTitle: String? = null, source: String? = null): Pending? {
        if (text.isBlank()) return null
        val meta = parse(text)
        val title = meta.title.ifBlank { fallbackTitle?.trim().orEmpty().ifBlank { "userscript" } }
        val existing = findByTitle(ctx, title)
        val change = if (existing == null) {
            Change.INSTALL
        } else {
            // 缺段按 0 补（1.0 与 1.0.0 同版），非数字段按字典序 —— 与插件那套同一个比较器
            val cmp = compareVersions(meta.version, existing.version)
            when {
                cmp > 0 -> Change.UPGRADE
                cmp < 0 -> Change.DOWNGRADE
                else -> Change.SAME
            }
        }
        val diff = existing?.let { diffLines(code(ctx, it.id).orEmpty(), text) }.orEmpty()
        return Pending(text, source, title, meta.version, existing, change, diff)
    }

    /** 从正文地址准备一次安装（拉正文 + 算关系）；拉不到返回 null。阻塞，调用方在 IO 线程上跑。 */
    fun prepareFromUrl(ctx: Context, url: String): Pending? {
        val text = runCatching { ScriptMarket.fetch(ctx, url) }.getOrNull() ?: return null
        return prepare(ctx, text, source = url)
    }

    /**
     * 用户点头之后落盘：装新的 + 把同名旧的那条删掉（开关状态搬过去）。返回新 id（失败 null）。
     */
    fun commit(ctx: Context, pending: Pending): String? {
        val wasOn = pending.existing?.let { it.id in enabledIds(ctx) } ?: true
        val newId = install(ctx, pending.text, pending.title, pending.source) ?: return null
        pending.existing?.let { if (it.id != newId) remove(ctx, it.id) }
        setEnabled(ctx, newId, wasOn)
        return newId
    }

    /**
     * 两版正文的逐行差异（LCS）。升级是脚本唯一的信任来源 —— 用户要的「diff 预览」就是它。
     *
     * 脚本通常几百行，O(n·m) 的动态规划够用；上万行（乘出来过 400k 个格子）就不算了，
     * 直接把两边当成「全删 + 全增」，免得在手机上花几十毫秒算一个没人看得完的表。
     */
    fun diffLines(old: String, new: String): List<DiffLine> {
        val a = old.lines()
        val b = new.lines()
        if (a.size.toLong() * b.size.toLong() > 400_000L) {
            return a.map { DiffLine(DiffLine.Kind.DEL, it) } + b.map { DiffLine(DiffLine.Kind.ADD, it) }
        }
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val out = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> { out += DiffLine(DiffLine.Kind.SAME, a[i]); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out += DiffLine(DiffLine.Kind.DEL, a[i]); i++ }
                else -> { out += DiffLine(DiffLine.Kind.ADD, b[j]); j++ }
            }
        }
        while (i < a.size) { out += DiffLine(DiffLine.Kind.DEL, a[i]); i++ }
        while (j < b.size) { out += DiffLine(DiffLine.Kind.ADD, b[j]); j++ }
        return out
    }

    /**
     * 这次页面加载要注入的**每一段** JS（已按 [Meta.runAt] 自行安排时机）。
     *
     * 一段一个脚本，而不是拼成一大段：WebView 分别编译，于是**一个脚本语法错不会拖垮别的**。
     * 空列表 = 没什么要注入的（一条都没启用、或都被 `@match` 挡掉）。
     *
     * 没有"总开关"这一层：注不注入**只由逐条开关**（[setEnabled]）决定。
     */
    fun injections(ctx: Context, url: String): List<String> {
        // list() 已经把"在启用集合里"算成了每条的 enabled
        val built = list(ctx)
            .filter { it.enabled }
            .mapNotNull { s ->
                val text = runCatching { File(dir(ctx), "${s.id}.user.js").readText() }.getOrNull()
                    ?: return@mapNotNull null
                val meta = parse(text)
                if (!applies(url, meta)) return@mapNotNull null
                // 从缓存读 @require 正文（本地文件，不碰网络）。
                //
                // 缓存是 install 时写的（见那里的说明）。读不到就跳过那一条 ——
                // 注入是 document-start 的关键路径，为一条依赖缺失而整段不注入，
                // 比"少一个库"糟得多。
                val reqBodies = meta.requires.mapNotNull { raw ->
                    val file = UserscriptRequire.cachedFile(ctx, raw)
                    UserscriptRequire.read(ctx, file)
                }
                blob(s.id, text, meta, reqBodies)
            }
        // 扩展拦截点：注入前让扩展**追加或替换**脚本。
        //
        // payload 里给的是 "url" 与本批已算好的 "scripts"（List<String>）。
        // 扩展可以往 "scripts" 里 add 自己的段，也可以整体换成自己的 —— 换掉不会影响
        // 用户脚本本身（那些已经读出来了，扩展改的是**这次注入的产物**）。
        //
        // 为什么值得给这个口子：用户脚本的能力被 @match 与 GM_* 受限，
        // 而扩展可以直接用宿主 API；两者都需要「往这个页面注入一段 JS」这个动作。
        if (ExtensionHookRegistry.has(ExtensionHookRegistry.Point.USERSCRIPTS_BUILD)) {
            val payload = mutableMapOf<String, Any?>("url" to url, "scripts" to built.toMutableList())
            ExtensionHookRegistry.runBefore(ExtensionHookRegistry.Point.USERSCRIPTS_BUILD, payload)
            @Suppress("UNCHECKED_CAST")
            val replaced = (payload["scripts"] as? List<String>) ?: built
            return replaced.ifEmpty { built }
        }
        return built
    }

    /** 标题 + 正文哈希 → 文件名安全、可读、稳定。 */
    internal fun idOf(title: String, text: String): String {
        val slug = title.lowercase()
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .split('-').filter { it.isNotEmpty() }.joinToString("-")
            .take(40)
        val hash = Integer.toHexString(text.hashCode())
        return if (slug.isEmpty()) "userscript-$hash" else "$slug-$hash"
    }

    /**
     * 本实现真正提供的 GM 能力（规范名，与 `@grant` 里写的一一对应）。
     *
     * ## 为什么是一份显式清单，而不是"注入体里有几个函数就是几个"
     *
     * 这份清单是 `@grant` 门控的**唯一真源**：注入时按它求交集，测试也按它断言。
     * 如果让"注入体里写了哪些函数"隐式决定，那么新增一个函数却忘了登记 grant 名，
     * 脚本写 `@grant GM_新能力` 就会拿到空集（能力明明有，声明了却用不了）——
     * 这种错在静态检查里看不出来，只能靠清单对齐。
     *
     * 名字用**旧式 `GM_xxx`**：那是 `@grant` 里的规范写法（Tampermonkey 也认新式
     * `GM.xxx` 形式，但旧式是两边都通的那个）。新式命名空间由 [blob] 转发到同一批实现。
     */
    /**
     * 注入体里 `GM_info.version` 的值（= 本实现的版本，不是脚本的版本）。
     *
     * 用宿主的版本号而不是另立一个：脚本作者写 `GM_info.version` 是想知道
     * "当前跑在哪个用户脚本宿主上"，宿主版本是最有用的那个答案。
     * 走 KernelEnv 而不是 BuildConfig —— 本模块够不着 :app 的 BuildConfig
     * （与 ScriptMarket 的 UA 同一条理由）。
     */
    private val DSH_INFO_VERSION: String
        get() = runCatching { me.bmax.apatch.dsh.KernelEnv.appVersionName }.getOrDefault("unknown")

    val GM_CAPABILITIES: Set<String> = linkedSetOf(
        "GM_getValue",
        "GM_setValue",
        "GM_deleteValue",
        "GM_addStyle",
        "GM_log",
        "GM_notification",
        // 跨站请求。走原生桥（JS 侧 fetch 受同源限制、绕不了 CORS，等于没做）。
        //
        // 这是**最危险的一个能力**：它让页面脚本能代理任意公网请求。
        // 白名单与重定向校验在**宿主侧**（DshWebUiActivity 的 UserscriptBridge），
        // 不在这里 —— 注入体里的 JS 校验随手就能绕过，必须由 Java 侧把关。
        "GM_xmlhttpRequest",
        // 写剪贴板。走原生桥 —— 页面里 `navigator.clipboard` 需要用户手势与安全上下文，
        // 脚本在 document-start 调它会被浏览器拒绝，行为与 TM 不一致。
        "GM_setClipboard",
        // 打开新标签/新窗口。我们这里"新标签"是宿主的多标签 WebView。
        "GM_openInTab",
        // 往页面里插一个元素。纯 DOM 操作，不需要宿主参与 ——
        // 但它是脚本"在页面上画自己的 UI"的正当途径：属性通过 API 传，
        // 比脚本直接操作 document 的意图更明确。
        "GM_addElement",
        // 注册菜单项。菜单**属于页面**（回调是页面里的函数对象），宿主只负责显示与
        // 转发触发 —— 详见 WebScriptsMenu 的 KDoc。
        //
        // 实现由 WebScriptsMenu.code 生成，不在这份模板里：它带注册表与上报逻辑，
        // 塞进来会让这个模板更难读，也没法单独测。
        "GM_registerMenuCommand",
        // unsafeWindow 是**特权**（TM 里要显式 @grant 才有）：它给的是页面上下文。
        // 我们这边脚本本来就跑在 page context，所以它的值恒等于 window —— 但"给不给"
        // 仍按 grant 判，否则 @grant none 的脚本会拿到一个它明确拒绝的东西。
        "unsafeWindow",
        // 注意 GM_info **不在**这份清单里：TM 的语义是「元数据，不需要授权」，
        // @grant none 的脚本照样能读它。把它列进来会让 @grant none 的脚本读不到
        // 自己的名字/版本，那是与 TM 不一致的静默偏差。
    )

    /**
     * 这个脚本实际能拿到哪些能力 —— `@grant` 的**三态**判据。
     *
     * | `@grant` 写法 | 结果 | 理由 |
     * |---|---|---|
     * | `@grant none` | **空集** | 用户明确拒绝特权，给了就是安全语义错误 |
     * | 没写 `@grant` | **全部** | 历史脚本占存量多数；严格处理会让它们集体静默失效 |
     * | 写了若干条 | **声明的那些**（与 [GM_CAPABILITIES] 求交） | 标准 Tampermonkey 语义 |
     *
     * ## 为什么"没写"要宽松
     *
     * 这不是偷懒。存量脚本多数没写 `@grant` 却用了 `GM_setValue`；按严格语义它们会在
     * 更新后**集体失效**，而用户看到的只是"我的脚本突然不工作了" —— 这种回归比"能力给多了"
     * 难查得多。兼容模式会记一条日志（见 [blob] 里的 `compat` 分支），给出将来收紧的依据。
     *
     * ## 为什么与 [GM_CAPABILITIES] 求交，而不是原样返回声明
     *
     * 脚本可能声明一个我们**没有**的能力（如 `GM_download`，尚未实现）。原样返回会让
     * 注入体试图定义它、从而抛错；求交之后，声明了但没有的条目被安静忽略 —— 脚本拿不到它，
     * 但也不会因此崩掉整个注入。
     *
     * 保留大小写敏感性：`@grant GM_setValue` 是规范写法，写成 `gm_setvalue` 不算数
     * （Tampermonkey 也不认，而且这里静默纠正会掩盖脚本自己的笔误）。
     */
    fun grantedCaps(meta: Meta): Set<String> = when {
        meta.grantNone -> emptySet()
        meta.grants.isEmpty() -> GM_CAPABILITIES
        else -> meta.grants.intersect(GM_CAPABILITIES)
    }

    /**
     * 解析 `==UserScript==` 元数据块。
     *
     * 只认 `// @key value` 这一种写法（油猴也认块注释，但那种写法罕见，而且要正确处理
     * "注释里套注释"的边界；**这一批先不做**，已写在文件头的"边界"里）。
     */
    fun parse(text: String): Meta {
        val out = LinkedHashMap<String, MutableList<String>>()
        var inside = false
        for (raw in text.replace("\r\n", "\n").split('\n')) {
            val line = raw.trim()
            if (line.contains("==UserScript==")) {
                inside = true
                continue
            }
            if (!inside) continue
            if (line.contains("==/UserScript==")) break
            if (!line.startsWith("//")) continue
            val body = line.removePrefix("//").trim()
            if (!body.startsWith("@")) continue
            val rest = body.substring(1)
            val key = rest.substringBefore(' ').trim().lowercase()
            if (key.isEmpty()) continue
            val value = if (rest.contains(' ')) rest.substringAfter(' ').trim() else ""
            out.getOrPut(key) { mutableListOf() }.add(value)
        }
        val first = { k: String -> out[k]?.firstOrNull().orEmpty() }
        // @match 与 @include 语义不同（前者按 scheme://host/path，后者是子串/通配），但都用
        // * 通配；这里合并处理，并去掉 @exclude 命中的。
        val include = (out["match"].orEmpty() + out["include"].orEmpty())
            .filter { it.isNotBlank() }
        val exclude = out["exclude"].orEmpty().filter { it.isNotBlank() }
        val runAt = when (first("run-at").lowercase()) {
            "document-start", "start" -> "start"
            "document-idle", "idle" -> "idle"
            else -> "end"
        }
        // -- @grant: 三态（none / 未声明 / 声明了若干）------------------------
        //
        // 注意 key 已 lowercase，所以这里取 "grant"；但**值**要保留原样大小写 --
        // GM_setValue 与 gm_setvalue 不是同一个能力名（见 grantedCaps 的说明）。
        val grantValues = out["grant"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        // @grant none 是显式拒绝特权，必须单独记下来：它与「根本没写 @grant」
        // 在集合层面都是空，但语义相反（见 Meta.grantNone 的 KDoc）。
        // 只认**单独**的 none：`@grant none GM_setValue` 这种混写不是油猴的合法写法，
        // 但出现了就按「声明了 GM_setValue」处理（宽松方向），而不是当成 none 把能力全砍掉。
        val grantNone = grantValues.size == 1 && grantValues[0].equals("none", ignoreCase = true)
        val grants = grantValues
            .filterNot { it.equals("none", ignoreCase = true) }
            .toSet()

        // -- @require / @resource ---------------------------------------------
        //
        // 两者都可**多条**，所以拿全列表而不是 first()。
        // 顺序必须保持：@require 按声明顺序依次执行，jQuery 插件依赖 jQuery 在前，
        // 打乱就是 ReferenceError。
        val requires = out["require"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        // 油猴的 @updateURL / @downloadURL 大小写不敏感（社区里 @updateUrl 也常见），
        // 而 out 的 key 已经是小写归一过的（见 parse 的开头），所以这里取小写名。
        val updateUrl = first("updateurl").trim()
        val downloadUrl = first("downloadurl").trim()
        val resources = out["resource"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }

        return Meta(
            title = first("name").ifBlank { first("title") },
            version = first("version"),
            description = first("description"),
            runAt = runAt,
            matches = include,
            excludes = exclude,
            grants = grants,
            grantNone = grantNone,
            requires = requires,
            resources = resources,
            updateUrl = updateUrl,
            downloadUrl = downloadUrl,
        )
    }

    /**
     * 决定一个脚本**该去哪儿**更新：脚本自带的元数据优先，记录的来源兜底。
     *
     * ## 顺序为什么是这个
     *
     * 1. `@updateURL` —— 脚本作者明确指定的更新通道，最权威
     * 2. `@downloadURL` —— 作者只写这个时用它（社区里很常见）
     * 3. 装它时记下的 source —— 手动/本地导入的脚本没有前两者时，回退到「从哪来的就从哪更新」
     *
     * 前两者与 source 的**语义差别**：source 是「我从哪弄到的」，`@updateURL` 是
     * 「作者说该去哪更新」。后者能跨过镜像/中转（比如作者从 A 站发布，用户从 B 站装的，
     * 更新应该回 A 站拿原版）。所以前者优先。
     *
     * @return 更新通道 URL；null = 三条都没有，无从更新。
     */
    fun updateChannelOf(meta: Meta, source: String?): String? =
        meta.updateUrl.takeIf { it.isNotBlank() }
            ?: meta.downloadUrl.takeIf { it.isNotBlank() }
            ?: source?.takeIf { it.isNotBlank() }

    /** 空 = 全放行（没写 @match/@include 的脚本按油猴的惯例到处跑；我们这儿"到处"就一个站）。 */
    internal fun matchesAny(url: String, patterns: List<String>): Boolean {
        if (patterns.isEmpty()) return false
        // 查询串与 fragment 不参与匹配（@match 的语义）：**两侧**都去掉 ——
        // 只去 URL 一侧的话，模式里写了 `?x=1` 就永远命中不了。
        val clean = url.substringBefore('#').substringBefore('?')
        return patterns.any {
            runCatching {
                Regex(globToRegex(it.substringBefore('#').substringBefore('?'))).matches(clean)
            }.getOrDefault(false)
        }
    }

    /** 跑不跑：没写 @match/@include 就当"到处"（我们这儿"到处"只有一个站 ✓）。 */
    internal fun applies(url: String, meta: Meta): Boolean =
        (meta.matches.isEmpty() || matchesAny(url, meta.matches)) &&
            !matchesAny(url, meta.excludes)

    /** 油猴的 `*` 通配 → 正则（并把其余元字符转义）。 */
    fun globToRegex(glob: String): String {
        val sb = StringBuilder("^")
        for (c in glob) {
            when {
                c == '*' -> sb.append(".*")
                c.isLetterOrDigit() || c == '/' || c == ':' || c == '.' || c == '-' || c == '_' -> {
                    if (c == '.') sb.append("\\.") else sb.append(c)
                }
                else -> sb.append('\\').append(c)
            }
        }
        return sb.append('$').toString()
    }

    /**
     * 一个脚本 = 一段自洽的注入体（GM_* 预置 + IIFE + 幂等哨兵 + 出错只影响自己）。
     *
     * internal 而不是 private：应用内置的那几段（见 [WebScripts]）走**同一个包装**，
     * 于是「一段一个脚本、互不牵连」这条性质对内置同样成立，也只有一处实现。
     */
    /**
     * @param requires 已抓到本地的 `@require` 正文，按声明顺序。
     *   由调用方（[injections]）从 [UserscriptRequire] 的缓存里读出后传入 ——
     *   `blob` 本身不碰磁盘、不发网络，它只负责把代码拼成一段。
     */
    fun blob(id: String, code: String, meta: Meta, requires: List<String> = emptyList()): String {
        // 按 @grant 三态算出这个脚本能拿到的能力（见 grantedCaps）。
        // 注入体是**每脚本独立生成**的，所以这里可以直接把"给不给"烘进代码里 ——
        // 而不是在运行期再判一次（那样脚本能改到判定依据）。
        val caps = grantedCaps(meta)
        // 兼容模式：完全没写 @grant 的老脚本，全给 + 记一条日志。
        // 日志走宿主日志（不是页面 console），这样它在 dsh.log 里能查到 ——
        // 将来要收紧语义时，这份日志就是"哪些脚本会受影响"的清单。
        if (!meta.grantNone && meta.grants.isEmpty()) {
            ExtLog.info(
                "[userscript] " + meta.title.ifBlank { id } +
                    " 未声明 @grant，按兼容模式给全部能力（将来会收紧）",
            )
        }
        val has = { cap: String -> cap in caps }
        //
        // @require 的拼接结果预先算好，作为**一个**模板占位符插入。
        //
        // 为什么不在模板里直接写 `requires.joinToString(...) { ... }`：
        // 那段表达式里含换行与引号，嵌在 raw string 的 `${}` 里既难读，
        // 也会让门禁的模板还原器无法处理（它按"占位符替换"工作，不是解释 Kotlin）。
        // 算好再插，两边都简单。
        val requireCode = requires.mapIndexed { i, body ->
            val indented = body.lines().joinToString("\n") { line -> "    " + line }
            "  try { // @require #" + (i + 1) + "\n" + indented + "\n  } catch (e) { warn(e); }"
        }.joinToString("\n")
        return """
(function(){
  var NS = ${js(id)};
  var NAME = ${js(meta.title.ifBlank { id })};
  var RUN = window.__dshFolkRunner || (window.__dshFolkRunner = {});
  if (RUN[NS]) return; RUN[NS] = 1;
  function warn(e){ try { console.warn("[userscript] " + NAME, e); } catch (_) {} }
  var S = window.__dshFolkGM || (window.__dshFolkGM = {});
  function K(k){ return "dshFolk.gm." + NS + "." + k; }
${if (has("GM_getValue")) """
  function GM_getValue(k, d){
    try { var v = window.localStorage.getItem(K(k)); return (v === null) ? d : JSON.parse(v); }
    catch (e) { return d; }
  }
""" else ""}
${if (has("GM_setValue")) """
  function GM_setValue(k, v){ try { window.localStorage.setItem(K(k), JSON.stringify(v)); } catch (e) {} }
""" else ""}
${if (has("GM_deleteValue")) """
  function GM_deleteValue(k){ try { window.localStorage.removeItem(K(k)); } catch (e) {} }
""" else ""}
${if (has("GM_addStyle")) """
  function GM_addStyle(css){
    var s = document.createElement("style"); s.textContent = String(css);
    (document.head || document.documentElement).appendChild(s); return s;
  }
""" else ""}
${if (has("GM_log")) """
  function GM_log(){
    try { console.log.apply(console, ["[userscript] " + NAME].concat(Array.prototype.slice.call(arguments))); }
    catch (e) {}
  }
""" else ""}
${if (has("GM_notification")) """
  function GM_notification(a, b){
    var text = (a && typeof a === "object") ? String(a.text || "") : String(a);
    var title = (a && typeof a === "object") ? String(a.title || "") : String(b || "");
    try {
      if (window.DshFolkNotify && window.DshFolkNotify.notify) window.DshFolkNotify.notify(title, text);
      else console.log("[userscript] " + (title ? title + ": " : "") + text);
    } catch (e) { warn(e); }
  }
""" else ""}
${if (has("GM_xmlhttpRequest")) """
  // ── GM_xmlhttpRequest：跨站请求 ─────────────────────────────────────────
  //
  // ## 为什么必须走原生桥
  //
  // 页面里的 fetch/XHR 受同源策略约束，绕不了 CORS —— 用它实现 GM_xmlhttpRequest
  // 等于什么都没做（脚本请求第三方 API 仍然被浏览器拦）。只有宿主的 Java 侧发请求
  // 才能真正跨站。所以这里把请求交给 DshFolkFetch 桥，拿回结果再回调脚本。
  //
  // ## 安全边界不在这一层
  //
  // 这段 JS 跑在页面里，**任何**校验都能被脚本改掉（它跟脚本共享同一个 window）。
  // 白名单、重定向检查、回环拒绝全部在 Java 侧做 —— 这里只是转发。
  // 别在这里加"看起来像防护"的判断，那只会给人虚假的安全感。
  //
  // ## 回调风格对齐 Tampermonkey
  //
  // TM 的 GM_xmlhttpRequest 是回调式（onload/onerror/ontimeout），不是 Promise。
  // 现代脚本常把它包成 Promise 用，但**原语必须是回调式** —— 改成 Promise 会让
  // 直接用 onload 的老脚本失效。所以这里保持回调式，另在 GM.* 里给 Promise 版。
  function GM_xmlhttpRequest(details){
    var d = details || {};
    var id = "x" + (++__dshReqSeq);
    var done = false;
    function finish(fn, arg){
      if (done) return; done = true;
      try { if (typeof fn === "function") fn(arg); } catch (e) { warn(e); }
    }
    var bridge = window.DshFolkFetch;
    if (!bridge || !bridge.request) {
      // 桥不在（外站页、或浏览器模式下被摘掉了）—— 这是**预期**情况，不是 bug。
      finish(d.onerror, { error: "no-bridge", readyState: 0, status: 0 });
      return { abort: function(){} };
    }
    try {
      bridge.request(
        id,
        String(d.method || "GET").toUpperCase(),
        String(d.url || ""),
        d.headers ? JSON.stringify(d.headers) : "",
        d.data === undefined || d.data === null ? "" : String(d.data),
        Number(d.timeout || 0)
      );
    } catch (e) {
      finish(d.onerror, { error: String(e && e.message || e), readyState: 0, status: 0 });
      return { abort: function(){} };
    }
    // 桥把结果回调到 __dshFetchDone(id, ok, status, body, err)
    __dshPending[id] = {
      onload: d.onload, onerror: d.onerror, ontimeout: d.ontimeout,
      onabort: d.onabort, onprogress: d.onprogress
    };
    return {
      abort: function(){
        if (done) return;
        try { if (bridge.abort) bridge.abort(id); } catch (e) {}
        var p = __dshPending[id]; delete __dshPending[id];
        finish(p && p.onabort, { readyState: 0, status: 0 });
      }
    };
  }
  var __dshReqSeq = 0;
  var __dshPending = {};
  // 桥回调入口：Java 侧通过 evaluateJavascript 调它。
  window.__dshFetchDone = function(id, ok, status, body, err){
    var p = __dshPending[id];
    if (!p) return;
    delete __dshPending[id];
    var res = { readyState: 4, status: Number(status) || 0, responseText: body == null ? "" : String(body) };
    if (ok) { try { if (typeof p.onload === "function") p.onload(res); } catch (e) { warn(e); } }
    else if (err === "timeout") { try { if (typeof p.ontimeout === "function") p.ontimeout(res); } catch (e) { warn(e); } }
    else { try { if (typeof p.onerror === "function") p.onerror(res); } catch (e) { warn(e); } }
  };
""" else ""}
${if (has("GM_setClipboard")) """
  // ── GM_setClipboard ────────────────────────────────────────────────────
  //
  // 为什么不用 navigator.clipboard：它要求安全上下文 + 用户手势，而用户脚本
  // 常在 document-start 或定时器里调它，浏览器会直接拒绝。TM 的做法是走原生，
  // 这里也一样。
  //
  // 参数对齐 TM：`GM_setClipboard(text, info)`，info 可以是 "text"/"html" 或
  // `{type: "text", mimetype: "text/plain"}`。我们只支持纯文本与 HTML 两种 ——
  // 其他类型（图片等）没有对应的 ClipData 构造方式，静默降级成纯文本。
  function GM_setClipboard(text, info){
    var type = "text";
    if (typeof info === "string") type = info;
    else if (info && typeof info === "object") type = String(info.type || info.mimetype || "text");
    var isHtml = String(type).toLowerCase().indexOf("html") >= 0;
    try {
      if (window.DshFolkClip && window.DshFolkClip.set) {
        window.DshFolkClip.set(String(text == null ? "" : text), isHtml);
      } else {
        // 桥不在（外站页）：退回浏览器 API，能成就成、不成也不抛。
        if (navigator.clipboard && navigator.clipboard.writeText) {
          navigator.clipboard.writeText(String(text == null ? "" : text));
        }
      }
    } catch (e) { warn(e); }
  }
""" else ""}
${if (has("GM_openInTab")) """
  // ── GM_openInTab ───────────────────────────────────────────────────────
  //
  // TM 的语义：打开一个新标签并返回一个可 close 的句柄。
  //
  // 我们这里"新标签"是宿主的多标签 WebView（不是系统浏览器）—— 那才是用户在
  // 这个应用里期待的"打开一个页面"。所以走 DshFolkTabs 桥，由宿主决定。
  //
  // 第二个参数：TM 允许 `{active: false}` 表示后台打开。我们支持它（宿主有后台标签）。
  function GM_openInTab(url, opts){
    var o = (opts && typeof opts === "object") ? opts : {};
    var active = (o.active === undefined) ? true : !!o.active;
    var ok = false;
    try {
      if (window.DshFolkTabs && window.DshFolkTabs.open) {
        ok = window.DshFolkTabs.open(String(url == null ? "" : url), active) === true;
      }
    } catch (e) { warn(e); }
    // 返回句柄：close 只是尽力而为（宿主不保证能定位到那个标签）。
    return {
      close: function(){
        try { if (window.DshFolkTabs && window.DshFolkTabs.closeLast) window.DshFolkTabs.closeLast(); }
        catch (e) {}
      },
      closed: !ok
    };
  }
""" else ""}
${if (has("GM_addElement")) """
  // ── GM_addElement ──────────────────────────────────────────────────────
  //
  // 两种签名（TM 都认）：
  //   GM_addElement(tag, attributes)         -- 创建后追加到 document.head
  //   GM_addElement(parent, tag, attributes) -- 创建后追加到指定父节点
  //
  // 第二个参数可以是对象（属性表）或字符串（对 style/script 来说是文本内容）。
  //
  // ## 为什么用 setAttribute 而不是 el[k] = v
  //
  // 直接赋属性会让 onclick、href 这类特殊属性走"真实属性"路径，语义与
  // HTML 解析出来的不一致（比如 onclick 赋值会真的绑定事件处理器，
  // 而 setAttribute 只是设了个同名属性）。setAttribute 才是"按 HTML 属性的
  // 字面语义"设置，与 TM 一致，也更可预测。
  function GM_addElement(a, b, c){
    var parent, tag, attrs;
    if (typeof a === "string") {
      parent = (document.head || document.documentElement);
      tag = a; attrs = b;
    } else {
      parent = a || (document.head || document.documentElement);
      tag = b; attrs = c;
    }
    if (!tag) return null;
    var el = document.createElement(String(tag));
    if (typeof attrs === "string") {
      el.textContent = attrs;
    } else if (attrs && typeof attrs === "object") {
      for (var k in attrs) {
        if (!Object.prototype.hasOwnProperty.call(attrs, k)) continue;
        try { el.setAttribute(k, String(attrs[k])); } catch (e) { warn(e); }
      }
    }
    try {
      if (parent && parent.appendChild) parent.appendChild(el);
    } catch (e) { warn(e); }
    return el;
  }
""" else ""}
${WebScriptsMenu.code(has("GM_registerMenuCommand"), id)}
  // GM_info 是**元数据**，不受 @grant 门控（与 Tampermonkey 一致：@grant none 的脚本
  // 照样能读自己的名字/版本）。形状对齐 TM：script / scriptHandler / version 三处常用。
  var GM_info = {
    scriptHandler: "DSH-Folk",
    version: ${js(DSH_INFO_VERSION)},
    script: { name: NAME, version: ${js(meta.version)}, description: ${js(meta.description)}, namespace: NS }
  };
  // ── 新式 GM.* 命名空间 ────────────────────────────────────────────────
  //
  // 只做**转发**，不写第二份实现：每个方法内部调同名的旧式 GM_xxx。
  // 两条纪律：
  //  1. **一律返回 Promise**。旧式是同步的，而 GM.getValue 在现代脚本里写作
  //     `await GM.getValue(...)`；直接挂同一个函数的话，await 一个非 Promise 值
  //     虽然不抛，但语义错了（拿不到 rejection 语义），而 .then() 会直接崩。
  //  2. **没授予的能力不挂上去**。脚本 `typeof GM.setValue === "undefined"`
  //     应当是 true —— 这是 @grant 门控可被脚本自己观测到的唯一方式。
  var GM = {};
${if (has("GM_getValue")) """
  GM.getValue = function(k, d){ return Promise.resolve(GM_getValue(k, d)); };
""" else ""}
${if (has("GM_setValue")) """
  GM.setValue = function(k, v){ GM_setValue(k, v); return Promise.resolve(); };
""" else ""}
${if (has("GM_deleteValue")) """
  GM.deleteValue = function(k){ GM_deleteValue(k); return Promise.resolve(); };
""" else ""}
${if (has("GM_addStyle")) """
  GM.addStyle = function(css){ return Promise.resolve(GM_addStyle(css)); };
""" else ""}
${if (has("GM_log")) """
  GM.log = function(){ GM_log.apply(null, arguments); return Promise.resolve(); };
""" else ""}
${if (has("GM_notification")) """
  GM.notification = function(a, b){ GM_notification(a, b); return Promise.resolve(); };
""" else ""}
${if (has("GM_setClipboard")) """
  GM.setClipboard = function(text, info){ GM_setClipboard(text, info); return Promise.resolve(); };
""" else ""}
${if (has("GM_openInTab")) """
  GM.openInTab = function(url, opts){ return Promise.resolve(GM_openInTab(url, opts)); };
""" else ""}
${if (has("GM_addElement")) """
  // 新式返回 Promise<Element>（TM 的 GM.addElement 如此）。
  GM.addElement = function(a, b, c){ return Promise.resolve(GM_addElement(a, b, c)); };
""" else ""}
${if (has("GM_xmlhttpRequest")) """
  // Promise 版：TM 的新式 API 返回 Promise<Response>。
  // 内部仍走回调式原语（见上面那段说明），只是把 onload/onerror 收进 Promise。
  GM.xmlHttpRequest = function(details){
    return new Promise(function(resolve, reject){
      var d = {};
      for (var k in (details || {})) d[k] = details[k];
      d.onload = function(r){ resolve(r); };
      d.onerror = function(r){ reject(r); };
      d.ontimeout = function(r){ reject(r); };
      GM_xmlhttpRequest(d);
    });
  };
""" else ""}
  GM.info = GM_info;
  // ── @require ──────────────────────────────────────────────────────────
  //
  // 依赖代码在这里执行，**早于**脚本体 —— 这是 @require 的语义。
  // 它们与脚本体共享同一个作用域（TM 也是如此），所以 jQuery 这类库把自己挂到
  // window 上的写法能工作；用 var 声明的全局变量也能被脚本看到。
  //
  // 每条单独 try 包住：一个依赖挂掉不该让后面的全都不执行 ——
  // 那会让"少一个库"变成"整个脚本不跑"，后者难查得多。
  //
  // 拼接发生在**注入时**（本地文件读取），不是安装时，所以脚本更新依赖后
  // 只要重新 install 就会用上新版本。
${requireCode}
  function boot(){
    (function(GM, GM_getValue, GM_setValue, GM_deleteValue, GM_addStyle, GM_log,
              GM_notification, GM_xmlhttpRequest, GM_setClipboard, GM_openInTab,
              GM_addElement, GM_info, unsafeWindow){
${code}
    }).call(window, GM,
      typeof GM_getValue === "function" ? GM_getValue : undefined,
      typeof GM_setValue === "function" ? GM_setValue : undefined,
      typeof GM_deleteValue === "function" ? GM_deleteValue : undefined,
      typeof GM_addStyle === "function" ? GM_addStyle : undefined,
      typeof GM_log === "function" ? GM_log : undefined,
      typeof GM_notification === "function" ? GM_notification : undefined,
      typeof GM_xmlhttpRequest === "function" ? GM_xmlhttpRequest : undefined,
      typeof GM_setClipboard === "function" ? GM_setClipboard : undefined,
      typeof GM_openInTab === "function" ? GM_openInTab : undefined,
      typeof GM_addElement === "function" ? GM_addElement : undefined,
      GM_info,
      ${if (has("unsafeWindow")) "window" else "undefined"});
  }
  function safely(){ try { boot(); } catch (e) { warn(e); } }
  var AT = ${js(meta.runAt)};
  if (AT === "start") safely();
  else if (AT === "idle") (window.requestIdleCallback || function (f) { setTimeout(f, 1); })(safely);
  else if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", safely);
  else safely();
})();
""".trimIndent()
    }

    /** Kotlin 值 → JS 字符串字面量（`JSONObject.quote` 与 JS 的字符串转义同源）。 */
    private fun js(s: String): String = JSONObject.quote(s)
}

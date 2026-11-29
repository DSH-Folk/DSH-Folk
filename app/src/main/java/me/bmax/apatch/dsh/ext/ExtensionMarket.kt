package me.bmax.apatch.dsh.ext

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.bmax.apatch.BuildConfig
import me.bmax.apatch.dsh.DshRuntime
import me.bmax.apatch.dsh.DshSource
import me.bmax.apatch.dsh.compareVersions
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * 市场目录（index.json）里的一条扩展记录。
 *
 * 字段与后台生成的目录**一一对应**，不做任何「智能」映射：目录里有什么就是什么，
 * 解析时缺什么由 [ExtensionMarket] 决定是「跳过这一条」还是「整份目录不可用」。
 *
 * [downloadUrl] 是 GitHub Release 上的 .dshx（本质是一个 zip）；[sha256] 是那个文件的
 * 摘要，安装前必须比对 —— 目录和安装包都来自网络，中间任何一环都能被换掉，摘要比对
 * 是「装进来的确实是目录里登记的那一份」的唯一证据。
 */
data class MarketEntry(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val author: String,
    val declaredCaps: List<String>,
    val downloadUrl: String,
    val sha256: String,
    val minApi: Int,
)

/**
 * 一条「可更新」：远端目录里的条目 + 本机已装的那个版本。
 *
 * [installedVersion] 单独带出来而不是让界面自己再查一次：判据（远端 > 本机）与展示
 * （「已装 v1.2 → v1.4」）必须来自同一次比较，否则两者可能对不上。
 */
data class MarketUpdate(
    val entry: MarketEntry,
    val installedVersion: String,
)

/**
 * 一次「检查更新」的结果。
 *
 * 为什么把目录与已装表**一起**带回来：界面要同时画「全部条目」和「哪几条可更新」，
 * 分两次拉会拿到两份可能互相矛盾的快照（用户刚装完一条，第二次拉到的却是旧目录）。
 *
 * [updates] 为空**不等于**「已是最新」：只有整个 Result 成功时才成立 —— 网络失败是
 * 另一种结论（见 [ExtensionMarket.checkUpdates] 的说明）。
 */
data class MarketUpdateReport(
    val entries: List<MarketEntry>,
    val installed: Map<String, String>,
    val updates: List<MarketUpdate>,
)

/**
 * 市场侧的失败。它的 message 就是**可以直接显示给用户的中文原因**（界面不需要再翻一层
 * 文案表），原始异常挂在 cause 上，只有写日志/排查时才用得到堆栈。
 */
private class MarketFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 扩展市场：只做两件事 —— **拉目录**、**装一条**。
 *
 * ## 为什么单独有这一层
 *
 * 安装的落盘、启用位、日志都已经由 [ExtensionRegistry] 在管；市场不该另开一套目录结构，
 * 否则「扩展页」与「市场页」看到的东西会慢慢对不上。所以这里的职责被压到最小：
 * 拿目录 → 下载到缓存 → 校验 → 解压到缓存 → 交给 [ExtensionRegistry.installFromDir] → 清理。
 *
 * ## 几条刻意的取舍（改动之前先读这里）
 *
 * 1. **不引入 okhttp**：这是 app 模块，加依赖要走版本目录（libs.versions.toml）并改构建
 *    脚本，为一次「下载一个 zip」不值得。JDK 自带的 [HttpURLConnection] 够用，代价是要
 *    自己处理超时、跳转与编码 —— 都收在这一个文件里，边界清楚。
 * 2. **下载即算摘要**：sha256 在 [MessageDigest] 里边读边更新，落盘完就有结果，不需要
 *    再整读一遍文件（大包在低端机上多读一遍是实打实的几秒）。
 * 3. **下载/解压都在 cacheDir**：cacheDir 是系统可以随时回收的目录，装扩展这种一次性
 *    中间产物放这里最合适；真正要长期保留的东西由 installFromDir 复制进 filesDir。
 * 4. **解压必须防 zip slip**：安装包里可以出现任意 entry 名，包括带 ../ 的相对路径与
 *    绝对路径。每个目标路径都要 canonical 化后仍然落在解压根目录内，否则中止并清理 ——
 *    不然一个恶意扩展能往 App 私有目录外面写文件（配合 root 通道就是灾难）。
 * 5. **失败用 Result + 中文原因，不抛**：市场是界面上的一块，任何失败都只该显示成一句话；
 *    区分「连不上 / HTTP 码 / 目录格式 / 校验 / 解压 / 安装」是为了让用户知道该找谁。
 *    唯一例外是协程取消：取消必须继续抛出（结构化并发的约定），见各函数的 catch 顺序。
 */
object ExtensionMarket {

    /**
     * 市场目录地址。默认指向扩展仓库 main 分支的 index.json。
     *
     * 放在这里而不是资源/配置：目录地址是**协议的一部分**（后台按这个路径生成），只有改了
     * 仓库结构才需要动它；做成参数是为了让镜像/内测目录能复用同一个实现。
     */
    const val DEFAULT_INDEX_URL = "https://raw.githubusercontent.com/DSH-Folk/dsh-folk-plugins/main/index.json"

    /** 连接超时：市场页面不该等一个连不上的域名太久。 */
    private const val CONNECT_TIMEOUT_MS = 10_000

    /** 读取超时：安装包可能几 MB，给 30s；再长的等待用户会以为卡死。 */
    private const val READ_TIMEOUT_MS = 30_000

    /** 目录本身很小（几 KB），1MB 已经很宽松；再大多半是被中间层换了内容。 */
    private const val MAX_INDEX_BYTES = 1 * 1024 * 1024

    /** 安装包上限：正常扩展（dex + 资源）远小于它；超过就当中毒处理，别把设备写满。 */
    private const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024

    /** 解压后上限：防压缩炸弹（1KB 的包解出几 GB，把 cache 分区吃光）。 */
    private const val MAX_UNZIPPED_BYTES = 128L * 1024 * 1024

    /** 目录里没有 minApi 时的默认值：1 表示「不限制」，与最早那批扩展的语义一致。 */
    private const val DEFAULT_MIN_API = 1

    /** sha256 只认 64 位小写十六进制（目录里也这么登记；大写由调用方先统一）。 */
    /** 单个扩展包的大小上限。扩展是代码包，几十 MB 已经异常。 */
    private const val MAX_ZIP_BYTES = 64L * 1024 * 1024

    private val SHA256_RE = Regex("^[0-9a-f]{64}$")

    private const val HEX = "0123456789abcdef"

    /** 给一个可辨识的 UA：GitHub 的 raw 与 Release 都按 UA 做限流/统计，匿名请求容易被拦。 */
    private val USER_AGENT = "DSH-Folk/" + BuildConfig.VERSION_NAME + " (Android; ExtensionMarket)"

    /**
     * 拉取并解析市场目录。
     *
     * 做什么：GET 目录地址（默认 [DEFAULT_INDEX_URL]，也可传镜像地址）→ 解析成 [MarketEntry]。
     * 为什么这样设计：
     *  - 内部自己切 [Dispatchers.IO]：调用方是界面，不该为了一个网络请求记住「要换线程」；
     *  - 失败一律返回 [Result.failure] 且 message 是中文原因，**绝不抛**（除了协程取消，
     *    那必须继续传播，否则取消语义就丢了）；
     *  - 单条坏数据只跳过它自己（见 parseIndex），一条坏记录不该废掉整个市场。
     *
     * @return 成功时是目录里的可用条目（可能为空列表 —— 目录合法但还没发布任何扩展）。
     */
    suspend fun fetchIndex(url: String = DEFAULT_INDEX_URL): Result<List<MarketEntry>> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(fetchIndexBlocking(url))
            } catch (ce: CancellationException) {
                // 取消不是「失败」：调用方的协程已经取消，吞掉它会让上游一直挂着
                throw ce
            } catch (e: MarketFailure) {
                ExtLog.log("市场目录拉取失败：" + e.message)
                Result.failure<List<MarketEntry>>(e)
            } catch (e: Exception) {
                // 兜底：意料之外的运行时异常也只能变成一句话，不能把市场页崩掉
                ExtLog.log("市场目录拉取异常：" + reasonOf(e))
                Result.failure<List<MarketEntry>>(MarketFailure("拉取市场目录失败：" + reasonOf(e), e))
            }
        }

    /**
     * 安装一条市场条目。
     *
     * 做什么：校验条目 → 下载 .dshx 到缓存 → 比对 sha256 → 解压到缓存 → 交给
     * [ExtensionRegistry.installFromDir]（它负责复制进 filesDir/extensions 并置「启用」）→
     * 无论成败都清掉临时目录。
     *
     * 为什么把最后一步交出去：启用位、日志文案、目录布局都是扩展系统既有的事实，
     * 市场另写一份就会和扩展页不一致。市场只保证「交给它的目录是干净且校验过的」。
     *
     * 额外拦一条：安装包 manifest 的 id 必须与目录条目的 id 一致。否则一个市场条目可以
     * 借 installFromDir 覆盖**另一个**已安装扩展的目录（条目 id 由后台生成，但安装包是
     * 外部文件，两者之间必须自己核对）。
     *
     * @return 成功时是安装好的 manifest；失败时 message 是可直接显示的中文原因。
     */
    suspend fun install(ctx: Context, entry: MarketEntry): Result<ExtensionManifest> =
        withContext(Dispatchers.IO) {
            // applicationContext：安装可能持续几秒，期间 Activity 完全可能已经销毁
            val appCtx = ctx.applicationContext
            try {
                Result.success(installBlocking(appCtx, entry))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: MarketFailure) {
                ExtLog.log("市场安装失败：" + entry.id + " —— " + e.message)
                Result.failure<ExtensionManifest>(e)
            } catch (e: Exception) {
                ExtLog.log("市场安装异常：" + entry.id + " —— " + reasonOf(e))
                Result.failure<ExtensionManifest>(MarketFailure("安装失败：" + reasonOf(e), e))
            }
        }

    /**
     * 从**链接**安装扩展（.zip）。
     *
     * 与市场安装的区别只有「条目从哪来」：这里没有目录索引，id / 版本 / sha256 都
     * 得从 zip 里读出来。所以流程是：先下到缓存 → 解开 manifest 拿到 id 与版本 →
     * 再走与市场完全相同的落盘路径（[ExtensionRegistry.installFromDir]）。
     *
     * ## 为什么不要求用户填 sha256
     *
     * 市场条目要求 sha256 是因为目录由**我们**维护，摘要可以事先算好；用户自己贴的
     * 链接没有这个前提。但代价要说清楚：不校验摘要意味着下载过程被中间人替换时
     * 装进去的就是替换后的内容。
     *
     * 缓解办法是**信任确认不跳过**：装完仍然要用户明确点「启用」并看到它声明的能力，
     * 那一步是这道防线真正的落点（见扩展页的启用流程）。
     *
     * @param url 直链（https）。不接受 http：明文传输下任何校验都没有意义。
     */
    /**
     * 只读预览：从链接**只拉 manifest**，不安装。
     *
     * 存在的理由是安装警告弹窗：用户要在**动手之前**看到"这个扩展声明了哪些能力"，
     * 而不是装完才看到。所以这里只下载、解出 manifest、返回它，一个字节都不往
     * 扩展目录写。
     *
     * 代价是链接会被下载两次（预览一次、真装一次）。对 .dshx 这种几 KB 的包无所谓；
     * 换来的是"用户同意之前不落地"这个更重要的性质。
     */
    suspend fun previewFromUrl(ctx: Context, url: String): Result<ExtensionManifest> =
        withContext(Dispatchers.IO) {
            val appCtx = ctx.applicationContext
            try {
                Result.success(previewFromUrlBlocking(appCtx, url))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(MarketFailure(e.message ?: "预览失败", e))
            }
        }

    /**
     * 只读预览：从本地文件**只读 manifest**，不安装。
     *
     * 与 [previewFromUrl] 同样的用途。文件已在本机，所以没有重复下载的代价。
     */
    suspend fun previewFromFile(ctx: Context, uri: android.net.Uri): Result<ExtensionManifest> =
        withContext(Dispatchers.IO) {
            val appCtx = ctx.applicationContext
            try {
                Result.success(previewFromFileBlocking(appCtx, uri))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(MarketFailure(e.message ?: "预览失败", e))
            }
        }

    suspend fun installFromUrl(ctx: Context, url: String): Result<ExtensionManifest> =
        withContext(Dispatchers.IO) {
            val appCtx = ctx.applicationContext
            try {
                Result.success(installFromUrlBlocking(appCtx, url))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: MarketFailure) {
                ExtLog.log("链接安装失败：" + url + " —— " + e.message)
                Result.failure<ExtensionManifest>(e)
            } catch (e: Exception) {
                ExtLog.log("链接安装异常：" + url + " —— " + reasonOf(e))
                Result.failure<ExtensionManifest>(MarketFailure("安装失败：" + reasonOf(e), e))
            }
        }

    /**
     * 从**本地文件**安装扩展（.zip）。
     *
     * 比链接安装更可信：文件是用户自己从磁盘选的，没有传输环节。但**不因此跳过任何
     * 校验** —— zip slip、大小上限、manifest 合法性全都照跑。
     */
    suspend fun installFromFile(ctx: Context, uri: android.net.Uri): Result<ExtensionManifest> =
        withContext(Dispatchers.IO) {
            val appCtx = ctx.applicationContext
            try {
                Result.success(installFromFileBlocking(appCtx, uri))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: MarketFailure) {
                ExtLog.log("文件安装失败：" + uri + " —— " + e.message)
                Result.failure<ExtensionManifest>(e)
            } catch (e: Exception) {
                ExtLog.log("文件安装异常：" + uri + " —— " + reasonOf(e))
                Result.failure<ExtensionManifest>(MarketFailure("安装失败：" + reasonOf(e), e))
            }
        }

    /**
     * 已安装的 id → version，给「已安装 / 可更新」判断用。
     *
     * 为什么直接读 [ExtensionRegistry.listInstalled] 而不是自己扫盘：市场与扩展页必须看到
     * **同一份**事实（含「清单损坏」的占位记录），否则同一台机器上两页的说法会互相矛盾。
     *
     * 注意：这一步会读文件系统（每个扩展解析一次 manifest），所以**界面侧应在 IO 线程调用**
     * （例如放进已有的 withContext 块）。之所以不做成 suspend，是让只需要一个 Map 的调用方
     * 不必为此额外开协程。
     */
    fun installedVersions(ctx: Context): Map<String, String> =
        runCatching {
            ExtensionRegistry.listInstalled(ctx).associate { it.manifest.id to it.manifest.version }
        }.getOrDefault(emptyMap())

    /**
     * 远端目录与本地已装版本的**唯一**比较处：远端版本更高才算「可更新」。
     *
     * 为什么不用「版本字符串不相等」：那会把**降级**也报成更新（用户手上是 2.0、
     * 目录里还挂着 1.9 时，界面会劝他"更新"到一个更旧的版本）。判据必须是
     * 「compareVersions(远端, 本地) > 0」—— 与插件 / 用户脚本 / 运行时同一套比较器。
     *
     * 已装但目录里没有的（下架 / 本地装的）不进结果：没有远端版本可比，硬报「可更新」
     * 就是编造。它们该由扩展页的「移除」处理。
     */
    fun updatesOf(entries: List<MarketEntry>, installed: Map<String, String>): List<MarketUpdate> =
        entries.mapNotNull { entry ->
            val local = installed[entry.id] ?: return@mapNotNull null
            if (entry.version.isBlank()) return@mapNotNull null
            if (compareVersions(entry.version, local) <= 0) return@mapNotNull null
            MarketUpdate(entry = entry, installedVersion = local)
        }

    /**
     * 检查更新：拉目录 + 读已装版本 + 算差集。
     *
     * 「查不到」与「已是最新」必须分开：网络失败时返回 [Result.failure]，界面才能说
     * 「检查失败」，而不是把空列表画成「全部都是最新的」—— 后者是**谎报**，用户会据此
     * 以为自己在用最新版。（同一条判断在运行时更新检查里已经写过一次，见
     * DshRuntime.checkRuntimeUpdate 的说明。）
     *
     * 阻塞部分在 IO 上跑：installedVersions 要读文件系统，与 [fetchIndex] 同一条规矩。
     */
    suspend fun checkUpdates(
        ctx: Context,
        url: String = DEFAULT_INDEX_URL,
    ): Result<MarketUpdateReport> {
        val entries = fetchIndex(url).getOrElse { return Result.failure(it) }
        // 目录拉到了：记进进程内缓存，角标（[pendingUpdates]）就不用再联一次网。
        rememberIndex(entries)
        return runCatching {
            // installedVersions 自己吞异常（返回空表）。这里不能在它之后再判空 ——
            // 空表是「一个都没装」的合法状态，不是失败。
            val installed = withContext(Dispatchers.IO) { installedVersions(ctx.applicationContext) }
            MarketUpdateReport(
                entries = entries,
                installed = installed,
                updates = updatesOf(entries, installed),
            )
        }.recoverCatching { e ->
            throw MarketFailure("检查扩展更新失败：" + reasonOf(e), e)
        }
    }

    /**
     * 已安装的扩展里，有哪些在**已知目录**上有更新（纯本地计算，不联网）。
     *
     * 用途是扩展页的**角标**：它必须在「打开页面」这一刻就有答案，而联网检查是一次
     * 网络请求 —— 每次进页面都发一遍既慢又费流量。所以调用方把上次拉到的目录传进来
     * （见 [lastIndex]）；没有目录时就如实返回空表（角标不亮，而不是猜）。
     */
    fun pendingUpdates(ctx: Context, entries: List<MarketEntry>): List<MarketUpdate> =
        if (entries.isEmpty()) emptyList() else updatesOf(entries, installedVersions(ctx))

    /**
     * 进程内缓存的最近一次目录。
     *
     * 为什么放在 object 里而不是 prefs：目录只是「这次会话里看到的远端状态」，落盘会让
     * 它跨越版本升级继续存在 —— 那时它可能已经比磁盘上的扩展还旧，角标就会指着一个
     * 不存在的更新。进程重启后重新拉一次是正确代价。
     */
    @Volatile
    private var cachedIndex: List<MarketEntry> = emptyList()

    /** 最近一次成功拉到的目录（没有就是空表）。给角标这类「不想再联网」的地方用。 */
    fun lastIndex(): List<MarketEntry> = cachedIndex

    /** 记下这次拉到的目录（[fetchIndex] 成功后由 [checkUpdates] 调用）。 */
    fun rememberIndex(entries: List<MarketEntry>) {
        cachedIndex = entries
    }

    // ────────────────────── 以下都是阻塞实现（调用方保证已在 IO 线程） ──────────────────────

    /** 拉目录 + 解析。同步版：[fetchIndex] 负责线程与异常边界，这里只管「做对」。 */
    private fun fetchIndexBlocking(rawUrl: String): List<MarketEntry> =
        // 走镜像回退：raw.githubusercontent 在国内直连经常不通，
        // 而宿主其它地方早就有镜像池，市场不该是唯一漏网的。
        parseIndex(withMirrorFallback(rawUrl) { url -> httpGetText(url) })

    /**
     * 链接安装的阻塞实现：下载到缓存 → 解压 → 校验 manifest → 交给 registry。
     *
     * **没有 sha256 可校验**（用户自己贴的链接，我们事先不知道摘要）。能做的防线是：
     *  - 只接受 https（明文下任何校验都没意义）；
     *  - 大小上限（见 MAX_ZIP_BYTES），防止一个链接把设备存储写满；
     *  - 解压防 zip slip（复用 [unzip]，与市场安装同一份实现）；
     *  - manifest 必须能被 [ExtensionLayout] 解析（id 合法、版本非空）。
     */
    /**
     * 从链接只读 manifest 的阻塞实现。
     *
     * 与 [installFromUrlBlocking] 的差别只有最后一步：解压后**读** manifest 就返回，
     * 不调 installFromDir（那一步才会真正落到扩展目录并登记）。
     */
    private fun previewFromUrlBlocking(ctx: Context, rawUrl: String): ExtensionManifest {
        // 先校验原址合法（只接受 https）。真正的连接由 withMirrorFallback 逐条尝试，
        // 但原址不合法就没必要开始了 —— 用户贴错链接时该立刻告诉他。
        parseHttpsUrl(rawUrl, "扩展下载地址")
        val work = File(ctx.cacheDir, "ext-preview-" + System.currentTimeMillis())
        if (!work.mkdirs()) throw MarketFailure("无法创建临时目录，请检查存储空间")
        try {
            val zip = File(work, "extension.zip")
            withMirrorFallback(rawUrl) { u -> downloadTo(u, zip, expectedSha256 = "") }
            return peekManifest(zip, work)
        } finally {
            work.deleteRecursively()
        }
    }

    /** 从本地文件只读 manifest 的阻塞实现。 */
    private fun previewFromFileBlocking(ctx: Context, uri: android.net.Uri): ExtensionManifest {
        val work = File(ctx.cacheDir, "ext-preview-" + System.currentTimeMillis())
        if (!work.mkdirs()) throw MarketFailure("无法创建临时目录，请检查存储空间")
        try {
            val zip = File(work, "extension.zip")
            val stream = ctx.contentResolver.openInputStream(uri)
                ?: throw MarketFailure("读不到这个文件（可能已被移动或没有访问权限）")
            stream.use { input ->
                zip.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ZIP_BYTES) {
                            throw MarketFailure("文件超过 " + (MAX_ZIP_BYTES / 1024 / 1024) + "MB，拒绝安装")
                        }
                        output.write(buf, 0, n)
                    }
                }
            }
            return peekManifest(zip, work)
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * 解压到临时目录、读出 manifest，然后什么都不做。
     *
     * **不校验 sha256**：从链接预览时本来就没有期望值（用户还没确认，市场条目也没参与）。
     * 真装的那一步会走各自的校验路径。这里的目的只有一个：让用户在同意之前
     * 看到"它声明了什么能力"。
     */
    private fun peekManifest(zip: File, work: File): ExtensionManifest {
        val unpacked = File(work, "unpacked")
        if (!unpacked.mkdirs()) throw MarketFailure("无法创建解压目录")
        unzip(zip, unpacked)
        val root = findManifestDir(unpacked)
            ?: throw MarketFailure("压缩包里没有找到扩展清单（extension.json / manifest.json）")
        return ExtensionManifest.read(root)
            ?: throw MarketFailure("扩展清单格式不对（缺 id / name / version）")
    }

    private fun installFromUrlBlocking(ctx: Context, rawUrl: String): ExtensionManifest {
        parseHttpsUrl(rawUrl, "扩展下载地址")
        val work = File(ctx.cacheDir, "ext-link-" + System.currentTimeMillis())
        if (!work.mkdirs()) throw MarketFailure("无法创建临时目录，请检查存储空间")
        try {
            val zip = File(work, "extension.zip")
            // 用户贴的 github 链接同样走镜像回退：这条路径没有 sha256（我们事先不知道摘要），
            // 但镜像只能原样转发，不改变"内容来自哪个 Release"这件事。
            withMirrorFallback(rawUrl) { u -> downloadTo(u, zip, expectedSha256 = "") }
            return installFromZip(ctx, zip, work)
        } finally {
            // 无论成败都清掉：缓存里留一堆半截 zip 只会占地方
            work.deleteRecursively()
        }
    }

    /**
     * 文件安装的阻塞实现：把用户选的 uri 复制到缓存 → 解压 → 校验 → 交给 registry。
     *
     * 必须先复制到缓存而不是直接从 uri 解压：content:// 的流**不能随机读**，
     * 而 ZipInputStream 只顺序读一遍就够 —— 但 installFromDir 之后还要再访问一次文件，
     * 那时 uri 的临时授权可能已经失效。复制一份是最省心的做法。
     */
    private fun installFromFileBlocking(ctx: Context, uri: android.net.Uri): ExtensionManifest {
        val work = File(ctx.cacheDir, "ext-file-" + System.currentTimeMillis())
        if (!work.mkdirs()) throw MarketFailure("无法创建临时目录，请检查存储空间")
        try {
            val zip = File(work, "extension.zip")
            val stream = ctx.contentResolver.openInputStream(uri)
                ?: throw MarketFailure("读不到这个文件（可能已被移动或没有访问权限）")
            stream.use { input ->
                zip.outputStream().use { output ->
                    // 边读边计数：不设上限的话，一个超大文件会把缓存写满，
                    // 而失败发生在写完之后，用户看到的只是"安装失败"。
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ZIP_BYTES) {
                            throw MarketFailure("文件超过 " + (MAX_ZIP_BYTES / 1024 / 1024) + "MB，拒绝安装")
                        }
                        output.write(buf, 0, n)
                    }
                }
            }
            return installFromZip(ctx, zip, work)
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * 从一个已经落在本地的 zip 装扩展：解压 → 解析 manifest → 交给 registry。
     *
     * 与市场安装共用 [unzip] 与 [ExtensionRegistry.installFromDir]，所以 zip slip、
     * 大小上限、manifest 合法性这三道检查是**同一份代码**，不会因为入口不同而漂移。
     */
    private fun installFromZip(ctx: Context, zip: File, work: File): ExtensionManifest {
        val unpacked = File(work, "unpacked")
        if (!unpacked.mkdirs()) throw MarketFailure("无法创建解压目录")
        unzip(zip, unpacked)
        // 目录里可能只有一层包裹目录（打包时多套了一层），找到真正含 manifest 的那一层
        val root = findManifestDir(unpacked)
            ?: throw MarketFailure("压缩包里没有找到扩展清单（extension.json / manifest.json）")
        // 先读一遍清单：一是确认它真的是扩展包，二是拿到 minAppVersion 做宿主门槛检查
        // （与市场安装同一道闸，见 installBlocking 的 3b）。
        val parsed = ExtensionManifest.read(root)
            ?: throw MarketFailure("安装失败：安装包里没有可用的 manifest.json（缺失或字段不合法）")
        parsed.minAppVersion?.takeIf { it.isNotBlank() }?.let { required ->
            if (!DshRuntime.appSatisfies(required)) {
                throw MarketFailure(
                    "安装失败：这个扩展要求宿主版本 >= " + required +
                        "，当前是 " + me.bmax.apatch.BuildConfig.VERSION_NAME,
                )
            }
        }
        val installed = ExtensionRegistry.installFromDir(ctx, root)
            ?: throw MarketFailure("扩展安装失败：清单不合法或目录无法写入")
        ExtLog.log("已安装扩展：" + installed.id + " v" + installed.version)
        return installed
    }

    /**
     * 找到真正含扩展清单的那一层目录。
     *
     * 用户打的 zip 经常多套一层（`my-ext/extension.json` 而不是 `extension.json`）。
     * 只向下找**一层**：再深就不是打包习惯问题，而是目录结构真的不对，
     * 那种情况应该如实报"没有找到清单"，而不是猜。
     */
    private fun findManifestDir(dir: File): File? {
        if (ExtensionManifest.read(dir) != null) return dir
        val children = dir.listFiles()?.filter { it.isDirectory } ?: return null
        // 只有一个子目录时才向下看：多个子目录说明这不像单个扩展的包
        if (children.size != 1) return null
        val only = children.first()
        return if (ExtensionManifest.read(only) != null) only else null
    }

    /** 下载 → 校验 → 解压 → 安装 → 清理。同步版：[install] 负责线程与异常边界。 */
    private fun installBlocking(ctx: Context, entry: MarketEntry): ExtensionManifest {
        // 1) 先校验条目本身，避免为一条坏数据下载几 MB 之后才报错
        if (!ExtensionLayout.isValidId(entry.id)) {
            throw MarketFailure("市场条目缺少合法的 id（不能用作目录名），拒绝安装：" + entry.id)
        }
        if (!SHA256_RE.matches(entry.sha256.trim().lowercase())) {
            throw MarketFailure("市场条目缺少合法的 sha256（应为 64 位十六进制），拒绝安装")
        }
        // 原址合法性先验：不合法就没必要进候选链（用户看到的是"链接不对"而不是"连不上"）。
        parseHttpsUrl(entry.downloadUrl, "扩展下载地址")

        // 2) 临时目录 cacheDir/extension_download/<id>/。id 已由 isValidId 保证不含分隔符
        //    与 ..，所以这里拼路径是安全的；目录名带 id 也便于把残留对上号。
        val tempRoot = File(File(ctx.cacheDir, "extension_download"), entry.id)
        try {
            // 上一次失败可能留下半截文件：先清干净，避免「旧包通过了新校验」这种最坏情况
            if (tempRoot.exists()) tempRoot.deleteRecursively()
            if (!tempRoot.mkdirs() && !tempRoot.isDirectory) {
                throw MarketFailure("安装失败：无法创建临时目录（缓存分区不可写）")
            }
            val archive = File(tempRoot, "package.dshx")
            // 走镜像回退。sha256 由 downloadTo 边下边算并强校验，
            // 所以从镜像拿包不会引入篡改风险 —— 内容对不上就直接被拒。
            withMirrorFallback(entry.downloadUrl) { u ->
                downloadTo(u, archive, entry.sha256.trim())
            }

            // 解压进单独的子目录：安装包本身（package.dshx）不该被 installFromDir 一起复制进扩展目录
            val unpacked = File(tempRoot, "unpacked")
            if (!unpacked.mkdirs() && !unpacked.isDirectory) {
                throw MarketFailure("安装失败：无法创建解压目录（缓存分区不可写）")
            }
            unzip(archive, unpacked)

            // 3) 清单核对：缺 manifest.json 说明这不是一个扩展包；id 不一致说明它在冒充别的扩展
            val parsed = ExtensionManifest.read(unpacked)
                ?: throw MarketFailure("安装失败：安装包里没有可用的 manifest.json（缺失或字段不合法）")
            if (parsed.id != entry.id) {
                throw MarketFailure(
                    "安装失败：安装包清单 id（" + parsed.id + "）与市场条目 id（" + entry.id + "）不一致"
                )
            }

            // 3b) 宿主版本门槛：扩展可能依赖只有新版本宿主才有的 API。
            // 在这里拦是为了「下载完就立刻失败」，而不是等用户重启后才发现它根本没加载
            // （加载期还有一道兜底，见 ExtensionLoader.boot —— 手工拷进来的扩展走不到这里）。
            parsed.minAppVersion?.takeIf { it.isNotBlank() }?.let { required ->
                if (!DshRuntime.appSatisfies(required)) {
                    throw MarketFailure(
                        "安装失败：这个扩展要求宿主版本 >= " + required +
                            "，当前是 " + me.bmax.apatch.BuildConfig.VERSION_NAME,
                    )
                }
            }

            // 4) 交给扩展系统：复制到 filesDir、置 enabled=true、写日志都在它内部完成
            val manifest = ExtensionRegistry.installFromDir(ctx, unpacked)
                ?: throw MarketFailure("安装失败：写入扩展目录失败（详见 dsh.log）")
            ExtLog.log(
                "市场安装完成：" + manifest.name + " v" + manifest.version + "（" + manifest.id + "）"
            )
            return manifest
        } finally {
            // 无论成败都清理：成功的部分已经复制进 filesDir，失败的半截包留在缓存里只会占地方
            runCatching { if (tempRoot.exists()) tempRoot.deleteRecursively() }
        }
    }

    /**
     * 解析 index.json。
     *
     * 容错策略（对应「一条坏数据不该废掉整个列表」）：
     *  - 单条条目缺 id / 缺 downloadUrl / sha256 不合法 → **跳过这一条**；
     *  - 同一 id 重复出现 → 只认第一条（列表里出现两个「可安装」的同名项，用户无从选择）；
     *  - 没有 extensions 数组 = 整份目录不可用（结构不对，继续解析没有意义）；
     *  - 数组非空却一条都没通过 = 目录内容有问题，也必须报出来。静默返回空列表会被界面
     *    显示成「市场里没有扩展」，把真正的生成 bug 藏起来。
     */
    private fun parseIndex(body: String): List<MarketEntry> {
        // 有些镜像/CDN 会在 JSON 前面带一个 UTF-8 BOM，org.json 会直接当语法错误 —— 先剥掉
        val json = body.removePrefix("\uFEFF").trim()
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw MarketFailure("市场目录格式不对（JSON 解析失败）", e)
        }
        val arr = root.optJSONArray("extensions")
            ?: throw MarketFailure("市场目录格式不对：缺少 extensions 数组")

        val out = ArrayList<MarketEntry>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            // id 会被拼进缓存路径与扩展目录名：不合法就跳过（绝不放行 . / .. / 带分隔符的）
            if (!ExtensionLayout.isValidId(id)) continue
            val downloadUrl = o.optString("downloadUrl").trim()
            // 没有下载地址的条目对市场没用：点了「安装」也没东西可拉
            if (downloadUrl.isEmpty()) continue
            val sha256 = o.optString("sha256").trim().lowercase()
            // 没有校验值等于装一个来源不明的 zip：宁可整条不显示，也不给「安装」按钮
            if (!SHA256_RE.matches(sha256)) continue
            if (!seen.add(id)) continue

            out.add(
                MarketEntry(
                    id = id,
                    // name 缺失时退回 id：宁可显示得难看，也不让整条消失（id 本身就是合法可显示串）
                    name = o.optString("name").trim().ifEmpty { id },
                    version = o.optString("version").trim(),
                    description = o.optString("description").trim(),
                    author = o.optString("author").trim(),
                    declaredCaps = capsOf(o),
                    downloadUrl = downloadUrl,
                    sha256 = sha256,
                    // 老目录没有这个字段时按 1 处理（= 不限制），与后台的默认值一致
                    minApi = o.optInt("minApi", DEFAULT_MIN_API),
                )
            )
        }
        if (out.isEmpty() && arr.length() > 0) {
            throw MarketFailure("市场目录里没有一条可用条目（id / downloadUrl / sha256 缺失或不合法）")
        }
        return out
    }

    /** 读 declaredCaps；非数组/空项一律忽略（能力列表只用于信任确认框展示，缺失不算错）。 */
    private fun capsOf(o: JSONObject): List<String> {
        val arr = o.optJSONArray("declaredCaps") ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val cap = arr.optString(i).trim()
            if (cap.isNotEmpty()) out.add(cap)
        }
        return out
    }

    /**
     * 按镜像候选链依次尝试，第一个成功的胜出。
     *
     * ## 为什么需要它
     *
     * 这里原来直接裸连 `github.com`。国内网络下直连经常 10 秒超时，用户看到的是
     * 「连不上扩展下载地址: failed to connect to github.com... after 10000ms」——
     * 而宿主别处（运行时下载、插件截图、APK 更新）早就有一套 gh-proxy 镜像回退，
     * 只有扩展市场漏了。
     *
     * ## 为什么回退是安全的
     *
     * `.dshx` 有**强制 sha256 校验**（见 [downloadTo] 边下边算摘要）。镜像只能提供
     * 与摘要一致的内容，否则直接被拒 —— 所以从镜像拿包不会引入篡改风险。
     * 目录（index.json）没有摘要，但它的作用只是列出条目，真正的完整性由每个包的
     * sha256 保证。
     *
     * ## 失败语义
     *
     * 全部候选都失败时，抛**最后一个**错误。那条通常最有信息量（往往是直连的
     * 超时，而用户最能理解）。
     */
    private fun <T> withMirrorFallback(rawUrl: String, action: (URL) -> T): T {
        val candidates = runCatching { DshSource.proxyCandidates(rawUrl) }
            .getOrElse { listOf(rawUrl) }
            .ifEmpty { listOf(rawUrl) }

        var lastError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            val url = runCatching { parseHttpsUrl(candidate, "市场地址") }.getOrElse { e ->
                lastError = e
                continue
            }
            try {
                return action(url)
            } catch (e: Throwable) {
                lastError = e
                // 还有候选就继续：单条线路失败不该让整个安装失败。
                // 记一行日志，排查时能看出"是第几条失败的"。
                if (index < candidates.size - 1) {
                    ExtLog.log(
                        "市场线路失败（第 " + (index + 1) + "/" + candidates.size + " 条），换下一条：" +
                            (e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
        throw lastError ?: MarketFailure("没有可用的下载线路")
    }

    /** GET 一段文本（目录）。超时与 UA 统一在 openConnection 里设，这里只管状态码与读取上限。 */
    private fun httpGetText(url: URL): String {
        val conn = openConnection(url)
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                // 连接阶段的失败（DNS / 拒连 / TLS 握手）：原因给用户，细节进 cause
                throw MarketFailure("连不上市场服务器：" + reasonOf(e), e)
            }
            if (code != HttpURLConnection.HTTP_OK) {
                // 404 多半是仓库名/分支写错；5xx 是 GitHub 自己出问题。两者都该让用户看到码
                throw MarketFailure("市场服务器返回 HTTP " + code + "（目录拉取失败）")
            }
            val bytes = try {
                conn.inputStream.use {
                    it.readBounded(MAX_INDEX_BYTES) { MarketFailure("市场目录异常大（超过 1MB），已拒绝") }
                }
            } catch (e: MarketFailure) {
                throw e
            } catch (e: Exception) {
                throw MarketFailure("读取市场目录时网络中断：" + reasonOf(e), e)
            }
            return String(bytes, Charsets.UTF_8)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 把 url 的内容下载到 dest，**边下边算 sha256**，结束后与 expectedSha256 比对。
     *
     * 为什么边下边算：落盘后再整读一遍是 2 倍 IO，几 MB 的包在低端机上要多花几秒；
     * 而且「读第二遍时文件被改」这种窗口也就不存在了。
     * 不一致时先删文件再报错：调用方（以及用户）不该看到一个「看起来下好了」的包。
     */
    private fun downloadTo(url: URL, dest: File, expectedSha256: String) {
        val conn = openConnection(url)
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                throw MarketFailure("连不上扩展下载地址：" + reasonOf(e), e)
            }
            if (code != HttpURLConnection.HTTP_OK) {
                // Release 资源正常是 200（302 已由 HttpURLConnection 跟随）；其它码意味着地址失效
                throw MarketFailure("下载扩展失败：服务器返回 HTTP " + code)
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            try {
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_ARCHIVE_BYTES) {
                                throw MarketFailure(
                                    "安装包异常大（超过 " + (MAX_ARCHIVE_BYTES / 1024 / 1024) + "MB），已中止下载"
                                )
                            }
                            // 关键：先喂摘要再落盘，两者覆盖的字节完全一致
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                }
            } catch (e: MarketFailure) {
                throw e
            } catch (e: Exception) {
                throw MarketFailure("下载扩展失败：网络中断（" + reasonOf(e) + "）", e)
            }
            if (total == 0L) throw MarketFailure("下载扩展失败：服务器返回了空文件")
            val actual = digest.digest().toHex()
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                dest.delete()
                throw MarketFailure("校验失败：文件可能被篡改或不完整")
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 解压 zip 到 destDir，逐条做 **zip slip** 校验。
     *
     * 判据是「canonical 化之后仍在解压根目录内」：只比较字符串（比如判断是否以 ../ 开头）
     * 挡不住 a/../../x、a//../x、绝对路径这些写法，canonical 化会把它们全部归一。目标文件
     * 此时还不存在，但 File.canonicalFile 对不存在的路径同样做词法归一（解析 .. 与多余分隔符）。
     *
     * 同时限制解压总字节数：zip 的压缩比可以到几千倍，一个 1KB 的「炸弹」能把缓存分区写满
     * （那会让整个 App 的图片缓存、更新下载一起失败）。
     */
    private fun unzip(zip: File, destDir: File) {
        val base = destDir.canonicalFile
        val basePrefix = base.path + File.separator
        var written = 0L
        try {
            ZipInputStream(BufferedInputStream(zip.inputStream())).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val target = File(base, entry.name).canonicalFile
                    // 越界（含绝对路径被规范化到根目录之外的情形）→ 立刻中止
                    if (target != base && !target.path.startsWith(basePrefix)) {
                        throw MarketFailure("解压失败：安装包内含越界路径（" + entry.name + "），已中止")
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { out ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                written += n
                                if (written > MAX_UNZIPPED_BYTES) {
                                    throw MarketFailure("解压失败：解压后体积超过上限（可能是压缩炸弹）")
                                }
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
        } catch (e: MarketFailure) {
            throw e
        } catch (e: Exception) {
            // ZipException / IOException 都落这里：包被截断、根本不是 zip、或磁盘写不进去
            throw MarketFailure("解压失败：安装包已损坏（" + reasonOf(e) + "）", e)
        }
    }

    /**
     * 建连并统一超时 / UA / 跳转设置。
     *
     * 两个超时都要设：只设 connectTimeout 时，连上之后对方不回数据会一直挂着（默认 0 =
     * 无限等待），市场页看起来就是「永远在转圈」。
     */
    private fun openConnection(url: URL): HttpURLConnection {
        val conn = try {
            url.openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw MarketFailure("连接地址不合法：" + url, e)
        }
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        // GitHub Release 的下载会 302 到 objects.githubusercontent.com；默认跟随，
        // 这里显式写出来，免得以后有人以为「没设就是没跳转」而自己重写一遍重定向逻辑
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json, application/octet-stream, */*")
        return conn
    }

    /**
     * 校验并解析成 [URL]，只收 **https**。
     *
     * 为什么连目录地址也强制 https：目录是「安装来源的源头」，明文 HTTP 下中间人可以连
     * 目录带 sha256 一起换掉（换目录 + 换包，校验全绿）。这一条把整条信任链钉在 TLS 上。
     */
    private fun parseHttpsUrl(raw: String, what: String): URL {
        val s = raw.trim()
        if (s.isEmpty()) throw MarketFailure(what + "为空")
        val url = try {
            URL(s)
        } catch (e: Exception) {
            throw MarketFailure(what + "不合法：" + s, e)
        }
        if (url.protocol != "https") throw MarketFailure(what + "必须是 https：" + s)
        return url
    }

    /** 读满 max 字节；若还有第 max+1 个字节就抛 onTooLarge（截断的 JSON 比「太大了」更难查）。 */
    private fun InputStream.readBounded(max: Int, onTooLarge: () -> MarketFailure): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (total < max) {
            val n = read(buf, 0, minOf(buf.size, max - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        if (read() >= 0) throw onTooLarge()
        return out.toByteArray()
    }

    /** 字节数组转小写十六进制（与目录里登记的 sha256 写法一致）。 */
    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    /** 异常的可读原因：message 为空时（很多 IOException 都是）退回类名，别让日志出现空串。 */
    private fun reasonOf(e: Throwable): String =
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
}

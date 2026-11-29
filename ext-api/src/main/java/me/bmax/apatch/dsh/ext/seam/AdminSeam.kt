package me.bmax.apatch.dsh.ext.seam

/**
 * 扩展在管理页需要展示的一条。
 *
 * 与 `:core-kernel` 的 `ExtensionRecord` 分开定义，理由与 [AdminSeam] 的 KDoc 相同：
 * `ext-api` 不能依赖 `:core-kernel`（依赖方向是 `:ext-*` → `:core-kernel` → `:ext-api`，
 * 反向会成环）。所以这里只声明扩展**看到的**形状，由宿主负责转换。
 */
data class ExtAdminItem(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    /** 目录是否存在。为 false = 损坏条目（目录被外部删了），要能在管理页里清掉。 */
    val installed: Boolean,
    /** 是否启用（来自持久化的 enabledIds）。 */
    val enabled: Boolean,
    /**
     * 是否**本次进程内真的加载过**。
     *
     * 与 [enabled] 不是一回事：刚装还没重启的扩展是 enabled=true 但 loaded=false。
     * 管理页显示「待重启」判据要用 [needsRestart]，不是这个。
     */
    val loaded: Boolean,
    /** 是否需要重启才生效（宿主算好，扩展不重复实现判据）。 */
    val needsRestart: Boolean,
    /** 声明要的宿主能力，信任确认时逐条展示。 */
    val declaredCaps: List<String>,
    /** 有没有字节码（纯声明式扩展为 false）。 */
    val hasCode: Boolean,
)

/** [AdminSeam.updateScript] 的结果。 */
enum class ScriptUpdateResult {
    /** 脚本没有来源地址，也没声明 `@updateURL`/`@downloadURL`，无从更新。 */
    NO_SOURCE,

    /** 拉取失败（网络/404）。 */
    FETCH_FAILED,

    /** 拉到了但正文一字未改。 */
    UP_TO_DATE,

    /** 已替换。 */
    UPDATED,
}

/** 用户脚本在管理页需要展示的一条。 */
data class ScriptAdminItem(
    val id: String,
    val title: String,
    val version: String,
    /** `document-start` / `document-end` / `document-idle`。 */
    val runAt: String,
    val enabled: Boolean,
    /**
     * 装它时记下来的来源 URL；null = 没有来源（从文件导入的）。
     *
     * 注意这不等于「能不能检查更新」：3.5.0 起脚本自身的 `@updateURL`/`@downloadURL`
     * 优先于它（见 #2）。所以这里如实给出 source，让扩展自己决定怎么显示，
     * 而不是在 Seam 里算一个会过期的布尔值。
     */
    val source: String?,
    /** 脚本声明的 `@match` / `@include`，管理页用来解释「为什么这脚本不生效」。 */
    val matches: List<String>,
)

/** 容器内插件（DSH 插件）在管理页需要展示的一条。 */
data class PluginAdminItem(
    val name: String,
    val version: String,
    /** 是否在 profile 的 package.json 里声明（声明了才会被 DSH 加载）。 */
    val declared: Boolean,
    /** 周下载量等统计，拿不到时为空。 */
    val weeklyDownloads: Long?,
    val stars: Long?,
    /** 可更新到的新版本；null = 已是最新或无法检查。 */
    val latestVersion: String?,
)

/**
 * 宿主设置的读与写，供「整页自实现设置」的扩展使用。
 *
 * 为什么用 `Map<String, Any?>` 而不是给每个设置项一个方法：设置项会持续增加，
 * 每加一项就要改接口、改实现、改三个扩展 —— 那是接口在跟着 UI 长。
 * 用键值对之后，新增设置项只需要在宿主实现里多注册一个键。
 *
 * 键名由 [SettingsKeys] 定义，扩展只认那些常量，不硬编码字符串。
 */
interface SettingsSeam {
    /** 读一个设置项。键不存在返回 null（不要返回默认值——扩展要能区分「没设过」）。 */
    fun get(key: String): Any?

    /**
     * 写一个设置项。
     *
     * **不校验类型**：类型由键决定，由扩展负责传对。传错类型抛 [IllegalArgumentException]，
     * 而不是静默存进去 —— 静默存一个类型不对的值，等到读的时候才炸，最难查。
     */
    fun set(key: String, value: Any?)

    /** 该键当前的取值类型，供扩展做表单校验。 */
    fun typeOf(key: String): SettingsType?
}

/** [SettingsSeam.typeOf] 的返回，也是 [SettingsSeam.set] 接受的类型集合。 */
enum class SettingsType { BOOLEAN, INT, STRING, STRING_SET }

/**
 * 设置键名常量。
 *
 * 每个常量都注明单位与合法范围 —— 扩展做表单时不必去读宿主源码猜。
 */
object SettingsKeys {
    /** 服务端口。Int，1024..65535。 */
    const val PORT = "dsh.port"

    /** 运行时版本（空串 = 用内置默认）。String。 */
    const val RUNTIME_VERSION = "dsh.runtimeVersion"

    /**
     * 竞速通道里**启用哪些镜像线路**。Set<String>，元素是 `DshSource` 的源 id。
     *
     * 与宿主 `DshSource.enabledMirrors()` / `setEnabledMirrors()` 同一份状态：
     * 勾了的线路才参与测速与竞速。**空集是合法状态** —— 表示「一条镜像都不用，只直连」，
     * 不是「没设置过」。所以扩展不能把空集当成「用默认值」。
     */
    const val MIRRORS = "dsh.mirrors"

    /** 是否启用浏览器模式。Boolean。 */
    const val BROWSER_MODE = "dsh.browserMode"

    /** 是否自动启动 DSH。Boolean。 */
    const val AUTOSTART = "dsh.autostart"

    /**
     * WebView 调试通道是否开启。Boolean，**只读**。
     *
     * 它不是一个用户开关，而是**推导值**：`ExtensionCaps.hasWebviewDebug(ctx)` ——
     * 「有已启用的扩展声明了 host:webview-debug」。所以：
     *
     * - [SettingsSeam.get] 能读到它
     * - [SettingsSeam.set] 会抛 `IllegalArgumentException`
     * - [SettingsSeam.typeOf] 返回 null（这就是扩展判断「能不能写」的依据）
     *
     * 为什么要登记一个不可写的键：扩展自实现设置页时需要**显示**这一项的状态
     * （用户会问「调试通道开了吗」）。不登记的话它只能硬编码字符串去读，那会漂移。
     * 而登记了并让 typeOf 返回 null，扩展就能画出「只读 + 说明」而不是一个点了抛异常的假开关。
     */
    const val WEBVIEW_DEBUG = "dsh.webviewDebug"

    /** 外观主题模式。Int（0=跟随系统 1=浅色 2=深色）。 */
    const val THEME_MODE = "dsh.themeMode"

    /** 是否启用动态取色。Boolean。 */
    const val DYNAMIC_COLOR = "dsh.dynamicColor"
}

/**
 * 扩展自实现管理页所需的全部宿主能力。
 *
 * ## 为什么需要这个 Seam
 *
 * `dsh-minimal-shell` 的定位是「完全替代宿主 UI」。但它编译期只看得见 `:ext-api`
 * （composite build 只替换那一个模块），`ExtensionEngine` 在 `:app` 里，够不着。
 *
 * 3.4.0 的极简壳因此只能显示「去宿主扩展页操作」——那不是替代，是跳转。
 * 当时拒绝硬写 prefs 是对的：`ExtensionEngine` 有 `bootLoadedIds` 快照，
 * 绕过它写 prefs 会造出「永远显示待重启」的假开关。
 *
 * ## 关键约定：判据只有一份
 *
 * [ExtAdminItem.needsRestart] 与 [AdminSeam.setExtensionEnabled] 的返回值都由宿主算，
 * 扩展**不要自己复刻**判据。宿主用的是 `ExtensionEngine.needsRestart`
 * （`(id in bootLoadedIds) != newEnabled || id in sessionMutated`）。
 * 复刻一份就会出现「扩展说待重启、宿主说不用」这种两个页面互相打脸的情况。
 *
 * ## 所有方法都可能耗时
 *
 * 列举要扫目录、检查更新要发网络请求。**扩展必须放到 IO 线程**，不要在主线程调。
 */
interface AdminSeam {

    // ── 扩展 ──

    /** 列举已装扩展（含损坏条目）。按 name 排序。 */
    suspend fun listExtensions(): List<ExtAdminItem>

    /**
     * 启停一个扩展。
     *
     * @return 是否**需要重启**才生效。true 时扩展应提示用户重启，
     *         并可通过 [restartApp] 触发。
     */
    suspend fun setExtensionEnabled(id: String, enabled: Boolean): Boolean

    /** 卸载扩展。目录不存在时返回 false（不算失败，只是没什么可卸的）。 */
    suspend fun uninstallExtension(id: String): Boolean

    /**
     * 检查扩展更新。
     *
     * @return `id -> 可更新的新版本号`。已是最新的不出现在结果里。
     *         检查失败抛异常（网络问题要让用户知道，不能当成"都是最新"）。
     */
    suspend fun checkExtensionUpdates(): Map<String, String>

    /**
     * 安装或更新一个扩展（含镜像回退 + SHA-256 校验）。
     *
     * @return 安装后的版本号。
     */
    suspend fun installExtension(id: String): String

    /** 重启应用（用于让启停生效）。会结束当前进程。 */
    fun restartApp()

    // ── 用户脚本 ──

    suspend fun listScripts(): List<ScriptAdminItem>

    suspend fun setScriptEnabled(id: String, enabled: Boolean)

    suspend fun uninstallScript(id: String)

    /**
     * 更新单个脚本：拉一份新正文替换本机上那一份。
     *
     * @return 更新结果。用枚举而不是布尔，因为三种失败要分开告诉用户：
     *         「没有来源」「拉取失败」「已是最新」—— 合成一个 false 用户没法判断该做什么。
     */
    suspend fun updateScript(id: String): ScriptUpdateResult

    // ── 容器内插件 ──

    suspend fun listPlugins(): List<PluginAdminItem>

    /** 安装或更新一个插件。返回装好后的版本。 */
    suspend fun installPlugin(name: String, version: String? = null): String

    suspend fun uninstallPlugin(name: String): Boolean

    // ── 设置 ──

    /** 设置读写。见 [SettingsKeys]。 */
    val settings: SettingsSeam
}
package me.bmax.apatch.dsh.ext

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 一段槽位内容：给宿主一个 Modifier，画什么由扩展决定。 */
typealias SlotContent = @Composable (Modifier) -> Unit

/**
 * 宿主运行时状态的「扁平快照」。
 *
 * 为什么不直接给宿主自己的 DshState：那是 :app 的内部类型，暴露出去等于把整个 app 变成公开
 * API（以后谁都改不动）。外壳真正需要的只有这几项，做成稳定的数据类。
 */
data class RuntimeSummary(
    /** 运行时版本，例如 0.2.1-rc.2-ubuntunoble-r6。 */
    val version: String,
    /** 当前容器运行时 id，例如 proot / proroot / chroot。 */
    val mode: String,
    /** 服务是否在跑。 */
    val running: Boolean,
    /** 监听端口（未启动时为 0）。 */
    val port: Int,
)

/**
 * 交给「外壳扩展」的宿主导航句柄。
 *
 * 外壳接管了整屏之后，**必须**还能把用户送回宿主原有的页面 —— 否则替换外壳就等于把 App 关进
 * 一个空房间。所以宿主把这些动作包成接口交给外壳，而不是让外壳自己去摸 navController。
 */
interface ShellHost {
    /** 四个主页面 id，见 [ExtensionShellTabs]。 */
    fun navigate(tabId: String)

    /** 当前所在的主页面 id（外壳用来高亮）。 */
    fun currentTabId(): String

    /**
     * 当前所在主页面的**可观察**版本。
     *
     * 为什么光有 [currentTabId] 不够：用户按系统返回键、或被别的入口切页时，外壳收不到通知，
     * 侧栏高亮会停在上一次调 navigate 的那一页 —— 看起来像点错了。外壳应收集这个流。
     */
    fun currentTabStates(): StateFlow<String>

    /**
     * 切回宿主默认外壳（= 停用当前这个外壳扩展）。
     *
     * 必须有这个入口：外壳接管了整个导航，一旦它自己画坏了，用户就没有任何「回去」的路 ——
     * 只能去扩展页找到它并关掉，而那需要先能看见扩展页，也正是被接管的部分。
     */
    fun resetToDefaultShell()

    /** 跳到任意目的地 route（设置子页等），外壳一般用不到。 */
    fun navigateRoute(route: String)

    /** 打开容器里的 WebUI（dsh 本体）。 */
    fun openWebUi()

    /** 运行时状态快照，供外壳显示「当前版本/运行方式」。 */
    fun runtimeSummary(): RuntimeSummary

    /** 运行时可观察状态（外壳想实时显示时收集它）。 */
    fun runtimeStates(): StateFlow<RuntimeSummary>
}

/** 主页面 id 常量（与宿主底栏四页一一对应）。 */
object ExtensionShellTabs {
    const val HOME = "home"
    const val TERMINAL = "terminal"
    const val PLUGINS = "plugins"
    const val SETTINGS = "settings"

    /** 全部主页面，顺序即宿主底栏顺序。 */
    val ALL = listOf(HOME, TERMINAL, PLUGINS, SETTINGS)
}

/**
 * 外壳内容：拿到宿主句柄与「原有页面树」的渲染入口。
 *
 * 第二个参数是宿主把同一棵导航树交出来的方式 —— 外壳负责画自己的顶栏/抽屉/底栏，
 * 但页面本体仍然是宿主原来的那套（插件页、设置页…一个都不能少）。
 */
typealias ShellContent = @Composable (ShellHost, @Composable (Modifier) -> Unit) -> Unit

/**
 * 界面接管总线。
 *
 * 能力（从保守到激进）：
 * 0. **配置面板**：扩展给宿主一块**自己的**配置界面，入口在它自己的卡片上（[registerConfigPanel]）；
 * 1. **具名槽位**：宿主在固定位置留插槽，扩展往里插内容（INSERT_BEFORE / REPLACE / …）；
 * 2. **整屏重绘**：接管某个界面的整屏；
 * 3. **外壳接管**：接管 App 的导航外壳（顶栏/抽屉/底栏），页面树仍由宿主提供；
 * 4. **主题色板拦截**：拿到宿主的 ColorScheme 再返回改过的一份。
 *
 * 0 是后来补的，补的理由值得写下来：在此之前，扩展想给用户一个调参数的地方，只有两条路 ——
 * 往宿主固定槽位塞控件，或者整屏接管。前者是**共享**位置，多个扩展往同一处堆，越长越乱，
 * REPLACE 更是硬冲突；后者天然独占，两个扩展同时干就必然有一个静默失效。配置面板按
 * extensionId 独占一格，**结构上不存在争抢**，于是也不需要任何优先级仲裁。
 *
 * 熔断后一律返回空 / 原样 —— 界面必须回到宿主原生样子，否则用户连求救按钮都点不到。
 */
object ExtensionUiRegistry {

    enum class SlotOp { INSERT_BEFORE, INSERT_AFTER, REPLACE, REMOVE, WRAP }

    /** 一条已注册的槽位内容。 */
    data class SlotEntry(val extensionId: String, val op: SlotOp, val content: SlotContent)

    /** 一次整屏接管（**带 extensionId**：否则卸载时撤不掉，整屏会一直被它占着）。 */
    data class ScreenOverride(val extensionId: String, val content: SlotContent)

    /** 一次外壳接管。 */
    data class ShellOverride(val extensionId: String, val content: ShellContent)

    /**
     * 一条扩展自带的配置界面：宿主给标准容器，扩展只画内容。
     *
     * 为什么不复用 [SlotContent] 的槽位机制：槽位是**共享**位置，多个扩展往同一处塞就必然
     * 要仲裁（谁先谁后、REPLACE 谁赢）。面板按 extensionId 独占，一个扩展最多一个，
     * 「冲突」这个概念在这里不成立 —— 不需要仲裁的隔离才是真的解决了冲突。
     */
    data class ConfigPanel(
        val extensionId: String,
        /** 面板标题；空 = 宿主用扩展名（多数扩展不关心标题怎么写）。 */
        val title: String,
        val content: SlotContent,
        /**
         * true = 扩展自绘整页；false（默认）= 宿主套一层底部弹层。
         *
         * ## 为什么要有两种
         *
         * 底部弹层适合「几个开关 + 一段说明」这类小面板：宿主负责背景遮罩、拖动关闭、
         * 圆角与最大高度，扩展只管画内容，写起来最省事。
         *
         * 但配置一复杂（多 Tab、列表、实时日志、要占满高度的编辑器）就撑不住了：
         * 弹层高度受限、不能有自己的顶栏、滚动与宿主的手势打架。这类扩展需要**整页**。
         *
         * 默认 false 保证旧扩展的 `registerConfigPanel(...)` 行为完全不变。
         */
        val fullPage: Boolean = false,
    )

    /** 扩展**独占**了哪个界面面（见 [ownedSurfaces]）。 */
    enum class SurfaceKind { SHELL, SCREEN }

    /**
     * 一处独占的界面面。
     *
     * 只收「独占」的两类（外壳 / 整屏）：槽位与色板是叠加式的，不存在「谁占了」这回事。
     */
    data class SurfaceClaim(val kind: SurfaceKind, val id: String)

    private val slots = ConcurrentHashMap<String, CopyOnWriteArrayList<SlotEntry>>()
    private val overrides = ConcurrentHashMap<String, CopyOnWriteArrayList<ScreenOverride>>()
    private val shells = CopyOnWriteArrayList<ShellOverride>()
    private val palette = CopyOnWriteArrayList<Pair<String, (ColorScheme) -> ColorScheme>>()
    private val panels = ConcurrentHashMap<String, ConfigPanel>()

    /**
     * 宿主内置**整屏**（可被 overrideScreen 接管）。与槽位不同：槽位是往页面里插一段，
     * 整屏是**替换掉整个页面** —— 扩展自己负责那一屏的全部内容。
     */
    object Screen {
        /** dsh 的 WebUI 页（DshWebUiActivity）。 */
        const val WEBUI = "screen.webui"
    }

    /** 宿主内置槽位名（新增一个就是加一行常量，扩展侧用字符串引用）。 */
    object Slot {
        const val EXTENSIONS_PAGE_TOP = "extensions.page.top"
        const val HOME_CARD = "home.card"
        const val SETTINGS_FUNCTION = "settings.function"
        const val WEBUI_OVERLAY = "webui.overlay"
    }

    fun registerSlot(extensionId: String, slot: String, op: SlotOp, content: SlotContent) {
        if (ExtensionGate.isLatched()) return
        slots.getOrPut(slot) { CopyOnWriteArrayList() }.add(SlotEntry(extensionId, op, content))
    }

    /**
     * 接管整屏（screenId 由宿主定义）。
     *
     * ## 语义：后注册的赢（**破坏性变更**，改自 first-wins）
     *
     * 原来这里是「第一个注册的永久生效」，而 [registerShell] 一直是「最后一个生效」——
     * 同一套 API 两种语义，扩展作者无法预期，而且是**最难排查的那种失效**：先加载的那个
     * 悄悄赢着，后加载的代码明明跑了（onLoad 没报错、注册也没被拒）却什么都看不见。
     *
     * 现在统一成 last-wins，理由不是「和外壳一样好看」，而是它有一条可解释的规则：
     * 谁的 onLoad 更晚，谁就是用户最近启用的那个，界面归它。被顶掉的会留下一条日志，
     * 写明「谁顶掉了谁」—— 排查时能直接看到输家是谁，而不是只看到「被顶掉了」。
     *
     * 已有扩展若依赖「先注册者赢」，实际表现会变；统一语义比维持一个偶然行为重要。
     */
    fun overrideScreen(extensionId: String, screenId: String, content: SlotContent) {
        if (ExtensionGate.isLatched()) {
            ExtLog.log("[ext:" + extensionId + "] overrideScreen 被熔断拦截，未注册（" + screenId + "）")
            return
        }
        val list = overrides.getOrPut(screenId) { CopyOnWriteArrayList() }
        // 同一扩展重复注册：先撤掉自己那条，否则会叠加成一串（与 registerShell 同一纪律）
        list.removeIf { it.extensionId == extensionId }
        list.lastOrNull()?.let { loser ->
            ExtLog.info(
                "[" + extensionId + "] 接管整屏 " + screenId +
                    "，顶掉了 [" + loser.extensionId + "]",
            )
        }
        list.add(ScreenOverride(extensionId, content))
    }

    /**
     * 接管 App 的导航外壳。
     *
     * 多条注册时取**最后注册**的那条（后启用的扩展赢），只有一个外壳在生效 —— 两个外壳叠在
     * 一起既画不出来也没法解释。
     *
     * 同一扩展重复注册是**覆盖**而不是叠加：原来这里是裸 add，同一个扩展在 onLoad 里调两次
     * 就会在 shells 里留两条一模一样的记录，日志里的「当前共 N 个」跟着失真（N 说的是记录数，
     * 不是真正在争外壳的扩展数），卸载时倒是会被 unregisterAll 一起清掉 —— 于是这个 bug
     * 只在「排查时看日志」这一种场景下露出来，最难发现。
     */
    fun registerShell(extensionId: String, content: ShellContent) {
        if (ExtensionGate.isLatched()) {
            // 熔断时静默返回会让「扩展加载成功但界面没换」变得完全无法解释，所以留一行
            ExtLog.log("[ext:" + extensionId + "] registerShell 被熔断拦截，未注册")
            return
        }
        shells.removeIf { it.extensionId == extensionId }
        shells.lastOrNull()?.let { loser ->
            ExtLog.info("[" + extensionId + "] 接管外壳，顶掉了 [" + loser.extensionId + "]")
        }
        shells.add(ShellOverride(extensionId, content))
        ExtLog.info("[" + extensionId + "] 已注册外壳（当前共 " + shells.size + " 个）")
    }

    /**
     * 注册本扩展的配置面板（**独占**，一个扩展最多一块）。
     *
     * 这是扩展给用户调参数的标准入口：宿主负责卡片上的入口、标题栏、空态，以及**滚动**，
     * 扩展只提供内容本身。
     *
     * ## 内容不要自己再套一层滚动
     *
     * 宿主的外框已经给了高度上限并做了 verticalScroll。内容里再放 LazyColumn / verticalScroll
     * 就是同方向嵌套 —— 内层会拿到无限高度，直接抛
     * "Vertically scrollable component was measured with an infinity maximum height"，
     * 而那行报错出现在扩展自己的调用栈里，看起来像宿主崩了。配置项多就用普通 Column 铺开，
     * 滚动由宿主负责。
     *
     * 重复注册按 id 覆盖（重新加载一个扩展时不该留下旧面板）。
     */
    /**
     * 扩展注册的**设置项**。
     *
     * 与 [Slot.SETTINGS_FUNCTION]（往功能页插一块 UI）的区别：这是往**搜索索引与分类页**
     * 里加一条真正的设置条目 —— 用户能在设置里搜到它、能跳到它所在的页面，
     * 就像宿主自带的 93 条一样。
     *
     * 为什么需要这个：宿主有 8 个分类、93 条设置项，全靠 SettingsRegistry 里写死。
     * 扩展如果只能在功能页末尾插一块 UI，那"设置项本身"就永远只有宿主能定义 ——
     * 这与「现有功能都可由扩展实现」矛盾。
     */
    data class SettingItem(
        /** 稳定 key，用于搜索与高亮。建议加扩展前缀避免撞车。 */
        val key: String,
        /** 标题（已是最终文案，不走资源 id —— 扩展的资源宿主读不到）。 */
        val title: String,
        /** 摘要，可为空。 */
        val summary: String = "",
        /** 分类 id，见 [SettingsCategory]；不认识的值会被归到 FUNCTION。 */
        val category: String = "function",
        /** 点击时回调。为空表示这条只是展示（例如状态项）。 */
        val onClick: (() -> Unit)? = null,
        /** 这条设置所属的扩展 id，用于展示与清理。 */
        val ownerId: String = "",
    )

    /** 宿主设置分类的 id 清单（与 SettingsRegistry 的 key 一致）。 */
    object SettingsCategory {
        const val GENERAL = "general"
        const val APPEARANCE = "appearance"
        const val BEHAVIOR = "behavior"
        const val SECURITY = "security"
        const val BACKUP = "backup"
        const val MODULE = "module"
        const val MULTIMEDIA = "multimedia"
        const val FUNCTION = "function"
    }

    /**
     * 扩展注册的**整页**。
     *
     * 与 [Slot] 的区别：槽位是"往宿主的页面里插一块"，页面是"扩展自己的一页"。
     * 用户能导航到它、能用系统返回键退出，和宿主自带页面同级。
     *
     * ## 为什么不是往生成的导航图里加路由
     *
     * 宿主的导航图由 compose-destinations 的 KSP 在**编译期**生成
     * （`NavGraphs.root` 是生成的 object），`DestinationsNavHost` 只接受一个固定的
     * NavGraphSpec，没有运行时追加路由的入口。
     *
     * 所以走另一条路：宿主有一个**通用路由**（`ExtensionPageDestination`），
     * 它接受一个扩展页面 id，然后从本注册表取出对应的 Composable 渲染。
     * 对用户来说这就是一个正常页面；对扩展来说不用碰任何导航代码。
     */
    data class Page(
        /** 稳定 id，宿主用它导航。建议加扩展前缀避免撞车。 */
        val id: String,
        /** 页面标题（宿主顶栏显示）。 */
        val title: String,
        /** 内容。给一个 Modifier，扩展负责画满它。 */
        val content: SlotContent,
        /** 所属扩展 id，用于展示与清理。 */
        val ownerId: String = "",
    )

    private val pages = CopyOnWriteArrayList<Page>()

    /** 注册一个整页。同 id 后注册的覆盖先注册的。 */
    fun registerPage(extensionId: String, page: Page) {
        if (ExtensionGate.isLatched()) return
        pages.removeIf { it.id == page.id }
        pages.add(page.copy(ownerId = extensionId))
    }

    /** 按 id 取页面（宿主通用路由用）。 */
    fun page(id: String): Page? =
        if (ExtensionGate.isLatched()) null else pages.firstOrNull { it.id == id }

    /** 全部扩展页面（宿主可据此做入口列表）。 */
    fun pages(): List<Page> =
        if (ExtensionGate.isLatched()) emptyList() else pages.toList()

    private val settingItems = CopyOnWriteArrayList<SettingItem>()

    /**
     * 注册一条设置项。同 key 后注册的覆盖先注册的（由启用顺序决定，行为可预期）。
     */
    fun registerSetting(extensionId: String, item: SettingItem) {
        if (ExtensionGate.isLatched()) return
        settingItems.removeIf { it.key == item.key }
        settingItems.add(item.copy(ownerId = extensionId))
    }

    /** 全部扩展设置项（宿主设置页与搜索索引都会读它）。 */
    fun settingItems(): List<SettingItem> =
        if (ExtensionGate.isLatched()) emptyList() else settingItems.toList()

    fun registerConfigPanel(extensionId: String, title: String = "", content: SlotContent) {
        if (ExtensionGate.isLatched()) {
            ExtLog.log("[ext:" + extensionId + "] registerConfigPanel 被熔断拦截，未注册")
            return
        }
        panels[extensionId] = ConfigPanel(extensionId, title, content)
        ExtLog.info("[" + extensionId + "] 已注册配置面板")
    }

    /**
     * 注册**整页**配置（扩展自绘，不套弹层）。
     *
     * 与 [registerConfigPanel] 的区别只有渲染方式：这里会额外向 [pages] 注册一个
     * 固定 id 的整页，于是扩展自己也能用 [configPageId] 跳进来（比如从它自己的
     * 主界面放一个「设置」入口）。
     *
     * 为什么保留 registerConfigPanel 而不直接改它的签名：那是公开 API，
     * 已发布的扩展用二进制引用它 —— 加参数会让旧 .dshx 在运行期 NoSuchMethodError。
     */
    fun registerConfigPage(extensionId: String, title: String = "", content: SlotContent) {
        if (ExtensionGate.isLatched()) {
            ExtLog.log("[ext:" + extensionId + "] registerConfigPage 被熔断拦截，未注册")
            return
        }
        panels[extensionId] = ConfigPanel(extensionId, title, content, fullPage = true)
        // 同时注册成通用页面：扩展可以自己 navigate(configPageId(id))，
        // 宿主点卡片「配置」时也走同一条路由 —— 两边渲染的是同一个 composable，
        // 不会出现「从卡片进来和从扩展自己进来长得不一样」。
        registerPage(extensionId, Page(id = configPageId(extensionId), title = title, content = content))
        ExtLog.info("[" + extensionId + "] 已注册整页配置")
    }

    /**
     * 整页配置页的固定 id。
     *
     * 用 "config:" 前缀而不是让扩展自己起名：宿主点「配置」时必须能算出目标路由，
     * 而这个约定只有一处定义才不会两边写歪。
     */
    fun configPageId(extensionId: String): String = "config:" + extensionId

    /** 取某个扩展的配置面板（没有则 null = 卡片上显示空态）。熔断返回 null。 */
    fun configPanel(extensionId: String): ConfigPanel? =
        if (ExtensionGate.isLatched()) null else panels[extensionId]

    /**
     * 这个扩展当前**独占**了哪些界面面。
     *
     * 存在的唯一理由是「让冲突可见」：外壳与整屏都是 last-wins，输的那一方完全没有运行时
     * 信号，用户只会看到「我装了两个，只有一个生效」。把这句摆进扩展自己的配置面板，
     * 用户和扩展作者都能一眼看到它此刻在占什么，而不必去翻 logcat。
     */
    fun ownedSurfaces(extensionId: String): List<SurfaceClaim> {
        if (ExtensionGate.isLatched()) return emptyList()
        val out = ArrayList<SurfaceClaim>()
        if (shells.lastOrNull()?.extensionId == extensionId) {
            out.add(SurfaceClaim(SurfaceKind.SHELL, ""))
        }
        for ((screenId, list) in overrides) {
            if (list.lastOrNull()?.extensionId == extensionId) {
                out.add(SurfaceClaim(SurfaceKind.SCREEN, screenId))
            }
        }
        return out
    }

    /** 拦截主题色板。 */
    fun interceptPalette(extensionId: String, transform: (ColorScheme) -> ColorScheme) {
        if (ExtensionGate.isLatched()) return
        palette.add(extensionId to transform)
    }

    /** 取某个槽位的全部内容（按注册顺序）。熔断返回空。 */
    fun slotEntries(slot: String): List<SlotEntry> =
        if (ExtensionGate.isLatched()) emptyList() else (slots[slot]?.toList() ?: emptyList())

    /**
     * 该界面是否被接管（返回**最后**注册的接管者，与 [overrideScreen] 的 last-wins 一致）。
     *
     * 判据必须与写入端用同一个方向：读写两端各取一头（原来写端 first-wins、这里 firstOrNull
     * 恰好一致，但那只是巧合）就会变成「注册了 A 却渲染了 B」这种没法复现的错乱。
     */
    fun screenOverride(screenId: String): ScreenOverride? =
        if (ExtensionGate.isLatched()) null else overrides[screenId]?.lastOrNull()

    /** 当前生效的外壳（没有则 null = 用宿主默认外壳）。 */
    fun shellOverride(): ShellOverride? =
        if (ExtensionGate.isLatched()) null else shells.lastOrNull()

    /** 依次过一遍色板拦截器。 */
    fun applyPalette(base: ColorScheme): ColorScheme {
        if (ExtensionGate.isLatched()) return base
        var out = base
        for ((id, transform) in palette) {
            out = runCatching { transform(out) }.getOrElse {
                ExtLog.log("[ext:" + id + "] 色板拦截抛异常（已跳过）")
                out
            }
        }
        return out
    }

    /** 撤掉某个扩展注册的全部界面内容（槽位 / 整屏 / 外壳 / 色板 / 配置面板）。 */
    fun unregisterAll(extensionId: String) {
        settingItems.removeIf { it.ownerId == extensionId }
        pages.removeIf { it.ownerId == extensionId }
        for (list in slots.values) list.removeIf { it.extensionId == extensionId }
        for (list in overrides.values) list.removeIf { it.extensionId == extensionId }
        shells.removeIf { it.extensionId == extensionId }
        palette.removeIf { it.first == extensionId }
        // 面板必须一起撤：它的 content 是扩展 dex 里的 lambda，扩展卸载之后这个 lambda
        // 还指着已卸载的类加载器 —— 留着就是一颗定时炸弹（用户再点开配置就 NoClassDefFoundError）。
        panels.remove(extensionId)
    }

    fun clearAll() {
        slots.clear(); overrides.clear(); shells.clear(); palette.clear(); panels.clear()
    }
}

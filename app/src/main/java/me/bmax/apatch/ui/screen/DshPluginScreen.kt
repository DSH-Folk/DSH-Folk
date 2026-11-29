package me.bmax.apatch.ui.screen

import android.app.Activity.RESULT_OK
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Segment
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.DshPluginStoreScreenDestination
import com.ramcosta.composedestinations.generated.destinations.ScriptMarketScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.generated.destinations.ExtensionPageScreenDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.bmax.apatch.R
import me.bmax.apatch.dsh.DshEnv
import me.bmax.apatch.dsh.DshHostPrompt
import me.bmax.apatch.dsh.DshPlugin
import me.bmax.apatch.dsh.DshPluginRepo
import me.bmax.apatch.ui.AppRestart
import me.bmax.apatch.ui.screen.settings.UserscriptAddFab
import me.bmax.apatch.ui.screen.settings.UserscriptsContent
import me.bmax.apatch.ui.screen.settings.rememberUserscriptInstallRequest
import me.bmax.apatch.dsh.DshRuntime
import me.bmax.apatch.dsh.ext.ExtensionMarket
import me.bmax.apatch.ui.component.ExtensionInstallWarningDialog
import me.bmax.apatch.dsh.ext.ExtensionEngine
import me.bmax.apatch.dsh.ext.ExtensionRecord
import me.bmax.apatch.dsh.ext.ExtensionLayout
import me.bmax.apatch.dsh.ext.ExtensionRegistry
import me.bmax.apatch.dsh.ext.ExtensionSafetyGuard
import me.bmax.apatch.dsh.ext.ExtensionUiRegistry
import me.bmax.apatch.ui.component.AddMenuEntry
import me.bmax.apatch.ui.component.AddMenuFab
import me.bmax.apatch.ui.component.DshPluginDetailSheet
import me.bmax.apatch.ui.component.DshPluginProgressDialog
import me.bmax.apatch.ui.component.ModuleLabel
import me.bmax.apatch.ui.component.ScrollableEmptyState
import me.bmax.apatch.ui.component.SearchAppBar
import me.bmax.apatch.ui.component.WallpaperAwareDropdownMenu
import me.bmax.apatch.ui.component.WallpaperAwareDropdownMenuItem
import me.bmax.apatch.ui.viewmodel.DshPluginViewModel
import me.bmax.apatch.util.ui.HomeBottomSpacer
import me.bmax.apatch.util.ui.LocalSnackbarHost
import me.bmax.apatch.res.R as CoreR

/**
 * DSH 插件页（底栏「插件」）。
 *
 * 沿用 FolkPatch 模块页的视觉语言（SearchAppBar + 卡片 + ModuleLabel 小标签 + 右下 FAB），
 * 但内容与逻辑换成 DSH 插件：
 * - 标签从「大小 / 模块 id」换成 **下载量 + 星标**；
 * - 保留 **可更新** 标签；
 * - 右上角进 **插件商店**（dsh-market）；脚本那一组则进 **脚本市场**；
 * - 右下 FAB 是 **本地安装**，两组都有：插件组选一个 `.tgz`，脚本组选一个 `.user.js`。
 */
/**
 * 这一页的两组内容。用户脚本的入口原本挂在「设置 → 功能」右上角，现在收到这里 ——
 * 它和 DSH 插件是同一件事的两半（都往容器/页面里塞东西），分成两页反而要用户记住入口在哪。
 */
private const val GROUP_PLUGINS = "plugins"
private const val GROUP_SCRIPTS = "scripts"

/**
 * 第三页：扩展。
 *
 * 它和另外两页不是一回事：插件与脚本装的是「容器里的东西」，扩展会被加载进 **App 自己的
 * 进程**、与宿主同权（root 通道、无障碍、全部文件）。所以这一页的重点是「怎么把它们关掉」，
 * 见 [ExtensionsPane]。
 */
private const val GROUP_EXTENSIONS = "extensions"

/** 「移除」二次确认态自己复位的时间：变红了却忘了再点一下，按钮不该一直停在危险态。 */
private const val ARMED_REVERT_MS = 8_000L

/** 切换器里的一页：[id] 是分组常量，[titleRes] 是菜单与标题栏上的名字。 */
private class PluginPage(val id: String, val titleRes: Int)

/** 三页平级，顺序即菜单顺序 —— 切换器与标题栏都照这一份走，不会再各写一遍 when。 */
private val PLUGIN_PAGES = listOf(
    PluginPage(GROUP_PLUGINS, CoreR.string.dsh_plugins),
    PluginPage(GROUP_SCRIPTS, CoreR.string.dsh_userscripts_title),
    PluginPage(GROUP_EXTENSIONS, CoreR.string.dsh_plugins_extensions),
)

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun DshPluginScreen(navigator: DestinationsNavigator) {
    val viewModel = viewModel<DshPluginViewModel>()
    val snackBarHost = LocalSnackbarHost.current
    // ── 应用更新检查（并入「管理扩展」页）──
    //
    // 为什么放在这里而不是只留在设置里：用户在「管理扩展」页做的事（装插件、装扩展）和
    // 「宿主本身该不该升」是同一个心智模型下的两件事 —— 都是"我这套东西是不是最新的"。
    // 原先更新入口只在设置里，用户装了插件之后不会想到再去设置里点一次。
    //
    // 状态放页级而不是塞进菜单：检查要几秒，结果可能弹对话框，都活在菜单项的生命周期之外。
    var appUpdateChecking by remember { mutableStateOf(false) }
    var appUpdateStatus by remember { mutableStateOf<me.bmax.apatch.util.UpdateChecker.Status?>(null) }
    var showAppUpdateDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val runtimeInstalled = remember { DshEnv.isRuntimeInstalled(context) }

    // 当前显示哪一组；以及脚本那一组的过滤词（与插件那边同样是**过滤**语义，所以共用搜索栏）。
    var group by rememberSaveable { mutableStateOf(GROUP_PLUGINS) }
    var scriptFilter by rememberSaveable { mutableStateOf("") }
    // 扩展页自己的过滤词（与插件页的 viewModel.search 分开：两页的列表来源完全不同，
    // 共用一个词会让「切页之后搜索框里还留着上一页的词、结果却是另一份列表」）
    var extensionFilter by rememberSaveable { mutableStateOf("") }
    // 扩展市场弹层开关（扩展页 ＋ 菜单里那颗）
    // 扩展的链接安装 / 文件安装
    var showExtLinkInstall by remember { mutableStateOf(false) }
    var extLinkInput by remember { mutableStateOf("") }
    var extLinkBusy by remember { mutableStateOf(false) }
    var extLinkError by remember { mutableStateOf("") }
    // 市场装完要让扩展列表重读。列表的事实来源在 ExtensionsPane 内部（磁盘 + prefs，没有可观察流），
    // 所以用一个自增信号从外面捅它一下，而不是把整份列表状态提到页面级。
    // 扩展状态变更后的重启确认。null = 不弹；存扩展名用于文案。
    //
    // 放在这一层（DshPluginScreen）而不是 ExtensionsPane 里：安装入口分散在
    // 文件安装、链接安装、市场安装三处，它们都在本函数作用域内 ——
    // 声明在 ExtensionsPane 里的话，那三处引用不到（编译期 Unresolved reference）。
    var restartPrompt by remember { mutableStateOf<String?>(null) }

    // 右上角电源按钮的二次确认。
    var confirmRestartApp by remember { mutableStateOf(false) }
    var extensionRefresh by remember { mutableStateOf(0) }
    // 扩展检查更新的状态（3.5.0 #1：从「扩展商店页」挪到扩展页顶栏）。
    //
    // 三个分开而不是合成一个 sealed state：界面对它们的用法完全不同 ——
    // checking 控制按钮禁用与转圈、updates 决定哪些卡片显示更新按钮、
    // checkError 决定顶部横幅。合成一个会让每次读取都要解构。
    var checking by remember { mutableStateOf(false) }
    var checkError by remember { mutableStateOf<String?>(null) }
    var updates by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 「隐藏内置」与脚本页那一页共用同一个 pref（两处看的是同一件事）。
    var hideBuiltins by remember { mutableStateOf(DshEnv.userscriptsHideBuiltins(context)) }
    // 脚本那组的安装请求：这一页的顶栏链接图标与右下角 FAB 只发请求，选择器与弹窗仍在
    // 共用的 UserscriptsContent 里（两处宿主不会各写一套安装逻辑）。
    val scriptInstall = rememberUserscriptInstallRequest()

    // 右上角那颗「切换页面」的菜单是否展开
    var groupMenu by remember { mutableStateOf(false) }
    // 「从链接安装」弹窗：入口从插件商店搬到了插件页的 ＋ 里（商店那边只留列表与详情）。
    var showLinkInstall by remember { mutableStateOf(false) }
    var linkInput by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf(false) }

    LaunchedEffect(runtimeInstalled) {
        if (runtimeInstalled && viewModel.plugins.isEmpty()) viewModel.refresh()
    }

    // 本地安装：容器内只看得到 rootfs 内的路径，所以先把用户选的 .tgz 落到
    // /root/.dsh/incoming，再把容器绝对路径交给 dsh plugin add
    val pickTarball = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        scope.launch {
            val guest = withContext(Dispatchers.IO) { DshPluginRepo.stageTarball(context, uri) }
            if (guest == null) {
                snackBarHost.showSnackbar(context.getString(CoreR.string.dsh_plugin_local_read_failed))
                return@launch
            }
            viewModel.installLocal(guest)
        }
    }

    // 安装前的风险确认。
    //
    // 三个入口（文件 / 链接 / 市场）都先经过这里：扩展与宿主同进程同权限，
    // 能读通知、调摄像头、跑 root 命令、往容器装脚本。用户必须在**动手之前**
    // 看到它声明了什么能力，而不是装完才看到。
    //
    // pendingExtInstall 保存"待确认的安装动作"——弹窗点确认后才真正执行。
    var pendingExtInstall by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingExtName by remember { mutableStateOf<String?>(null) }
    var pendingExtCaps by remember { mutableStateOf<List<String>>(emptyList()) }

    // 扩展包选择器：与插件的 pickTarball 同构，只是走 ExtensionMarket.installFromFile。
    val pickExtZip = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        scope.launch {
        // 先只读 manifest：用户要在动手之前看到它声明了什么能力。
        // 预览不落盘（见 ExtensionMarket.previewFromFile），确认后才真装。
        val preview = ExtensionMarket.previewFromFile(context, uri)
        preview.fold(
            onSuccess = { mf ->
                pendingExtName = mf.name
                pendingExtCaps = mf.declaredCaps
                pendingExtInstall = {
                    scope.launch {
                        val r = ExtensionMarket.installFromFile(context, uri)
                        r.fold(
                            onSuccess = {
                                snackBarHost.showSnackbar(
                                    context.getString(CoreR.string.dsh_ext_installed_ok, it.name),
                                )
                                // 刚装进来的扩展还没被加载过（不在启动快照里），必须重启才跑得起来。
                                ExtensionEngine.markSessionMutated(it.id)
                                restartPrompt = it.name
                                extensionRefresh++
                            },
                            onFailure = { e ->
                                snackBarHost.showSnackbar(e.message ?: e.javaClass.simpleName)
                            },
                        )
                    }
                }
            },
            onFailure = { e ->
                snackBarHost.showSnackbar(e.message ?: e.javaClass.simpleName)
            },
        )
        }
    }

    // 扩展市场：放在**页面级**而不是 ExtensionsPane 里 —— 它装完要让列表重读，
    // 而列表的事实来源在 ExtensionsPane 内部，所以靠 extensionRefresh 这个自增信号从外面捅它。
    //
    // ## 必须包在 Dialog 里
    //
    // 它现在是**整页**（Scaffold + TopAppBar），而这里与主 Scaffold 是**并列**关系。
    // 两个 Scaffold 并列在同一个父布局里会互相抢高度：主 Scaffold 已经吃掉全部，
    // 后一个拿不到任何空间 → 画不出来 → 用户看到的是「点商店按钮没反应」。
    //
    // 用 Dialog 把它提到**独立窗口**，尺寸由窗口决定而不是由父布局分配，
    // 这样它才能真正铺满整屏。usePlatformDefaultWidth = false 是必须的：
    // 默认 Dialog 会留一圈边距、宽度受限，那正是"看起来像半窗"的另一半原因。
    // 从链接安装扩展
    // 安装风险确认弹窗。
    //
    // 放在所有安装入口之前渲染：pendingExtInstall 不为空就说明有动作在等确认。
    // 确认后才真正执行那个动作 —— 用户点「取消」时什么都不发生，
    // 已经下载到临时目录的预览包也已经随 preview 的 finally 清掉了。
    pendingExtInstall?.let { action ->
        ExtensionInstallWarningDialog(
            extensionName = pendingExtName,
            declaredCaps = pendingExtCaps,
            onConfirm = {
                pendingExtInstall = null
                action()
            },
            onDismiss = {
                pendingExtInstall = null
                pendingExtName = null
                pendingExtCaps = emptyList()
            },
        )
    }

    if (showExtLinkInstall) {
        AlertDialog(
            onDismissRequest = { if (!extLinkBusy) showExtLinkInstall = false },
            title = { Text(stringResource(CoreR.string.dsh_ext_install_link)) },
            text = {
                Column {
                    Text(
                        stringResource(CoreR.string.dsh_ext_install_link_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = extLinkInput,
                        onValueChange = { extLinkInput = it; extLinkError = "" },
                        singleLine = true,
                        isError = extLinkError.isNotEmpty(),
                        enabled = !extLinkBusy,
                        placeholder = { Text("https://…/extension.zip") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (extLinkError.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            extLinkError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !extLinkBusy && extLinkInput.isNotBlank(),
                    onClick = {
                        extLinkBusy = true
                        extLinkError = ""
                        val target = extLinkInput.trim()
                        scope.launch {
                            // 先只拉 manifest 做预览：链接可能指向任何东西，
                            // 用户要在同意之前看到它声明了什么能力。
                            val preview = ExtensionMarket.previewFromUrl(context, target)
                            extLinkBusy = false
                            preview.fold(
                                onSuccess = { mf ->
                                    showExtLinkInstall = false
                                    extLinkInput = ""
                                    pendingExtName = mf.name
                                    pendingExtCaps = mf.declaredCaps
                                    pendingExtInstall = {
                                        scope.launch {
                                            val r = ExtensionMarket.installFromUrl(context, target)
                                            r.fold(
                                                onSuccess = {
                                                    snackBarHost.showSnackbar(
                                                        context.getString(CoreR.string.dsh_ext_installed_ok, it.name),
                                                    )
                                                    // 刚装进来的扩展还没被加载过（不在启动快照里），必须重启才跑得起来。
                                                    ExtensionEngine.markSessionMutated(it.id)
                                                    restartPrompt = it.name
                                                    extensionRefresh++
                                                },
                                                onFailure = { e ->
                                                    snackBarHost.showSnackbar(
                                                        e.message ?: e.javaClass.simpleName,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                },
                                onFailure = { e ->
                                    // 失败留在弹窗里而不是用 snackbar：用户要能直接改链接重试，
                                    // 关掉弹窗再找入口是多余的一步。
                                    extLinkError = e.message ?: e.javaClass.simpleName
                                },
                            )
                        }
                    },
                ) { Text(stringResource(CoreR.string.dsh_ext_install_go)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showExtLinkInstall = false },
                    enabled = !extLinkBusy,
                ) { Text(stringResource(R.string.update_channel_cancel)) }
            },
        )
    }


    // 右上角电源按钮的确认框。
    //
    // 与 restartPrompt 分开两个弹窗：那个是"刚做完某个操作，提示你重启"，
    // 这个是"我要主动重启" —— 前者有具体对象（某个扩展），后者没有。
    // 合成一个会让文案在两种场景下都不对劲。
    if (confirmRestartApp) {
        AlertDialog(
            onDismissRequest = { confirmRestartApp = false },
            title = { Text(stringResource(CoreR.string.dsh_ext_restart_title)) },
            text = { Text(stringResource(CoreR.string.dsh_ext_restart_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestartApp = false
                    AppRestart.restart(context)
                }) {
                    Text(stringResource(CoreR.string.dsh_ext_restart_now))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestartApp = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    // 扩展状态变更后的重启确认。
    //
    // 为什么必须问一句而不是静默重启：用户可能刚装完扩展还想看看它的配置页，
    // 也可能一次装了好几个。自动重启会把他的操作打断，而且"App 突然自己关了"
    // 是很吓人的体验。给一个明确的「稍后」出口，让他自己决定什么时候重启。
    restartPrompt?.let { name ->
        AlertDialog(
            onDismissRequest = { restartPrompt = null },
            title = { Text(stringResource(CoreR.string.dsh_ext_restart_title)) },
            text = { Text(stringResource(CoreR.string.dsh_ext_restart_body, name)) },
            confirmButton = {
                TextButton(onClick = {
                    restartPrompt = null
                    // AppRestart 用 exitProcess(0)：正常退出码，不经过 uncaughtException，
                    // 所以不会被崩溃熔断误判成"扩展连续崩溃"。
                    AppRestart.restart(context)
                }) {
                    Text(stringResource(CoreR.string.dsh_ext_restart_now))
                }
            },
            dismissButton = {
                TextButton(onClick = { restartPrompt = null }) {
                    Text(stringResource(CoreR.string.dsh_ext_restart_later))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            SearchAppBar(
                title = {
                    Text(
                        stringResource(
                            when (group) {
                                GROUP_SCRIPTS -> CoreR.string.dsh_userscripts_title
                                // 标题栏用扩展自己的串（与菜单里那行「扩展」同一份文案）：
                                // 菜单是给三页做索引的，标题说的是「你现在在哪一页」，两者分开取。
                                GROUP_EXTENSIONS -> CoreR.string.dsh_ext_title
                                else -> CoreR.string.dsh_plugins
                            }
                        )
                    )
                },
                // 两组的搜索都是「过滤已加载的列表」：插件过滤已装插件，脚本过滤「我装的」。
                // 语义一样才敢共用一个框 —— 换成"去 GreasyFork 搜"就必须分开（那个框在市场那一页上）。
                searchText = when (group) {
                    GROUP_SCRIPTS -> scriptFilter
                    GROUP_EXTENSIONS -> extensionFilter
                    else -> viewModel.search
                },
                onSearchTextChange = {
                    when (group) {
                        GROUP_SCRIPTS -> scriptFilter = it
                        GROUP_EXTENSIONS -> extensionFilter = it
                        else -> viewModel.search = it
                    }
                },
                onClearClick = {
                    when (group) {
                        GROUP_SCRIPTS -> scriptFilter = ""
                        GROUP_EXTENSIONS -> extensionFilter = ""
                        else -> viewModel.search = ""
                    }
                },
                // 三页都给搜索：扩展页按 名称/id/说明/声明能力 过滤（与插件页同一套「过滤已加载列表」语义）。
                searchEnabled = true,
                dropdownContent = {
                    // 「重启应用」只在扩展页出现。
                    //
                    // 为什么只给扩展页：插件页/脚本页的变更不需要重启（插件是容器里的 npm 包，
                    // 脚本是运行期注入的），给它们也放一颗只会让用户以为"什么都要重启"，
                    // 反而把真正需要重启的那个场景淹掉。
                    //
                    // 为什么还要这颗按钮：扩展的启停/装卸要重启才生效，而"待重启"标签只是
                    // 提示。用户看完提示后需要一个**立刻能按**的出口 —— 否则他得自己去
                    // 最近任务里划掉 App 再打开，那是普通用户想不到的操作。
                    if (group == GROUP_EXTENSIONS) {
                        IconButton(onClick = { confirmRestartApp = true }) {
                            Icon(
                                Icons.Outlined.PowerSettingsNew,
                                contentDescription = stringResource(CoreR.string.dsh_ext_restart_now),
                            )
                        }
                        //
                        // 「检查更新」：3.5.0 #1 从「扩展商店页」挪到这里。
                        //
                        // 检查在顶栏、更新按钮在卡片上 —— 分工的理由：
                        // 「查」是一次网络请求，属于页面级动作（一次查全部）；
                        // 「更新」是针对某一条的下载安装，属于卡片级动作。
                        // 把两者都放顶栏就得先选扩展，多一步；都放卡片就得每张卡各发一次请求。
                        //
                        IconButton(
                            enabled = !checking,
                            onClick = {
                                checking = true
                                // 这里在 DshPluginScreen 作用域内，checkError 是本层持有的状态
                                // （不是 ExtensionsPane 的参数），所以直接赋值。
                                checkError = null
                                scope.launch {
                                    //
                                    // 用 checkUpdates 而不是 fetchIndex：一次请求同时拿到
                                    // 「目录」与「哪几条可更新」，省一次网络往返。
                                    //
                                    // 失败时**必须**把错误显示出来，不能当成"都是最新"——
                                    // 那会让用户以为扩展生态停更了，而实际是自己网络不通。
                                    //
                                    me.bmax.apatch.dsh.ext.ExtensionMarket
                                        .checkUpdates(context)
                                        .fold(
                                            onSuccess = { report ->
                                                updates = report.updates
                                                    .associate { it.entry.id to it.entry.version }
                                                checkError = null
                                                if (updates.isEmpty()) {
                                                    snackBarHost.showSnackbar(
                                                        context.getString(
                                                            CoreR.string.dsh_ext_all_up_to_date,
                                                        ),
                                                    )
                                                }
                                            },
                                            onFailure = { e ->
                                                updates = emptyMap()
                                                checkError = e.message ?: e.javaClass.simpleName
                                            },
                                        )
                                    checking = false
                                }
                            },
                        ) {
                            if (checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    Icons.Outlined.SystemUpdate,
                                    contentDescription = stringResource(
                                        CoreR.string.dsh_ext_check_updates,
                                    ),
                                )
                            }
                        }
                    }
                    //
                    // 上面那组（扩展页专属）的两颗按钮，顺序即优先级：
                    //  - 电源按钮在最前：看完「待重启」标签后要立刻能按，是最需要的出口。
                    //  - 「检查更新」在后：低频动作，且结果会显示在列表里。
                    //
                    // 刷新只对插件那组有意义；脚本那组的「重读列表」在安装/删除后自己会做。
                    if (group == GROUP_PLUGINS) {
                        IconButton(onClick = { viewModel.refresh() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                        }
                    }
                    // 检查**应用本体**的更新（与上面那颗只管"重读插件列表"的刷新不同）。
                    //
                    // 三页都显示：宿主版本与当前在哪一页无关，把它藏进某一组里等于让用户在
                    // 另外两组时找不到。放在最前，与"刷新列表"相邻但语义不同，所以用不同图标
                    // （SystemUpdate vs Refresh）并且在提示文案里说清是"应用更新"。
                    IconButton(
                        enabled = !appUpdateChecking,
                        onClick = {
                            if (appUpdateChecking) return@IconButton
                            appUpdateChecking = true
                            scope.launch {
                                // 通道从持久化读，不在这里猜：Alpha/Beta/Stable 决定能看到哪些版本
                                val st = me.bmax.apatch.util.UpdateChecker.checkManually(
                                    channel = me.bmax.apatch.util.UpdateChannel.read(context),
                                )
                                appUpdateChecking = false
                                appUpdateStatus = st
                                when {
                                    // 查不到与"已是最新"必须分开说 —— 前者是失败，后者是结论。
                                    // 混成一句"已是最新"就是拿错误结论骗用户（UpdateChecker 的
                                    // KDoc 里记着这个坑）。
                                    st.failure != null ->
                                        snackBarHost.showSnackbar(
                                            context.getString(CoreR.string.dsh_plugins_update_check_failed),
                                        )
                                    st.hasUpdate -> showAppUpdateDialog = true
                                    else -> snackBarHost.showSnackbar(
                                        context.getString(CoreR.string.dsh_plugins_update_up_to_date),
                                    )
                                }
                            }
                        },
                    ) {
                        if (appUpdateChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                Icons.Outlined.SystemUpdate,
                                contentDescription = stringResource(CoreR.string.dsh_plugins_check_app_update),
                            )
                        }
                    }
                    // 隐藏内置脚本：只作用于脚本组那份列表（hideBuiltins 传给 UserscriptsContent），
                    // 所以也只在脚本组显示 —— 在别的组里按了没有可见变化，那是按钮失灵的样子。
                    // 图标说「按下去会发生什么」：正在显示内置 → 给「隐藏」的眼睛；已经隐藏 → 给睁开的眼睛。
                    if (group == GROUP_SCRIPTS) {
                        IconButton(onClick = {
                            val next = !hideBuiltins
                            hideBuiltins = next
                            DshEnv.setUserscriptsHideBuiltins(context, next)
                        }) {
                            Icon(
                                if (hideBuiltins) Icons.Outlined.Visibility
                                else Icons.Outlined.VisibilityOff,
                                contentDescription = stringResource(
                                    if (hideBuiltins) CoreR.string.dsh_userscripts_show_builtin
                                    else CoreR.string.dsh_userscripts_hide_builtin
                                ),
                            )
                        }
                    }
                    // 页面切换器：原先底下那排 FilterChip 撤了，收进这颗按钮（用户：「右上角增加一个
                    // 按钮（原来的商店入口处）供切换」）。三页平级，所以菜单里列出三页并标出当前页。
                    IconButton(onClick = { groupMenu = true }) {
                        Icon(
                            Icons.Filled.Segment,
                            contentDescription = stringResource(CoreR.string.dsh_plugins_switch),
                        )
                    }
                    WallpaperAwareDropdownMenu(
                        expanded = groupMenu,
                        onDismissRequest = { groupMenu = false },
                    ) {
                        for (page in PLUGIN_PAGES) {
                            WallpaperAwareDropdownMenuItem(
                                text = { Text(stringResource(page.titleRes)) },
                                onClick = {
                                    group = page.id
                                    groupMenu = false
                                },
                                leadingIcon = {
                                    // 当前页打勾（而不是换颜色）：菜单收起后三行长得一样，
                                    // 勾一眼能看出「现在在哪一页」
                                    if (page.id == group) {
                                        Icon(Icons.Filled.Check, contentDescription = null)
                                    } else {
                                        Spacer(Modifier.size(24.dp))
                                    }
                                },
                            )
                        }
                    }
                    // 顶栏不再有商店入口：三页的商店与安装都收进了右下角那个 ＋（见 [AddMenuFab]）。
                    // 用户要撤掉的正是「右上角那个商店入口」—— 顶栏再留一份就是同一件事的第二个说法。
                },
            )
        },
        floatingActionButton = {
            // 三页共用一个「＋ 环绕菜单」（[AddMenuFab]）：
            //   - 插件页 → 链接 + 文件 + 商店（链接安装这一颗是从插件商店搬过来的）；
            //   - 脚本页 → 链接 + 文件 + 商店（[UserscriptAddFab] 把三个动作交给同一份实现）；
            //   - 扩展页 → 没有 App 内的安装入口（装法是把目录放进 files/extensions/），不画。
            when (group) {
                GROUP_SCRIPTS -> {
                    // 正文（UserscriptsContent）只在运行时已装时组合；没装时这一组的界面是「需要先装
                    // 运行时」，脚本装了也无处可跑。所以这一格干脆不画，而不是画一个点了没反应的 ＋
                    // （旧写法就是这样：按钮在，点了什么也不会发生）。
                    if (runtimeInstalled) {
                        UserscriptAddFab(
                            installRequest = scriptInstall,
                            onOpenMarket = { navigator.navigate(ScriptMarketScreenDestination(initialQuery = "")) { launchSingleTop = true } },
                        )
                    }
                }
                // 扩展页的 ＋ 只有「装」这一个语义。
                //
                // **顺序与插件页 / 脚本页一致**：链接 → 文件 → 商店。
                // 曾经这里是「商店 → 链接 → 文件」，三页三种排法 —— 同一个 ＋ 按钮，
                // 用户点开的菜单项位置却各不相同，只能每次重新找。统一的依据是
                // 「本地优先」：用户手上的包（链接 / 文件）是他已经知道要装的东西，
                // 商店是"还没决定装什么"时才去逛的地方，放最后。
                GROUP_EXTENSIONS -> AddMenuFab(
                    listOf(
                        AddMenuEntry(
                            icon = Icons.Outlined.Link,
                            labelRes = CoreR.string.dsh_ext_install_link,
                            onClick = { showExtLinkInstall = true },
                        ),
                        AddMenuEntry(
                            icon = Icons.Outlined.FolderOpen,
                            labelRes = CoreR.string.dsh_ext_install_file,
                            onClick = {
                                pickExtZip.launch(
                                    Intent(Intent.ACTION_GET_CONTENT).apply {
                                        // 扩展包是 zip；限制 MIME 让选择器直接停在压缩包上，
                                        // 而不是让用户在几百个文件里找。
                                        type = "application/zip"
                                        addCategory(Intent.CATEGORY_OPENABLE)
                                    },
                                )
                            },
                        ),
                        //
                        // 「扩展商店」入口在 3.5.0 移除了（#1）。
                        //
                        // 原因：它是一整个独立的全屏页面（ExtensionMarketSheet），
                        // 而用户真正要做的事只有两件 —— 「装一个新的」和「更新已有的」。
                        // 前者链接/文件两个入口已经覆盖（本地优先），后者现在直接在
                        // 扩展页顶栏「检查更新」里做。多一个只能"逛"的页面，
                        // 结果是用户每次都要先想"我该去哪一页"。
                        //
                        // 注意：`showMarket` 的 state 与 ExtensionMarketSheet 的渲染
                        // 也一并删掉了 —— 留着不用的 state 会让下一个人以为还有入口。
                    ),
                )
                GROUP_PLUGINS -> AddMenuFab(
                    listOf(
                        AddMenuEntry(
                            icon = Icons.Outlined.Link,
                            labelRes = CoreR.string.dsh_plugin_install_link,
                            onClick = { showLinkInstall = true },
                        ),
                        AddMenuEntry(
                            icon = Icons.Outlined.FolderOpen,
                            labelRes = CoreR.string.dsh_local_install,
                            onClick = {
                                pickTarball.launch(
                                    Intent(Intent.ACTION_GET_CONTENT).apply {
                                        type = "*/*"
                                        addCategory(Intent.CATEGORY_OPENABLE)
                                    }
                                )
                            },
                        ),
                        AddMenuEntry(
                            icon = Icons.Outlined.Storefront,
                            labelRes = CoreR.string.dsh_plugin_store,
                            onClick = { navigator.navigate(DshPluginStoreScreenDestination) { launchSingleTop = true } },
                        ),
                    )
                )
                else -> Unit
            }
        },
        // 内容延伸到透明的小白条下方（见 docs：edge-to-edge 页面约定）。
        // 底部安全区由各页面自己补回，避免最后一项被手势条压住。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding_raw ->
        // contentWindowInsets 归零之后，Scaffold 不再替我们让开手势条。这里把底部
        // 安全区加回 innerPadding：各页面已有的 padding(innerPadding) 于是自动带上它，
        // 内部滚动容器一行都不用改。
        val innerPadding = PaddingValues(
            start = innerPadding_raw.calculateStartPadding(LocalLayoutDirection.current),
            top = innerPadding_raw.calculateTopPadding(),
            end = innerPadding_raw.calculateEndPadding(LocalLayoutDirection.current),
            // contentWindowInsets 归零后 Scaffold 不再让开手势条，这里把底部安全区补回来。
            bottom = innerPadding_raw.calculateBottomPadding() + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        )
        // 扩展页不看运行时：扩展跑在 App 自己的进程里，与容器毫无关系。没装运行时的用户
        // 同样要能进这一页 —— 尤其是某个扩展把 App 弄崩之后，这里是他唯一能把它关掉的地方。
        if (!runtimeInstalled && group != GROUP_EXTENSIONS) {
            DshRuntimeNeeded(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                onGoHome = { navigator.popBackStack() },
            )
        } else {
            Column(Modifier.fillMaxSize().padding(innerPadding)) {
                // 切换器在顶栏（原来那排 FilterChip 撤了），所以这里直接按当前页铺内容。
                when (group) {
                    // 用户脚本：与「设置 → 用户脚本」那一页**同一份正文**（UserscriptsContent）。
                    // 入口搬过来之后两处各留一份实现，很快就会各长各的 —— 那正是"对齐 UI"要防的事。
                    GROUP_SCRIPTS -> UserscriptsContent(
                        modifier = Modifier.weight(1f),
                        filter = scriptFilter,
                        hideBuiltins = hideBuiltins,
                        installRequest = scriptInstall,
                        // 没记来源的那条：更新去市场按名字找一遍
                        onOpenMarket = { navigator.navigate(ScriptMarketScreenDestination(initialQuery = it)) { launchSingleTop = true } },
                    )
                    // 扩展页：真实列表 + 安全模式横幅（见 [ExtensionsPane]）。
                    GROUP_EXTENSIONS -> ExtensionsPane(
                        modifier = Modifier.weight(1f),
                        snackBarHost = snackBarHost,
                        navigator = navigator,
                        filter = extensionFilter,
                        externalRefresh = extensionRefresh,
                        onRequestRestart = { name -> restartPrompt = name },
                        updates = updates,
                        checking = checking,
                        checkError = checkError,
                        onClearCheckError = { checkError = null },
                        onDropUpdate = { id -> updates = updates - id },
                    )
                    else -> DshPluginList(
                        // 外层 Column 已经吃掉 scaffold 的 inset，这里不能再吃一遍
                        innerPadding = PaddingValues(0.dp),
                        viewModel = viewModel,
                        snackBarHost = snackBarHost,
                    )
                }
            }
        }
    }

    // 应用更新对话框。挂在这一页而不是复用设置页那个 —— 两者状态各自独立，
    // 共用一份状态会让"在设置里检查完、切到插件页又弹一次"。
    //
    // 「更新」这一下的去向照设置页：应用内更新走 AppUpdater（UpdateDialog 自己处理），
    // 拿不到可直装的包时退回浏览器 —— 这条分支在 UpdateDialog 内部。
    if (showAppUpdateDialog) {
        me.bmax.apatch.ui.component.UpdateDialog(
            onDismiss = { showAppUpdateDialog = false },
            onUpdate = {
                showAppUpdateDialog = false
                me.bmax.apatch.util.UpdateChecker.openUpdateUrl(context)
            },
            status = appUpdateStatus,
        )
    }

    // 「从链接安装」（插件页的 ＋ 里那一颗）：与脚本那套一样，粘 owner/name 或仓库地址即可。
    // 这段弹窗原来在插件商店页，用户要求把入口从商店移到 ＋ 下面，于是整段搬过来。
    if (showLinkInstall) {
        AlertDialog(
            onDismissRequest = { showLinkInstall = false },
            title = { Text(stringResource(CoreR.string.dsh_plugin_install_link)) },
            text = {
                Column {
                    Text(stringResource(CoreR.string.dsh_plugin_install_link_desc))
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = linkInput,
                        onValueChange = { linkInput = it; linkError = false },
                        singleLine = true,
                        isError = linkError,
                        placeholder = { Text("owner/name") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (linkError) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(CoreR.string.dsh_plugin_install_link_invalid),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // 归一化受「GitHub 插件镜像」开关约束：install() 内部会走 installGitSpec
                    val spec = DshPluginRepo.normalizeInstallSpec(linkInput)
                    if (spec == null) {
                        linkError = true
                    } else {
                        showLinkInstall = false
                        linkInput = ""
                        viewModel.install(spec)
                    }
                }) { Text(stringResource(CoreR.string.dsh_plugin_install_action)) }
            },
            dismissButton = {
                TextButton(onClick = { showLinkInstall = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    // 安装/卸载进度：pnpm 可能跑几分钟，不能只在结束后弹一条 snackbar
    PluginProgressHost(viewModel)
}

/**
 * 安装进度对话框的宿主（商店页与已安装页共用）。
 *
 * 运行中、或运行完但日志还没被关掉时都显示 —— 失败日志必须能被留住阅读，
 * 而不是一闪而过。
 */
@Composable
internal fun PluginProgressHost(viewModel: DshPluginViewModel) {
    val clipboard = LocalClipboardManager.current

    // 构建脚本放行确认。摆在进度对话框之前：它是对刚失败那次安装的处置，
    // 用户该先看到「要不要放行」，而不是先关掉日志再自己想起来重装。
    viewModel.buildApproval?.let { ask ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissBuildApproval() },
            title = { Text(stringResource(CoreR.string.dsh_plugin_allow_builds_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(CoreR.string.dsh_plugin_allow_builds_text, ask.target),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    for (p in ask.packages) {
                        Text(
                            text = "• $p",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(CoreR.string.dsh_plugin_allow_builds_warn),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.approveBuilds() }) {
                    Text(stringResource(CoreR.string.dsh_plugin_allow_builds_go))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissBuildApproval() }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    // 「隐藏窗口」只是把对话框收起来，操作还在跑 —— 不能因为收起来就把它当成结束
    val visible = (viewModel.installing || viewModel.installLog.isNotEmpty()) && !viewModel.progressHidden
    if (!visible) return
    DshPluginProgressDialog(
        target = viewModel.installTarget,
        lines = viewModel.installLog,
        running = viewModel.installing,
        failed = viewModel.installFailed,
        // 停止是用户的意图：只有操作真的结束之后才按「已停止」显示
        stopped = viewModel.installStopped && !viewModel.installing,
        // 点了停止但容器还没收尾：标题给「正在停止…」，让点击立刻有反馈
        stopping = viewModel.installStopped && viewModel.installing,
        actionKind = viewModel.installActionKind,
        onStop = { viewModel.stopInstall() },
        onHide = { viewModel.hideProgress() },
        onDismiss = { viewModel.dismissInstallLog() },
        onCopy = { clipboard.setText(AnnotatedString(it)) },
        onRestart = {
            viewModel.clearNeedsRestart()
            DshRuntime.restart()
        },
        // 装全局 CLI 那类操作不动插件树，别提示「重启后生效」。
        // needsRestart 由 run() 在成功时按操作类型置位。
        needsRestart = viewModel.needsRestart,
    )
}

/**
 * 运行时未安装时的引导卡（已安装页与商店页共用）。
 *
 * 插件与商店都依赖容器里的 dsh：未装运行时既查不到已装插件，也不该发网络请求。
 */
@Composable
internal fun DshRuntimeNeeded(
    modifier: Modifier = Modifier,
    onGoHome: () -> Unit,
) {
    // 可滚动：否则底栏自动隐藏后无法下拉唤回（见 ScrollableEmptyState）
    ScrollableEmptyState(modifier) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(CoreR.string.dsh_plugin_needs_runtime),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onGoHome) {
                Text(stringResource(CoreR.string.dsh_plugin_go_home))
            }
        }
    }
}

@Composable
private fun DshPluginList(
    innerPadding: PaddingValues,
    viewModel: DshPluginViewModel,
    snackBarHost: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val list = viewModel.filtered
    val builtInVisible = viewModel.search.isBlank() ||
        context.getString(CoreR.string.dsh_host_plugin_name).contains(viewModel.search, ignoreCase = true)
    // 只存 id，实体每次从列表取：装/卸/切换之后列表会刷新，
    // 存快照的话详情面板里的开关会停在打开那一刻的状态（与商店页同一纪律）
    var detailId by remember { mutableStateOf<String?>(null) }
    val detail = detailId?.let { id ->
        viewModel.plugins.firstOrNull { (it.pkg.ifEmpty { it.id }) == id }
    }

    // 「移除」的二次确认态：存的是列表键，同一时刻最多一项是红的。
    // 第一下只变红，第二下才真的卸载；点别处、8 秒不动、列表刷新都会复位。
    var pendingUninstall by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(pendingUninstall) {
        if (pendingUninstall != null) {
            delay(ARMED_REVERT_MS)
            pendingUninstall = null
        }
    }
    // 搜索变了、列表重载了，之前那颗红按钮对应的项可能已经不在列表里：复位，免得指向幽灵
    LaunchedEffect(viewModel.search, list) { pendingUninstall = null }
    // 滚动也算「点别处」：滚走了还留着红按钮没有意义
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) pendingUninstall = null
    }
    // 「为什么这次点击没生效」这类一次性提示（例如运行中又点了别的动作）
    LaunchedEffect(viewModel.transientMessage) {
        viewModel.transientMessage?.let {
            viewModel.consumeTransientMessage()
            snackBarHost.showSnackbar(it)
        }
    }

    detail?.let { p ->
        DshPluginDetailSheet(
            plugin = p,
            onDismiss = { detailId = null; pendingUninstall = null },
            // 用 addSpec 而不是 pkg：目录里 23 条没有 npm 包名的条目，pkg 是空串，
            // 走 addSpec 才会取到 github:owner/name。商店页一直用的是 addSpec，
            // 详情页这里漏了 —— 同一份数据在两个入口给出不同结果，正是要避免的。
            onInstall = { viewModel.install(p.addSpec, fallbackTgz = p.tarball) },
            onUpdate = { viewModel.update(p.pkg.ifEmpty { p.addSpec }) },
            onUninstall = { viewModel.uninstall(p.pkg) },
            onToggle = { viewModel.setDisabled(p.pkg, !p.disabled) },
            onOpenRepo = { openPluginRepo(context, p) { msg -> scope.launch { snackBarHost.showSnackbar(msg) } } },
        )
    }

    if (list.isEmpty() && !builtInVisible) {
        // 必须可滚动：否则底栏自动隐藏后无法下拉唤回（见 ScrollableEmptyState）
        ScrollableEmptyState(Modifier.padding(innerPadding)) {
            // 三态分开：正在读 / 一个都没装 / 装了但搜索没命中。
            // 合成一条会让搜不到时误报「尚未安装任何插件」。
            val query = viewModel.search
            Text(
                text = when {
                    viewModel.isRefreshing -> stringResource(CoreR.string.dsh_plugin_loading)
                    viewModel.plugins.isNotEmpty() && query.isNotBlank() ->
                        stringResource(CoreR.string.dsh_plugin_no_match, query)
                    else -> stringResource(CoreR.string.dsh_plugin_empty)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            // 点空白处 = 「别处」：被按钮/卡片消费掉的手势不会冒到这里，所以它们照常工作
            .pointerInput(pendingUninstall) {
                detectTapGestures { if (pendingUninstall != null) pendingUninstall = null }
            },
        contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding() + 8.dp,
            start = 16.dp,
            end = 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 刷新失败要看得见：旧实现把失败吞掉，用户只看到「刷新不管用」
        if (viewModel.refreshError.isNotEmpty()) {
            item(key = "refresh-error") {
                Text(
                    text = stringResource(CoreR.string.dsh_plugin_refresh_failed, viewModel.refreshError),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        // 窗口被「隐藏窗口」收起来时，这里就是把它叫回来的入口：
        // 更新还在跑，不能让用户找不到它（以前运行中那颗「关闭」还是禁用的）。
        if (viewModel.installing && viewModel.progressHidden) {
            item(key = "plugin-progress-hidden") {
                TextButton(onClick = { viewModel.showProgress() }) {
                    Text(stringResource(CoreR.string.dsh_plugin_show_progress))
                }
            }
        }
        if (builtInVisible) {
            item(key = "builtin:dsh-folk-host") {
                BuiltInHostPluginItem()
            }
        }
        items(list, key = { it.pkg.ifEmpty { it.id } }) { plugin ->
            val key = plugin.pkg.ifEmpty { plugin.id }
            DshPluginItem(
                plugin = plugin,
                showMoreInfo = viewModel.showMoreInfo,
                onUpdate = {
                    pendingUninstall = null
                    viewModel.update(plugin.pkg)
                },
                uninstallArmed = pendingUninstall == key,
                onUninstallClick = {
                    if (pendingUninstall == key) {
                        // 第二下：确认过了，真的卸载
                        pendingUninstall = null
                        viewModel.uninstall(plugin.pkg)
                    } else {
                        // 第一下：只进入确认态，不发任何命令
                        pendingUninstall = key
                    }
                },
                onToggle = {
                    pendingUninstall = null
                    viewModel.setDisabled(plugin.pkg, !plugin.disabled)
                },
                onOpenDetail = {
                    pendingUninstall = null
                    detailId = key
                },
            )
        }
        item { HomeBottomSpacer() }
    }
}

/**
 * 扩展页正文：已安装扩展列表 + 安全模式横幅。
 *
 * 与插件 / 用户脚本两页最大的不同：扩展不是容器里的东西，它会被加载进**本进程**、与宿主同权。
 * 所以这一页的重点不是「装了哪些」，而是「哪几个开着、怎么把它们关掉」：
 *  - 安全模式横幅固定在最上面、不随列表滚动 —— 熔断之后它就是唯一的出口；
 *  - 启停统一「重启后生效」：开关只写盘，**不**在运行期 unload（否则接管外壳的扩展
 *    会被半路扯掉，用户正看着的界面当场撕裂）；是否弹重启提示由
 *    [ExtensionEngine.toggleNeedsRestart] 判 —— 唯一基准是启动快照；
 *  - 移除沿用插件页那套两段式确认（第一下变红，第二下才真的删目录），且**必须**当场 unload
 *    （文件马上要删，留着实例跑更糟），只有卸掉「本次会话已加载」的扩展才提示重启。
 */
@Composable
private fun ExtensionsPane(
    modifier: Modifier = Modifier,
    snackBarHost: SnackbarHostState,
    /** 打开扩展注册的整页用（宿主预留的通用路由）。 */
    navigator: DestinationsNavigator,
    /** 顶栏搜索框里的词（由插件页统一持有，与脚本页各用各的）。 */
    filter: String = "",
    /** 外部要求重读列表的信号（市场装完一个扩展之后会 +1）。 */
    externalRefresh: Int = 0,
    /**
     * 请求弹出「需要重启」确认（传扩展名）。
     *
     * 用回调而不是把 restartPrompt 的 state 传进来：卸载/启用发生在本函数内部，
     * 而弹窗渲染在外层（DshPluginScreen）。传 state 的话两边都能改，
     * "谁负责关掉弹窗"就说不清了。回调让所有权明确：本层只上报"发生了"，
     * 外层决定要不要弹、什么时候关。
     */
    onRequestRestart: (String) -> Unit = {},
    /**
     * 「id → 可更新到的新版本号」。空 = 没查过或全是最新。
     *
     * 由外层持有：顶栏的「检查更新」按钮写它，这里的横幅与卡片读它。
     * **不能在本函数内 remember** —— 那样按钮写的和这里读的不是同一份。
     */
    updates: Map<String, String> = emptyMap(),
    /** 正在检查更新（顶栏按钮禁用 + 转圈）。由外层持有，理由同 [updates]。 */
    checking: Boolean = false,
    /** 检查失败的原因；null = 没有错误。由外层持有，理由同 [updates]。 */
    checkError: String? = null,
    /** 清掉错误（横幅上的关闭按钮）。 */
    onClearCheckError: () -> Unit = {},
    /** 从 updates 里摘掉一条（更新成功后调用）。 */
    onDropUpdate: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 注册表的事实来源是磁盘（files/extensions/）加 SharedPreferences，没有可观察的数据流。
    // 所以拿自增的 refreshTick 当 remember 的 key：开关 / 移除之后 +1，等于重读一次磁盘。
    var refreshTick by remember { mutableStateOf(0) }
    val allRecords = remember(refreshTick, externalRefresh) {
        ExtensionRegistry.listInstalled(context)
    }
    // 过滤 + 排序：与插件页同一套「过滤已加载列表」语义。排序改成「启用在前、名称升序」——
    // 插件页那套「有更新优先」在这里没有对应概念（扩展没有远端版本可对比）。
    val records = remember(allRecords, filter) {
        val q = filter.trim()
        allRecords
            .filter { rec ->
                q.isEmpty() ||
                    rec.manifest.name.contains(q, ignoreCase = true) ||
                    rec.id.contains(q, ignoreCase = true) ||
                    rec.manifest.description.contains(q, ignoreCase = true) ||
                    rec.manifest.declaredCaps.any { it.contains(q, ignoreCase = true) }
            }
            .sortedWith(
                compareByDescending<ExtensionRecord> { it.enabled }
                    .thenBy { it.manifest.name.lowercase() },
            )
    }
    // 安全模式不进 remember：刚在崩溃页点过「禁用全部扩展」，回到这一页时熔断位已经变了，
    // 缓存住就会显示成「一切正常」，恰好把用户刚做的处置藏起来。
    val safeMode = ExtensionSafetyGuard.isSafeMode(context)
    // 原因优先用本进程熔断时记下的那句；若磁盘上只是有标志文件（比如用户自己建的），
    // 就把那个文件的绝对路径摆出来 —— 至少让他知道该去删哪个文件。
    val safeReason = if (safeMode) {
        ExtensionSafetyGuard.reason.ifEmpty {
            ExtensionSafetyGuard.findKillSwitch(context)?.absolutePath.orEmpty()
        }
    } else {
        ""
    }
    // 「重新启用扩展」的二次确认：它等于允许那些可能把 App 弄崩的代码下次启动时回来。
    var confirmReenable by remember { mutableStateOf(false) }
    // 「这个扩展将获得完整权限」的确认：非空 = 正在为这一项做授权确认。
    // 为什么放在**打开开关**这一刻而不是安装时：当前没有 App 内安装入口（装法是把目录放进
    // files/extensions/），而「开关打开」才是扩展真正获得宿主权限的瞬间。用户从别处拷进来一个
    // 扩展，界面上最该看到这句话的就是这里。
    var trustRecord by remember { mutableStateOf<ExtensionRecord?>(null) }
    // 详情弹层：只存「哪一条」，实体每次从 records 里按 id 取 —— 开关/移除之后列表会重读，
    // 存快照的话弹层里的开关会停在打开那一刻的状态（与插件详情弹层同一纪律）。
    var detailId by remember { mutableStateOf<String?>(null) }
    val detailRecord = records.firstOrNull { it.id == detailId }
        ?: (allRecords.firstOrNull { it.id == detailId })
    // 配置面板：与 detailId 同一套纪律 —— 只存 id，实体每次现取。
    // 面板内容本身**不能**存进状态：它是扩展 dex 里的 lambda，存进 remember 会在扩展
    // 卸载之后继续持有一个指向已卸载类加载器的闭包。
    var configId by remember { mutableStateOf<String?>(null) }
    val configRecord = records.firstOrNull { it.id == configId }
        ?: (allRecords.firstOrNull { it.id == configId })

    //
    // ── 检查更新（3.5.0 #1：从「扩展商店页」挪到扩展页顶栏）──
    //
    // 快照存的是「id → 可更新到的新版本号」。空 = 没查过或全是最新。
    //
    // 为什么不存 MarketUpdate 整个对象：卡片只需要「有没有新版本 + 是多少」，
    // 而 MarketUpdate 里带完整 MarketEntry（描述、sha256、大小…），
    // 存进状态会让整份目录常驻内存，且列表重读后还要跟它同步。
    //
    // updates / checking / checkError 由外层（DshPluginScreen）持有并传入 —— 见函数签名。
    //
    // **为什么必须是同一个实例**：顶栏的「检查更新」按钮在外层 actions 里，
    // 而横幅与卡片的更新按钮在这里渲染。两边各 remember 一份的话，
    // 按钮把结果写进外层那份，这里读的永远是空 —— 表现为
    // 「点了没反应、更新按钮永不出现、失败也不报」，且**不崩、不报错**。
    // 这是 v3.5.0 第一版真实踩到的 bug（终审才发现）。
    // 正在更新哪一条（同一时刻只允许一条：安装是重 IO，并发几条只会互相拖慢，
    // 且用户看不出进度是哪条的）。
    var updatingId by remember { mutableStateOf<String?>(null) }

    // 「移除」的二次确认态：存扩展 id，同一时刻最多一项是红的。
    // 范式与下方插件列表的 pendingUninstall 完全一致（第一下只变红、第二下才执行，
    // 点别处 / 8 秒 / 滚动 / 列表重读都会复位）。同一页里两种「移除」手感不同是最糟的。
    var pendingUninstall by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(pendingUninstall) {
        if (pendingUninstall != null) {
            delay(ARMED_REVERT_MS)
            pendingUninstall = null
        }
    }
    // 列表重读（启用 / 停用 / 移除）之后，那颗红按钮对应的项可能已经不在了：复位，免得指向幽灵
    LaunchedEffect(refreshTick) { pendingUninstall = null }
    // 滚动也算「点别处」：滚走了还留着红按钮没有意义
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) pendingUninstall = null
    }

    Column(modifier.fillMaxSize()) {
        // 扩展页顶部槽位。这是扩展系统里第一处真正被宿主渲染的槽位 ——
        // 以前 slotEntries 只有注册、没有渲染点，所以「能插内容」这件事在代码层面并不成立。
        // 渲染放在安全模式横幅之前：扩展内容属于「页面内容」，不该盖在熔断横幅上面
        // （熔断时 slotEntries 本身也会返回空）。
        ExtensionSlotHost(
            slot = ExtensionUiRegistry.Slot.EXTENSIONS_PAGE_TOP,
            modifier = Modifier.fillMaxWidth(),
        )
        if (safeMode) {
            ExtensionSafeModeBanner(
                reason = safeReason,
                onReenable = { confirmReenable = true },
            )
        }
        //
        // 检查更新失败时的横幅。
        //
        // 为什么不用 snackbar：这条信息要**持续可见** —— 用户可能正在滚动找那个要更新的
        // 扩展，snackbar 几秒就没了，滚走再回来就不知道刚才为什么失败。
        //
        // 为什么必须显示而不是静默：把网络失败当成"都是最新"，用户会以为扩展生态
        // 停更了，而实际是自己网络不通（ExtensionMarket 的 KDoc 里记着这个坑）。
        //
        checkError?.let { err ->
            ExtensionUpdateErrorBanner(
                message = err,
                onRetry = {
                    // 重试 = 把错误清掉并重新走一次检查。
                    // 这里不直接调检查逻辑（那要重复一整段协程），而是让用户
                    // 再点一次顶栏按钮 —— 错误横幅只负责"告诉"，动作仍由顶栏那个入口承担，
                    // 保持"一个动作一个入口"。
                    onClearCheckError()
                },
            )
        }
        if (records.isEmpty()) {
            // 空态分两种：一个都没装（该告诉他怎么装）与搜索没命中（该告诉他换个词）。
            // 混成一句「还没有安装扩展」会让搜过东西的人以为自己的扩展被弄丢了。
            val filteredOut = allRecords.isNotEmpty() && filter.isNotBlank()
            // 必须可滚动：否则底栏自动隐藏后无法下拉唤回（见 ScrollableEmptyState）
            ScrollableEmptyState(Modifier.weight(1f)) {
                Column(
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(
                            if (filteredOut) CoreR.string.dsh_ext_empty_filtered else CoreR.string.dsh_ext_empty,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(
                            if (filteredOut) {
                                CoreR.string.dsh_ext_empty_filtered_hint
                            } else {
                                CoreR.string.dsh_ext_install_hint
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // 点空白处 = 「别处」：被按钮 / 卡片消费掉的手势不会冒到这里，所以它们照常工作
                    .pointerInput(pendingUninstall) {
                        detectTapGestures { if (pendingUninstall != null) pendingUninstall = null }
                    },
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(records, key = { it.id }) { record ->
                    ExtensionItem(
                        record = record,
                        removeArmed = pendingUninstall == record.id,
                        newVersion = updates[record.id],
                        updating = updatingId == record.id,
                        onUpdate = {
                            updatingId = record.id
                            scope.launch {
                                //
                                // 走 ExtensionMarket.install：它内部已含
                                // 镜像回退 + SHA-256 校验 + 解包，与市场页用的是同一条路。
                                // 不在这里另写一份下载逻辑 —— 那样两边的校验强度会漂。
                                //
                                // 目录用 lastIndex()（checkUpdates 刚填过）；
                                // 为空说明用户跳过了检查直接点更新（不可能，按钮只在查到后出现），
                                // 但空目录时**重新拉一次**比抛错好 —— 那是可自愈的状态。
                                //
                                val entries = me.bmax.apatch.dsh.ext.ExtensionMarket
                                    .lastIndex()
                                    .ifEmpty {
                                        me.bmax.apatch.dsh.ext.ExtensionMarket
                                            .fetchIndex()
                                            .getOrElse { emptyList() }
                                    }
                                val entry = entries.firstOrNull { it.id == record.id }
                                if (entry == null) {
                                    snackBarHost.showSnackbar(
                                        context.getString(
                                            CoreR.string.dsh_ext_update_no_entry,
                                        ),
                                    )
                                    updatingId = null
                                    return@launch
                                }
                                me.bmax.apatch.dsh.ext.ExtensionMarket
                                    .install(context, entry)
                                    .fold(
                                        onSuccess = {
                                            // 更新成功：从"可更新"表里摘掉这一条，
                                            // 并重读列表（磁盘上的 manifest 已经变了）。
                                            //
                                            // 不用重新 checkUpdates：那要多发一次网络请求，
                                            // 而"刚装的这个已经是最新"是确定的 ——
                                            // 摘掉它就够了，其余条目的结论不受影响。
                                            onDropUpdate(record.id)
                                            refreshTick++
                                            // 扩展是 dex，宿主启动时才加载 → 必须重启才生效。
                                            onRequestRestart(entry.name)
                                        },
                                        onFailure = { e ->
                                            snackBarHost.showSnackbar(
                                                e.message ?: e.javaClass.simpleName,
                                            )
                                        },
                                    )
                                updatingId = null
                            }
                        },
                        // 判据在 ExtensionEngine 里（启动快照 vs 当前 enabled + 本次会话装/更/卸）。
                        // 放那边是因为它需要的是进程级状态，界面不该自己拼。
                        pendingRestart = ExtensionEngine.needsRestart(record.id, record.enabled),
                        onClick = { detailId = record.id },
                        onConfigClick = {
                            // 点「配置」= 明确的「我要看这一个」，顺手把红色移除态撤掉
                            pendingUninstall = null
                            // 扩展声明了整页配置就跳整页（它自己画顶栏/Tab/滚动），
                            // 否则走宿主套的底部弹层。
                            //
                            // 判据取注册表里的 ConfigPanel.fullPage，而不是在这里猜扩展
                            // "看起来复不复杂" —— 渲染方式由扩展声明，宿主只负责照办。
                            val panel = me.bmax.apatch.dsh.ext.ExtensionUiRegistry.configPanel(record.id)
                            if (panel?.fullPage == true) {
                                navigator.navigate(
                                    ExtensionPageScreenDestination(
                                        pageId = me.bmax.apatch.dsh.ext.ExtensionUiRegistry
                                            .configPageId(record.id),
                                    ),
                                )
                            } else {
                                configId = record.id
                            }
                        },
                        onToggle = { checked ->
                            pendingUninstall = null
                            val appCtx = context.applicationContext
                            // 打开 = 授予完整权限，必须先让用户看懂这件事；关闭是安全方向，直接执行。
                            if (checked) {
                                trustRecord = record
                            } else {
                                ExtensionRegistry.setEnabled(appCtx, record.id, false)
                                // 停用要不要弹「需要重启」，唯一基准是启动快照
                                // （见 ExtensionEngine.toggleNeedsRestart）：
                                //  - 启动时加载过 → 它**此刻还在内存里跑着**，重启才会真的停掉，
                                //    必须提示。不提示等于告诉用户"已经关掉了"，而它其实一直活着。
                                //  - 启动时没加载过（本次会话刚装、还没重启加载）→ 重启前后一模一样，
                                //    不提示，并且撤掉那条「待重启」标记：否则卡片会永远挂着一个
                                //    永远不兑现的提示，用户照着重启一次什么都不会变。
                                if (ExtensionEngine.toggleNeedsRestart(record.id, false)) {
                                    onRequestRestart(record.manifest.name)
                                } else {
                                    ExtensionEngine.clearSessionMutated(record.id)
                                }
                                // **不立即 unload**，只写盘 + 标「待重启」。
                                //
                                // 原来这里会马上 ExtensionEngine.unload：好处是开关与内存状态
                                // 立刻对齐，坏处是——它把「停用」变成了一次运行期拆卸。
                                // 对一个只是插了几个 Hook 的扩展没问题，但对**接管外壳**的
                                // 扩展（极简启动壳）就是灾难：unload 会撤掉它的整棵界面注册，
                                // 用户正看着的启动屏当场被扯掉，露出宿主原来的四 Tab 外壳，
                                // 而他刚才只是想"关掉它试试"。
                                //
                                // 现在启停统一为「重启后生效」：开关立刻反映意愿（已落盘），
                                // 界面上标「待重启」，真正的装卸发生在下次冷启动。
                                // 这样也顺带消掉了"开关显示未启用、行为还在"的困惑 ——
                                // 因为界面上明确写着还没生效。
                                refreshTick++
                            }
                            // 打开的方向不在这里生效：先走信任确认（见下面的信任对话框），
                            // 用户点「我了解」之后才真正 setEnabled。否则一次误触就等于授权。
                        },
                        onRemoveClick = {
                            if (pendingUninstall == record.id) {
                                // 第二下：确认过了。先卸载再删目录 —— 反过来的话 onUnload 跑在
                                // 目录已经消失之后，扩展自己收尾时会踩空。
                                //
                                // 卸载**必须**当场 unload（与"停用"不同）：文件马上要被删掉，
                                // 留着一个指向已删除目录的实例在内存里跑，比撕裂界面更糟 ——
                                // 它的 onUnload 也永远跑不到了。
                                //
                                // 但接管外壳的扩展被卸载时仍会撕裂界面，所以卸完立刻弹重启确认，
                                // 让用户把"界面变了"和"需要重启"关联起来。
                                pendingUninstall = null
                                val appCtx = context.applicationContext
                                // 必须在 unload **之前**问：unload 会把它从内存里摘掉，
                                // 之后再问就永远是"没加载过"（见 ExtensionEngine.wasLoadedInSession）。
                                val wasLoaded = ExtensionEngine.wasLoadedInSession(record.id)
                                ExtensionEngine.unload(appCtx, record.id)
                                ExtensionRegistry.remove(appCtx, record.id)
                                if (wasLoaded) {
                                    // 卸掉的是本次会话真的加载过的扩展：它的代码刚刚被从内存里
                                    // 抽走（界面可能当场变样），必须提示重启，让用户把两件事关联起来。
                                    ExtensionEngine.markSessionMutated(record.id)
                                    onRequestRestart(record.manifest.name)
                                } else {
                                    // 本来就未加载（启动时没加载 / 本次会话刚装还没重启过）：
                                    // 内存里没有它、磁盘上也没有它了，重启不改变任何东西 ——
                                    // 不提示，并把可能存在的会话标记撤掉（否则那条「待重启」
                                    // 会一直挂在一条已经不存在的记录上）。
                                    ExtensionEngine.clearSessionMutated(record.id)
                                }
                                refreshTick++
                            } else {
                                // 第一下：只进入确认态，什么都不删
                                pendingUninstall = record.id
                            }
                        },
                    )
                }
                item { HomeBottomSpacer() }
            }
        }
    }

    // 详情弹层：单击卡片进这里。动作（开关 / 移除）仍然留在卡片上 ——
    // 进弹层是为了「看清楚它是什么」，不是为了把常用动作藏起来。
    detailRecord?.let { rec ->
        ExtensionDetailSheet(
            record = rec,
            onDismiss = { detailId = null },
            onOpenPage = { pageId ->
                navigator.navigate(ExtensionPageScreenDestination(pageId = pageId)) {
                    launchSingleTop = true
                }
            },
        )
    }

    // 配置面板：入口在卡片左下角。面板内容归扩展，壳（标题 / 空态 / 接管说明）归宿主。
    configRecord?.let { rec ->
        ExtensionConfigSheet(
            record = rec,
            onDismiss = { configId = null },
        )
    }

    // 信任确认：把「它会以完整权限运行」这件事说清楚，并列出扩展自己声明的能力。


    trustRecord?.let { rec ->
        AlertDialog(
            onDismissRequest = { trustRecord = null },
            title = { Text(stringResource(CoreR.string.dsh_ext_trust_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(CoreR.string.dsh_ext_trust_body, rec.manifest.name),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (rec.manifest.declaredCaps.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                CoreR.string.dsh_ext_caps,
                                rec.manifest.declaredCaps.joinToString(", "),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val appCtx = context.applicationContext
                    ExtensionRegistry.setEnabled(appCtx, rec.id, true)
                    trustRecord = null
                    refreshTick++
                    // 启用后要重启才真正加载（运行期不做热加载，理由见 onToggle）。
                    // 用弹窗而不是 Snackbar：Snackbar 几秒就消失，用户很可能正好没看到，
                    // 然后以为"启用了但没反应"。弹窗必须给一个明确的「现在重启 / 稍后」。
                    //
                    // 但只在「重启真的会改变它的运行状态」时才弹：判据是启动快照
                    // （ExtensionEngine.toggleNeedsRestart）。**关了再开**是最容易被误弹的一条 ——
                    // 停用后又打开 = 状态回到启动时的原样，它从启动起就没停过；
                    // 这时弹窗会逼用户为一个什么都没变的操作重启一次。
                    if (ExtensionEngine.toggleNeedsRestart(rec.id, true)) {
                        onRequestRestart(rec.manifest.name)
                    }
                }) {
                    Text(stringResource(CoreR.string.dsh_ext_trust_accept))
                }
            },
            dismissButton = {
                TextButton(onClick = { trustRecord = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    if (confirmReenable) {
        AlertDialog(
            onDismissRequest = { confirmReenable = false },
            title = { Text(stringResource(CoreR.string.dsh_ext_reenable)) },
            text = { Text(stringResource(CoreR.string.dsh_ext_reenable_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReenable = false
                    // 只清标志、解除熔断位：不在这一刻加载任何扩展（运行期热加载会与已经跑着的
                    // 宿主状态打架），统一「重启后生效」。
                    ExtensionEngine.reEnable(context.applicationContext)
                    refreshTick++
                    scope.launch {
                        snackBarHost.showSnackbar(context.getString(CoreR.string.dsh_ext_reenable_hint))
                    }
                }) {
                    Text(stringResource(CoreR.string.dsh_ext_reenable))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReenable = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

/**
 * 安全模式横幅（原生红色，不可被扩展接管）。
 *
 * 为什么它必须固定在最上面、而不是混在列表里：熔断之后列表里的每一项都可能已经不在了，
 * 「怎么退出安全模式」是这一页唯一还确定有效的东西，不能要求用户先滚到某一行。
 */
@Composable
private fun ExtensionSafeModeBanner(
    reason: String,
    onReenable: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = 12.dp, end = 16.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_ext_safe_mode),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
            }
            if (reason.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_ext_safe_mode_reason, reason),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = onReenable) {
                Text(stringResource(CoreR.string.dsh_ext_reenable))
            }
        }
    }
}

/**
 * 单个扩展卡片：名字 + 版本 + 能力标签 + 说明 + 启用开关 + 配置入口 + 移除。
 *
 * 能力（declaredCaps）最多显示三个，逗号分隔：这是扩展**自己声明的**东西，卡片上给一眼
 * 扫过的量就够了；要逐条核对就去看它的 manifest.json，别把列表撑成一面墙。
 *
 * 底部那一行左右分居：「配置」靠左、「移除」靠右。为什么不并排挤在右边 —— 配置是
 * 这一页里唯一**非破坏性**的动作，而移除是两段式确认的危险动作，两者贴在一起时手指
 * 很容易从前者滑到后者（真机上误触就是这么来的）。分开两端，距离本身就是一道防呆。
 */
@Composable
private fun ExtensionItem(
    record: ExtensionRecord,
    removeArmed: Boolean,
    /** 这个扩展的状态改了但还没生效（重启才生效）。 */
    pendingRestart: Boolean,
    /**
     * 可更新到的新版本号；null = 这条没有更新（没检查过 / 已是最新 / 市场里没有）。
     *
     * 传 String 而不是 Boolean：卡片上要显示「v2.1.0 → v2.2.0」，
     * 只说"有更新"用户还得自己去市场页看新版本是多少。
     */
    newVersion: String? = null,
    /** 正在更新这一条（下载 + 安装中）。 */
    updating: Boolean = false,
    onUpdate: () -> Unit = {},
    onToggle: (Boolean) -> Unit,
    onRemoveClick: () -> Unit,
    onConfigClick: () -> Unit,
    onClick: () -> Unit,
) {
    val caps = record.manifest.declaredCaps
    // 清单解析失败时 ExtensionRegistry 会造一条 version="?" 的占位记录（否则那个目录永远删不掉）。
    // 它同时意味着「这个扩展没有任何可用信息」，徽章上必须说清楚，否则用户会以为是自己装错了。
    val broken = record.manifest.version == "?"
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.2f),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = record.manifest.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (broken) "—" else "v" + record.manifest.version,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // 徽章按「用户最需要先知道的那件事」排序：坏了 > 没有代码 > 未启用。
                        if (broken) {
                            Spacer(Modifier.size(6.dp))
                            ModuleLabel(
                                text = stringResource(CoreR.string.dsh_ext_badge_broken),
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        } else if (!record.manifest.hasCode) {
                            // 纯声明式扩展（只注册槽位/主题，不带 dex）：不是错误，但值得说明，
                            // 否则用户会奇怪「为什么它没有 classes.dex 也能启用」。
                            Spacer(Modifier.size(6.dp))
                            ModuleLabel(
                                text = stringResource(CoreR.string.dsh_ext_badge_nocode),
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!record.enabled) {
                            Spacer(Modifier.size(6.dp))
                            ModuleLabel(
                                text = stringResource(CoreR.string.dsh_ext_badge_disabled),
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // 「待重启」与「未启用」是两件事，可以同时出现：
                        //  - 未启用 = 用户已表达"不要它"（已落盘）
                        //  - 待重启 = 这个意愿（或刚装/刚更的文件）还没生效
                        // 只标"未启用"的话，用户会以为已经关掉了，而它其实还在跑。
                        if (pendingRestart) {
                            Spacer(Modifier.size(6.dp))
                            ModuleLabel(
                                text = stringResource(CoreR.string.dsh_ext_pending_restart),
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                }
                ModuleLabel(
                    text = stringResource(
                        if (record.enabled) CoreR.string.dsh_ext_enable else CoreR.string.dsh_ext_disable,
                    ),
                    containerColor = if (record.enabled) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (record.enabled) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(Modifier.size(8.dp))
                // 待重启时把轨道调灰：一眼能看出"这个开关还没真正生效"。
                // 只靠标签的话，用户扫视列表时容易漏掉那颗小字。
                Switch(
                    checked = record.enabled,
                    onCheckedChange = onToggle,
                    colors = if (pendingRestart) {
                        SwitchDefaults.colors(
                            checkedTrackColor = MaterialTheme.colorScheme.outlineVariant,
                            checkedThumbColor = MaterialTheme.colorScheme.surfaceVariant,
                            uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        )
                    } else {
                        SwitchDefaults.colors()
                    },
                )
            }

            if (caps.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_ext_caps, caps.take(3).joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (record.manifest.description.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = record.manifest.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                // SpaceBetween 而不是 End：配置在左、移除在右（理由见函数 KDoc 的防误触那段）。
                // 用 SpaceBetween 而不是「左项 weight(1f)」——后者会把左侧的点击区拉满半行，
                // 用户点在两个按钮中间的空地上也会命中「配置」，反而更容易误触。
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtensionConfigEntry(onClick = onConfigClick)
                //
                // 「更新」按钮（3.5.0 #1）。只在**查到了新版本**时出现。
                //
                // 为什么不常驻：一颗永远灰着的「更新」按钮会让用户以为功能坏了。
                // 不显示 = 没有更新，这是最清楚的表达。
                //
                // 位置在「配置」与「移除」之间：移除是最危险的动作，保持在最右（
                // 与防误触的既有布局一致）；更新是正向动作，靠近配置一侧。
                //
                if (newVersion != null) {
                    TextButton(
                        onClick = onUpdate,
                        enabled = !updating,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.tertiary,
                        ),
                    ) {
                        if (updating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Outlined.SystemUpdate, null, Modifier.size(16.dp))
                        }
                        Spacer(Modifier.size(6.dp))
                        //
                        // 文案带版本号：「更新」两个字说不出"会变成什么"。
                        // 用「v2.1.0 → v2.2.0」的形式，用户能自己判断这次值不值得更。
                        //
                        Text(
                            if (updating) {
                                stringResource(CoreR.string.dsh_ext_updating)
                            } else {
                                stringResource(
                                    CoreR.string.dsh_ext_update_to,
                                    newVersion,
                                )
                            },
                        )
                    }
                }
                // 两段式：第一下只把按钮变红（确认移除），第二下才真的删；
                // contentColor 同时管住图标与文字，默认的 primary 就是原来的蓝色。
                TextButton(
                    onClick = onRemoveClick,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = if (removeArmed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    ),
                ) {
                    Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(
                        stringResource(
                            if (removeArmed) CoreR.string.dsh_plugin_confirm_remove else R.string.apm_remove,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * 检查更新失败的横幅。
 *
 * 与 [ExtensionSafeModeBanner] 同一套视觉语言（同色系、同圆角、同内边距），
 * 因为它们在页面上是同一类东西：「这条信息你需要知道，它不是列表内容」。
 *
 * 用 errorContainer 而不是普通 surface：检查失败是**异常状态**，用户需要立刻注意到。
 */
@Composable
private fun ExtensionUpdateErrorBanner(
    message: String,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(20.dp))
            Spacer(Modifier.size(12.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(8.dp))
            TextButton(onClick = onRetry) {
                Text(stringResource(CoreR.string.dsh_ext_restart_later))
            }
        }
    }
}

/**
 * 扩展卡片左侧的配置入口：图标 + 两字，竖排紧凑。
 *
 * 几处细节都是踩出来的，不是审美：
 *  1. **竖排 + labelSmall**：卡片底部那行还要塞「移除」，横排「图标 + 配置」会把它挤到换行。
 *  2. **heightIn(min = 40.dp) + widthIn(min = 48.dp)**：竖排之后整块很窄，不垫一下的话
 *     手指（和 TalkBack 焦点框）能碰到的地方只有十几个 dp。高度取 40dp 是为了与同一行右侧
 *     TextButton 的默认高度对齐（Material3 的 ButtonDefaults.MinHeight），否则两颗按钮
 *     一高一低。用 heightIn/widthIn 而不是写死 size：系统字体调到 200% 时文字会自己撑大，
 *     写死就把字裁掉了。
 *  3. **softWrap = false + overflow = Visible、不设 maxLines**：200% 字号下「配置」两个字
 *     比图标宽得多，限制成一行再配 Ellipsis 就会显示成「配…」。这一行横向本来就只有它
 *     一个控件，溢出没有代价（Row 用 SpaceBetween，右侧移除按钮的位置由 Row 自己分配）。
 *     之所以不用 allowOverflow（那是 Row/Column 的参数，不是 Text 的）。
 *  4. **contentDescription = null**：Modifier.clickable 会合并子节点语义，TalkBack 读到的
 *     是文字「配置」，不必再把图标念一遍。
 */
@Composable
private fun ExtensionConfigEntry(onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .widthIn(min = 48.dp)
            .wrapContentWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.Settings,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(CoreR.string.dsh_ext_config),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            softWrap = false,
            overflow = TextOverflow.Visible,
        )
    }
}

@Composable
private fun BuiltInHostPluginItem() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(DshHostPrompt.enabled(context)) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.2f),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            ModuleLabel(
                text = stringResource(CoreR.string.dsh_plugin_builtin_label),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(CoreR.string.dsh_host_plugin_name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(CoreR.string.dsh_host_plugin_version), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        DshHostPrompt.setEnabled(context.applicationContext, it)
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(CoreR.string.dsh_host_plugin_description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 单个插件卡片：标签行为「下载量 · 星标 · 可更新」。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DshPluginItem(
    plugin: DshPlugin,
    showMoreInfo: Boolean,
    onUpdate: () -> Unit,
    /** 这颗「移除」是否已经处在二次确认态（第一下变红，第二下才真的卸载）。 */
    uninstallArmed: Boolean,
    onUninstallClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onOpenDetail: () -> Unit,
) {
    // 长按仍展开描述（原来的单击行为），单击改为打开详情弹层
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onOpenDetail,
                onLongClick = { expanded = !expanded },
            ),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.2f),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                if (plugin.seeded) {
                    ModuleLabel(
                        text = stringResource(CoreR.string.dsh_plugin_seeded_label),
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ModuleLabel(
                    text = "↓ " + formatCount(plugin.downloads),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                ModuleLabel(
                    text = "★ " + formatCount(plugin.stars),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                // 点赞来自 dsh-market，只有目录收录的插件有；未知（-1）时不占位
                if (plugin.likes >= 0) {
                    ModuleLabel(
                        text = stringResource(CoreR.string.dsh_plugin_likes, formatCount(plugin.likes)),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                if (plugin.updatable) {
                    ModuleLabel(
                        text = stringResource(R.string.apm_update),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                if (!plugin.enabled) {
                    ModuleLabel(
                        text = stringResource(CoreR.string.dsh_plugin_inactive),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                if (plugin.disabled) {
                    ModuleLabel(
                        text = stringResource(CoreR.string.dsh_plugin_disabled_label),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = plugin.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = !plugin.disabled,
                    onCheckedChange = onToggle,
                    enabled = plugin.entryIds.isNotEmpty(),
                )
            }
            // 开关灰着却不给原因，等于让用户以为「开关坏了」：说清是读不到 entry id
            if (plugin.entryIds.isEmpty()) {
                Text(
                    text = stringResource(CoreR.string.dsh_plugin_toggle_state_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = if (plugin.updatable) "${plugin.installedVersion} → ${plugin.version}"
                else plugin.installedVersion.ifEmpty { plugin.version },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (showMoreInfo) {
                Text(
                    text = listOf(plugin.pkg.ifEmpty { plugin.id }, plugin.author)
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!plugin.enabled) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_plugin_inactive_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (plugin.description.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = plugin.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) 12 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (plugin.updatable) {
                    TextButton(onClick = onUpdate) {
                        Icon(Icons.Outlined.SystemUpdate, null, Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.apm_update))
                    }
                }
                // 两段式：第一下只把按钮变红（确认移除），第二下才真的卸载；
                // contentColor 同时管住图标与文字，默认的 primary 就是原来的蓝色。
                TextButton(
                    onClick = onUninstallClick,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = if (uninstallArmed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    ),
                ) {
                    Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(
                        stringResource(
                            if (uninstallArmed) CoreR.string.dsh_plugin_confirm_remove else R.string.apm_remove,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * 打开插件仓库页。没浏览器时把提示交给调用方（商店页与详情弹层共用）。
 */
internal fun openPluginRepo(
    context: android.content.Context,
    plugin: DshPlugin,
    onNoBrowser: (String) -> Unit,
) {
    val url = plugin.homepage.ifEmpty { plugin.repo }
    if (url.isEmpty()) return
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure { onNoBrowser(context.getString(CoreR.string.dsh_no_browser)) }
}

/** 下载量/星标的紧凑写法；-1 表示还没取到。 */
internal fun formatCount(n: Long): String = when {
    n < 0 -> "—"
    n >= 1_000_000 -> String.format("%.1fM", n / 1_000_000.0)
    n >= 1_000 -> String.format("%.1fk", n / 1_000.0)
    else -> n.toString()
}
/**
 * 扩展详情弹层：把「它到底是什么」一次说全。
 *
 * 为什么动作不搬进来：开关与移除留在卡片上（那一页的主要操作就是反复开关），
 * 弹层只负责看清楚 —— id、入口类、安装目录、**完整**的能力清单。
 * 卡片上最多显示三个能力，是因为那只是给一眼扫过的；真要核对就点开这里。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionDetailSheet(
    record: ExtensionRecord,
    onDismiss: () -> Unit,
    /** 打开该扩展注册的整页（没有页面时为 null）。 */
    onOpenPage: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val manifest = record.manifest
    val broken = manifest.version == "?"
    val dir = remember(record.id) { ExtensionLayout.dirOf(context, record.id) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
        ) {
            Text(
                text = manifest.name,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (broken) "—" else "v" + manifest.version,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (manifest.description.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(text = manifest.description, style = MaterialTheme.typography.bodyMedium)
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            DetailRow(stringResource(CoreR.string.dsh_ext_detail_id), manifest.id)
            DetailRow(
                stringResource(CoreR.string.dsh_ext_detail_entry),
                manifest.entryClass ?: stringResource(CoreR.string.dsh_ext_badge_nocode),
            )
            // 目录直接给绝对路径：用户要删/要改 manifest 时，这句话就是唯一有用的信息。
            DetailRow(stringResource(CoreR.string.dsh_ext_detail_dir), dir.absolutePath)

            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(CoreR.string.dsh_ext_detail_caps_all),
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(6.dp))
            if (manifest.declaredCaps.isEmpty()) {
                Text(
                    text = stringResource(CoreR.string.dsh_ext_detail_nocaps),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // 一条一行，不 Join 成一句：能力名可能很长，逗号串起来会看不清到底声明了几条。
                for (cap in manifest.declaredCaps) {
                    Text(
                        text = "· " + cap,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // 扩展注册的整页入口。
            //
            // 只在这个扩展真的注册了页面时才显示：画一个点了没反应的按钮，
            // 比不显示更糟（用户会以为功能坏了）。
            val pages = ExtensionUiRegistry.pages().filter { it.ownerId == record.id }
            if (pages.isNotEmpty() && onOpenPage != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_ext_pages_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(6.dp))
                for (pg in pages) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenPage(pg.id)
                        },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    ) {
                        Text(pg.title.ifEmpty { pg.id })
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * 扩展的配置面板：宿主给标准容器，扩展只画内容。
 *
 * 这一层刻意做得**薄**，因为它是「多扩展同时覆写」问题的正解：
 *  - 内容按 extensionId 独占（[ExtensionUiRegistry.configPanel]），结构上不存在争抢，
 *    所以这里没有任何优先级 / 仲裁逻辑 —— 那正是它比整屏接管更适合做「配置」的原因；
 *  - **滚动归宿主**：内容区有高度上限并由宿主滚动，扩展只管画，别自己再套一层
 *    LazyColumn / verticalScroll（同方向嵌套会让内层拿到无限高度直接抛
 *    "Vertically scrollable component was measured with an infinity maximum height"，
 *    而那行报错出现在扩展的调用栈里，看起来像宿主崩了）。这条约定是**新增 API 时**定的，
 *    此刻没有任何已发布扩展在用配置面板，所以现在写死这条契约没有兼容代价。
 *
 * 没有面板时**不隐藏这个入口**，而是显示空态：卡片上「有的有按钮、有的没有」会让用户
 * 以为前者是另一种东西，而且「点了没反应」是这个仓反复被投诉的毛病。空态里补一句
 * 「刚启用的话重启后再看」—— 扩展没有热加载，面板要等 onLoad 才会注册。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionConfigSheet(
    record: ExtensionRecord,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // 现取而不是从外面传进来：面板是运行期注册的（要等扩展 onLoad），列表这一层
    // 手里只有磁盘上的 manifest，拿不到它。熔断态下 configPanel 返回 null，自然落到空态。
    val panel = remember(record.id) { ExtensionUiRegistry.configPanel(record.id) }
    val claims = remember(record.id) { ExtensionUiRegistry.ownedSurfaces(record.id) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
        ) {
            Text(
                text = panel?.title?.takeIf { it.isNotBlank() } ?: record.manifest.name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "v" + record.manifest.version,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // 它此刻在独占什么 —— 外壳 / 整屏都是 last-wins，输的一方没有任何运行时信号，
            // 用户只会看到「我装了两个却只有一个生效」。这句话把冲突摆到明面上。
            if (claims.isNotEmpty()) {
                // 必须用 for 循环在**组合上下文**里逐个取串，不能写成
                // claims.map { stringResource(...) } 或 joinToString { ... }：
                // stringResource 是 @Composable，而 map/joinToString 的 lambda 不是
                // 组合上下文，那样写编译不过（Unresolved reference / @Composable invocations
                // can only happen from the context of a @Composable function）。
                val labels = ArrayList<String>(claims.size)
                for (claim in claims) {
                    when (claim.kind) {
                        ExtensionUiRegistry.SurfaceKind.SHELL ->
                            labels.add(stringResource(CoreR.string.dsh_ext_config_owns_shell))
                        ExtensionUiRegistry.SurfaceKind.SCREEN ->
                            labels.add(stringResource(CoreR.string.dsh_ext_config_owns_screen, claim.id))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_ext_config_owns, labels.joinToString("、")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            if (panel == null) {
                Text(
                    text = stringResource(CoreR.string.dsh_ext_config_empty),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreR.string.dsh_ext_config_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // 高度上限 + 宿主滚动：扩展可以画很长（一屏配置项），但不该把整屏顶满到
                // 看不见关闭手势。上限取 420dp 是「大约半屏再多一点」——再高就把弹层自己的
                // 拖拽手势区挤没了，用户想下拉关闭会摸不到地方。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    panel.content(Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** 详情弹层里的一行「标签 + 值」（值是等宽可选的，这里统一正文样式）。 */
@Composable
private fun DetailRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = value, style = MaterialTheme.typography.bodySmall)
    }
}



/**
 * 把某个具名槽位里的扩展内容渲染出来。
 *
 * 语义按注册顺序依次施加：
 *  - INSERT_BEFORE / INSERT_AFTER：在宿主内容前后各插一段；
 *  - REPLACE：替换宿主内容（有它时宿主原本那块不画，取最后注册的那条）；
 *  - WRAP：包住宿主内容；
 *  - REMOVE：抑制宿主内容。
 *
 * 为什么做成通用组件而不是每处手写：槽位是宿主定义的固定位置，五条语义如果每处各写一遍，
 * 「REPLACE 到底算不算 INSERT_AFTER」这类问题很快各页不一样。
 *
 * [hostContent] 为空表示这个位置本身没有宿主内容（扩展页顶部就是纯插入位），
 * 此时 REPLACE / WRAP / REMOVE 无对象可作用，只处理 INSERT_*。
 */
@Composable
private fun ExtensionSlotHost(
    slot: String,
    modifier: Modifier = Modifier,
    hostContent: (@Composable (Modifier) -> Unit)? = null,
) {
    val entries = ExtensionUiRegistry.slotEntries(slot)
    if (entries.isEmpty()) {
        hostContent?.invoke(modifier)
        return
    }
    val replace = entries.lastOrNull { it.op == ExtensionUiRegistry.SlotOp.REPLACE }
    val remove = entries.any { it.op == ExtensionUiRegistry.SlotOp.REMOVE }
    val before = entries.filter { it.op == ExtensionUiRegistry.SlotOp.INSERT_BEFORE }
    val after = entries.filter { it.op == ExtensionUiRegistry.SlotOp.INSERT_AFTER }
    val wrap = entries.filter { it.op == ExtensionUiRegistry.SlotOp.WRAP }

    Column(modifier) {
        for (e in before) e.content(Modifier.fillMaxWidth())
        when {
            replace != null -> replace.content(Modifier.fillMaxWidth())
            remove -> Unit
            wrap.isNotEmpty() && hostContent != null -> {
                // 从后往前套，最后注册的在最外层。用局部 val 逐层闭包，
                // 不能在 for 里直接捕获循环变量（Kotlin 的 e 是同一个引用，套完全变成最后一个）。
                val layers = wrap.map { entry -> entry.content }
                var current: @Composable (Modifier) -> Unit = { m -> hostContent(m) }
                for (i in layers.indices.reversed()) {
                    val outer = layers[i]
                    val inner = current
                    current = { m -> outer(m) }
                }
                current(Modifier.fillMaxWidth())
            }
            else -> hostContent?.invoke(Modifier.fillMaxWidth())
        }
        for (e in after) e.content(Modifier.fillMaxWidth())
    }
}


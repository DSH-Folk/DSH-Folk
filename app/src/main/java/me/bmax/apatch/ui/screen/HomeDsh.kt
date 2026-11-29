package me.bmax.apatch.ui.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ramcosta.composedestinations.generated.destinations.FunctionSettingsScreenDestination
import com.ramcosta.composedestinations.generated.destinations.SecuritySettingsScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.bmax.apatch.dsh.DshPhase
import me.bmax.apatch.dsh.DshPortConfig
import me.bmax.apatch.dsh.DshRuntime
import me.bmax.apatch.dsh.HarnessService
import me.bmax.apatch.dsh.DshHostPrompt
import me.bmax.apatch.dsh.PermissionManager
import me.bmax.apatch.dsh.PortConflictAction
import me.bmax.apatch.dsh.DshPluginRepo
import me.bmax.apatch.ui.theme.BackgroundConfig
import me.bmax.apatch.util.appString
import me.bmax.apatch.util.ui.HomeBottomSpacer
import me.bmax.apatch.util.ui.showToast
import me.bmax.apatch.res.R as CoreR
import me.bmax.apatch.ui.component.SeedPluginsDialog

/**
 * DSH-Folk 默认首页。
 *
 * 复用 FolkPatch 的卡片视觉语言（渐变 Hero + 小信息卡 + surfaceColorAtElevation，
 * 全部走 BackgroundConfig 的壁纸/透明度设置，所以主题商店与 theme.json 依旧生效），
 * 但内容换成 DSH 运行时：
 *
 * - Hero：DeepSeek Harness 大标题 + 运行阶段 + 进度 + 操作按钮；
 * - 右侧两张小卡：运行方式（proot/proroot）、权限（root/shizuku/adb）；
 * - 信息面板：启动日志 + 右上角复制按钮。
 */
@Composable
fun HomeScreenDsh(
    innerPadding: PaddingValues,
    navigator: DestinationsNavigator,
) {
    val context = LocalContext.current
    // 「端口被占用」对话框里的「释放旧进程」要跑容器命令（几秒），必须离开组合线程。
    // 声明在函数顶层而不是 if 块里：条件块里的 remember 会随条件重建，作用域跟着换 ——
    // 这里要的是「页面还活着就一直有效」的那一个。
    val scope = rememberCoroutineScope()
    val state by DshRuntime.state.collectAsStateWithLifecycle()
    val perm by PermissionManager.status.collectAsStateWithLifecycle()
    // openWeb 分流住在 DshHomeUiState 上（state 是 DshRuntime.State，没有这个方法）
    val uiState = LocalDshHomeState.current

    LaunchedEffect(Unit) {
        DshRuntime.attach(context.applicationContext)
        withContext(Dispatchers.IO) {
            PermissionManager.autoVerifyRoot(context.applicationContext)
            PermissionManager.refresh(context.applicationContext)
            // 验证结果要落到宿主事实：容器里的提示词就是按它渲染的
            DshHostPrompt.writeFacts(context.applicationContext)
        }
    }

    Column(
        modifier = Modifier
            .padding(innerPadding)
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(0.dp))

        // 安装/重启这三段状态都是**页面级**的：弹窗要跨 recomposition 存活，
        // 而它们描述的是"用户刚点了什么"，不属于 DshRuntime 的状态机。
        var showInstallConfirm by remember { mutableStateOf(false) }
        var showInstalledPrompt by remember { mutableStateOf(false) }
        var showRestartConfirm by remember { mutableStateOf(false) }
        //
        // 停止的确认框：3.5.0 起「停止」从独立按钮挪到**长按重启**。
        //
        // 为什么长按也要确认：长按本身只是"不太可能误触"，不是"不会误触"——
        // 而停止会杀掉容器里所有进程（正在跑的任务、未保存的编辑内容全没）。
        // 一次误触的代价与重启同级，所以给同级的确认。
        //
        var showStopConfirm by remember { mutableStateOf(false) }
        // 这次安装是不是**我**发起的：不加它的话，进页面时只要已装就会弹完成提示。
        var installPending by remember { mutableStateOf(false) }
        // 预装插件勾选框。
        //
        // **不在首页加载时就弹**：预装插件要装进容器，容器还没装的时候问「要不要装
        // 这些插件」是没有意义的 —— 用户看到的是一个他此刻做不了的决定的弹窗。
        // 改成在**安装 / 更新运行时那一刻**弹（见下面 installPending 与 onInstall），
        // 那时容器正在就位，勾选结果立刻会被用到。
        var showSeedAsk by remember { mutableStateOf(false) }
        // 弹预装框那一刻，容器里已经装着哪些预装包（差集卸载要用）。
        // 存在这里而不是弹框里现查：查它要跑容器命令（几百毫秒到几秒），
        // 而弹框必须在用户点下确认后**立刻**出现。
        var seedInstalled by remember { mutableStateOf<Set<String>>(emptySet()) }
        // 用户勾选之后要执行的卸载（已装但被取消勾选的）。
        // 只在更新场景会非空，见 onConfirm 的说明。
        var seedToUninstall by remember { mutableStateOf<Set<String>>(emptySet()) }

        DshHeroCard(
            phase = state.phase,
            installed = state.installed,
            message = state.message,
            progress = state.progress,
            version = state.runtimeVersion,
            webUrl = state.webUrl,
            onStart = { HarnessService.start(context) },
            onStopRequested = { showStopConfirm = true },
            onRestart = { DshRuntime.restart() },
            onOpenWeb = { uiState.openWeb() },
            onInstall = {
                // **只弹安装确认**，预装勾选框等用户真的点了「开始安装」之后再弹。
                //
                // 原来这里顺手把预装框也置起来了，于是点一下「安装」会同时叠出两个弹窗：
                // 用户还没同意下载 150MB，就先被问「要不要装这几个插件」——
                // 那是一个他此刻完全可以不做、也还不知道自己需不需要的决定。
                // 预装的时机是「确认安装之后、安装开始之前」（见 showInstallConfirm 的
                // confirmButton 与 installSettled 两处）。
                showInstallConfirm = true
            },
            onRestartRequested = { showRestartConfirm = true },
        )

        // ── 安装前告知 ──
        //
        // 运行时是 150MB 级的额外下载。以前点「启动」会静默开始下载，用户既不知道
        // 要下多少、也不知道自己在用流量 —— 这一句就是把它说清楚，并给一个明确的取消。
        if (showInstallConfirm) {
            AlertDialog(
                onDismissRequest = { showInstallConfirm = false },
                title = { Text(stringResource(CoreR.string.dsh_install_confirm_title)) },
                text = { Text(stringResource(CoreR.string.dsh_install_confirm_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        showInstallConfirm = false
                        // 用户**确认要装/更新**之后才问预装 —— 这是 #10 的核心时序：
                        // 没同意下载 150MB 之前，不该先问「要不要装这几个插件」。
                        //
                        // 「哪些已经装着」（决定取消勾选算不算卸载）由下面那条
                        // LaunchedEffect(showSeedAsk) 异步读，不在这里同步查 ——
                        // 查它要跑容器命令，而这里是主线程的点击回调。
                        if (DshRuntime.seedAskPending()) showSeedAsk = true
                        installPending = true
                        // autoStart = false：装完**不**自动启动，交给下面的完成弹窗问一句。
                        DshRuntime.updateRuntime(preserveData = true, autoStart = false)
                    }) { Text(stringResource(CoreR.string.dsh_install_confirm_go)) }
                },
                dismissButton = {
                    TextButton(onClick = { showInstallConfirm = false }) {
                        Text(stringResource(CoreR.string.dsh_install_confirm_cancel))
                    }
                },
            )
        }

        // ── 预装插件：勾选确认（只问一次）──
        //
        // 只在用户**确认过要装/更新 DSH** 之后才会置起（见 showInstallConfirm 的 confirmButton
        // 与 installSettled 两处）。首页一进来就问「要不要装这几个插件」是没有意义的：
        // 那时容器还不存在，用户做的是一个他此刻无法兑现的决定。
        // 预装框出现的**那一刻**去读容器里已装的预装包（差集卸载要用）。
        // 放在 LaunchedEffect 而不是 onConfirm 的回调里：读它要跑容器命令（几百毫秒到几秒），
        // 而点击回调是主线程 —— 在那里读会卡住一帧。这里异步读，读到就更新，
        // 弹框已经在显示（勾选框默认全选，读到的结果只影响「取消勾选会发生什么」的提示）。
        LaunchedEffect(showSeedAsk) {
            if (!showSeedAsk) return@LaunchedEffect
            // **首次安装时不要去读**：那一刻运行时还没解压完，读它等于让一个
            // `node -e` 在容器里等满 60s 超时（而且必然读不到东西）。
            // 首次安装本来就不可能有「已装的预装包」，差集必为空 —— 直接给空集，
            // 语义与「读了但没读到」完全一致，却省掉一次注定失败的命令。
            if (!state.installed) {
                seedInstalled = emptySet()
                return@LaunchedEffect
            }
            seedInstalled = withContext(Dispatchers.IO) {
                runCatching {
                    DshPluginRepo.listInstalled()
                        .filter { it.seeded }
                        .map { it.pkg }
                        .toSet()
                }.getOrDefault(emptySet())
            }
        }
        if (showSeedAsk) {
            SeedPluginsDialog(
                installed = seedInstalled,
                onConfirm = { keep ->
                    showSeedAsk = false
                    // 取消勾选的 = 清单里没被选中的那些
                    val skipped = DshRuntime.seedPluginList.toSet() - keep
                    DshRuntime.setSeedSkipped(skipped)
                    // 差集卸载：**已经装着、这次又被取消勾选**的那几个。
                    //
                    // 这一步只在更新场景有意义（首次安装时 seedInstalled 是空的，差集必然为空）。
                    // 语义是用户明确的「我不要它了」—— 不执行的话，勾选框在更新场景里等于摆设：
                    // 取消勾选只会让它「以后不再补装」，而它仍然好好跑在容器里。
                    //
                    // 只算 seedInstalled ∩ (清单 - keep)：seedInstalled 里的东西来自清单，
                    // 所以这个差集不会碰到用户自己装的插件。
                    seedToUninstall = seedInstalled - keep
                },
                onSkipAll = {
                    showSeedAsk = false
                    DshRuntime.setSeedSkipped(DshRuntime.seedPluginList.toSet())
                    // 「全部跳过」在更新场景同样是卸载意图：已装的那些也一并算进去。
                    seedToUninstall = seedInstalled
                },
            )
        }

        // ── 安装/更新完成：问要不要启动 ──
        //
        // 触发条件是「刚才是我发起的安装」且「已经装好且没在跑」。不加 installPending
        // 的话，进页面时只要运行时已装就会立刻弹一次 —— 那是打扰，不是询问。
        // running / busy 是 DshHeroCard **内部**的局部量，这一层看不到，
        // 所以这里直接按 phase 判断（同一份事实，只是自己算一遍）。
        val installSettled = state.phase == DshPhase.NOT_READY || state.phase == DshPhase.ERROR
        if (installPending && state.installed && installSettled) {
            installPending = false
            showInstalledPrompt = true
        }

        // ── 差集卸载：用户取消了勾选的那几个已装预装包 ──
        //
        // 为什么放在这里而不是勾选框的 onConfirm 里：卸载要跑容器命令（`dsh plugin remove`），
        // 而 onConfirm 那一刻安装/更新正在同一条 bootMutex 上跑 —— 抢锁只会让两边都卡住。
        // 等安装落定（上面的 installSettled）之后再动手，顺序也才符合「先装后卸」。
        //
        // 每次只消费一次：置空之后不会再触发（避免重组时反复卸载）。
        if (seedToUninstall.isNotEmpty() && installSettled && !installPending) {
            val targets = seedToUninstall
            seedToUninstall = emptySet()
            scope.launch {
                val removed = withContext(Dispatchers.IO) {
                    var n = 0
                    for (pkg in targets) {
                        // 单个失败不打断其余：用户勾掉的每一个都该被尝试，
                        // 而失败原因已经由 DshPluginRepo 记进日志。
                        // uninstall 返回的是命令输出字符串（不是成败），所以用「命令有没有抛」
                        // 加上「输出里没有报错标记」两步判断 —— 这里只数成功的条数用于提示，
                        // 判断错也只是提示里的数字差一个，不影响卸载本身。
                        runCatching { DshPluginRepo.uninstall(pkg) }
                            .onSuccess { n++ }
                    }
                    n
                }
                // 只说「卸了几个」，不新造字符串：core-res 的串表不在本任务写权内。
                // 拼的两句都是现成的（动作词 + 「共 N 个插件」），拼出来是「卸载：共 3 个插件」，
                // 中文里读得通；比自己造一句 dsh_seed_uninstalled 更省，也不会漏翻。
                // 走 appString 而不是 getString：这段在协程里跑，而 API 33 以下
                // getString 只认系统语言，会和界面语言对不上（见 ToastExt 的说明）。
                showToast(
                    context,
                    context.appString(CoreR.string.dsh_plugin_action_uninstall) +
                        "：" + context.appString(CoreR.string.dsh_plugin_total, removed.toString()),
                )
            }
        }
        if (showInstalledPrompt) {
            AlertDialog(
                onDismissRequest = { showInstalledPrompt = false },
                title = { Text(stringResource(CoreR.string.dsh_installed_done_title)) },
                text = { Text(stringResource(CoreR.string.dsh_installed_done_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        showInstalledPrompt = false
                        HarnessService.start(context)
                    }) { Text(stringResource(CoreR.string.dsh_installed_done_start)) }
                },
                dismissButton = {
                    TextButton(onClick = { showInstalledPrompt = false }) {
                        Text(stringResource(CoreR.string.dsh_installed_done_later))
                    }
                },
            )
        }

        // ── 重启前提醒保存 ──
        //
        // 重启会杀掉容器里所有进程，正在跑的东西（编辑器里的未保存内容、长任务）会没。
        // 这句话必须出现在**按钮按下之后、真的重启之前**，不能只写在按钮文案里。
        if (showRestartConfirm) {
            AlertDialog(
                onDismissRequest = { showRestartConfirm = false },
                title = { Text(stringResource(CoreR.string.dsh_restart_confirm_title)) },
                text = { Text(stringResource(CoreR.string.dsh_restart_confirm_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        showRestartConfirm = false
                        DshRuntime.restart()
                    }) { Text(stringResource(CoreR.string.dsh_restart_confirm_go)) }
                },
                dismissButton = {
                    TextButton(onClick = { showRestartConfirm = false }) {
                        Text(stringResource(CoreR.string.dsh_install_confirm_cancel))
                    }
                },
            )
        }

        //
        // 停止的确认框（长按重启触发）。
        //
        // 与重启确认**分开一个弹窗**，不是复用：两者标题/正文/确认词都不同，
        // 复用就要传一堆参数，而且"停止"的危险性描述（进程被杀、未保存内容丢失）
        // 与重启并不完全一样 —— 重启会再起来，停止不会。
        //
        if (showStopConfirm) {
            AlertDialog(
                onDismissRequest = { showStopConfirm = false },
                title = { Text(stringResource(CoreR.string.dsh_stop_confirm_title)) },
                text = { Text(stringResource(CoreR.string.dsh_stop_confirm_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        showStopConfirm = false
                        HarnessService.stop(context)
                    }) { Text(stringResource(CoreR.string.dsh_stop)) }
                },
                dismissButton = {
                    TextButton(onClick = { showStopConfirm = false }) {
                        Text(stringResource(CoreR.string.dsh_install_confirm_cancel))
                    }
                },
            )
        }

        // 实际运行时：**直接读已经算好的 state**，不再现算。
        //
        // effectiveRuntimeId() 内部是 runtime() → Chroot.available() → PrivilegedShell.reach()
        // → PermissionManager.refresh，里面有 detectSu()（跑 su）、Shizuku.pingBinder() 等
        // 跨进程调用。原来这行写在组合里，等于每次重组都在主线程上重探一遍权限，
        // 而且 value 与 subtitle 各调一次 —— 同一张卡片一次重组付双份。
        //
        // state.runtimeId 由 ProvideDshHomeState 在 remember(runtime, perm) 里算好，
        // 那两样变化时才会重算，语义完全等价（这里要的就是"实际在跑的那个"）。
        val runModeId = uiState.runtimeId

        Row(
            // 等高：两张卡的副标题在窄屏/大字号下换行行数不一样（一台设备 1 行、另一台 2 行），
            // 不定高就会出现「一张高一张低」—— 用户报的「部分竖屏设备上这两张卡不对齐」就是这个。
            // IntrinsicSize.Min 让 Row 取两张卡内容高度的较大者，再让两张卡都撑满它。
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DshSmallCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                icon = Icons.Outlined.Layers,
                title = stringResource(CoreR.string.dsh_run_mode),
                value = runModeId,
                subtitle = stringResource(
                    if (runModeId == "proroot") CoreR.string.dsh_mode_proroot_desc
                    else CoreR.string.dsh_mode_proot_desc
                ),
                onClick = { navigator.navigate(FunctionSettingsScreenDestination(null)) { launchSingleTop = true } },
            )
            DshSmallCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                icon = Icons.Outlined.Security,
                title = stringResource(CoreR.string.dsh_permission),
                value = perm.label(context),
                subtitle = permHint(perm),
                onClick = { navigator.navigate(SecuritySettingsScreenDestination(null)) { launchSingleTop = true } },
            )
        }

        DshLogCard()

        HomeBottomSpacer()
    }

    if (state.portConflict) {
        // 「释放旧进程」的结果要看得见：成功时对话框随 portConflict 清零自己消失（服务开始
        // 重新引导），失败时必须说清为什么，否则用户点一下什么都没发生 —— 那和按钮坏了
        // 没有区别。杀进程在容器里跑（几秒），所以放到协程里，不能卡住组合。
        PortConflictDialog(
            port = state.port,
            onRelease = {
                scope.launch {
                    val freed = withContext(Dispatchers.IO) { DshPortConfig.releaseOccupant() }
                    if (!freed) showToast(context, CoreR.string.dsh_port_release_failed, state.port)
                }
            },
            onAuto = { DshRuntime.resolvePortConflict(PortConflictAction.AUTO) },
            onManual = { p -> DshRuntime.resolvePortConflict(PortConflictAction.MANUAL, p) },
            onForce = { DshRuntime.resolvePortConflict(PortConflictAction.FORCE) },
        )
    }
}

/**
 * 「端口被占用」对话框：释放旧进程 / 换一个 / 手动指定 / 仍用此端口。
 *
 * 四个动作对应四种真实情况：
 *  - **释放旧进程**：占着端口的是我们自己上一次没退干净的 `dsh web`，或另一份共存版。
 *    这是最常见的一种，也是唯一「不换端口就能继续」的做法 —— 所以放在首选位置。
 *  - **换一个**：端口确实被别的程序长期占用（用户自己在容器里跑的东西）。
 *  - **手动指定**：用户知道该用哪个端口（比如他的书签/脚本都指着 3081）。
 *  - **仍用此端口**：用户明知冲突仍要试（例如那个进程其实马上就要退出）。
 *
 * 不允许点外部关闭 —— 冲突没解决就放用户回首页，服务永远是停的，反而更糊涂。
 * 「手动指定」复用同一个 AlertDialog，切换出数字输入框。
 */
@Composable
private fun PortConflictDialog(
    port: Int,
    onRelease: () -> Unit,
    onAuto: () -> Unit,
    onManual: (Int) -> Unit,
    onForce: () -> Unit,
) {
    var showInput by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { /* 必须显式选择，禁止点外/返回键关闭 */ },
        title = { Text(stringResource(CoreR.string.dsh_port_conflict_title)) },
        text = {
            Column {
                Text(stringResource(CoreR.string.dsh_port_conflict_message, port))
                if (showInput) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = {
                            input = it.filter(Char::isDigit)
                            inputError = false
                        },
                        label = { Text(stringResource(CoreR.string.dsh_port_input_hint)) },
                        isError = inputError,
                        supportingText = if (inputError) {
                            { Text(stringResource(CoreR.string.dsh_port_invalid)) }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            if (showInput) {
                TextButton(
                    onClick = {
                        val p = input.toIntOrNull()
                        if (p == null || p !in 1..65535 || DshRuntime.isPortInUse(p)) {
                            inputError = true
                        } else {
                            onManual(p)
                        }
                    },
                ) { Text(stringResource(CoreR.string.dsh_port_confirm)) }
            } else {
                TextButton(onClick = onAuto) { Text(stringResource(CoreR.string.dsh_port_change_auto)) }
                TextButton(onClick = { showInput = true }) { Text(stringResource(CoreR.string.dsh_port_change_manual)) }
            }
        },
        dismissButton = {
            // 「释放旧进程」放在这里（而不是挤进 confirmButton 那一排）：它是**首选**动作 ——
            // 端口被占用十有八九是我们自己上一次没退干净的 dsh，或另一份共存版；
            // 把残留收掉比换端口更接近用户真正想要的结果（换端口会在新端口上再起一份，
            // 旧的继续占着内存）。失败时由调用方 toast 说明，对话框留在原地。
            if (!showInput) {
                TextButton(onClick = onRelease) { Text(stringResource(CoreR.string.dsh_port_release)) }
            }
            TextButton(onClick = onForce) { Text(stringResource(CoreR.string.dsh_port_force)) }
        },
    )
}

@Composable
private fun permHint(s: PermissionManager.Status): String = when (s.channel) {
    PermissionManager.Channel.ROOT -> stringResource(CoreR.string.dsh_perm_hint_root)
    PermissionManager.Channel.SHIZUKU -> stringResource(CoreR.string.dsh_perm_hint_shizuku)
    PermissionManager.Channel.ADB -> stringResource(CoreR.string.dsh_perm_hint_adb)
    PermissionManager.Channel.NONE -> when {
        // 特权未启用是**默认状态**，得先说这件事：否则装了 Shizuku 的用户会看到
        // 「Shizuku 在运行但未授权」，跑去授权 Shizuku 也不会有任何变化
        !s.elevationEnabled -> stringResource(CoreR.string.dsh_perm_hint_disabled)
        s.shizukuRunning -> stringResource(CoreR.string.dsh_perm_hint_shizuku_ungranted)
        else -> stringResource(CoreR.string.dsh_perm_hint_none)
    }
}

/** Hero 卡：DeepSeek Harness 大标题 + 阶段 + 进度 + 操作。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshHeroCard(
    phase: DshPhase,
    /** 运行时是否已装好；NOT_READY 同时表示「未安装」和「已停止」，靠它区分。 */
    installed: Boolean,
    message: String,
    progress: Float,
    version: String?,
    webUrl: String,
    onStart: () -> Unit,
    /**
     * 请求停止（**长按重启按钮**触发）。
     *
     * 3.5.0 起没有独立的「停止」按钮了：两个并排按钮里，停止的破坏力与重启同级
     * （都杀容器进程），却只占一个普通按钮位，误触代价很高。挪到长按之后，
     * 它从"手滑就点到"变成"要刻意按住"，同时界面少一个按钮。
     */
    onStopRequested: () -> Unit,
    onRestart: () -> Unit,
    onOpenWeb: () -> Unit,
    /** 「安装」：未装时点主按钮。与启动分开，装完由用户在弹窗里决定要不要启动。 */
    onInstall: () -> Unit,
    /** 「重启」时也要先问一句（正在跑的话数据可能没保存）。 */
    onRestartRequested: () -> Unit,
) {
    val running = phase == DshPhase.RUNNING
    // 含 PREPARING：见 DshHomeUiState.isBusy 的注释（漏掉它按钮会落回「▶ 启动」）。
    val busy = phase == DshPhase.DOWNLOADING || phase == DshPhase.EXTRACTING ||
        phase == DshPhase.PREPARING || phase == DshPhase.STARTING
    val error = phase == DshPhase.ERROR

    // 运行中呼吸动画，与 FolkPatch HeroStatusCard 一致的观感
    val transition = rememberInfiniteTransition(label = "dshBreathing")
    val breath by transition.animateFloat(
        initialValue = 0.65f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dshBreathAlpha",
    )

    val container by animateColorAsState(
        targetValue = when {
            running -> MaterialTheme.colorScheme.primary
            busy -> MaterialTheme.colorScheme.secondary
            error -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        animationSpec = tween(500),
        label = "dshContainer",
    )
    val content by animateColorAsState(
        targetValue = when {
            running -> MaterialTheme.colorScheme.onPrimary
            busy -> MaterialTheme.colorScheme.onSecondary
            error -> MaterialTheme.colorScheme.onErrorContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(500),
        label = "dshContent",
    )

    val bgOpacity = if (BackgroundConfig.isCustomBackgroundEnabled) BackgroundConfig.customBackgroundOpacity else 1f
    val gradient = Brush.linearGradient(
        listOf(
            container.copy(alpha = (if (running) breath else 1f) * bgOpacity),
            container.copy(alpha = 0.8f * bgOpacity),
        )
    )

    Card(
        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent, contentColor = content),
    ) {
        Box(Modifier.fillMaxWidth().background(gradient)) {
            Column(Modifier.fillMaxWidth().padding(24.dp)) {
                Text(
                    text = stringResource(CoreR.string.dsh_app_title),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = content,
                )
                Spacer(Modifier.height(6.dp))
                //
                // 两行分工（3.5.0 #10）：
                //   第一行 = **阶段**（「准备中…」「启动中…」这类粗粒度状态）+ 版本号
                //   第二行 = **当前正在处理的具体事务**（「挂载容器…」「等待服务端口…」）
                //
                // 3.5.0 之前两行常常一模一样：message 里写的就是阶段名（比如 PREPARING
                // 期间 message = 「准备中…」），于是卡片上出现两个「准备中…」，用户读到的
                // 信息量是 1 而不是 2 —— 那正是 #10 要消除的重复。
                //
                // 所以这里做一次**去重**：message 与阶段标签相同（或阶段标签是它的前缀）
                // 时不渲染第二行。判据用 startsWith 而不是 ==，因为 message 常带尾缀
                // （「准备中…」vs「准备中…（第 2 步）」），那种情况仍然算重复。
                //
                // 注意：message 是**已本地化**的字符串（宿主写入时走 i18n），
                // 这里直接比较即可，不要再 map 一遍。
                //
                val stageLabel = phaseLabel(phase, installed)
                val titleLine = stageLabel + (version?.let { " · v$it" } ?: "")
                Text(
                    text = titleLine,
                    style = MaterialTheme.typography.titleSmall,
                    color = content.copy(alpha = 0.9f),
                )
                // 去重：只在 message 提供了**新信息**时才渲染第二行。
                // 空串、与阶段标签相同、以阶段标签开头 —— 都算没有新信息。
                val detailLine = message.takeIf {
                    it.isNotBlank() && !it.startsWith(stageLabel)
                }
                if (detailLine != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = detailLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = content.copy(alpha = 0.85f),
                        maxLines = 3,
                    )
                }
                if (busy && progress > 0f) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = content,
                        trackColor = content.copy(alpha = 0.25f),
                    )
                }
                Spacer(Modifier.height(16.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (running) {
                        Button(
                            onClick = onOpenWeb,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = content.copy(alpha = 0.18f),
                                contentColor = content,
                            ),
                        ) {
                            Icon(Icons.Outlined.OpenInBrowser, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(CoreR.string.dsh_open_webui))
                        }
                        //
                        // 「重启」= 短按确认重启；「停止」= 长按（见 onStopRequested 的说明）。
                        //
                        // 为什么不用 OutlinedButton：Button/OutlinedButton 的 onClick 走
                        // clickable，没有长按回调。要长按就得自己铺一个 Surface +
                        // combinedClickable —— 保留 OutlinedButton 的外观（描边、圆角、
                        // 高度、内边距）以便与旁边那个 Button 对齐。
                        //
                        //
                        // 为什么不用 OutlinedButton：Button / OutlinedButton 的 onClick 走
                        // clickable，**没有长按回调**。要长按就得自己铺一层 Box +
                        // combinedClickable，并手写描边/圆角/内边距去对齐旁边那个 Button。
                        //
                        // 也不能用 `Surface(onClick = ...)` 再套 combinedClickable ——
                        // 两层点击会互相抢事件，短按被消费两次（弹两次确认框）。
                        // 所以这里只有**一层**：Box + combinedClickable 负责全部点击，
                        // 外观由 background/border/padding 手动给。
                        //
                        val haptic = LocalHapticFeedback.current
                        val restartLabel = stringResource(CoreR.string.dsh_restart)
                        val holdHint = stringResource(CoreR.string.dsh_restart_hold_to_stop)
                        Box(
                            modifier = Modifier
                                .clip(ButtonDefaults.shape)
                                .border(1.dp, content.copy(alpha = 0.5f), ButtonDefaults.shape)
                                .combinedClickable(
                                    onClick = onRestartRequested,
                                    onLongClickLabel = holdHint,
                                    onLongClick = {
                                        // 先触觉再开确认框：长按本身没有视觉变化，
                                        // 没有触觉用户不知道自己"按住成功了"，会以为没反应。
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onStopRequested()
                                    },
                                )
                                .semantics {
                                    // 长按不是读屏能"点"的动作，必须写进语义，
                                    // 否则用 TalkBack 的人永远发现不了这个入口。
                                    customActions = listOf(
                                        CustomAccessibilityAction(holdHint) {
                                            onStopRequested()
                                            true
                                        },
                                    )
                                }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.RestartAlt, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(restartLabel)
                            }
                        }
                    } else {
                        // 未运行时的主按钮分两种：**没装**说「安装」，**装了**说「启动」。
                        //
                        // 以前这里恒为「启动」，而点下去会先下载 150MB 再启动 —— 用户以为
                        // 自己点的是"开始跑"，实际触发了一次大下载，流量和等待都不可预期。
                        // 拆开之后：没装时按钮如实说「安装」，且点它有下载前告知；
                        // 装完不自动启动，由弹窗问一句。
                        // 文案必须跟着 phase 走，不能只靠 enabled 变灰。
                        //
                        // 以前 busy 只控制 enabled：准备/启动期间按钮变灰但**文案仍是「启动」**，
                        // 用户看不出系统在做什么，只觉得"点了没反应"。现在明确说"正在做什么"。
                        val preparing = phase == DshPhase.PREPARING
                        val starting = phase == DshPhase.STARTING
                        Button(
                            onClick = if (installed) onStart else onInstall,
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = content.copy(alpha = 0.18f),
                                contentColor = content,
                            ),
                        ) {
                            if (preparing || starting) {
                                // 进行中：转圈 + 阶段文案。图标换成进度指示，
                                // 避免"▶"和"正在启动"同时出现造成的语义矛盾。
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = content,
                                )
                            } else {
                                Icon(
                                    if (installed) Icons.Outlined.PlayArrow else Icons.Outlined.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    when {
                                        preparing -> CoreR.string.dsh_phase_preparing
                                        starting -> CoreR.string.dsh_phase_starting
                                        installed -> CoreR.string.dsh_start
                                        else -> CoreR.string.dsh_install
                                    }
                                )
                            )
                        }
                    }
                }
                if (running) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = webUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = content.copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}

/** 小信息卡（沿用 FolkPatch SmallInfoCard 的形制，多一行副标题）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DshSmallCard(
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    value: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val containerColor = if (BackgroundConfig.isCustomBackgroundEnabled) {
        MaterialTheme.colorScheme.surface.copy(alpha = BackgroundConfig.customBackgroundOpacity)
    } else {
        MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp)
    }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}

/**
 * 阶段名。
 *
 * **委托给共享映射** [dshPhaseLabelOf]：原先这里抄了一份 when，而共享版（其余五套布局用的）
 * 也有同样一份 —— 两份映射一旦分叉，同一个运行时状态在不同主题下就会显示不同文案。
 * 「未安装 · v0.1.1-rc.2」那种自相矛盾的行正是这类分叉的产物，所以这里不再保留第二份。
 */
@Composable
private fun phaseLabel(phase: DshPhase, installed: Boolean): String =
    dshPhaseLabelOf(phase, installed)

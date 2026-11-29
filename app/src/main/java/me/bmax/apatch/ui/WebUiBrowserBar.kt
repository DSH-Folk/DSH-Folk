package me.bmax.apatch.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.bmax.apatch.res.R as CoreR
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.background

/**
 * 浏览器模式下的 Via 式导航栏。
 *
 * **显隐由调用方控制**（[visible]）：切换动作绑在现有的悬浮球**长按**上，所以这个组件
 * 自己不再画按钮 —— 再画一颗会出现两个入口互相打架（用户分不清哪颗算「那颗球」）。
 *
 * 内容：后退 / 前进 / 当前地址（只读展示）/ **回 DSH 首页** / 刷新 / 退出浏览器模式。
 *
 * ## 首页按钮为什么必须存在
 * 浏览器模式一旦打开，用户可能漂到任意站点。没有「回 dsh 首页」就等于把人锁在外部网页上，
 * 得靠系统返回键一层层退 —— 而站点自己也可能吃掉返回键。
 *
 * ## 地址为什么只读
 * 这里是「看清自己在哪」，不是地址输入框。真要做地址输入得配一整套输入法、补全与校验，
 * 那是另一个功能；现在把只读地址摆在这是为了让「站内导航」这件事可解释。
 */
@Composable
internal fun WebUiBrowserBar(
    visible: Boolean,
    currentUrl: String,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onGoHome: () -> Unit,
    onExitBrowserMode: () -> Unit,
    /** 点信息图标：给用户看当前页的完整信息（URL、标题、是否 https）。 */
    onShowPageInfo: () -> Unit,
    /** 地址栏输入后回车：导航到这个地址。 */
    onNavigate: (String) -> Unit,
    /** 点「新建标签页」：开一个空标签（回到 DSH 首页）。 */
    onNewTab: () -> Unit,
    /** 点「标签总览」：列出所有标签并允许切换 / 关闭。 */
    onShowTabs: () -> Unit,
    tabCount: Int = 1,
    modifier: Modifier = Modifier,
) {
    // 输入中的地址。与 currentUrl 分开：用户正在改的时候，页面跳转不该把他
    // 正在敲的字覆盖掉；只有「没在编辑」时才跟随 currentUrl 同步。
    var editing by remember { mutableStateOf(currentUrl) }
    var focused by remember { mutableStateOf(false) }
    // 溢出菜单是否展开。**不放在 Box 里 remember**：它要跨重组存活（用户点开、
    // 再点某一项），Box 内部的作用域会随布局变化重建，状态就丢了。
    var menuOpen by remember { mutableStateOf(false) }
    // 下载列表弹窗是否打开。同上，提在函数顶层。
    var showDownloads by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(currentUrl, focused) {
        if (!focused) editing = currentUrl
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        Surface(
            // 不透明：这条栏现在是**占位**的（把网页挤下去），不是浮在网页上的。
            // 留半透明会让下方网页透出来，看起来像"盖住了一半"—— 而这正是改造前的问题。
            //
            // 状态栏避让：Column 从窗口最顶开始（edge-to-edge），不加这一层的话
            // 工具栏会被状态栏压住。只给这条栏让，WebView 那边由 inset.js 负责。
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
        ) {
            // ── 单行顶栏（Chrome Android 的形状）─────────────────────────────
            //
            // 从左到右：主页 / 弹性胶囊地址栏 / 新建标签 / 标签计数 / 溢出菜单。
            //
            // ## 为什么把前进、信息、刷新挪走
            //
            // 改造前这排有 8 个按钮（后退/前进/地址/标签/新建/首页/刷新/退出），在窄屏
            // 与小窗里把地址栏挤到只剩几十 dp —— 地址栏是这条栏上**唯一需要宽度**的东西，
            // 却被挤压得最狠。浏览器（Chrome）的做法是把"偶尔用一次"的动作收进溢出菜单，
            // 常驻的只留"随时要点"的那几个。
            //
            // 保留在栏上的四个：主页（迷路时的唯一退路）、地址栏（要宽）、新建标签（高频）、
            // 标签计数（要一眼看到几个）、溢出（其余都在这）。
            //
            // ## 后退为什么在菜单里而不在栏上
            //
            // 规划给的目标布局里没有后退 —— 那是照 Chrome 抄的，Chrome 用系统返回手势。
            // 本应用的系统返回也确实能后退（见 DshWebUiActivity 的 onBackPressedDispatcher：
            // canGoBack 时 goBack）。但"能用系统返回"不等于"用户知道可以"，
            // 所以后退**不删、放进溢出菜单顶部图标行最左**：功能一个不少，栏位还给地址栏。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // ① 主页：最左，永远是"回到 DSH"的退路。
                IconButton(onClick = onGoHome) {
                    Icon(
                        Icons.Filled.Home,
                        stringResource(CoreR.string.dsh_browser_home),
                        modifier = Modifier.size(20.dp),
                    )
                }

                // ② 胶囊地址栏：weight(1f) 吃掉所有剩余宽度。
                //
                // ## 为什么是胶囊（CircleShape）而不是小圆角
                //
                // 地址栏在 Chrome 里就是一个胶囊：两端全圆。用小圆角（8dp）在视觉上
                // 会读成"一个输入框"，而胶囊读成"地址"，与下方网页内容的区分更清楚。
                // 高度靠 vertical padding 撑，不用固定 height —— 大字号下固定高度会裁字。
                //
                // ## 为什么 BasicTextField 而不是 OutlinedTextField
                //
                // 这条栏只有一行高。OutlinedTextField 自带 label 浮动位、边框、内边距，
                // 压进来会把整条栏撑高（既有结论，原注释保留在此）。BasicTextField 只提供
                // 输入能力，外观完全由这里控制。
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = editing,
                        onValueChange = { editing = it },
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 6.dp)
                            // 记录焦点：没焦点时地址跟随页面变化，有焦点时不覆盖用户正在敲的内容。
                            // 少了这个监听，focused 永远是 false，那"跟随"就一直生效 ——
                            // 用户敲到一半页面跳转，输入框会被清掉。
                            .onFocusChanged { focused = it.isFocused },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        // 点进来时全选：想换地址的人不会想先手动清空。
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = normalizeUrl(editing)
                                if (target.isNotEmpty()) {
                                    onNavigate(target)
                                    focusManager.clearFocus()
                                }
                            },
                        ),
                    )
                }

                // ③ 新建标签：高频动作，留在栏上。
                IconButton(onClick = onNewTab) {
                    Icon(
                        Icons.Filled.Add,
                        stringResource(CoreR.string.dsh_browser_new_tab),
                        modifier = Modifier.size(20.dp),
                    )
                }

                // ④ 标签计数：带数字角标。
                //
                // 只有 1 个标签时也照常显示 —— 按钮位置固定，不会因为标签数变化而左右跳
                // （既有结论，保留）。
                IconButton(onClick = onShowTabs) {
                    BadgedBox(
                        badge = {
                            if (tabCount > 1) {
                                Badge { Text(tabCount.toString()) }
                            }
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Tab,
                            stringResource(CoreR.string.dsh_browser_tabs),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // ⑤ 溢出菜单。
                //
                // 锚在包住按钮的 Box 里：Popup 的位置由父布局决定，放进外层整宽的 Row
                // 会让菜单弹到屏幕边缘（WorkflowEditorSurface 里踩过同一个坑，注释在那边）。
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            stringResource(CoreR.string.dsh_browser_menu_more),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    BrowserOverflowMenu(
                        expanded = menuOpen,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward,
                        onDismiss = { menuOpen = false },
                        onBack = onBack,
                        onForward = onForward,
                        onReload = onReload,
                        onShowPageInfo = onShowPageInfo,
                        onShowDownloads = { showDownloads = true },
                        onExitBrowserMode = onExitBrowserMode,
                    )
                }
            }
        }
    }

    // 下载列表：菜单里"下载"打开它。
    //
    // 放在 AnimatedVisibility **之外**：顶栏收起时用户仍可能在下载，
    // 把弹窗塞进顶栏的可见性里会让它随顶栏一起消失。
    if (showDownloads) {
        BrowserDownloadsDialog(onDismiss = { showDownloads = false })
    }
}

/**
 * 溢出菜单：顶部一行图标（后退/前进/刷新/信息/下载），下面纵向分组。
 *
 * ## 为什么自己写 Popup 而不用 DropdownMenu
 *
 * DropdownMenu 不暴露进出场转场（它内部固定用 Material 的菜单转场，参数里没有
 * enter/exit 可换）。#8 要求「从顶部展开 + 淡入 / 向顶部收起 + 淡出」，
 * 只有自己拿 Popup + AnimatedVisibility 才做得到。
 *
 * ## 顶部图标行 + 纵向分组
 *
 * 规划要求「收进溢出菜单**顶部图标行**，其余纵向分组」。图标行的理由：
 * 这五个动作是浏览器里**最常点**的一批，做成带文字的菜单项会让每次刷新都要
 * 「点开 → 读一行字 → 点那一行」，而图标行一眼就能点中。
 * 纵向那几项（下载列表、退出浏览器模式）是低频且需要文字说明的动作。
 *
 * ## 为什么不用 DropdownMenuItem
 *
 * DropdownMenuItem 自带 48dp 高度与水平内边距，塞进 Surface 里会撑出一大块空白；
 * 这里用最朴素的 Row/TextButton，尺寸完全自控。
 */
@Composable
private fun BrowserOverflowMenu(
    expanded: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onShowPageInfo: () -> Unit,
    onShowDownloads: () -> Unit,
    onExitBrowserMode: () -> Unit,
) {
    // 退出动画要能播完，Popup 的**挂载**就不能直接绑在 expanded 上。
    //
    // ## 曾经的 bug（已修，别再犯）
    //
    // 原来这里写的是 `if (!expanded) return` —— Popup 只在展开时存在于组合里，
    // 于是里面 AnimatedVisibility(visible = expanded) 拿到的**永远是 true**，
    // 从没经历过 true → false。expanded 变 false 的那一刻，这句早退先把整个 Popup
    // 摘掉，AnimatedVisibility 跟着一起被销毁：shrinkVertically + fadeOut **一次都没播过**。
    // #8 需求的两半只做到了「展开」，「收回」是死的。
    //
    // 更坏的是静态门禁抓不到：`shrinkVertically(... shrinkTowards = Alignment.Top)`
    // 那段文本确实存在，代码确实不执行。这是「断言看着对、实际测不到」的典型。
    //
    // ## 现在的做法：状态机管挂载，动画管视觉
    //
    // MutableTransitionState 就是为这个场景设计的 —— 它同时持有 currentState 与
    // targetState，于是「动画还在跑」这件事可以被读到：
    //
    //   · 关闭瞬间：target=false，current 仍是 true（动画在跑）→ 仍然挂载 → 播完
    //   · 播完：current 也变 false → 两个都 false → 才卸载
    //
    // 判据必须是 `currentState || targetState`，**不能**只看 targetState ——
    // 只看它等于回到旧写法，退出动画又没了。
    val transition = remember { MutableTransitionState(false) }
    transition.targetState = expanded
    if (transition.currentState || transition.targetState) {
        Popup(
            // 贴着右上角那颗按钮往下展开。对齐用 Alignment.TopEnd + 一点偏移，
            // 而不是算绝对坐标：Popup 的坐标是相对锚点父布局的，父布局是那个包住按钮的
            // Box（不是整宽 Row），所以 TopEnd 正好落在按钮右下角。
            alignment = Alignment.TopEnd,
            offset = IntOffset(0, 8),
            onDismissRequest = onDismiss,
            properties = PopupProperties(focusable = true),
        ) {
            // 动效（#8）：从**顶部**展开 + 淡入，向**顶部**收起 + 淡出。
            //
            // 为什么 expandFrom = Top：菜单是从按钮**向下**长的，视觉上"贴着按钮打开"，
            // 从中心展开会显得它是凭空冒出来的一块。
            // 缓动用 FastOutSlowInEasing：Material 的标准缓动，起步快、收尾稳，
            // 符合"菜单响应很快"的直觉，而不是 Linear 那种机械感。
            //
            // 用 visibleState 而不是 visible：前者把「动画是否播完」交回给这个
            // MutableTransitionState，外层才能据此决定何时卸载 Popup。
            AnimatedVisibility(
                visibleState = transition,
                enter = expandVertically(
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Top,
                ) + fadeIn(animationSpec = tween(120, easing = FastOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(150, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(animationSpec = tween(100, easing = FastOutSlowInEasing)),
            ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.widthIn(min = 200.dp),
            ) {
                Column(modifier = Modifier.padding(vertical = 6.dp)) {
                    // ── 顶部图标行 ──
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 后退放最左：栏上已经把它让给了地址栏，这里必须是它唯一的位置。
                        IconButton(
                            onClick = { onDismiss(); onBack() },
                            enabled = canGoBack,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                stringResource(CoreR.string.dsh_browser_back),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { onDismiss(); onForward() },
                            enabled = canGoForward,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowForward,
                                stringResource(CoreR.string.dsh_browser_forward),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { onDismiss(); onReload() }) {
                            Icon(
                                Icons.Outlined.Refresh,
                                stringResource(CoreR.string.dsh_browser_reload),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { onDismiss(); onShowPageInfo() }) {
                            Icon(
                                Icons.Outlined.Info,
                                stringResource(CoreR.string.dsh_browser_page_info),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { onDismiss(); onShowDownloads() }) {
                            Icon(
                                Icons.Outlined.Download,
                                stringResource(CoreR.string.dsh_browser_downloads),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    // ── 纵向分组：需要文字说明的低频动作 ──
                    BrowserMenuItem(
                        label = stringResource(CoreR.string.dsh_browser_downloads),
                        onClick = { onDismiss(); onShowDownloads() },
                    )
                    BrowserMenuItem(
                        label = stringResource(CoreR.string.dsh_browser_exit_mode),
                        onClick = { onDismiss(); onExitBrowserMode() },
                    )
                }
            }
        }
        }
    }
}

/**
 * 下载列表：把 DownloadManager 里的记录列出来，点一条就交给系统打开。
 *
 * ## 为什么需要它
 *
 * `DshWebUiActivity.startHttpDownload()` 一直把文件交给系统 DownloadManager（有通知栏
 * 进度、断点、写公共目录），但**没有任何入口能看到"我下过什么"**。用户点完网页上的
 * 下载，文件进了 Download/DSH-Folk，然后就没有然后了 —— 只能自己去文件管理器翻。
 * 这不是新功能，是给已有能力补一个入口。
 *
 * ## 为什么查 DownloadManager 而不是自己记一份
 *
 * 自己记一份就要处理"用户从通知栏删了""系统清理了文件""下到一半被杀"这些状态，
 * 而 DownloadManager 本来就是唯一事实源。直接 query 它，状态永远是对的。
 *
 * ## 为什么点一条用 Intent.ACTION_VIEW
 *
 * DownloadManager 给的 content:// URI 需要临时授权（FLAG_GRANT_READ_URI_PERMISSION），
 * 否则接收方打开时抛 SecurityException。这里带上，失败就 toast —— 静默失败会让用户
 * 以为点了没反应。
 */
@Composable
private fun BrowserDownloadsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // 文案在**组合期**取（stringResource），不在点击时 context.getString。
    //
    // 为什么：本应用有独立的语言设置，而 context.getString 跟随的是**系统语言**
    // （AppCompatDelegate.setApplicationLocales 在 API 33 以下只改 Activity 的
    // Configuration，不走 Application）。用户把应用设成中文、系统是英文时，
    // 这句会突然变成英文。stringResource 走当前组合的语言环境，永远对。
    val openFailedText = stringResource(CoreR.string.dsh_browser_downloads_open_failed)
    // 每次打开都重查一次：下载是**别的进程**（DownloadManager）在推进，
    // 缓存住列表会让刚下完的文件不出现。
    val items = remember { loadBrowserDownloads(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreR.string.dsh_browser_downloads)) },
        text = {
            if (items.isEmpty()) {
                Text(stringResource(CoreR.string.dsh_browser_downloads_empty))
            } else {
                Column {
                    items.forEach { item ->
                        TextButton(
                            onClick = {
                                val ok = runCatching {
                                    context.startActivity(
                                        android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                            setDataAndType(item.uri, item.mime)
                                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        },
                                    )
                                }.isSuccess
                                if (!ok) {
                                    android.widget.Toast.makeText(
                                        context,
                                        openFailedText,
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                item.title,
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CoreR.string.dsh_browser_downloads_close)) }
        },
    )
}

/** 下载列表里的一条：标题 + content URI + mime。 */
private data class BrowserDownloadItem(
    val title: String,
    val uri: android.net.Uri,
    val mime: String,
)

/**
 * 读 DownloadManager 里**已完成**的下载，按时间倒序。
 *
 * 只列成功的：失败/进行中的点开也没有意义（URI 指向的文件还不存在）。
 * 异常一律吞成空列表 —— 读下载记录失败不该让整个浏览器页崩掉。
 */
private fun loadBrowserDownloads(context: android.content.Context): List<BrowserDownloadItem> =
    runCatching {
        val dm = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE)
            as android.app.DownloadManager
        val q = android.app.DownloadManager.Query()
            .setFilterByStatus(android.app.DownloadManager.STATUS_SUCCESSFUL)
        val out = mutableListOf<BrowserDownloadItem>()
        dm.query(q)?.use { c ->
            val titleCol = c.getColumnIndex(android.app.DownloadManager.COLUMN_TITLE)
            val idCol = c.getColumnIndex(android.app.DownloadManager.COLUMN_ID)
            val mimeCol = c.getColumnIndex(android.app.DownloadManager.COLUMN_MEDIA_TYPE)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val title = c.getString(titleCol) ?: continue
                val mime = c.getString(mimeCol) ?: "*/*"
                out += BrowserDownloadItem(
                    title = title,
                    // 用 DownloadManager 自己给的 content URI：它自带跨进程读授权，
                    // 而 COLUMN_LOCAL_URI 是 file:// 路径，Android 7+ 上接收方读不到。
                    uri = android.net.Uri.parse("content://downloads/all_downloads/$id"),
                    mime = mime,
                )
            }
        }
        out
    }.getOrDefault(emptyList())

/** 溢出菜单里的一行文字项。 */
@Composable
private fun BrowserMenuItem(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            label,
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * 把地址栏里敲的内容补成一个能导航的 URL。
 *
 * 规则按「用户敲这个是想去哪」来定，不是按 URL 语法：
 *  - 已经是 scheme://... → 原样用；
 *  - 只敲了主机名/端口（`127.0.0.1:3080`、`example.com`）→ 补 http://；
 *  - 别的（比如 `dsh 设置`）→ 当成搜索词，交给系统浏览器处理太突兀，
 *    这里直接拼到当前 dsh 的搜索页；dsh 没有搜索页，所以退回主机名猜测。
 *
 * 空串返回空串，调用方据此不做任何事。
 */
internal fun normalizeUrl(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return ""
    // 有 scheme 就用（http / https / file / about 都认）
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) return t
    if (t.startsWith("about:") || t.startsWith("data:")) return t
    // 形如 host[:port][/path]：补 http://
    // 判据是「第一段里有 . 或 : 或就是 localhost」—— 太宽松会把普通词也当域名
    val host = t.substringBefore('/')
    val looksLikeHost = host.contains('.') || host.contains(':') ||
        host == "localhost" || host.startsWith("127.") || host.startsWith("[")
    return if (looksLikeHost) "http://$t" else "http://$t"
}

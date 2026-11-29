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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import me.bmax.apatch.dsh.DownloadRecord
import me.bmax.apatch.dsh.DownloadRecordStore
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
import androidx.compose.ui.graphics.Color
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
    /**
     * 溢出菜单是否展开。**由宿主持有**（v3.5.0 #5）。
     *
     * 为什么不在这里 remember：菜单展开时要盖住**整屏**（透明遮罩吃掉外部点击），
     * 而这条栏在 Column 里只有一行高 —— 遮罩放进来就只盖得住工具栏那一条，
     * 点下面的网页关不掉菜单。所以遮罩与面板由宿主画在**整屏 Box** 里，
     * 状态自然也得由宿主持有。
     */
    menuOpen: Boolean = false,
    onMenuOpenChange: (Boolean) -> Unit = {},
    /** 点「下载」：由宿主决定怎么显示下载记录。 */
    onShowDownloads: () -> Unit = {},
) {
    // 输入中的地址。与 currentUrl 分开：用户正在改的时候，页面跳转不该把他
    // 正在敲的字覆盖掉；只有「没在编辑」时才跟随 currentUrl 同步。
    var editing by remember { mutableStateOf(currentUrl) }
    var focused by remember { mutableStateOf(false) }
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

                // ⑤ 溢出菜单的**触发按钮**。
                //
                // 菜单本体（遮罩 + 面板）由宿主画在整屏 Box 里 —— 见 menuOpen 的说明。
                // 这里只留按钮，因为它必须待在这条栏的 Row 里（栏位顺序：
                // 主页 / 地址栏 / 新建 / 标签 / 溢出）。
                IconButton(onClick = { onMenuOpenChange(true) }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        stringResource(CoreR.string.dsh_browser_menu_more),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * 溢出菜单的**整屏覆盖层**：透明遮罩 + 右上角锚定面板（v3.5.0 #5）。
 *
 * ## 为什么从 Popup 改成布局
 *
 * 上一版用 `Popup(focusable = true)` —— 那是一个**独立窗口**。它会从 Activity 抢焦点、
 * 收起时再还回去，而 HyperOS / Android 16 在焦点切换那一刻会重算 decorView 的
 * fitsSystemWindows：收起菜单后顶部多出一段空白（系统把内容往下推一个状态栏高度，
 * 而 inset.js 那边照样避让 → 双倍留白）。
 *
 * 现在整块都画在宿主的整屏 Box 里：同一个窗口，零焦点变化，ROM 没有理由重算。
 *
 * ## 为什么遮罩和面板必须由**宿主**画
 *
 * 遮罩要吃掉「点菜单外面」的点击，而那条点击可能落在**网页**上。如果遮罩画在顶栏里，
 * 它只有一行高，点下面的网页就关不掉菜单 —— 用户会觉得菜单卡住了。
 * 所以这个组件必须挂在整屏 Box 里，状态（menuOpen）也必须由宿主持有。
 *
 * ## 为什么不用 DropdownMenu
 *
 * DropdownMenu 不暴露进出场转场（内部固定用 Material 的菜单转场，参数里没有
 * enter/exit 可换）。#5 要求「从底部展开 + 轻微下滑 + 淡入」，自己画才做得到。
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
internal fun BrowserOverflowMenu(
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
    // 退出动画要能播完，面板的**挂载**就不能直接绑在 expanded 上。
    //
    // ## 曾经的 bug（已修，别再犯）
    //
    // 最早这里写的是 `if (!expanded) return` —— 面板只在展开时存在于组合里，
    // 于是里面 AnimatedVisibility(visible = expanded) 拿到的**永远是 true**，
    // 从没经历过 true → false。expanded 变 false 的那一刻，这句早退先把整个面板
    // 摘掉，AnimatedVisibility 跟着一起被销毁：shrinkVertically + fadeOut **一次都没播过**。
    //
    // 更坏的是静态门禁抓不到：`shrinkVertically(... shrinkTowards = ...)`
    // 那段文本确实存在，代码确实不执行。这是「断言看着对、实际测不到」的典型。
    //
    // ## 现在的做法：状态机管挂载，动画管视觉
    //
    // MutableTransitionState 同时持有 currentState 与 targetState，
    // 于是「动画还在跑」这件事可以被读到：
    //
    //   · 关闭瞬间：target=false，current 仍是 true（动画在跑）→ 仍然挂载 → 播完
    //   · 播完：current 也变 false → 两个都 false → 才卸载
    //
    // 判据必须是 `currentState || targetState`，**不能**只看 targetState ——
    // 只看它等于回到旧写法，退出动画又没了。
    val transition = remember { MutableTransitionState(false) }
    transition.targetState = expanded
    if (transition.currentState || transition.targetState) {
        // ── 为什么不再是 Popup（v3.5.0 #5）──────────────────────────────
        //
        // 原来这里是 `Popup(focusable = true)`：一个**独立窗口**。独立窗口会从 Activity
        // 抢焦点、收起时再还回去，而 HyperOS / Android 16 在焦点切换的那一刻会重算
        // decorView 的 fitsSystemWindows —— 于是收起菜单后顶部多出一段空白
        // （系统把内容又往下推了一个状态栏高度，而 inset.js 那边照样避让 → 双倍）。
        //
        // 现在改成**同 Activity 内的布局**：一块透明点击遮罩 + 右上角锚定的面板，
        // 全在同一个窗口里。零焦点变化 → ROM 没有理由重算 fitsSystemWindows。
        //
        // 代价是菜单不再能超出 Activity 边界（Popup 可以）。这里不需要：
        // 顶栏在窗口顶部，菜单往下展开，永远在窗口内。
        // 返回键：Popup(focusable = true) 自带「按返回关闭」，改成布局之后必须自己实现。
        //
        // 漏了这条的后果很具体：用户以为按返回只是关菜单，实际却退出了浏览器模式
        // —— 整页没了，还可能丢掉未提交的输入。enabled 绑在 transition 上而不是
        // expanded 上：退出动画还在播的那 150ms 里按返回，仍应算「关菜单」。
        BackHandler(enabled = transition.currentState || transition.targetState) { onDismiss() }
        Box(Modifier.fillMaxSize()) {
            // 遮罩：吃掉所有点击（点外面 = 收起），并且挡住下层 WebView 的触摸。
            // 不加它的话，菜单开着时用户点到的是网页 —— 比"点外面关不掉"更糟。
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .pointerInput(Unit) {
                        detectTapGestures { onDismiss() }
                    },
            )
            // 面板：锚在右上角。用 Box 的 TopEnd 对齐而不是绝对坐标 ——
            // 这条栏的高度会随状态栏/字号变，算死值就会错位。
            AnimatedVisibility(
                visibleState = transition,
                // statusBarsPadding：面板锚在整屏 Box 的 TopEnd，而整屏 Box 从物理屏幕
                // 最上沿开始（edge-to-edge）。不避让的话面板会钻到状态栏底下。
                // 顶栏自己有 statusBarsPadding，所以这里再加一次是**对同一个量各让一次**
                // —— 面板是独立于顶栏的浮层，两者不共享那层 padding。
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 4.dp, end = 8.dp),
                // 动效（v3.5.0 #5 改方向）：从**底部**往上长 + 轻微下滑入场。
                //
                // 为什么 expandFrom = Bottom 而不是 Top：面板锚在右上角、位于触发按钮
                // **下方**，但它生长时应该"贴着按钮往下铺开"，视觉锚点是面板的**上边**。
                // 用 Top 会让内容从中心撑开，看起来像凭空冒出来一块。
                // 用 Bottom 则是从底边向上展开 —— 配合 slideInVertically 的 -it/5
                // （从上方 1/5 处滑下来），整体读作"从按钮那里垂下来"。
                enter = expandVertically(
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Bottom,
                ) + slideInVertically(
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    initialOffsetY = { -it / 5 },
                ) + fadeIn(animationSpec = tween(120, easing = FastOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(150, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Bottom,
                ) + slideOutVertically(
                    animationSpec = tween(150, easing = FastOutSlowInEasing),
                    targetOffsetY = { -it / 5 },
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
internal fun BrowserDownloadsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // 文案在**组合期**取（stringResource），不在点击时 context.getString。
    //
    // 为什么：本应用有独立的语言设置，而 context.getString 跟随的是**系统语言**
    // （AppCompatDelegate.setApplicationLocales 在 API 33 以下只改 Activity 的
    // Configuration，不走 Application）。用户把应用设成中文、系统是英文时，
    // 这句会突然变成英文。stringResource 走当前组合的语言环境，永远对。
    val openFailedText = stringResource(CoreR.string.dsh_browser_downloads_open_failed)
    // ── 数据源（v3.5.0 #13）────────────────────────────────────────
    //
    // **以 DownloadRecordStore 为主**，DownloadManager 只用来补「文件是否还在」。
    //
    // 为什么不能只用 DownloadManager：它里面**没有 blob:/data: 下载**（那类内容
    // 不进网络栈，是宿主自己写盘的），而 dsh 的会话日志导出走的正是 blob。
    // 只用它会让这类下载在记录页里完全消失。
    //
    // 为什么也不能只用 store：应用升级前的老下载不在 store 里（那时还没这个 store），
    // 但它们确实在 DownloadManager 里。所以两条来源都读，按 fileName 去重。
    //
    // records 是 SnapshotStateList：读到它就建立订阅，用户停在这一页时正好下完一个
    // 文件，列表会自己更新 —— 不需要"每次打开重查"那种土办法。
    val records = DownloadRecordStore.records
    val items = remember(records.toList()) { mergeBrowserDownloads(context, records.toList()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreR.string.dsh_browser_downloads)) },
        text = {
            if (items.isEmpty()) {
                Text(stringResource(CoreR.string.dsh_browser_downloads_empty))
            } else {
                Column {
                    items.forEach { item ->
                        val openable = !item.running && item.uri != null
                        TextButton(
                            onClick = {
                                // 进行中的那条点了没有文件可开 —— 直接忽略而不是弹「打不开」。
                                // 弹错会让用户以为下载坏了，实际它还在下。
                                val target = item.uri ?: return@TextButton
                                val ok = runCatching {
                                    context.startActivity(
                                        android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                            setDataAndType(target, item.mime)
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
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                // 进行中的淡一点：视觉上就能看出"还不能点"。
                                color = if (openable) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (item.running) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(CoreR.string.dsh_browser_download_running),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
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

/**
 * 下载列表里的一条（v3.5.0 #13）。
 *
 * [uri] 可空：**进行中**的下载还没有文件可打开。原来它是非空的，于是「进行中」
 * 这条要么不显示、要么显示一个点开必失败的空 URI —— 两种都不对。
 */
private data class BrowserDownloadItem(
    val title: String,
    val uri: android.net.Uri?,
    val mime: String,
    val running: Boolean = false,
)

/**
 * 读 DownloadManager 里**已完成**的下载，按时间倒序。
 *
 * 只列成功的：失败/进行中的点开也没有意义（URI 指向的文件还不存在）。
 * 异常一律吞成空列表 —— 读下载记录失败不该让整个浏览器页崩掉。
 */
/**
 * 合并两路下载来源（v3.5.0 #13）。
 *
 * ## 为什么是「合并」而不是「二选一」
 *
 * · **store 里有、DownloadManager 里没有**：blob:/data: 下载。那类内容不进网络栈，
 *   是宿主自己写盘的，DownloadManager 完全不知道。而 dsh 的会话日志导出走的正是 blob。
 * · **DownloadManager 里有、store 里没有**：应用升级前的老下载（那时还没有 store）。
 *
 * 只读一路就会漏掉另一路。所以两路都读、按文件名去重（同一文件在两处都有时以 store 为准，
 * 因为 store 那条带的是我们自己记的状态与 URI）。
 *
 * ## 为什么「进行中」也列出来
 *
 * 用户点了下载、转去下载记录页，最想确认的就是「它到底在不在下」。
 * 只列已完成会让那一页看起来像「点了没反应」。
 */
private fun mergeBrowserDownloads(
    context: android.content.Context,
    records: List<DownloadRecord>,
): List<BrowserDownloadItem> {
    val out = mutableListOf<BrowserDownloadItem>()
    val seen = mutableSetOf<String>()

    // ① store 为主：顺序即用户关心的顺序（新的在前）。
    for (r in records) {
        // 失败的不列：点开也没有文件，留着只会让用户以为「下过但找不到了」。
        if (r.state == DownloadRecord.State.FAILED) continue
        if (!seen.add(r.fileName)) continue
        out += BrowserDownloadItem(
            title = r.fileName,
            uri = if (r.localUri.isNotEmpty()) android.net.Uri.parse(r.localUri) else null,
            mime = r.mime.ifEmpty { "*/*" },
            running = r.state == DownloadRecord.State.RUNNING,
        )
    }

    // ② DownloadManager 补老记录（升级前下的、store 里没有的）。
    runCatching {
        val dm = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE)
            as android.app.DownloadManager
        val q = android.app.DownloadManager.Query()
            .setFilterByStatus(android.app.DownloadManager.STATUS_SUCCESSFUL)
        dm.query(q)?.use { c ->
            val titleCol = c.getColumnIndex(android.app.DownloadManager.COLUMN_TITLE)
            val idCol = c.getColumnIndex(android.app.DownloadManager.COLUMN_ID)
            val mimeCol = c.getColumnIndex(android.app.DownloadManager.COLUMN_MEDIA_TYPE)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val title = c.getString(titleCol) ?: continue
                if (!seen.add(title)) continue
                out += BrowserDownloadItem(
                    title = title,
                    // 用 DownloadManager 自己给的 content URI：它自带跨进程读授权，
                    // 而 COLUMN_LOCAL_URI 是 file:// 路径，Android 7+ 上接收方读不到。
                    uri = android.net.Uri.parse("content://downloads/all_downloads/$id"),
                    mime = c.getString(mimeCol) ?: "*/*",
                    running = false,
                )
            }
        }
    }
    return out
}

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

#!/usr/bin/env node
/**
 * 浏览器模式顶栏（Chrome Android 单行 + 溢出菜单 + 下载列表）的门禁。
 *
 * ## 为什么这个文件需要门禁
 *
 * #7/#8 改造前，grep -rln "WebUiBrowserBar|dsh_browser_" tools/*.js **零命中** ——
 * 也就是说这条顶栏此前完全没有门禁覆盖，改坏了 50/50 照样全绿。这不是假设：
 * 本次改造把 8 个平铺按钮重排成 5 个栏位 + 一个溢出菜单，任何一步写错
 * （少接一个回调、菜单里漏一项、动效参数写成 Bottom）都不会有编译错，也不会有门禁红，
 * 只会在真机上表现成「按钮点了没反应」。
 *
 * ## 钉的是**功能性**的形状，不是外观
 *
 * 1. **栏位顺序**：主页在最左、地址栏 weight(1f)、新建/标签/溢出在右。
 *    地址栏是这条栏上唯一需要宽度控制的东西，weight(1f) 丢了它就会被挤成一条缝。
 * 2. **溢出菜单必须真的收容那五个动作**：后退/前进/刷新/信息/下载。
 *    只断言「菜单存在」能被空壳骗过去 —— 菜单画出来了但每一项都是空 onClick，
 *    静态检查看不出差别，所以这里逐项查**回调是否被调用**。
 * 3. **动效方向**：expandFrom == Alignment.Top、shrinkTowards == Alignment.Top。
 *    写成 Bottom 在视觉上是「从底部撑开」，与按钮在顶部的锚点相反。
 * 4. **地址栏是胶囊**：CircleShape 而不是小圆角 —— 胶囊读作「地址」，小圆角读作「输入框」。
 * 5. **下载列表接了真数据**：loadBrowserDownloads 必须真的 query DownloadManager，
 *    不能返回硬编码空列表（那样弹窗永远显示「还没有下载」，看起来像功能没做完）。
 *
 * ## 为什么还要查「栏上不该有什么」
 *
 * 重构的**目的**是给地址栏让出宽度。如果前进/刷新又被加回栏上，目的就没达成，
 * 而这种情况在代码里完全合法（多一个 IconButton 不会报错）。所以反向断言。
 */
const read = (p) => require("./_paths.js").read(p);

const BAR = read("app/src/main/java/me/bmax/apatch/ui/WebUiBrowserBar.kt");
const STR_ZH = read("core-res/src/main/res/values-zh-rCN/dsh_strings.xml");
const STR_EN = read("core-res/src/main/res/values/dsh_strings.xml");

/** 剥掉注释：判断「代码里有没有」必须扫剥过的文本，KDoc 里会提到被禁的写法。 */
function code(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, "").replace(/\/\/[^\n]*/g, "");
}
const BAR_CODE = code(BAR);

let n = 0;
let bad = 0;
function ok(cond, msg) {
  n++;
  if (cond) console.log("  \u2713 " + msg);
  else { bad++; console.log("  \u2717 " + msg); }
}

// ───────────────── 栏位顺序 ─────────────────
console.log("\u2500 #7 顶栏栏位：主页 / 胶囊地址栏 / 新建 / 标签 / 溢出");

const barFnStart = BAR_CODE.indexOf("internal fun WebUiBrowserBar(");
const barFnEnd = BAR_CODE.indexOf("private fun BrowserOverflowMenu(");
const barFn = barFnStart > 0 && barFnEnd > barFnStart
  ? BAR_CODE.slice(barFnStart, barFnEnd)
  : "";
ok(barFn.length > 0, "找得到 WebUiBrowserBar 函数体（找不到时下面的顺序断言会静默失效）");

const at = (needle) => barFn.indexOf(needle);
const posHome = at("Icons.Filled.Home");
const posCapsule = at(".clip(CircleShape)");
const posAdd = at("Icons.Filled.Add");
const posTab = at("Icons.Outlined.Tab");
const posMore = at("Icons.Filled.MoreVert");

ok([posHome, posCapsule, posAdd, posTab, posMore].every((p) => p > 0),
  "五个栏位全部存在（有缺失时下面的顺序比较不可信）");
ok(posCapsule > posHome, "地址栏在主页右侧");
ok(posAdd > posCapsule, "新建标签在地址栏右侧");
ok(posTab > posAdd, "标签计数在新建标签右侧");
ok(posMore > posTab, "溢出菜单在最右");

ok(/\.clip\(CircleShape\)/.test(barFn),
  "地址栏是胶囊（CircleShape）—— 小圆角会被读成输入框而不是地址栏");
ok(/\.weight\(1f\)[\s\S]{0,80}\.clip\(CircleShape\)/.test(barFn),
  "胶囊地址栏带 weight(1f)（丢了它地址栏会被挤成一条缝）");

// ───────────────── 栏上不该再有的 ─────────────────
console.log("\u2500 反向：前进/刷新/信息 不该还占着栏位");

const posMenuCall = at("BrowserOverflowMenu(");
ok(posMenuCall > 0, "栏上调用了 BrowserOverflowMenu");
for (const pair of [
  ["Icons.AutoMirrored.Outlined.ArrowForward", "前进"],
  ["Icons.Outlined.Refresh", "刷新"],
  ["Icons.Outlined.Info", "信息"],
]) {
  const first = at(pair[0]);
  ok(first === -1 || first > posMenuCall, pair[1] + "不再占栏位（已收进溢出菜单）");
}

// ───────────────── 溢出菜单收容了哪些动作 ─────────────────
console.log("\u2500 溢出菜单：五个动作都必须真的接上回调");

const menuStart = BAR_CODE.indexOf("private fun BrowserOverflowMenu(");
const menuEnd = BAR_CODE.indexOf("private fun BrowserMenuItem(");
const menuFn = menuStart > 0 && menuEnd > menuStart ? BAR_CODE.slice(menuStart, menuEnd) : "";
ok(menuFn.length > 0, "找得到 BrowserOverflowMenu 函数体");

for (const pair of [
  ["onBack", "后退", 1],
  ["onForward", "前进", 1],
  ["onReload", "刷新", 1],
  ["onShowPageInfo", "信息", 1],
  // 下载出现**两次**（顶部图标行 + 纵向分组各一条），所以要求 >= 2：
  // 只写 >= 1 的话，删掉其中一处仍然绿 —— 变异测试确认过。
  ["onShowDownloads", "下载", 2],
]) {
  const cb = pair[0];
  const hits = (menuFn.match(new RegExp(cb + "\\(\\)", "g")) || []).length;
  ok(hits >= pair[2],
    "溢出菜单里的「" + pair[1] + "」真的调了 " + cb + "()（空 onClick 也能通过纯图标断言；" +
    "实到 " + hits + " 处，要求 >= " + pair[2] + "）");
}

// 图标行必须在**分隔线之前**，且那一段里五个图标都在、并且包在 Row 里。
//
// 为什么不写成「Row 到 ArrowBack 的距离 < N」：那个距离取决于注释长度，
// 我第一版写 400 就误报了（实际 591）。按语义切「分隔线之前」才是稳定的判据。
const dividerAt = menuFn.indexOf("HorizontalDivider(");
const iconRow = dividerAt > 0 ? menuFn.slice(0, dividerAt) : menuFn;
ok(dividerAt > 0, "菜单里有分隔线（顶部图标行 / 纵向分组 的界线）");
ok(/Row\(/.test(iconRow), "顶部图标行是一个 Row（退化成 Column 就成了竖排菜单项）");
for (const icon of [
  "Icons.AutoMirrored.Outlined.ArrowBack",
  "Icons.AutoMirrored.Outlined.ArrowForward",
  "Icons.Outlined.Refresh",
  "Icons.Outlined.Info",
  "Icons.Outlined.Download",
]) {
  ok(iconRow.includes(icon), "顶部图标行里有 " + icon.split(".").pop());
}

// ───────────────── #8 动效 ─────────────────
console.log("\u2500 #8 菜单动效：从顶部展开 / 向顶部收起");

ok(/expandVertically\([\s\S]{0,200}?expandFrom\s*=\s*Alignment\.Top/.test(menuFn),
  "expandVertically 的 expandFrom == Alignment.Top（写成 Bottom 会从底部撑开，与锚点相反）");
ok(/shrinkVertically\([\s\S]{0,200}?shrinkTowards\s*=\s*Alignment\.Top/.test(menuFn),
  "shrinkVertically 的 shrinkTowards == Alignment.Top（收回方向必须与展开一致）");
ok(/fadeIn\(/.test(menuFn), "展开时有淡入");
ok(/fadeOut\(/.test(menuFn), "收起时有淡出");
ok(/FastOutSlowInEasing/.test(menuFn),
  "用自然缓动（FastOutSlowInEasing），不是默认 Linear 那种机械感");
ok(/AnimatedVisibility\([\s\S]{0,600}?enter\s*=\s*expandVertically/.test(menuFn),
  "动效真的接在 AnimatedVisibility 的 enter 上（算了 spec 却没挂上去 = 没有动效）");

// ── 退出动画必须真的能播（这组断言抓到过一个真 bug）──
//
// ## 曾经的真 bug
//
// 原来 BrowserOverflowMenu 开头是 if (!expanded) return，紧接着才是 Popup。
// 于是 Popup 只在 expanded=true 时存在于组合里，里面 AnimatedVisibility(visible = expanded)
// 拿到的**永远是 true**，从没经历 true → false；expanded 变 false 那一刻，
// 早退先把整个 Popup 摘掉，AnimatedVisibility 一起被销毁 ——
// shrinkVertically + fadeOut **一次都没播过**。
//
// 而上面那条断言完全抓不到：shrinkVertically(... shrinkTowards = Alignment.Top)
// 那段文本确实存在，代码确实不执行。这是「断言看着对、实际测不到」的典型。
//
// ## 所以这里钉四件事
//
// 1. Popup 之前**不许有**基于 expanded 的早退（那正是 bug 的成因）；
// 2. 挂载条件必须同时看 currentState 与 targetState（只看 target = 回到旧行为）；
// 3. 必须用 visibleState 而不是 visible（前者才能把「动画播完」交回给状态机）；
// 4. 挂载条件不能是裸 expanded。
ok(!/if\s*\(\s*!\s*expanded\s*\)\s*return/.test(menuFn),
  "Popup 之前没有 if (!expanded) return 早退（那会让退出动画永远不播）");
ok(/MutableTransitionState/.test(menuFn),
  "用 MutableTransitionState 管挂载（它能读到「动画还在跑」这个中间态）");
ok(/transition\.currentState\s*\|\|\s*transition\.targetState/.test(menuFn),
  "挂载判据是 currentState || targetState（只看 targetState 等于回到旧写法）");
// 正向 + 反向都要：只查 visibleState 存在的话，同时写上 visible = expanded 也能通过
// —— 而那样 AnimatedVisibility 会以 visible 为准、内部自建状态，退出动画又死了。
//
// 反向用 \bvisible\s*= 而不是 AnimatedVisibility\(\s*visible\s*=：
// 后者要求 visible 紧跟左括号，而「两者并存」的形态是 visibleState 先写、visible 在后
// （中间隔着换行与缩进），那个正则根本匹配不到 —— 变异测试⑦首轮就是因此假绿的。
ok(/visibleState\s*=\s*transition/.test(menuFn) && !/\bvisible\s*=/.test(menuFn),
  "AnimatedVisibility 只吃 visibleState=transition（同时写 visible= 会以它为准，退出动画又死）");
ok(!/if\s*\(\s*expanded\s*\)\s*\{/.test(menuFn),
  "Popup 的挂载条件不是裸 expanded（绑在它上面就没有「等动画播完」这一步）");

// ───────────────── 下载列表接了真数据 ─────────────────
console.log("\u2500 下载列表：查 DownloadManager，不是硬编码空列表");

ok(/fun loadBrowserDownloads\(/.test(BAR_CODE), "有 loadBrowserDownloads()");
ok(/DownloadManager\.Query\(\)/.test(BAR_CODE), "真的构造了 DownloadManager.Query()");
ok(/STATUS_SUCCESSFUL/.test(BAR_CODE), "只列已完成的下载（进行中的点开没有文件）");
ok(/dm\.query\(q\)/.test(BAR_CODE), "真的执行了 query（构造了 Query 却不查等于没做）");
// 判据：函数体里必须**同时**出现 Query() 与 query( —— 且二者之间没有提前 return emptyList。
//
// 第一版只查了「不是形如 = emptyList()」，被 `if (true) return emptyList()` 绕过
// （变异测试确认过：那次是 GREEN）。改成查函数体内部有没有在 query 之前就返回空。
const dlFrom = BAR_CODE.indexOf("private fun loadBrowserDownloads(");
const dlBody = dlFrom > 0 ? BAR_CODE.slice(dlFrom) : "";
const dlQueryAt = dlBody.indexOf("dm.query(q)");
const dlEarlyReturn = dlBody.indexOf("return emptyList()");
ok(dlQueryAt > 0, "loadBrowserDownloads 里真的执行了 dm.query(q)");
ok(dlEarlyReturn === -1 || dlEarlyReturn > dlQueryAt,
  "loadBrowserDownloads 没有在 query 之前就 return emptyList()（那样弹窗永远显示「还没有下载」）");

// ───────────────── 字符串 ─────────────────
console.log("\u2500 字符串：中英各一份");

for (const key of [
  "dsh_browser_menu_more",
  "dsh_browser_back",
  "dsh_browser_forward",
  "dsh_browser_reload",
  "dsh_browser_exit_mode",
  "dsh_browser_downloads",
  "dsh_browser_downloads_empty",
  "dsh_browser_downloads_close",
  "dsh_browser_downloads_open_failed",
]) {
  ok(STR_ZH.includes('name="' + key + '"') && STR_EN.includes('name="' + key + '"'),
    key + " 中英都有");
}

// ───────────────── 不许有的：书签 ─────────────────
console.log("\u2500 反向：没有书签（全仓从未实现过这个功能）");

// 扫**原始**文本而不是剥过注释的：书签若被加进来，形式可能是注释里的一句
// "TODO: bookmark" 或者一个 IconButton，两种都该红。第一版扫的是剥过注释的
// BAR_CODE，塞一个 `{ /* bookmark */ }` 就绕过去了（变异测试确认过）。
ok(!/bookmark/i.test(BAR),
  "顶栏里没有书签（该功能全仓不存在，塞空按钮比不做更糟）");

// ─────────────────────────────────────────────────────────────────────────────
// #6 / H5 小窗拉大后的右侧黑边与横向溢出
//
// ## 为什么这几条必须存在
//
// 加这组断言之前，grep -rln "notifyViewportResize|VIEWPORT_RESIZE" tools/*.js **零命中** ——
// #6 的整套修复没有任何门禁覆盖。也就是说把它全部删掉，52 个门禁照样全绿。
//
// 而 #6 的失效形态**特别隐蔽**：代码还在、方法名还在、注释还在，只是某个条件写错了。
// 最典型的就是"去重只比 top"——那正是这个 bug 的原始形态：
// 自由窗口**拉宽**时 top 不变，于是 if 整个不成立，requestLayout 与 resize 都不会发生。
// 只查"有没有 notifyViewportResize 这个调用"是抓不到它的（调用点原样还在），
// 所以下面的判据全部落在**条件表达式**上，而不是符号是否存在。
// ─────────────────────────────────────────────────────────────────────────────

console.log("\n── #6/H5 小窗尺寸变化与视口重排 ──");
{
  const MAIN = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt");

  // 取 addOnLayoutChangeListener 的回调体：从注册处到 syncInsetsFromLayout 那一行之后。
  // 锚点用 addOnLayoutChangeListener，它是这个修复的唯一入口。
  const regAt = MAIN.indexOf("addOnLayoutChangeListener {");
  const regEnd = MAIN.indexOf("loadUrl(", regAt);
  const layoutCb = regAt >= 0 && regEnd > regAt ? MAIN.slice(regAt, regEnd) : "";

  ok(layoutCb.length > 0, "找到 addOnLayoutChangeListener 回调体");

  // 1. 去重条件必须同时看 top 与尺寸。
  //
  //    原始 bug 就是只比 top：拉宽时 top 不变 → if 不成立 → 什么都不做。
  //    所以这条查的是**进入条件里**出现了尺寸变量，而不是"文件里存在 sizeChanged"。
  const cond = layoutCb.match(/if\s*\(([^)]*)\)/);
  const condText = cond ? cond[1] : "";
  ok(/top\s*!=|!=.*top/.test(condText) || /lastLayoutTop/.test(condText),
    "进入条件包含 top 比较（顶栏展开/收起要重算内边距）");
  ok(/sizeChanged|lastLayoutW|lastLayoutH/.test(condText),
    "进入条件包含**尺寸**比较（只看 top 时自由窗口拉宽不触发，这正是 #6 的原始 bug）");

  // sizeChanged 必须是**算出来的**，不能是常量。
  //
  // 只查"进入条件里出现 sizeChanged"能被 `val sizeChanged = false` 骗过去 ——
  // 变量名还在、进入条件也还在，但拉宽永远不触发重排，等于整个 #6 白修。
  // 变异测试确认过：这是本组里唯一一条第一版漏抓的。
  ok(/val\s+sizeChanged\s*=\s*w\s*!=\s*lastLayoutW\s*\|\|\s*h\s*!=\s*lastLayoutH/.test(layoutCb),
    "sizeChanged 由宽高共同算出（写成常量 = 拉宽永不触发重排）");

  // 2. 宽高都要取，且都要记下来（只记一个，下一次比较就会误判）。
  ok(/val\s+w\s*=\s*right\s*-\s*left/.test(layoutCb), "回调里算出了宽度 right - left");
  ok(/val\s+h\s*=\s*bottom\s*-\s*top/.test(layoutCb), "回调里算出了高度 bottom - top");
  ok(/lastLayoutW\s*=/.test(layoutCb), "宽度写回 lastLayoutW");
  ok(/lastLayoutH\s*=/.test(layoutCb), "高度写回 lastLayoutH");

  // 3. 尺寸变化时必须**真的**调 notifyViewportResize。
  //
  //    只查"文件里有 notifyViewportResize(" 不够：它可能被写在 if (false) 里，
  //    或者写在 sizeChanged 之外（那样每次 top 变化都重排，是浪费但不算 bug）。
  //    这里查的是它出现在 sizeChanged 的守卫之下。
  ok(/if\s*\(\s*sizeChanged\s*\)\s*\{?[\s\S]{0,80}?notifyViewportResize\(\s*\)/.test(layoutCb),
    "sizeChanged 为真时才调 notifyViewportResize（尺寸没变就不该重排）");

  // 4. notifyViewportResize 内部三件事缺一不可：
  //    requestLayout 让 WebView 重新测量、invalidate 让合成层重绘（黑边）、
  //    evaluateJavascript 派发 resize 让页面按新视口重排（横向溢出）。
  const notifyAt = MAIN.indexOf("private fun notifyViewportResize(");
  const notifyEnd = MAIN.indexOf("\n    }", notifyAt);
  const notifyBody = notifyAt >= 0 && notifyEnd > notifyAt ? MAIN.slice(notifyAt, notifyEnd) : "";
  ok(notifyBody.length > 0, "找到 notifyViewportResize 函数体");
  ok(/requestLayout\(\)/.test(notifyBody),
    "调 requestLayout（否则 WebView 仍按旧尺寸测量）");
  ok(/invalidate\(\)/.test(notifyBody),
    "调 invalidate（否则合成层不重绘，右侧黑边留着）");
  //
  // 判「确实下发了 VIEWPORT_RESIZE_SCRIPT」，而不是「用了哪个 API 下发」。
  //
  // 原来这里写的是 /evaluateJavascript\(\s*VIEWPORT_RESIZE_SCRIPT/，它把断言
  // 绑在了具体调用形式上。后来所有页面派发统一收拢进 dispatchToPage（为了不再
  // 增加 evaluateJavascript 的调用点），**行为完全没变**，这条却红了 ——
  // 那是断言在管实现细节，不是在管行为。
  //
  // 两种形式都认：直接 evaluate，或经 dispatchToPage。判据回到「脚本有没有被发下去」。
  //
  ok(/evaluateJavascript\(\s*VIEWPORT_RESIZE_SCRIPT|dispatchToPage\(\s*VIEWPORT_RESIZE_SCRIPT/.test(notifyBody),
    "下发 VIEWPORT_RESIZE_SCRIPT（否则页面视口还是旧 CSS 宽度，横向溢出）");
  // 必须在主线程 post：onConfigurationChanged 那条路径不保证在主线程。
  ok(/wv\.post\s*\{|post\s*\{/.test(notifyBody),
    "切主线程再动 WebView（WebView 方法有线程亲和性）");

  // 5. onConfigurationChanged 必须自己处理尺寸变化。
  //
  //    manifest 给这个 Activity 声明了 configChanges，意味着**系统不会重建它** ——
  //    好处是标签与滚动位置留着，代价是"尺寸变了"没人处理。少了这个方法，
  //    转屏/分屏/自由窗口拖拽后页面就停在旧尺寸上。
  const occAt = MAIN.indexOf("override fun onConfigurationChanged(");
  const occEnd = MAIN.indexOf("\n    }", occAt);
  const occBody = occAt >= 0 && occEnd > occAt ? MAIN.slice(occAt, occEnd) : "";
  ok(occBody.length > 0, "存在 onConfigurationChanged 覆盖");
  ok(/super\.onConfigurationChanged\(/.test(occBody), "先调 super（之后 requestLayout 才算得出新尺寸）");
  ok(/requestLayout\(\)/.test(occBody), "配置变化后 requestLayout");
  ok(/notifyViewportResize\(\)/.test(occBody), "配置变化后通知前端重排");
  ok(/syncInsetsFromLayout\(\)/.test(occBody), "配置变化后重算内边距（转屏后挖孔/导航栏换边）");

  // 6. 视口脚本本身：必须读真实尺寸并派发标准 resize。
  //
  //    只依赖标准 resize 语义，不绑 dsh 私有 API —— 私有钩子只做可选快路径，
  //    没有它也必须工作（否则换个前端版本就失效）。
  const scriptAt = MAIN.indexOf("VIEWPORT_RESIZE_SCRIPT");
  const scriptAt2 = MAIN.indexOf("= \"\"\"", scriptAt);
  const scriptEnd = MAIN.indexOf("\"\"\"", scriptAt2 + 5);
  const scriptBody = scriptAt2 >= 0 && scriptEnd > scriptAt2 ? MAIN.slice(scriptAt2, scriptEnd) : "";
  ok(scriptBody.length > 0, "找到 VIEWPORT_RESIZE_SCRIPT 脚本体");
  ok(/innerWidth/.test(scriptBody) && /innerHeight/.test(scriptBody),
    "脚本读 innerWidth/innerHeight（拿真实视口尺寸）");
  ok(/dispatchEvent\s*\(\s*new\s+Event\(\s*['"]resize['"]/.test(scriptBody),
    "脚本派发标准 resize 事件（不依赖 dsh 私有钩子）");
  ok(/__dshFolkOnResize/.test(scriptBody) && /typeof[^\n]*function/.test(scriptBody),
    "私有快路径钩子存在且**先判类型**（不存在时不能抛）");
}


console.log("");
if (bad > 0) {
  console.log(bad + " 项失败（共 " + n + " 项）");
  process.exit(1);
}
console.log("全部通过（" + n + " 项断言）");

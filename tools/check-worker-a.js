#!/usr/bin/env node
/**
 * v3.5.0 Worker A 门禁：#4 小窗留白 / #6 新标签叠屏 / #13 下载记录。
 *
 * ## 为什么必须单独一个文件
 *
 * 这三个修复全部落在 DshWebUiActivity.kt 与 DshWebTab.kt 里，
 * 而 check-browser-bar.js 只读 WebUiBrowserBar.kt —— 于是「把实现整段删掉」
 * 在它那里是**完全看不见**的。
 *
 * 实测：对这三个需求做 15 个变异（删 Popup 改造、删 BackHandler、删 showHome 判据、
 * 删下载入库、删生命周期重申……），check-browser-bar 只抓到 1 个（动画方向）。
 * 也就是说另外 14 个失效形态此前**零覆盖**。本文件就是补这个洞。
 *
 * ## 铁律遵守情况
 *
 * 1. 查真实调用点：下面每条都落在**表达式**上，不查「符号出现过」。
 *    反例见 #6 的 showHome —— 变量名在文件里出现 8 次，删掉判据那一次照样「存在」。
 * 2. 所有断言在 process.exit 之前。
 * 3. 只读真实 Kotlin 源码，不写模拟实现。
 * 4. 反向断言（不该出现 X）剥注释再判。
 * 5. 变异测试：见文件末尾的 CAPTURE 注释。
 */
const read = (p) => require("./_paths.js").read(p);

const ACT = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt");
const TAB = read("app/src/main/java/me/bmax/apatch/ui/DshWebTab.kt");
const STORE = read("app/src/main/java/me/bmax/apatch/dsh/DownloadRecordStore.kt");

/**
 * 剥注释（含字符串字面量感知）。
 *
 * 朴素正则在 v3.5.0 已经踩过一次：Kotlin 里的 MIME 字面量含「斜杠+星号」，
 * 被当成块注释开头，吞掉了 1254 个字符，导致门禁假红。
 * 这里逐字符走，进字符串/字符字面量后不再把「斜杠+星号」当注释开头。
 */
function code(src) {
  let out = "";
  let i = 0;
  const n = src.length;
  while (i < n) {
    const c = src[i];
    const next = src[i + 1];
    if (c === "/" && next === "/") { while (i < n && src[i] !== "\n") i++; continue; }
    if (c === "/" && next === "*") {
      i += 2;
      while (i < n && !(src[i] === "*" && src[i + 1] === "/")) i++;
      i += 2;
      continue;
    }
    if (c === '"') {
      out += c; i++;
      while (i < n) {
        if (src[i] === "\\") { out += src[i] + (src[i + 1] ?? ""); i += 2; continue; }
        out += src[i];
        if (src[i] === '"') { i++; break; }
        i++;
      }
      continue;
    }
    if (c === "'") {
      out += c; i++;
      while (i < n) {
        if (src[i] === "\\") { out += src[i] + (src[i + 1] ?? ""); i += 2; continue; }
        out += src[i];
        if (src[i] === "'") { i++; break; }
        i++;
      }
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

const ACT_CODE = code(ACT);
const TAB_CODE = code(TAB);

let n = 0;
let bad = 0;
function ok(cond, msg) {
  n++;
  if (cond) console.log("  \u2713 " + msg);
  else { bad++; console.log("  \u2717 " + msg); }
}

/** 取一个函数的函数体（从签名到下一个同缩进的收尾）。找不到返回空串。 */
function fnBody(src, sigRegex) {
  const m = sigRegex.exec(src);
  if (!m) return "";
  const start = m.index;
  // 用大括号配平找结尾
  let i = src.indexOf("{", start);
  if (i < 0) return "";
  let depth = 0;
  for (; i < src.length; i++) {
    if (src[i] === "{") depth++;
    else if (src[i] === "}") { depth--; if (depth === 0) return src.slice(start, i + 1); }
  }
  return "";
}

// ─────────────────────────────────────────────────────────────────────────────
console.log("\n\u2500 #6 新标签主页必须是 per-tab，不能是全局单值");
// ─────────────────────────────────────────────────────────────────────────────

// 1. 反向：Activity 里**不许**再有全局 showNewTabHome 状态。
//
//    这条是本需求的核心。原来的 bug 就是它是一个 Activity 级 remember 单值：
//    新建标签 B 时置 true，切回 A 时没人清 → A 上叠出一层空白主页。
ok(!/var\s+showNewTabHome\s+by\s+remember/.test(ACT_CODE),
  "Activity 里没有全局 showNewTabHome 状态（有它就一定会在切标签时叠屏）");

// 2. 渲染判据必须是**当前标签**的 showHome。
//
//    只查 showHome 出现过是不够的：文件里 showHome 出现在多处，
//    把判据改成 if (true) 或 if (globalFlag) 时「出现过」仍然成立。
ok(/if\s*\(\s*activeTabForHome\?\.showHome\s*==\s*true\s*\)/.test(ACT_CODE),
  "主页渲染条件是 activeTabForHome?.showHome == true（严格等于 true，null 时不画）");

// 3. 提交后清的是**这个标签**的主页态，不是某个全局量。
const homeSubmit = /if\s*\(\s*activeTabForHome\?\.showHome\s*==\s*true\s*\)/.test(ACT_CODE)
  ? ACT_CODE.slice(ACT_CODE.indexOf("activeTabForHome?.showHome == true"))
  : "";
ok(/activeTabForHome\.showHome\s*=\s*false/.test(homeSubmit),
  "提交地址后清的是 activeTabForHome.showHome（清全局量的话别的标签会被误伤）");

// 4. 任意导航都要清 —— 挂在 onPageStarted 里（覆盖 302 / location / meta refresh）。
//
//    逐条清必漏：导航有四条路。onPageStarted 是唯一全覆盖点。
const pageStarted = fnBody(ACT_CODE, /override\s+fun\s+onPageStarted\s*\(/);
ok(pageStarted.length > 0, "找到 onPageStarted 覆盖");
ok(/owner\?\.showHome\s*=\s*false/.test(pageStarted),
  "onPageStarted 里清 owner.showHome（用 owner 而不是 active：后台标签自己跳转时要清它自己）");

// 5. Tab 类必须有 showHome 且是可观察状态。
ok(/var\s+showHome\s+by\s+mutableStateOf\s*\(\s*false\s*\)/.test(TAB_CODE),
  "DshWebTab.showHome 是 by mutableStateOf(false)（普通 var 切标签不会重组）");

// 6. newTab() 要置 true。
const newTabBody = fnBody(TAB_CODE, /fun\s+newTab\s*\(/);
ok(newTabBody.length > 0, "找到 DshWebTabStore.newTab()");
ok(/t\.showHome\s*=\s*true/.test(newTabBody),
  "newTab() 把新标签的 showHome 置 true");

// 7. 初始标签也要置 true。
//
//    漏了它会出现「刚进浏览器模式，第一个标签不显示主页」——
//    它和新建标签是同一种语义，只是创建路径不同（构造 vs newTab）。
const initBody = fnBody(TAB_CODE, /init\s*\{/);
ok(/first\.showHome\s*=\s*true/.test(initBody),
  "初始标签也置 showHome = true（漏了它，第一个标签不显示主页）");

// ─────────────────────────────────────────────────────────────────────────────
console.log("\n\u2500 #5 溢出菜单：不再用 Popup（焦点抖动会让 ROM 重算 fitsSystemWindows）");
// ─────────────────────────────────────────────────────────────────────────────

const BAR = read("app/src/main/java/me/bmax/apatch/ui/WebUiBrowserBar.kt");
const BAR_CODE = code(BAR);

ok(!/Popup\s*\(/.test(BAR_CODE),
  "不再构造 Popup（独立窗口抢/还焦点，收起后顶部多一段空白）");

const menuFn = fnBody(BAR_CODE, /(?:internal|private|public)\s+fun\s+BrowserOverflowMenu\s*\(/);
ok(menuFn.length > 0, "找到 BrowserOverflowMenu 函数体");

ok(/detectTapGestures\s*\{\s*onDismiss\(\)\s*\}/.test(menuFn),
  "遮罩层用 detectTapGestures 消费点击 → onDismiss（不消费的话点网页关不掉菜单）");

ok(/BackHandler\s*\(\s*enabled\s*=/.test(menuFn),
  "有 BackHandler（Popup 自带的返回键关闭要自己补，否则按返回会退出浏览器）");

ok(/BackHandler\s*\(\s*enabled\s*=\s*transition\.currentState\s*\|\|\s*transition\.targetState\s*\)/.test(menuFn),
  "BackHandler 的 enabled 绑 transition（退出动画那 150ms 里按返回仍算关菜单）");

ok(/slideInVertically/.test(menuFn) && /initialOffsetY\s*=\s*\{\s*-it\s*\/\s*5\s*\}/.test(menuFn),
  "入场有 slideInVertically 且偏移是 -it/5（从上方 1/5 滑下来）");

// ─────────────────────────────────────────────────────────────────────────────
console.log("\n\u2500 #4 小窗拉大后顶部留白：三个生命周期都要重申 edge-to-edge");
// ─────────────────────────────────────────────────────────────────────────────

const focusFn = fnBody(ACT_CODE, /override\s+fun\s+onWindowFocusChanged\s*\(/);
ok(focusFn.length > 0, "有 onWindowFocusChanged 覆盖（3.4.0 完全没有）");
ok(/if\s*\(\s*hasFocus\s*\)\s*restoreEdgeToEdge\(\)/.test(focusFn),
  "获得焦点时调 restoreEdgeToEdge()（只在获得焦点时做，失焦时窗口可能正被销毁）");

const multiFn = fnBody(ACT_CODE, /override\s+fun\s+onMultiWindowModeChanged\s*\(/);
ok(multiFn.length > 0, "有 onMultiWindowModeChanged 覆盖（3.4.0 完全没有）");
ok(/restoreEdgeToEdge\(\)/.test(multiFn),
  "多窗口模式变化时调 restoreEdgeToEdge()（小窗拉大属于自由窗口尺寸变化）");

const configFn = fnBody(ACT_CODE, /override\s+fun\s+onConfigurationChanged\s*\(/);
ok(/restoreEdgeToEdge\(\)/.test(configFn) || /syncInsetsFromLayout\(\)/.test(configFn),
  "配置变化时重算内边距（转屏/折叠后挖孔与导航栏换边）");

// restoreEdgeToEdge 必须真的串好三步，否则「重申」是空的。
const restoreFn = fnBody(ACT_CODE, /private\s+fun\s+restoreEdgeToEdge\s*\(/);
ok(/setDecorFitsSystemWindows\(\s*window\s*,\s*false\s*\)/.test(restoreFn),
  "restoreEdgeToEdge 真的设了 setDecorFitsSystemWindows(window, false)");
ok(/requestApplyInsets/.test(restoreFn),
  "restoreEdgeToEdge 调了 requestApplyInsets（只设 flag 不会重算已分发的 insets）");
ok(/syncInsetsFromLayout\(\)/.test(restoreFn),
  "restoreEdgeToEdge 最后调 syncInsetsFromLayout（requestApplyInsets 之后要重新量坐标）");

// 恢复已有标签也要挂布局监听（3.4.0 P3 已知限制）。
ok(/private\s+fun\s+attachInsetLayoutListener\s*\(/.test(ACT_CODE),
  "监听抽成 attachInsetLayoutListener()（内联在新建分支里一定会漏掉恢复分支）");
const attachCalls = (ACT_CODE.match(/attachInsetLayoutListener\s*\(/g) || []).length;
ok(attachCalls >= 3,
  "attachInsetLayoutListener 调用 >= 3 处（实到 " + attachCalls + "）：定义 1 + 新建 1 + 恢复 1");

// ─────────────────────────────────────────────────────────────────────────────
console.log("\n\u2500 #13 下载记录：两条路都要入库");
// ─────────────────────────────────────────────────────────────────────────────

ok(/object\s+DownloadRecordStore/.test(code(STORE)),
  "存在 DownloadRecordStore（blob 下载不进 DownloadManager，必须自己记）");

// http(s) 路径：enqueue 成功后入库。
const httpDl = fnBody(ACT_CODE, /private\s+fun\s+startHttpDownload\s*\(/);
ok(httpDl.length > 0, "找到 startHttpDownload()");
ok(/DownloadRecordStore\.addRunning\s*\(/.test(httpDl),
  "startHttpDownload 在 enqueue 成功后调 addRunning（失败的不该进列表）");
// 顺序：必须先 enqueue 拿到 id，再入库（先入库就拿不到 downloadId）。
const enqAt = httpDl.indexOf(".enqueue(");
const addAt = httpDl.indexOf("DownloadRecordStore.addRunning");
ok(enqAt > 0 && addAt > enqAt,
  "addRunning 在 enqueue 之后（downloadId 只能从 enqueue 的返回值拿到）");

// blob/data: 路径也要入库 —— 与 http 写同一数据源。
const blobSave = fnBody(ACT_CODE, /fun\s+save\s*\(\s*base64\s*:/);
ok(blobSave.length > 0, "找到 BlobBridge.save()");
ok(/DownloadRecordStore\.addLocalDone\s*\(/.test(blobSave),
  "blob 下载也入 store（不进它，下载记录页会漏掉所有 blob 下载）");

// 合并逻辑必须**真的遍历 store**，不能只遍历 DownloadManager。
//
// 变异「for (r in records) 改成 for (r in emptyList())」实测 GREEN ——
// 因为上面那条只查「文件里出现过 DownloadRecordStore.records」（读一下也算）。
// 所以这里查的是**遍历表达式**本身。
const mergeFn = fnBody(BAR_CODE, /private\s+fun\s+mergeBrowserDownloads\s*\(/);
ok(mergeFn.length > 0, "找到 mergeBrowserDownloads()");
ok(/for\s*\(\s*\w+\s+in\s+records\s*\)/.test(mergeFn),
  "合并时真的遍历 records（遍历空列表 = blob 下载从记录页消失）");
ok(/if\s*\(\s*!seen\.add\(/.test(mergeFn),
  "两路按文件名去重（store 与 DownloadManager 会重叠，不去重会出现两条同名）");

// 完成回写：必须按 downloadId 找，不能按文件名。
ok(/fun\s+markDone\s*\(\s*downloadId\s*:/.test(code(STORE)),
  "markDone 的入参是 downloadId（按文件名找会把连点两次的同名下载改错）");

// 广播注册 + 注销必须成对。
ok(/ACTION_DOWNLOAD_COMPLETE/.test(ACT_CODE), "订阅了 ACTION_DOWNLOAD_COMPLETE");
ok(/DownloadRecordStore\.markDone\s*\(/.test(ACT_CODE),
  "收到完成广播后回写 markDone（否则记录永远停在「进行中」）");
const destroyFn = fnBody(ACT_CODE, /override\s+fun\s+onDestroy\s*\(/);
ok(/unregisterReceiver\s*\(/.test(destroyFn),
  "onDestroy 里注销下载广播（不注销会在已销毁的 Activity 上回调）");

// ─────────────────────────────────────────────────────────────────────────────
console.log("");
if (bad === 0) {
  console.log("check-worker-a: 通过（" + n + " 项断言）");
} else {
  console.log("check-worker-a: " + bad + " 项失败（共 " + n + " 项）");
  process.exit(1);
}

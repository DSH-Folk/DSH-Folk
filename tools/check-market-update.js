#!/usr/bin/env node
// 门禁：扩展「检查更新 + 一键更新」（task-14 #1）。
//
// ## 为什么单独一个脚本
//
// 这一块的核心不是「界面上有个角标」，而是**三处判据必须一致**：
//   1. 什么算「可更新」—— 远端版本 > 本机版本，用 semver 比较器，不是字符串不等；
//   2. 角标数字 —— 必须来自同一份快照，装完一条就要重算，否则会比实际多一条；
//   3. 装完的重启提示 —— 必须用 **id** 标 sessionMutated，不是显示名。
//
// 这三条各自都能"看着对但没用"，而且失败方式都很安静：
// 判据写成字符串不等 → 用户被劝着「更新」到更旧的版本（降级）；
// 角标不重算 → 点「全部更新」会把已经装好的再装一遍；
// 用显示名标 → 卡片永远不显示「待重启」，用户以为新版本已经生效。
//
// 所以断言钉的是「谁调用谁」「用什么当参数」，不是"这些词出现过"。

const read = (p) => require("./_paths.js").read(p);

const errors = [];
const must = (c, m) => { if (!c) errors.push(m); };
const ok = (c, m) => { if (!c) errors.push(m); };

/** 剥掉 Kotlin 注释，只留代码（断言必须落在代码上，注释里正写着反例）。 */
function codeOf(src) {
  let out = "";
  let i = 0;
  const n = src.length;
  let block = 0;
  while (i < n) {
    const c = src[i];
    const c2 = src[i + 1];
    if (block > 0) {
      if (c === "/" && c2 === "*") { block++; i += 2; continue; }
      if (c === "*" && c2 === "/") { block--; i += 2; continue; }
      out += c === "\n" ? "\n" : " ";
      i++;
      continue;
    }
    if (c === "/" && c2 === "/") { while (i < n && src[i] !== "\n") { out += " "; i++; } continue; }
    if (c === "/" && c2 === "*") { block++; out += "  "; i += 2; continue; }
    if (c === '"' || c === "'") {
      const q = c;
      out += c;
      i++;
      while (i < n) {
        if (src[i] === "\\") { out += src[i] + (src[i + 1] || ""); i += 2; continue; }
        out += src[i];
        if (src[i] === q) { i++; break; }
        i++;
      }
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

/** 从 startMarker 起取到 endMarker 前；找不到 endMarker 就取到结尾。 */
function between(src, startMarker, endMarker) {
  const i = src.indexOf(startMarker);
  if (i < 0) return "";
  if (!endMarker) return src.slice(i);
  const j = src.indexOf(endMarker, i + startMarker.length);
  return j < 0 ? src.slice(i) : src.slice(i, j);
}

const market = codeOf(read("app/src/main/java/me/bmax/apatch/dsh/ext/ExtensionMarket.kt"));
const sheet = codeOf(read("app/src/main/java/me/bmax/apatch/ui/component/ExtensionMarketSheet.kt"));

console.log("\n── 1. 「可更新」的判据 ──");

// 判据必须是「远端 > 本机」，且走 semver 比较器。
//
// 为什么不能用「版本字符串不相等」：那会把**降级**也报成更新 —— 用户手上是 2.0、
// 目录里还挂着 1.9 时，界面会劝他"更新"到一个更旧的版本。这条不是风格问题，
// 是会让用户主动把一个好好的扩展换成旧版的错误。
{
  const body = between(market, "fun updatesOf(", "suspend fun checkUpdates(");
  must(body.length > 0, "ExtensionMarket 里找不到 updatesOf（#1 的判据没有独立成函数）");
  must(/compareVersions\(/.test(body),
    "updatesOf 没有用 compareVersions：字符串比较会把降级也判成可更新");
  // 判据的两种等价写法都认：守卫式（<= 0 就跳过）与断言式（> 0 才收下）。
  // 钉的是**比较的方向**，不是代码形状 —— 只认一种写法会让正确实现被判红。
  const skipWhenNotNewer = /compareVersions\([^)]*\)\s*<=\s*0\)\s*return@/.test(body);
  const keepWhenNewer = /compareVersions\([^)]*\)\s*>\s*0\)/.test(body);
  must(skipWhenNotNewer || keepWhenNewer,
    "updatesOf 的判据不是「远端 > 本机」：写成 != 会把降级也报成更新");
  must(!/!=\s*(cur|local|installed\[)/.test(body),
    "updatesOf 里有「版本字符串不等」的判据（会把降级算成可更新）");
  // 没装过的不算更新（那是"新装"，由安装按钮管）；目录里没版本的也不能比。
  must(/installed\[.*\]\s*\?:\s*return@/.test(body) || /\?:\s*return@mapNotNull null/.test(body),
    "updatesOf 没有跳过「本机没装」的条目：新装会被误算成更新");
  must(/isBlank\(\)/.test(body),
    "updatesOf 没有跳过「目录里没写版本」的条目：拿空串比会把任何已装版本都判成更新");
}

console.log("\n── 2. 检查更新：一次请求拿到同一份快照 ──");

// checkUpdates 必须同时带回 entries / installed / updates。
// 分两次取会拿到两份可能互相矛盾的快照 —— 界面就会同时显示「已安装」和「可更新」。
{
  const body = between(market, "suspend fun checkUpdates(", "fun pendingUpdates(");
  must(body.length > 0, "ExtensionMarket 里找不到 checkUpdates（#1 的检查入口）");
  must(/fetchIndex\(/.test(body),
    "checkUpdates 没有走 fetchIndex：镜像回退与 sha256 那套边界就绕过去了");
  must(/installedVersions\(/.test(body),
    "checkUpdates 没有读已装版本表");
  // 「查不到」与「已是最新」必须分开：网络失败要能表达成 failure。
  must(/Result\.failure/.test(body) || /getOrElse \{ return Result\.failure/.test(body),
    "checkUpdates 把网络失败吞成了空列表：界面会把「检查失败」显示成「全部最新」");
}

console.log("\n── 3. 角标与一键更新 ──");

// 角标数字必须来自 updates，且在装完之后重算。
{
  must(/BadgedBox\(/.test(sheet), "市场页没有角标容器：用户看不出有几个可更新");
  must(/updates\.size/.test(sheet),
    "角标数字不是来自 updates 清单：会与「哪几条可更新」各说各话");
  // 重算：装完一条之后必须重新算，否则角标永远比实际多一条，
  // 点「全部更新」会把已经装好的再装一遍。
  must(/fun recomputeUpdates\(\)/.test(sheet),
    "没有 recomputeUpdates：装完之后角标不会减少（点全部更新会重复装）");
  must(/updatesOf\(entries, installed\)/.test(sheet),
    "recomputeUpdates 没有用同一份 updatesOf 重算：界面与引擎会各判各的");
  {
    // doInstall 的成功分支里必须调它（而不是只调 refreshInstalled）。
    const body = between(sheet, "fun doInstall(", "fun updateAll(");
    must(body.length > 0, "市场页找不到 doInstall");
    must(/recomputeUpdates\(\)/.test(body),
      "doInstall 装完没有重算可更新清单：那一行会一直留在角标里");
  }
}

// 一键更新必须串行：并发下载只会让每条都更慢（同一条镜像线路被自己挤），
// 且失败原因会交错，用户看不懂「哪条失败了」。
{
  const body = between(sheet, "fun updateAll(", "LaunchedEffect(Unit)");
  must(body.length > 0, "市场页没有 updateAll（一键更新）");
  must(/for \(entry in batch\)/.test(body),
    "updateAll 不是串行 for 循环：并发下载会互相挤同一条线路");
  must(/ExtensionMarket\.install\(/.test(body),
    "updateAll 没有复用 ExtensionMarket.install：镜像回退 + sha256 校验 + 覆写安装那一整套都没走");
  // 失败不中断整批：一条装不上不该让后面几条白等。
  must(/onFailure/.test(body),
    "updateAll 没有处理单条失败：一条失败会让整批停下");
  must(/recomputeUpdates\(\)/.test(body),
    "updateAll 结束后没有重算可更新清单：角标会留着已经装好的那些");
}

console.log("\n── 4. 重启提示必须用 id，不是显示名 ──");

// 这是最容易踩的一处：市场安装的回调只给**显示名**（给用户看的），
// 而「待重启」判据用的是 **id**。拿名字去标，标不上，卡片永远不显示「待重启」，
// 用户会以为新版本已经生效。
{
  const marked = sheet.match(/ExtensionEngine\.markSessionMutated\(([^)]*)\)/g) || [];
  must(marked.length > 0,
    "市场安装后没有标 sessionMutated：更新完的扩展卡片不会显示「待重启」");
  for (const call of marked) {
    must(/\.id\b/.test(call),
      "markSessionMutated 的参数不是 *.id（拿到的是显示名）：标记永远标不上（" + call + "）");
  }
  // 反面：不许把 onInstalled 的形参（显示名）拿去标。
  must(!/markSessionMutated\(\s*(name|title|entry\.name)\s*\)/.test(sheet),
    "markSessionMutated 被传了显示名（name/title）：id 与显示名不同，这样标永远标不上");
}

console.log("\n── 5. 更新场景的「已是最新」判据与引擎同源 ──");

// 行内那颗按钮的 upToDate 必须与 updatesOf 用同一个比较器。
// 两处各写一套时，会出现「列表说可更新、角标说没有」这种自相矛盾的界面。
{
  const rows = sheet.match(/val upToDate = installedVersion != null[\s\S]{0,120}/g) || [];
  must(rows.length >= 2,
    "市场页的行内与详情两处没有各自算 upToDate（少一处说明有一处漏了状态）");
  for (const r of rows) {
    must(/compareVersions\(/.test(r),
      "upToDate 用版本字符串相等判断：降级会被显示成可更新（应与 updatesOf 同源）");
  }
}

if (errors.length) {
  console.error("check-market-update FAILED:");
  for (const e of errors) console.error("  ✗ " + e);
  process.exit(1);
}
console.log("check-market-update: 通过");

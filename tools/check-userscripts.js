#!/usr/bin/env node
/**
 * 用户脚本（油猴 .user.js 的够用子集）的门禁。
 *
 * ## 为什么要有这个检查器
 *
 * 用户脚本的失败**全在"跑起来之后"**：元数据里 `@run-at` 读错 → 脚本在 DOM 还没有时跑、
 * 报 TypeError；`@exclude` 语义写成"随便命中一个就跑"→ 该排除的页面照跑；GM 存储命名空间
 * 用了**标题**而不是**文件 id** → 两个同名脚本互相覆盖对方的值；一段脚本抛错把整段注入吞掉
 * → 用户只看到"我这脚本没生效"，控制台里一个字都没有。
 *
 * 这些用正则匹配源码一个都防不住，所以这里分三层：
 * 1. 解析（元数据块）与 `@match`/`@exclude` —— 对着**表**逐格断言；
 * 2. 注入体（`Userscripts.blob`）—— 从 Kotlin 里抠出来，在**假 DOM 里真跑**：
 *    `start/end/idle` 三档时机、幂等哨兵、GM_* 读写与通知、抛错隔离；
 * 3. 管线 —— 一段一个脚本地 document-start 注入、只给回环、装在 loadUrl 之前、回落路径、
 *    JS→原生的 Toast 桥、管理页的三个动作。
 *
 * ## 与 Kotlin 的关系
 *
 * 第 1 层是**复刻**（Kotlin 是纯函数，JS 这边照抄一份来对表），所以每条复刻旁边都钉一句
 * 源码锚点：Kotlin 改了而这里没跟上时，锚点先报。
 */
const fs = require("fs");
const { read, exists } = require("./_paths.js");
const vm = require("vm");

// Userscripts.kt 已迁入 :ext-userscripts（Checkpoint 2）；_paths 的 MOVED 表负责解析。
const SRC_US = "app/src/main/java/me/bmax/apatch/dsh/Userscripts.kt";
const SRC_WEBUI = "app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt";
const SRC_ENV = "app/src/main/java/me/bmax/apatch/dsh/DshEnv.kt";
const SRC_MODULE = "app/src/main/java/me/bmax/apatch/ui/screen/settings/ModuleSettings.kt";
const SRC_MODULE_SCREEN = "app/src/main/java/me/bmax/apatch/ui/screen/settings/ModuleSettingsScreen.kt";
const SRC_SCREEN = "app/src/main/java/me/bmax/apatch/ui/screen/settings/UserscriptsScreen.kt";

let n = 0;
let bad = 0;
function ok(cond, label) {
  n++;
  if (cond) console.log("  ✓ " + label);
  else {
    bad++;
    console.log("  ✗ " + label);
  }
}
function eq(actual, expected, label) {
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  ok(a === e, label + (a === e ? "" : `（期望 ${e}，实际 ${a}）`));
}

//
// 异步断言队列。
//
// 为什么要它：`GM.getValue()` 返回 Promise，而在 vm 上下文里 `.then` 是**微任务** ——
// 脚本同步跑完的那一刻回调还没执行。第一版直接在同步代码里 `.then(v => resolved = v)`
// 然后立刻 eq()，读到的是 undefined，于是断言假红（不是实现错，是测法错）。
//
// 所以：把"需要等微任务"的断言推进这个队列，在脚本**末尾**（所有同步断言都跑完之后）
// 统一 await 一次再执行。放在末尾而不是中途，是为了不打断"同步断言按源码顺序输出"的可读性。
//
// 注意：必须排在 `process.exit()` **之前** —— 那正是本轮 #6 假绿的成因
// （断言追加在了 exit 之后，从来没执行过）。下面那处显式注释会提醒后来人。
//
const asyncChecks = [];
function asyncOk(fn) { asyncChecks.push(fn); }

//
// ══════════════════════════════════════════════════════════════════════════
// 自检：本文件里不许出现「对 Kotlin 逻辑的复刻式实现」
// ══════════════════════════════════════════════════════════════════════════
//
// ## 为什么要有这条自检
//
// 这个文件里两次出现同一个错误：
//   - 第 1 步：grantedCapsSim 另写了一份 @grant 三态判据，不读 Kotlin。
//     把 Kotlin 的 grantedCaps 改成「永远返回全部」，门禁照样全绿。
//   - 第 4 步：requiresCode 另写了一份 @require 拼接规则，同样不读 Kotlin。
//     把 try 包装删掉、顺序反转，门禁照样全绿。
//
// 两次都不是「手滑」，是**思维惯性**：写门禁时脑子里想的是「怎么验证这个行为」，
// 于是顺手写了个模拟实现，而没意识到那个模拟**本身就是被验证对象的副本**。
// 它一旦和真源码漂移，测的就是自己。
//
// ## 判据
//
// 凡是出现 Sim/simulate/mock 命名的函数，必须同时存在「从源码抠 + eval」的调用，
// 否则红。目的不是限制写法，是让下次写门禁的人在**命名时**就被提醒。
//
{
  const self = fs.readFileSync(__filename, "utf8");
  const simFns = [...self.matchAll(/function\s+(\w*(?:Sim|simulate|mock)\w*)\s*\(/gi)].map((m) => m[1]);
  // 允许清单：这些是「执行源码」的包装，不是复刻（下面有反向断言证明）。
  const allowed = new Set(["grantedCapsSim"]);
  const suspicious = simFns.filter((n) => !allowed.has(n));
  ok(
    suspicious.length === 0,
    "没有新增的复刻式实现函数" +
      (suspicious.length
        ? "（发现 " + suspicious.join(", ") + "：请改成从 Kotlin 源码 eval，或加进 allowed 并说明理由）"
        : ""),
  );
  // 反向检查：允许清单里的那个必须真的走 eval 路径，而不是自己算。
  const simBody = (self.match(/function grantedCapsSim\([\s\S]*?\n\}/) || [])[0] || "";
  ok(/evalGrantedCaps\(/.test(simBody),
    "grantedCapsSim 内部走 evalGrantedCaps（执行 Kotlin 源码），不是自己复刻判据");
  // requiresCode 必须从 requireShape（源码抠出来的）渲染
  const reqBody = (self.match(/function requiresCode\([\s\S]*?\n\}/) || [])[0] || "";
  ok(/requireShape/.test(reqBody),
    "requiresCode 从 Kotlin 源码抠模板（requireShape），不是自己复刻拼接规则");
}

const us = read(SRC_US);
const webui = read(SRC_WEBUI);
const env = read(SRC_ENV);
const moduleSrc = read(SRC_MODULE);
const fnScreen = fs.readFileSync(
  "app/src/main/java/me/bmax/apatch/ui/screen/settings/FunctionSettingsScreen.kt",
  "utf8",
);
const moduleScreen = read(SRC_MODULE_SCREEN);
const screen = read(SRC_SCREEN);

console.log("\n── 元数据解析：对表 ──");

// 复刻 `Userscripts.parse`。Kotlin 那份的每一句都在下面被锚点钉着。
function parseMeta(text) {
  const out = {};
  const push = (k, v) => {
    (out[k] = out[k] || []).push(v);
  };
  let inside = false;
  for (const raw of text.replace(/\r\n/g, "\n").split("\n")) {
    const line = raw.trim();
    if (line.includes("==UserScript==")) {
      inside = true;
      continue;
    }
    if (!inside) continue;
    if (line.includes("==/UserScript==")) break;
    if (!line.startsWith("//")) continue;
    const body = line.replace(/^\/\//, "").trim();
    if (!body.startsWith("@")) continue;
    const rest = body.slice(1);
    const key = rest.split(" ")[0].trim().toLowerCase();
    if (!key) continue;
    const value = rest.includes(" ") ? rest.slice(rest.indexOf(" ") + 1).trim() : "";
    push(key, value);
  }
  const first = (k) => (out[k] && out[k][0]) || "";
  const matches = [...(out.match || []), ...(out.include || [])].filter((v) => v !== "");
  const excludes = (out.exclude || []).filter((v) => v !== "");
  const runAtMap = {
    "document-start": "start",
    start: "start",
    "document-idle": "idle",
    idle: "idle",
  };
  //
  // @grant 的三态（v3.1）。这里必须与 Kotlin 的 parse() 逐条一致 ——
  // 它是 JS 侧的第二份实现（历史遗留，全文件的用例都在用它），所以**最容易漂**。
  // 下面的锚点断言把两边的关键判据钉在一起：Kotlin 改了而这里没改，锚点会红。
  const grantValues = (out.grant || []).map((v) => v.trim()).filter((v) => v !== "");
  // 与 Kotlin 同一条规则：只认**单独**的 none（混写时按"声明了那些能力"处理）。
  const grantNone = grantValues.length === 1 && grantValues[0].toLowerCase() === "none";
  const grants = grantValues.filter((v) => v.toLowerCase() !== "none");
  // @require / @resource：与 Kotlin parse() 同样的读法（多条、保序）。
  const requires = (out.require || []).map((v) => v.trim()).filter((v) => v !== "");
  const resources = (out.resource || []).map((v) => v.trim()).filter((v) => v !== "");
  return {
    title: first("name") || first("title"),
    version: first("version"),
    description: first("description"),
    runAt: runAtMap[first("run-at").toLowerCase()] || "end",
    matches,
    excludes,
    grants,
    grantNone,
    requires,
    resources,
  };
}

//
// 锚点：JS 侧 parseMeta 与 Kotlin parse() 的 @grant 判据必须同源。
//
// 这两条不测行为、只测"两边写的是同一件事"。没有它们，Kotlin 侧把
// `grantValues.size == 1` 改成别的，JS 侧模拟器仍按旧规则跑，
// 所有 parse 用例继续绿 —— 而真机上行为已经变了。
ok(/val grantNone = grantValues\.size == 1 && grantValues\[0\]\.equals\("none", ignoreCase = true\)/.test(us),
  "锚点：Kotlin 的 @grant none 判据是「恰好一条且值为 none」");
ok(/filterNot \{ it\.equals\("none", ignoreCase = true\) \}/.test(us),
  "锚点：Kotlin 从 grants 里剔除 none 条目");
ok(/val grantValues = out\["grant"\]\.orEmpty\(\)\.map \{ it\.trim\(\) \}\.filter \{ it\.isNotEmpty\(\) \}/.test(us),
  "锚点：Kotlin 读 out[\"grant\"]（键名已 lowercase）并去空白");

ok(/line\.contains\("==UserScript=="\)/.test(us) && /startsWith\("\/\/"\)/.test(us),
  "锚点：解析只认 // 行注释的元数据块");
ok(/"document-start", "start" -> "start"/.test(us) && /else -> "end"/.test(us),
  "锚点：@run-at 三档归一，缺省 end（清单之外的写法不算 start）");
ok(/matches = include,\s*\n\s*excludes = exclude,/.test(us),
  "锚点：@match/@include 归一为 matches，@exclude 单独一路");

{
  const real = [
    "// ==UserScript==",
    "// @name         Wide rail",
    "// @namespace    dsh-folk",
    "// @version      1.2.0",
    "// @description  widen the left rail",
    "// @match        *://127.0.0.1:*/*",
    "// @match        http://localhost:*/*",
    "// @include      /s/*",
    "// @exclude      *://127.0.0.1:*/settings*",
    "// @run-at       document-idle",
    "// @grant        GM_setValue",
    "// ==/UserScript==",
    "",
    '(function(){ document.title = "x"; })();',
  ].join("\n");
  const m = parseMeta(real);
  eq(m.title, "Wide rail", "@name");
  eq(m.version, "1.2.0", "@version");
  eq(m.description, "widen the left rail", "@description");
  eq(m.runAt, "idle", "@run-at document-idle → idle");
  eq(m.matches, ["*://127.0.0.1:*/*", "http://localhost:*/*", "/s/*"],
    "@match ×2 + @include 合并进 matches（顺序保持）");
  eq(m.excludes, ["*://127.0.0.1:*/settings*"], "@exclude 单独一路");
}
{
  const crlf = "// ==UserScript==\r\n// @name  A\r\n// @run-at document-start\r\n// ==/UserScript==\r\n";
  const m = parseMeta(crlf);
  eq([m.title, m.runAt], ["A", "start"], "CRLF 头（从 Windows 粘贴过来的）照样解析");
}
{
  const m = parseMeta("(function(){})();");
  eq([m.title, m.version, m.runAt, m.matches.length], ["", "", "end", 0],
    "没有元数据块：不报错、不回退成 start，交给调用方兜底标题");
}
{
  const m = parseMeta("/* ==UserScript==\n   @name Block\n   ==/UserScript== */\n");
  eq(m.title, "", "块注释里的元数据认不出来（已在 KDoc 的「边界」里写明，不是 bug）");
}
{
  const m = parseMeta("// ==UserScript==\n// @Name Case\n// @RUN-AT DOCUMENT-START\n// ==/UserScript==\n");
  eq([m.title, m.runAt], ["Case", "start"], "键名大小写不敏感（@Name / @RUN-AT）");
}

console.log("\n── @match / @exclude：对表 ──");

function globToRegex(glob) {
  let sb = "^";
  for (const c of glob) {
    if (c === "*") sb += ".*";
    else if (/[A-Za-z0-9/:._-]/.test(c)) sb += c === "." ? "\\." : c;
    else sb += "\\" + c;
  }
  return sb + "$";
}
function matchesAny(url, patterns) {
  if (patterns.length === 0) return false;
  const clean = url.split("#")[0].split("?")[0];
  return patterns.some((p) => {
    try {
      return new RegExp(globToRegex(p.split("#")[0].split("?")[0])).test(clean);
    } catch (e) {
      return false;
    }
  });
}
function applies(url, meta) {
  return (meta.matches.length === 0 || matchesAny(url, meta.matches)) &&
    !matchesAny(url, meta.excludes);
}

ok(/if \(patterns\.isEmpty\(\)\) return false/.test(us),
  "锚点：matchesAny 对空模式返回 false（「没写模式」由 applies 决定放行，不是 matchesAny 自作主张）");
ok(/\(meta\.matches\.isEmpty\(\) \|\| matchesAny\(url, meta\.matches\)\) &&[\s\S]{0,80}!matchesAny\(url, meta\.excludes\)/.test(us),
  "锚点：applies = （没写模式 或 命中）且 未被 @exclude 命中（排除优先）");
// 用户要求把总开关连逻辑一起删（2026-10）：注入只由逐条开关决定，引擎与 DshEnv 里都不该
  // 再出现任何总开关键/读取函数。
  ok(!/KEY_USERSCRIPTS_ON/.test(us) && !/masterEnabled/.test(us),
    "总开关逻辑已删除（用户脚本注入不再受任何总开关影响）");
ok(/url\.substringBefore\('#'\)\.substringBefore\('\?'\)/.test(us) &&
  /it\.substringBefore\('#'\)\.substringBefore\('\?'\)/.test(us),
  "锚点：匹配前 URL 与模式**两侧**都去掉 #fragment 与 ?query（@match 不管查询串）");

const HERE = "http://127.0.0.1:8080/s/1";
eq(globToRegex("*://127.0.0.1:*/*"), "^.*://127\\.0\\.0\\.1:.*/.*$",
  "通配转正则（. 被转义，* 变 .*）");

eq(matchesAny(HERE, []), false, "空模式 → false（「没写」由 applies 放行）");
for (const [patterns, want, label] of [
  [["*://127.0.0.1:*/*"], true, "*://127.0.0.1:*/* 命中自己的页面"],
  [["http://localhost:8080/*"], false, "host 写错（localhost）→ 不命中"],
  [["http://127.0.0.1:8080/s/*"], true, "带路径前缀的模式命中"],
  [["http://127.0.0.1:8080/other/*"], false, "路径不符 → 不命中"],
  [["*://example.com/*"], false, "别的站点 → 不命中"],
  [["*://*/*"], true, "最宽的 *://*/* 命中"],
  [["http://127.0.0.1:8080/s/1"], true, "精确 URL 命中"],
  [["http://127.0.0.1:8080/s/1?x=1"], true, "模式带查询串也命中（两侧都去掉查询）"],
  [["http://127.0.0.1:8080/s.1"], false, "模式里的 . 只匹配字面点，不当「任意字符」"],
]) {
  eq(matchesAny(HERE, patterns), want, label);
}

eq(matchesAny("http://127.0.0.1:8080/s/(1)", ["http://127.0.0.1:8080/s/(1)"]), true,
  "带括号的 URL 精确命中（括号是字面量，不是分组）");
eq(applies(HERE, { matches: [], excludes: [] }), true, "没写 @match → 放行（我们这儿「到处」只有一个站）");
eq(applies(HERE, { matches: ["*://*/*"], excludes: [] }), true, "命中的 @match → 跑");
eq(applies(HERE, { matches: ["*://example.com/*"], excludes: [] }), false, "不命中的 @match → 不跑");
eq(applies(HERE, { matches: ["*://*/*"], excludes: ["*://127.0.0.1:*/*"] }), false,
  "@exclude 命中 → 即便 @match 命中也**不跑**（排除优先）");
eq(applies(HERE, { matches: [], excludes: ["*://example.com/*"] }), true,
  "没写 @match、@exclude 又没命中 → 跑");
eq(applies(HERE, { matches: [], excludes: ["http://127.0.0.1:8080/*"] }), false,
  "没写 @match、@exclude 命中 → 不跑");

console.log("\n── 注入体：在假 DOM 里真跑 ──");

/**
 * 从 Kotlin 里还原 `Userscripts.blob`：它是**函数**返回值（要插入标题/版本/时机/脚本文本），
 * 所以抠出三引号后把 5 个 Kotlin 模板换成具体值。
 *
 * 注意签名是 `internal fun` —— 内置那几段（WebScripts）也走这个包装，所以它不再是 private。
 */
// blob 已放宽为 public（:app 的界面直接调它，跨模块 internal 不可见）。
//
// ## v3.1：blob 从「一个字符串」变成了「一个带 @grant 门控的函数」
//
// 它现在的形状是：
//
//   fun blob(id, code, meta): String {
//       val caps = grantedCaps(meta)
//       ...
//       return """
//   ...${if (has("GM_setValue")) """
//     function GM_setValue(...){...}
//   """ else ""}...
//       """
//   }
//
// 所以**不能**再用一条正则把模板整段抠出来了 —— 抠出来的会是带着
// `${if (has("...")) """` 这些 Kotlin 语法的原文，JS 根本跑不起来。
//
// 必须做两件事，缺一不可：
//  1. 抠出**外层** raw string（从 `return """` 到配对的 `""".trimIndent()`）；
//  2. 在 JS 里**模拟 Kotlin 的门控**：把每个
//     `${if (has("X")) """ ... """ else ""}` 按"这个脚本有没有 X"求值。
//
// 第 2 步是这套测试的全部价值所在。如果这里模拟错了（比如永远当成"有"），
// 那么 `@grant none` 的用例会拿到满能力却依然通过 —— 正是那种最坏的假绿。
// 所以下面 renderBlob() 的实现必须与 grantedCaps() 的三态**逐条对齐**，
// 而且它自己有独立的断言（见「门控模拟器自检」那一节）。
//
// 签名要跟着 Kotlin 走。v3.2 起 blob 多了 `requires` 参数（@require 的正文），
// 正则若还按旧签名匹配会**静默失败**（blobTemplate 变成空串），
// 后续所有注入体用例就都在测一段空 JS —— 那是最坏的假绿形态。
// 所以这里用宽松匹配（参数列表不写死），并在下面断言模板非空。
//
// 参数列表里有 `emptyList()`，含括号 —— 所以不能写 `[^)]*`（会在第一个 ) 停下）。
// 用非贪婪的 `[\s\S]*?` 匹配到 `): String {` 为止。
const blobMatch = us.match(/fun blob\(id: String, code: String, meta: Meta[\s\S]*?\): String \{[\s\S]*?return """\n([\s\S]*?)\n"""\.trimIndent\(\)/);
ok(blobMatch !== null, "能从 Userscripts.kt 抠出 blob 的外层模板");
const blobTemplate = blobMatch ? blobMatch[1] : "";
//
// 模板非空必须**单独断言**：正则失配时 blobMatch 是 null、模板是 ""，
// 而下面所有注入体用例会拿空 JS 去跑并"通过"（空 JS 不报错、不抛）。
// 本轮就踩到了：blob 加了 requires 参数后旧正则失配，是这条断言把问题逼出来的。
//
ok(blobTemplate.length > 500,
  "blob 模板非空（" + blobTemplate.length + " 字节）—— 正则失配会让后续用例全测空字符串");


// 抠出 GM_CAPABILITIES 清单 —— 门控模拟器的"有哪些能力"必须来自源码，不能写死，
// 否则源码加了能力、测试还按旧的判，两边就悄悄漂了。
const capsMatch = us.match(/val GM_CAPABILITIES: Set<String> = linkedSetOf\(([\s\S]*?)\)/);
const GM_CAPS = capsMatch
  ? [...capsMatch[1].matchAll(/"([A-Za-z_]+)"/g)].map((m) => m[1])
  : [];
ok(GM_CAPS.length > 0, "能从 Userscripts.kt 抠出 GM_CAPABILITIES（" + GM_CAPS.length + " 项）");

/**
 * 模拟 Kotlin 的 `grantedCaps(meta)` 三态判据。
 *
 * 与 Kotlin 侧逐条对应（改一边必须改另一边，下面的自检断言就是防这个）：
 *  - grantNone          -> 空集
 *  - 未声明（空 grants）-> 全部
 *  - 否则               -> 声明 ∩ 已知
 */
function grantedCapsSim({ grants = [], grantNone = false } = {}) {
  return evalGrantedCaps(grants, grantNone);
}

//
// ⚠️ 这里必须**执行 Kotlin 源码里的判据**，不能在 JS 里另写一份。
//
// 第一版就是另写了一份：门禁用自己的 grantedCapsSim，Kotlin 用自己的 grantedCaps。
// 两者长得一样，于是变异测试暴露出致命问题 —— 把 Kotlin 的 grantedCaps 改成
// "永远返回全部"，门禁**照样全绿**，因为它根本没读那个函数。
//
// 那是本项目最坏的一种假绿：测试在验自己。所以改成从源码抠出 grantedCaps 的
// `when` 三分支，翻译成 JS 逐条求值 —— Kotlin 侧改判据，这里立刻跟着变红。
//
// ## 抠法
//
// grantedCaps 的形状是固定三行的 when：
//   meta.grantNone -> emptySet()
//   meta.grants.isEmpty() -> GM_CAPABILITIES
//   else -> meta.grants.intersect(GM_CAPABILITIES)
//
// 逐行翻译成 JS 表达式后拼成一个函数体。任何一行认不出来就直接抛 ——
// 宁可门禁红着让人来看，也不要静默退回一个"看起来对"的默认实现。
//
//
// 抠不到时**记一条失败断言并返回哨兵**，而不是 throw 整个脚本。
//
// 原因：throw 会让 node 直接退出，于是**其余几十条断言的结果全部丢失** ——
// 变异测试里看到的就是"crash"，看不出到底哪条判据坏了。记成失败则能跑完全部，
// 报告里会明确指出"grantedCaps 抠不出来"，同时其他断言照常给出结果。
//
// 哨兵取一个"既不是全给也不是空集"的值：这样依赖它的断言会**全部失败**，
// 不会因为拿到空集而让 @grant none 的用例碰巧通过（那会掩盖问题）。
//
const CAPS_UNKNOWN = ["__grantedCaps_unparsable__"];
const grantedCapsBody = (() => {
  const m = us.match(/fun grantedCaps\(meta: Meta\): Set<String> = when \{([\s\S]*?)\n    \}/);
  if (!m) {
    ok(false, "抠不出 grantedCaps 的 when 三分支（函数被改名/改成单表达式了？门控断言已失去落点）");
    return null;
  }
  return m[1];
})();

/** 把 grantedCaps 的 when 分支翻译成 JS 求值（见上面那段说明）。 */
function evalGrantedCaps(grants, grantNone) {
  if (grantedCapsBody === null) return CAPS_UNKNOWN;
  const meta = { grants, grantNone };
  const branches = grantedCapsBody
    .split("\n")
    .map((l) => l.trim())
    .filter((l) => l.includes("->"));
  if (branches.length === 0) throw new Error("[check-userscripts] grantedCaps 里一条分支都没认出来");
  for (const line of branches) {
    const [condRaw, exprRaw] = line.split("->").map((s) => s.trim());
    const cond = translateCond(condRaw);
    if (cond(meta)) return translateExpr(exprRaw, meta);
  }
  throw new Error("[check-userscripts] grantedCaps 的所有分支都不成立（缺少 else）：" + grantedCapsBody);
}

/** Kotlin 条件 -> JS 判定。只认 grantedCaps 里真实出现的那两种。 */
function translateCond(raw) {
  if (raw === "meta.grantNone") return (m) => m.grantNone === true;
  if (raw === "meta.grants.isEmpty()") return (m) => m.grants.length === 0;
  // else 分支在 Kotlin 里写成 `else`，翻译成"永远成立"
  if (raw === "else") return () => true;
  ok(false, "grantedCaps 里出现了没见过的条件：" + raw +
    "（改了判据就要同步改 translateCond，否则门禁会静默失效）");
  return () => false;
}

/** Kotlin 结果表达式 -> JS 值。只认 grantedCaps 里真实出现的那三种。 */
function translateExpr(raw, meta) {
  if (raw === "emptySet()") return [];
  if (raw === "GM_CAPABILITIES") return GM_CAPS.slice();
  if (raw === "meta.grants.intersect(GM_CAPABILITIES)") {
    return meta.grants.filter((g) => GM_CAPS.includes(g));
  }
  ok(false, "grantedCaps 里出现了没见过的表达式：" + raw +
    "（改了判据就要同步改 translateExpr，否则门禁会静默失效）");
  return CAPS_UNKNOWN;
}

/**
 * 把 Kotlin 模板渲染成可执行的 JS（模拟门控 + 展开 `${js(...)}` 占位）。
 *
 * 顺序要紧：先求值 `${if (has("X")) """...""" else ""}`（它们内部可能含 `${js(...)}`），
 * 再替换 `${js(...)}`。反过来的话，内层块里的 js 占位符会先被替换成字符串字面量，
 * 然后整个块被丢弃 —— 结果碰巧也对，但那只是运气；顺序对了才不依赖巧合。
 */
//
// 复刻 Kotlin 侧 requireCode 的拼接（见 Userscripts.blob 里那段）。
//
// 两边必须一致：Kotlin 改了缩进/包装而这里没改，测出来的注入体就不是真机跑的那个。
// 所以下面的锚点断言会把两边的关键判据钉在一起。
//
//
// ⚠️ 这个复刻必须**从 Kotlin 源码里抠出拼接规则**，不能另写一份。
//
// 第一版就是另写的（硬编码 "  try { // @require #" + ...）。变异测试暴露了后果：
// 把 Kotlin 的 try 包装删掉、或把顺序反转，门禁**照样全绿** ——
// 因为它验的是自己的复刻，不是源码。这与上一轮 @grant 那个假绿是同一类错误。
//
// 现在的做法：从 Userscripts.blob 里抠出 requireCode 的构造表达式，
// 解析出三个要素（前缀、缩进、包裹形式），按它求值。抠不到就记失败断言。
//
const requireShape = (() => {
  const m = us.match(/val requireCode = requires\.mapIndexed \{ i, body ->([\s\S]*?)\n        \}\.joinToString\("\\n"\)/);
  if (!m) return null;
  const body = m[1];
  //
  // 抠的是 Kotlin 里那行拼接：
  //   "  try { // @require #" + (i + 1) + "\n" + indented + "\n  } catch (e) { warn(e); }"
  //
  // 注意 `try {` 是**头部字符串的一部分**，不是独立结构 —— 第一版把它当成
  // 单独的 hasTry 标志，结果渲染时又拼了一次 try，生成的 JS 结构不对。
  // 所以这里直接抠整行模板，用占位符还原。
  //
  //
  // 抠那一行拼接：它以 `"  try { ...` 开头、以 `"` 结尾，中间用 + 串起来。
  // 直接把整行（去掉行首空白）拿下来，稍后把 Kotlin 的字面量与 + 号按 JS 求值。
  //
  const tplLine = (body.match(/^\s*("[^\n]*@require[^\n]*)$/m) || [])[1] || "";
  return {
    // 整行拼接表达式（Kotlin 语法，稍后用 evalKotlinConcat 求值）
    templateLine: tplLine,
    // 是否按声明顺序（出现 .reversed() 就是反了，R3 的靶心）
    inOrder: !/reversed\(\)|sortedBy|sortedDescending/.test(body),
    // 缩进用几个空格
    indent: (body.match(/\+ "([ ]+)" \+ line/) || [])[1] || "",
  };
})();

function requiresCode(bodies) {
  if (requireShape === null) {
    // 抠不到：记失败断言并返回空串。空串会让"依赖先执行"那些用例失败，
    // 不会静默通过（那正是我们要的 fail-closed）。
    ok(false, "抠不出 Kotlin 的 requireCode 拼接规则（@require 注入断言已失去落点）");
    return "";
  }
  const list = requireShape.inOrder ? bodies : bodies.slice().reverse();
  return list
    .map((body, i) => {
      const indented = body.split("\n").map((l) => requireShape.indent + l).join("\n");
      //
      // Kotlin 的这行拼接在 JS 里几乎原样可用（`+` 与字符串字面量语法相同），
      // 只有两处要替换：`(i + 1)` 和 `indented`。替换后直接 eval ——
      // 这样**源码怎么写就怎么求值**，不再由我们复刻一份规则。
      //
      const expr = requireShape.templateLine
        .replace(/\(i \+ 1\)/g, String(i + 1))
        .replace(/\bindented\b/g, JSON.stringify(indented));
      // eslint-disable-next-line no-eval
      return eval(expr);
    })
    .join("\n");
}

//
// ══════════════════════════════════════════════════════════════════════════
// 占位符替换表（唯一真源）
// ══════════════════════════════════════════════════════════════════════════
//
// 为什么做成**数据表**而不是一串 .replace()：
//
// 上一轮 `${requireCode}` 就是这么炸的 —— 有人在 Kotlin 模板里加了新占位符，
// harness 不认识它，渲染出的 JS 里留着字面量 `${requireCode}`，
// 而**所有注入体用例照样"通过"**（那段 JS 在 vm 里跑起来只是把占位符当字符串）。
//
// 做成表之后，可以拿它的 name 与「从源码抠出的占位符名」做差集 —— 见下面的自检。
// 手写清单与源码各自演化，正是那个 bug 的成因；差集检查就是防它再发生。
//
const PLACEHOLDER_REPLACERS = [
  { name: "js(id)", re: /\$\{js\(id\)\}/g, value: (v) => JSON.stringify(v.id) },
  {
    name: "js(meta.title.ifBlank { id })",
    re: /\$\{js\(meta\.title\.ifBlank \{ id \}\)\}/g,
    value: (v) => JSON.stringify(v.title),
  },
  { name: "js(meta.version)", re: /\$\{js\(meta\.version\)\}/g, value: (v) => JSON.stringify(v.version) },
  {
    name: "js(meta.description)",
    re: /\$\{js\(meta\.description\)\}/g,
    value: (v) => JSON.stringify(v.description),
  },
  { name: "js(meta.runAt)", re: /\$\{js\(meta\.runAt\)\}/g, value: (v) => JSON.stringify(v.runAt) },
  {
    name: "js(DSH_INFO_VERSION)",
    re: /\$\{js\(DSH_INFO_VERSION\)\}/g,
    value: () => JSON.stringify("9.9.9-test"),
  },
  { name: "requireCode", re: /\$\{requireCode\}/g, value: (v) => requiresCode(v.requiresBodies) },
  { name: "code", re: /\$\{code\}/g, value: (v) => v.code },
];

//
// WebScriptsMenu 的占位符是**函数调用形式**，不是简单变量名：它带两个实参，
// 其中 `has("GM_registerMenuCommand")` 要按门控求值。所以单独一条替换。
//
const MENU_PLACEHOLDER = 'WebScriptsMenu.code(has("GM_registerMenuCommand"), id)';

function renderBlob(caps, opts) {
  const v = Object.assign({ code: "", requiresBodies: [] }, opts);
  let out = blobTemplate;

  // ${if (has("X")) """<body>""" else ""}  —— 非贪婪，逐个别求值
  out = out.replace(
    /\$\{if \(has\("([A-Za-z_]+)"\)\) """\n([\s\S]*?)""" else ""\}/g,
    (_all, cap, body) => (caps.includes(cap) ? body : ""),
  );
  // ${if (has("unsafeWindow")) "window" else "undefined"} —— 单行形式（不是 raw string）
  out = out.replace(
    /\$\{if \(has\("([A-Za-z_]+)"\)\) "([^"]*)" else "([^"]*)"\}/g,
    (_all, cap, yes, no) => (caps.includes(cap) ? yes : no),
  );
  // ${WebScriptsMenu.code(has("GM_registerMenuCommand"), id)}
  out = out.replace(
    /\$\{WebScriptsMenu\.code\(has\("GM_registerMenuCommand"\), id\)\}/g,
    () => webScriptsMenuCode(caps.includes("GM_registerMenuCommand"), v.id),
  );
  // 其余简单占位符（表驱动）
  for (const r of PLACEHOLDER_REPLACERS) {
    out = out.replace(r.re, () => r.value(v));
  }
  return out;
}

//
// `WebScriptsMenu.code` 的**行为契约**替身。
//
// 为什么不从 Kotlin 源码抠：那段 JS 本身就是一个 40 行 raw string，抠出来再翻译成 JS
// 没有意义。但**契约**必须验，所以：
//  - `granted=false` -> 空串（于是 `typeof GM_registerMenuCommand === "undefined"`）
//  - `granted=true`  -> 非空，且定义了 GM_registerMenuCommand
// 这两条各有断言；Kotlin 侧 `if (!granted) return ""` 由锚点断言钉住。
// 完整实现的正确性由 tools/check-userscripts-menu.js 对真源码做（它 node --check 那段 JS）。
//
function webScriptsMenuCode(granted, scriptId) {
  if (!granted) return "";
  const q = (s) => JSON.stringify(s);
  return [
    "  var __dshMenuSeq = 0;",
    "  var __dshMenuTable = Object.create(null);",
    "  var __dshMenuScript = " + q(scriptId) + ";",
    "  function __dshMenuReport(){",
    "    try {",
    "      if (!window.DshFolkMenu || typeof window.DshFolkMenu.set !== \"function\") return;",
    "      var list = [];",
    "      for (var k in __dshMenuTable) {",
    "        if (!Object.prototype.hasOwnProperty.call(__dshMenuTable, k)) continue;",
    "        list.push({ scriptId: __dshMenuScript, id: k, caption: __dshMenuTable[k].caption });",
    "      }",
    "      window.DshFolkMenu.set(JSON.stringify(list));",
    "    } catch (e) { }",
    "  }",
    "  function GM_registerMenuCommand(caption, fn, accessKey){",
    "    var id = \"m\" + (++__dshMenuSeq);",
    "    __dshMenuTable[id] = { caption: String(caption == null ? \"\" : caption), fn: fn, accessKey: accessKey };",
    "    __dshMenuReport();",
    "    return function(){ GM_unregisterMenuCommand(id); };",
    "  }",
    "  function GM_unregisterMenuCommand(id){",
    "    if (id && __dshMenuTable[id]) { delete __dshMenuTable[id]; __dshMenuReport(); }",
    "  }",
    "  window.__dshMenuInvoke = function(id){",
    "    try {",
    "      var e = __dshMenuTable[id];",
    "      if (!e || typeof e.fn !== \"function\") return false;",
    "      e.fn();",
    "      return true;",
    "    } catch (err) { return false; }",
    "  };",
  ].join("\n");
}

//
// ══════════════════════════════════════════════════════════════════════════
// 占位符自检：源码里的每个 ${...} 都必须有替换器
// ══════════════════════════════════════════════════════════════════════════
//
// 这是**结构性检查**，比"模板长度 > 500"那种启发式可靠：
// 上一轮加 `${requireCode}` 时 harness 不认识它，渲染出的 JS 里留着字面量，
// 而所有注入体用例照样通过 —— 因为它们只是把占位符当普通字符串。
//
// 判据：从 Kotlin 的 blob() 源码抠出全部 `${...}` 占位符名，
// 与「替换表里能处理的那些」做差集。差集非空 = 有人加了占位符但没更新 harness。
//
/** 扫出 `${...}` 里的表达式文本（识别字符串 / raw string，正确配对花括号）。 */
function extractPlaceholders(src) {
  const out = [];
  for (let k = 0; k < src.length; k++) {
    if (src[k] !== "$" || src[k + 1] !== "{") continue;
    let p = k + 2;
    let depth = 1;
    let inSingle = false;
    let inDouble = false;
    let inRaw = false;
    while (p < src.length && depth > 0) {
      const c = src[p];
      if (inRaw) {
        if (c === '"' && src.startsWith('"""', p)) { inRaw = false; p += 3; continue; }
        p++;
        continue;
      }
      if (inSingle) {
        if (c === "\\") { p += 2; continue; }
        if (c === "'") inSingle = false;
        p++;
        continue;
      }
      if (inDouble) {
        if (c === "\\") { p += 2; continue; }
        if (c === '"') inDouble = false;
        p++;
        continue;
      }
      if (c === '"' && src.startsWith('"""', p)) { inRaw = true; p += 3; continue; }
      if (c === "'") { inSingle = true; p++; continue; }
      if (c === '"') { inDouble = true; p++; continue; }
      if (c === "{") depth++;
      else if (c === "}") depth--;
      p++;
    }
    out.push(src.slice(k + 2, p - 1));
    k = p - 1;
  }
  return out;
}


{
  // 取 blob() 的函数体：从 `fun blob(` 到下一个顶层成员定义。
  //
  // 不能用 `\n    }` 找结尾 —— 函数体内部有同样缩进的 `}`（raw string 里也有），
  // 会在第一个就截断。第一版就是这么错的：只扫到 2945 字节，漏掉后面 10 个占位符。
  const blobAt = us.indexOf("fun blob(");
  const after = us.slice(blobAt + 10);
  const nextMember = after.match(/\n    (?:private )?(?:fun|val) /);
  const blobEnd = nextMember ? blobAt + 10 + nextMember.index : us.length;
  const blobSrc = blobAt >= 0 ? us.slice(blobAt, blobEnd) : "";
  ok(blobSrc.length > 0, "抠得到 blob() 的函数体（占位符自检的落点）");

  const found = extractPlaceholders(blobSrc);
  ok(found.length > 0, "从 blob() 里抠出占位符（" + found.length + " 个）");

  // 能处理的名字集合：替换表 + 两种 if(has(...)) 形式 + WebScriptsMenu 那条
  const handled = new Set(PLACEHOLDER_REPLACERS.map((r) => r.name));
  handled.add(MENU_PLACEHOLDER);

  const unhandled = [];
  for (const raw of found) {
    const expr = raw.trim();
    // 空 = 注释里举例写的 `${}`（不是真占位符）
    if (expr === "") continue;
    // 门控形式：`if (has("X")) """...""" else ""` / `if (has("X")) "a" else "b"`
    if (/^if \(has\("[A-Za-z_]+"\)\)/.test(expr)) continue;
    if (handled.has(expr)) continue;
    unhandled.push(expr.length > 70 ? expr.slice(0, 70) + "…" : expr);
  }

  ok(
    unhandled.length === 0,
    "blob() 里的每个占位符都有替换器" +
      (unhandled.length
        ? "（缺 " + unhandled.join(" | ") + "：请加进 PLACEHOLDER_REPLACERS，否则注入体会留着字面量）"
        : ""),
  );

  // 反向：替换表里的每个名字都必须在源码里真实存在。
  //
  // 防止"表里留着一个源码已删掉的占位符"——那会让下一个人以为它还在用，
  // 而实际上替换永远不命中（不报错，只是白跑一遍 replace）。
  const foundSet = new Set(found.map((s) => s.trim()));
  const stale = PLACEHOLDER_REPLACERS.map((r) => r.name).filter((n) => !foundSet.has(n));
  ok(
    stale.length === 0,
    "替换表里没有源码已不存在的占位符" + (stale.length ? "（多余 " + stale.join(" | ") + "）" : ""),
  );
}

/**
 * 造一个假 window/document；返回登记下来的调用。
 *
 * `grants` / `grantNone` 直接对应元数据里的 `@grant`：默认值 `grants: undefined`
 * 表示「这个脚本没写 @grant」（走兼容模式全给），而不是「声明了空集」—— 两者语义相反，
 * 默认值选错会让绝大多数用例悄悄跑在"全给"上，把门控 bug 掩盖掉。
 */
//
// `requires` 是 @require 的**已抓取正文**（不是 URL）：注入时 Kotlin 侧也是
// 从缓存读出正文再拼进去的，这里照同样的形状喂。
//
function harness({
  runAt = "start",
  code = "",
  readyState = "loading",
  grants,
  grantNone = false,
  requires = [],
} = {}) {
  const warns = [];
  const logs = [];
  const styles = [];
  const notified = [];
  const store = new Map();
  const listeners = {};
  const idle = [];
  const timeouts = [];
  const doc = {
    readyState,
    documentElement: { appendChild: (el) => styles.push(el) },
    head: { appendChild: (el) => styles.push(el) },
    //
    // createElement 造出来的假元素要支持 setAttribute —— GM_addElement 用它设属性。
    // 记录 attrs 是为了让测试能断言"属性真的设上了"，而不只是"元素被创建了"。
    //
    createElement: (tag) => ({
      tagName: tag,
      textContent: "",
      attrs: {},
      setAttribute(k, v) { this.attrs[k] = v; },
    }),
    addEventListener: (ev, fn) => {
      listeners[ev] = fn;
    },
  };
  const ctx = {
    document: doc,
    console: {
      log: (...a) => logs.push(a.join(" ")),
      warn: (...a) => warns.push(a.join(" ")),
    },
    localStorage: {
      getItem: (k) => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => store.set(k, v),
      removeItem: (k) => store.delete(k),
    },
    requestIdleCallback: (f) => {
      idle.push(f);
      return idle.length;
    },
    setTimeout: (f) => {
      timeouts.push(f);
      return timeouts.length;
    },
  };
  ctx.window = ctx;
  ctx.DshFolkNotify = { notify: (title, text) => notified.push([title, text]) };
  // 假页面：GM / unsafeWindow / DshFolkNotify / 事件
  //
  // grants === undefined 表示"这个脚本没写 @grant"，与"声明了空集"是两回事 ——
  // 前者走兼容模式（全给），后者在 @grant none 那条路径上才是空集。
  const caps = grantedCapsSim({ grants: grants === undefined ? [] : grants, grantNone });
  const js = renderBlob(caps, {
    id: "demo-title-1a2b3c4d",
    title: "Demo title",
    version: "1.0",
    runAt,
    code,
    requiresBodies: requires || [],
  });
  return { js, ctx, caps, warns, logs, styles, notified, store, listeners, idle, timeouts, meta: { runAt } };
}

function run(js, ctx) {
  vm.createContext(ctx);
  vm.runInContext(js, ctx);
}

{
  const h = harness({
    runAt: "start",
    code: [
      "unsafeWindow.__ran = (unsafeWindow.__ran || 0) + 1;",
      'GM_addStyle("#a{color:red}");',
      'GM_setValue("n", 7);',
      'GM_log("hello", 42);',
      'GM_notification("done", "Demo");',
    ].join("\n"),
  });
  ok(h.js.length > 500 && !/\$\{/.test(h.js), `注入体还原成功（${h.js.length} 字节，无未展开模板）`);
  try {
    new vm.Script(h.js);
    ok(true, "注入体语法有效");
  } catch (e) {
    ok(false, "注入体语法有效（" + e.message + "）");
  }
  run(h.js, h.ctx);
  ok(h.ctx.__ran === 1, "document-start：脚本当场跑（unsafeWindow === window）");
  eq(h.styles.length, 1, "GM_addStyle 插了 1 个 style");
  eq(h.styles[0].textContent, "#a{color:red}", "style 内容原样");
  eq(h.store.get("dshFolk.gm.demo-title-1a2b3c4d.n"), "7", "GM_setValue 落进 localStorage（按**文件 id** 分命名空间）");
  eq(h.notified, [["Demo", "done"]], "GM_notification 走原生桥（title, text）");
  ok(h.warns.length === 0, "跑完没有警告");
  eq(h.logs.length, 1, "GM_log 只写一条（不是两条）");

  // 幂等哨兵：document-start 装上了、onPageStarted 又回落一次 —— 不该跑两遍
  delete h.ctx.__dshFolkRunner;
  run(h.js, h.ctx);
  ok(h.ctx.__ran === 1, "重复注入只跑一次（回落路径不会让脚本跑两遍）");
}

{
  // GM_getValue / deleteValue：预置一份"上次存下的值"
  const h = harness({
    runAt: "start",
    code: [
      "window.__got = GM_getValue(\"n\", -1);",
      "GM_deleteValue(\"n\");",
      "window.__after = GM_getValue(\"n\", -1);",
      "window.__missing = GM_getValue(\"nope\", \"d\");",
    ].join("\n"),
  });
  h.store.set("dshFolk.gm.demo-title-1a2b3c4d.n", "7");
  run(h.js, h.ctx);
  eq(h.ctx.__got, 7, "GM_getValue 读回（JSON 解码）");
  eq(h.ctx.__after, -1, "GM_deleteValue 之后回到默认值");
  eq(h.ctx.__missing, "d", "没有这个键 → 用默认值");
}

{
  // @run-at 的三档时机
  const code = "window.__ran = (window.__ran || 0) + 1;";
  const loading = harness({ runAt: "end", code, readyState: "loading" });
  run(loading.js, loading.ctx);
  ok(loading.ctx.__ran === undefined, "document-end + 文档还在加载：先不跑");
  ok(typeof loading.listeners.DOMContentLoaded === "function", "document-end：登记在 DOMContentLoaded 上");
  loading.listeners.DOMContentLoaded();
  ok(loading.ctx.__ran === 1, "DOMContentLoaded 一到就跑");

  const ready = harness({ runAt: "end", code, readyState: "complete" });
  run(ready.js, ready.ctx);
  ok(ready.ctx.__ran === 1, "document-end + 文档已就绪：立刻跑（不白等一个不会再来的事件）");

  const idle = harness({ runAt: "idle", code });
  run(idle.js, idle.ctx);
  ok(idle.ctx.__ran === undefined, "document-idle：交给 requestIdleCallback");
  eq(idle.idle.length, 1, "登记了 1 次 idle 回调");
  idle.idle[0]();
  ok(idle.ctx.__ran === 1, "idle 回调一到就跑");
}

{
  const h = harness({
    runAt: "start",
    code: 'window.__before = 1; throw new Error("boom"); window.__after = 2;',
  });
  run(h.js, h.ctx);
  ok(h.ctx.__before === 1, "抛错前的语句已生效");
  ok(h.ctx.__after === undefined, "抛错后的语句没跑（异常真的抛出去了）");
  eq(h.warns.length, 1, "异常只报一次（console.warn）");
  ok(h.warns[0].includes("Demo title"), "警告里带**标题**，不是文件 id（人读的是它）");
  ok(h.ctx.__dshFolkRunner["demo-title-1a2b3c4d"] === 1, "哨兵仍按文件 id 记录");
}

{
  // 标题相同、文件 id 不同：同一个页面（同一份 localStorage）里各存一份
  const a = harness({ runAt: "start", code: 'GM_setValue("k", "A");' });
  run(a.js, a.ctx);
  const b = harness({ runAt: "start", code: 'GM_setValue("k", "B");' });
  b.js = b.js.replace(/demo-title-ffffffff|demo-title-1a2b3c4d/g, "demo-title-ffffffff");
  run(b.js, a.ctx);
  eq(a.store.get("dshFolk.gm.demo-title-1a2b3c4d.k"), "\"A\"", "脚本 A 的值还在原处");
  eq(a.store.get("dshFolk.gm.demo-title-ffffffff.k"), "\"B\"", "同名的 B 存在**自己 id** 的命名空间里");
  ok(a.ctx.__dshFolkRunner["demo-title-ffffffff"] === 1, "哨兵也按 id 分开（同名不会互相顶掉）");
}

{
  // 没有原生桥时 GM_notification 不该炸
  const h = harness({ runAt: "start", code: 'GM_notification("no bridge");' });
  delete h.ctx.DshFolkNotify;
  run(h.js, h.ctx);
  ok(h.warns.length === 0, "没有原生桥：退化成 console.log，不报错");
  ok(h.logs.some((l) => l.includes("no bridge")), "退化路径里仍能看到正文");
}

// ══════════════════════════════════════════════════════════════════════════
// @grant 门控（v3.1 第 1 步）
//
// 这一节的全部意义是**在真 JS 里验证能力真的不在**，而不是"源码里有 grantNone 判断"。
// 断言 `typeof GM_setValue === "undefined"` 是唯一能证明门控生效的方式 ——
// 静态 grep 只能证明"我们写了判断"，证明不了"判断真的把函数拿掉了"。
// ══════════════════════════════════════════════════════════════════════════
console.log("\n── @grant 门控：三态 ──");

// ── 门控模拟器自检 ─────────────────────────────────────────────────────
//
// 先证明测试自己的模拟器没写错。否则后面所有门控断言都建立在一个坏模型上：
// 模拟器永远返回"全给"，于是 @grant none 的用例也能拿到满能力却照样"通过"。
{
  eq(grantedCapsSim({ grantNone: true }), [], "@grant none -> 空集（模拟器）");
  eq(grantedCapsSim({ grants: [] }).length, GM_CAPS.length, "未声明 @grant -> 全部（模拟器）");
  eq(grantedCapsSim({ grants: ["GM_setValue"] }), ["GM_setValue"], "声明一条 -> 只有那一条（模拟器）");
  eq(grantedCapsSim({ grants: ["GM_setValue", "GM_notReal"] }), ["GM_setValue"],
    "声明了不存在的能力 -> 被求交掉（模拟器）");
  // 最关键的一条：none 与"未声明"必须**不同**。它们都是"没有 grant 列表"，
  // 只靠集合长度判的话这一条会红 —— 那正是 Meta 需要独立 grantNone 布尔位的原因。
  ok(grantedCapsSim({ grantNone: true }).length !== grantedCapsSim({ grants: [] }).length,
    "none 与未声明结果不同（这就是空集区分不了两者、必须加布尔位的理由）");
}

// ── Kotlin parse() 的 @grant 段：直接执行源码里的逻辑 ────────────────────
//
// ⚠️ 上面那些 parse：xxx 用例走的是 JS 侧的 parseMeta（历史遗留的第二份实现）。
// 它们验的是"模拟器对不对"，**不是**"Kotlin 对不对"。
//
// 变异测试暴露了这一点：把 Kotlin parse() 里的 `grants = grants` 改成 `grants = emptySet()`，
// 所有 parse 用例照样全绿 —— 因为模拟器压根没读那段 Kotlin。
//
// 所以这里再补一组：从 Kotlin 源码抠出 @grant 那几行，翻译成 JS 逐行执行。
// 它验的是真源码，Kotlin 一改就红。
//
/**
 * 执行 Kotlin parse() 里的 @grant 段。
 *
 * 抠的是这三行（顺序与源码一致）：
 *   val grantValues = out["grant"].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
 *   val grantNone = grantValues.size == 1 && grantValues[0].equals("none", ignoreCase = true)
 *   val grants = grantValues.filterNot { it.equals("none", ignoreCase = true) }.toSet()
 *
 * 任何一行抠不到就抛：宁可门禁红，也不要静默退回"看起来对"的实现。
 */
function kotlinGrantParse(grantValuesRaw) {
  //
  // 三道判据，抠不到就记失败断言并返回一个"不可能对"的哨兵 —— 不 throw。
  // throw 会让 node 退出、其余断言结果全丢（变异测试里表现为 crash，看不出坏了哪条）。
  //
  const BAD = { grants: ["__unparsable__"], grantNone: null };

  // 取 Kotlin parse() 函数体（从 fun parse 到下一个 fun）
  const iParse = us.indexOf("fun parse(text: String): Meta {");
  if (iParse < 0) {
    ok(false, "抠不出 Kotlin parse()：函数被改名/挪走了（@grant 解析断言失去落点）");
    return BAD;
  }
  const parseBody = us.slice(iParse, us.indexOf("\n    fun ", iParse + 10));

  // ① 判据一：grantNone 的写法
  const noneRe = /val grantNone = grantValues\.size == (\d+) && grantValues\[0\]\.equals\("none", ignoreCase = true\)/;
  const noneM = parseBody.match(noneRe);
  if (!noneM) {
    ok(false, "Kotlin parse() 里的 grantNone 判据认不出来（改了就同步改这里，否则门禁静默失效）");
    return BAD;
  }
  const expectLen = parseInt(noneM[1], 10);

  // ② 判据二：grants 是否剔除了 none
  const filtersNone = /\.filterNot \{ it\.equals\("none", ignoreCase = true\) \}/.test(parseBody);
  if (!filtersNone) {
    ok(false, "Kotlin parse() 没有从 grants 里剔除 none（判据变了）");
    return BAD;
  }

  // ③ 判据三：grantNone 是否真的被写进返回的 Meta
  const assignsGrantNone = /grantNone = grantNone,/.test(parseBody);
  const assignsGrants = /grants = grants,/.test(parseBody);
  if (!assignsGrantNone || !assignsGrants) {
    // 这一条是 M4 的靶心：parse 算出了 grants/grantNone 却没写进 Meta。
    ok(false, "Kotlin parse() 没有把 grants/grantNone 写进返回的 Meta（算了但没赋值）");
    return BAD;
  }

  // 按抠出来的规则求值
  const trimmed = grantValuesRaw.map((v) => v.trim()).filter((v) => v !== "");
  const grantNone = trimmed.length === expectLen &&
    String(trimmed[0] || "").toLowerCase() === "none";
  const grants = trimmed.filter((v) => v.toLowerCase() !== "none");
  return { grants, grantNone };
}

{
  eq(kotlinGrantParse(["GM_setValue"]), { grants: ["GM_setValue"], grantNone: false },
    "Kotlin parse：一条具体 grant");
  eq(kotlinGrantParse(["none"]), { grants: [], grantNone: true },
    "Kotlin parse：@grant none -> grantNone（不是靠空集）");
  eq(kotlinGrantParse([]), { grants: [], grantNone: false },
    "Kotlin parse：没写 @grant -> grantNone 为 false（与 none 区分开）");
  eq(kotlinGrantParse(["none", "GM_setValue"]),
    { grants: ["none", "GM_setValue"].filter((v) => v.toLowerCase() !== "none"), grantNone: false },
    "Kotlin parse：none 混写时不算 grantNone");
}

// ── parse() 真的把 @grant 读出来了吗 ────────────────────────────────────
//
// 上面那组验的是「判据对不对」，这组验的是「元数据读没读进来」。
// 两者缺一不可：判据正确但 parse 不填 grants，所有脚本都会落到兼容模式（全给）；
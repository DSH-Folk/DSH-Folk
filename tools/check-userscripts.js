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

function renderBlob(caps, { id, title, version, runAt, description = "", code = "", requiresBodies = [] }) {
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
  //
  // 单独一条，因为它不是简单变量名：带两个实参，其中 has(...) 要按门控求值。
  out = out.replace(
    /\$\{WebScriptsMenu\.code\(has\("GM_registerMenuCommand"\), id\)\}/g,
    () => webScriptsMenuCode(caps.includes("GM_registerMenuCommand"), id),
  );
  // ${js(x)} 占位
  out = out
    .replace(/\$\{js\(id\)\}/g, JSON.stringify(id))
    .replace(/\$\{js\(meta\.title\.ifBlank \{ id \}\)\}/g, JSON.stringify(title))
    .replace(/\$\{js\(meta\.version\)\}/g, JSON.stringify(version))
    .replace(/\$\{js\(meta\.description\)\}/g, JSON.stringify(description))
    .replace(/\$\{js\(meta\.runAt\)\}/g, JSON.stringify(runAt))
    .replace(/\$\{js\(DSH_INFO_VERSION\)\}/g, JSON.stringify("9.9.9-test"))
    .replace(/\$\{requireCode\}/g, requiresCode(requiresBodies))
    .replace(/\$\{code\}/g, code);
  return out;
}

//
// `WebScriptsMenu.code` 的**行为契约**替身：granted=false 返回空串，否则返回一段 JS。
//
// 为什么不从 Kotlin 抠：那段 JS 本身就是 40 行 raw string，抠出来再翻译成 JS 没意义。
// 但**契约**必须验：false -> 空串（于是 typeof 是 undefined）、true -> 有那个函数。
// 两条各有断言；Kotlin 侧 `if (!granted) return ""` 由锚点断言钉住。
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
// 反之 parse 正确但判据不看它，@grant none 也白写。
//
// 变异测试里 M4/M5 就是这一组抓的（第一版没这组，两条都漏）。
{
  const withGrants = [
    "// ==UserScript==",
    "// @name    Gated",
    "// @version 1.0",
    "// @grant   GM_setValue",
    "// @grant   GM_getValue",
    "// ==/UserScript==",
    "void 0;",
  ].join("\n");
  const m1 = parseMeta(withGrants);
  eq(m1.grants, ["GM_setValue", "GM_getValue"], "parse：两条 @grant 都读进来了（顺序保持）");
  eq(m1.grantNone, false, "parse：有具体 grant 时 grantNone = false");

  const withNone = [
    "// ==UserScript==",
    "// @name    NoPerm",
    "// @version 1.0",
    "// @grant   none",
    "// ==/UserScript==",
    "void 0;",
  ].join("\n");
  const m2 = parseMeta(withNone);
  eq(m2.grantNone, true, "parse：@grant none -> grantNone = true（不是靠空集表示）");
  eq(m2.grants, [], "parse：@grant none 时 grants 为空");

  // 最关键的一条：**没有 @grant** 与 **@grant none** 解析结果必须不同。
  // 若 M4（parse 恒返回空+false）或 M5（grantNone 恒 false）生效，这条会红。
  const noGrant = [
    "// ==UserScript==",
    "// @name    Legacy",
    "// @version 1.0",
    "// ==/UserScript==",
    "void 0;",
  ].join("\n");
  const m3 = parseMeta(noGrant);
  eq(m3.grantNone, false, "parse：没写 @grant 时 grantNone = false");
  eq(m3.grants, [], "parse：没写 @grant 时 grants 为空");
  ok(
    m2.grantNone !== m3.grantNone,
    "parse：@grant none 与「没写 @grant」解析结果不同（这是三态能成立的前提）",
  );

  // 大小写：`@GRANT` 键名不敏感，但**值**要保留原样（GM_setValue != gm_setvalue）
  const upperKey = [
    "// ==UserScript==",
    "// @NAME  Upper",
    "// @GRANT GM_setValue",
    "// ==/UserScript==",
    "void 0;",
  ].join("\n");
  const m4 = parseMeta(upperKey);
  eq(m4.grants, ["GM_setValue"], "parse：@GRANT 键名不敏感，值保留原样大小写");

  // `@grant none` 混写具体能力：按"声明了那个能力"处理（宽松方向），不整段当 none
  const mixed = [
    "// ==UserScript==",
    "// @name  Mixed",
    "// @grant none GM_setValue",
    "// ==/UserScript==",
    "void 0;",
  ].join("\n");
  const m5 = parseMeta(mixed);
  eq(m5.grantNone, false, "parse：`none` 与能力混写时不算 @grant none");
}

// ── 三态在真 JS 里的可观测结果 ──────────────────────────────────────────
{
  // ① @grant none：一个 GM_* 都不该存在
  const h = harness({
    grantNone: true,
    code: [
      "window.__r = {",
      "  get: typeof GM_getValue,",
      "  set: typeof GM_setValue,",
      "  del: typeof GM_deleteValue,",
      "  style: typeof GM_addStyle,",
      "  log: typeof GM_log,",
      "  notify: typeof GM_notification,",
      "  unsafe: typeof unsafeWindow,",
      "  gmSet: typeof GM.setValue,",
      "  gmGet: typeof GM.getValue,",
      "  gmInfo: typeof GM.info",
      "};",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  const r = h.ctx.__r || {};
  eq(r.get, "undefined", "@grant none：GM_getValue 真的不存在");
  eq(r.set, "undefined", "@grant none：GM_setValue 真的不存在");
  eq(r.del, "undefined", "@grant none：GM_deleteValue 真的不存在");
  eq(r.style, "undefined", "@grant none：GM_addStyle 真的不存在");
  eq(r.log, "undefined", "@grant none：GM_log 真的不存在");
  eq(r.notify, "undefined", "@grant none：GM_notification 真的不存在");
  eq(r.unsafe, "undefined", "@grant none：unsafeWindow 是 undefined（不是 window）");
  eq(r.gmSet, "undefined", "@grant none：GM.setValue 也不存在（新式命名空间同样受门控）");
  eq(r.gmGet, "undefined", "@grant none：GM.getValue 也不存在");
  // GM_info 是元数据，不受门控（与 Tampermonkey 一致）
  eq(r.gmInfo, "object", "@grant none：GM.info 仍可读（元数据不属特权）");
}

{
  // ② 声明了具体能力：只有那一个
  const h = harness({
    grants: ["GM_setValue"],
    code: [
      "window.__r = { set: typeof GM_setValue, get: typeof GM_getValue, log: typeof GM_log };",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__r.set, "function", "只声明 GM_setValue：它在");
  eq(h.ctx.__r.get, "undefined", "只声明 GM_setValue：GM_getValue 不在");
  eq(h.ctx.__r.log, "undefined", "只声明 GM_setValue：GM_log 不在");
}

{
  // ③ 未声明 @grant：兼容模式全给（存量脚本不能被这次改动弄挂）
  const h = harness({
    code: [
      "window.__r = {",
      "  get: typeof GM_getValue, set: typeof GM_setValue, style: typeof GM_addStyle,",
      "  notify: typeof GM_notification, unsafe: typeof unsafeWindow, gmSet: typeof GM.setValue",
      "};",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__r.get, "function", "未声明 @grant：GM_getValue 在（兼容模式）");
  eq(h.ctx.__r.set, "function", "未声明 @grant：GM_setValue 在");
  eq(h.ctx.__r.style, "function", "未声明 @grant：GM_addStyle 在");
  eq(h.ctx.__r.notify, "function", "未声明 @grant：GM_notification 在");
  eq(h.ctx.__r.unsafe, "object", "未声明 @grant：unsafeWindow 是 window");
  eq(h.ctx.__r.gmSet, "function", "未声明 @grant：GM.setValue 也在");
}

{
  // ④ 门控之后，被授予的能力仍然**真的能用**（不是"存在但空壳"）
  const h = harness({
    grants: ["GM_setValue", "GM_getValue"],
    code: [
      "GM_setValue(\"k\", 42);",
      "window.__back = GM_getValue(\"k\", -1);",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__back, 42, "门控后授予的能力功能正常（setValue -> getValue 往返）");
  eq(h.store.get("dshFolk.gm.demo-title-1a2b3c4d.k"), "42", "且真的落进了 localStorage");
}

// ══════════════════════════════════════════════════════════════════════════
// @require（v3.2 第 4 步）
//
// 核心语义只有一条：**依赖代码必须在脚本体之前执行**。
// 所以断言不能只看"代码拼进去了"，要在真 JS 里验证执行顺序与作用域。
// ══════════════════════════════════════════════════════════════════════════
console.log("\n── @require ──");

{
  // ① 依赖先执行：脚本体能用到依赖声明的变量
  const h = harness({
    requires: ["var LIB = { hello: function(){ return \"hi\"; } };"],
    code: "window.__got = LIB.hello();",
  });
  run(h.js, h.ctx);
  eq(h.ctx.__got, "hi", "@require 的库在脚本体之前执行（脚本体能用到它）");
}

{
  // ② 顺序保持：多条 require 按声明顺序执行
  const h = harness({
    requires: [
      "window.__order = (window.__order || []); window.__order.push(1);",
      "window.__order.push(2);",
      "window.__order.push(3);",
    ],
    code: "window.__order.push(4);",
  });
  run(h.js, h.ctx);
  eq(h.ctx.__order, [1, 2, 3, 4], "@require 按声明顺序执行，且在脚本体之前");
}

{
  // ③ 一个依赖抛错不拖垮后面的（这是拼接时逐条 try 的意义）
  const h = harness({
    requires: [
      "throw new Error(\"bad lib\");",
      "window.__second = true;",
    ],
    code: "window.__body = true;",
  });
  run(h.js, h.ctx);
  ok(h.ctx.__second === true, "前一个 require 抛错后，后面的仍然执行");
  ok(h.ctx.__body === true, "脚本体仍然执行（一个依赖坏掉不该让整个脚本不跑）");
}

{
  // ④ 没有 @require 时注入体不受影响（回归保护）
  const h = harness({ code: "window.__ran = 1;" });
  run(h.js, h.ctx);
  eq(h.ctx.__ran, 1, "没有 @require 时脚本体正常执行");
  ok(!/@require #/.test(h.js), "没有 @require 时注入体里不含依赖段");
}

{
  // ⑤ 依赖段确实被 try 包住（结构断言，配合 ③ 的行为断言）
  const h = harness({ requires: ["var X = 1;"], code: "" });
  ok(/try \{ \/\/ @require #1[\s\S]*?catch \(e\) \{ warn\(e\); \}/.test(h.js),
    "每个 require 段都被 try/catch 包住");
}

// ── Kotlin 侧：抓取与缓存 ────────────────────────────────────────────────
console.log("\n── @require：抓取与缓存 ──");
{
  const reqSrc = read("ext-userscripts/src/main/java/me/bmax/apatch/dsh/userscripts/UserscriptRequire.kt");
  const reqCode = reqSrc.replace(/\/\/.*$/gm, "").replace(/\/\*[\s\S]*?\*\//g, "");
  ok(/fun fetchAll\(/.test(reqCode), "@require 有批量抓取入口");
  ok(/fun cachedFile\(/.test(reqCode), "有按 URL 反查缓存的入口（注入时用）");
  ok(/fun read\(/.test(reqCode), "有读缓存正文的入口");
  // 安全：@require 也必须过 URL 守卫
  ok(/UserscriptUrlGuard\.literal\(url\)/.test(reqCode),
    "@require 的 URL 也过 UserscriptUrlGuard（不能因为不是 GM_xmlhttpRequest 就放行内网）");
  // 镜像：直连优先
  ok(/listOf\(url\) \+ MIRROR_PREFIXES/.test(reqCode), "候选列表直连在前、镜像在后");
  ok(/GITHUB_PREFIXES/.test(reqCode), "只对 GitHub 系套镜像（其他站点不白套第三方代理）");
  //
  // 光有 GITHUB_PREFIXES 这个常量不够：变异测试里把 `if (!isGithub) return listOf(url)`
  // 改成 `if (false) ...`，上面那条照样绿（常量还在，只是不再生效）。
  // 必须钉住**这个分支真的在起作用**。
  //
  ok(/val isGithub = GITHUB_PREFIXES\.any \{ url\.startsWith\(it\) \}/.test(reqCode),
    "isGithub 是按 GITHUB_PREFIXES 判的（不是恒真/恒假）");
  ok(/if \(!isGithub\) return listOf\(url\)/.test(reqCode),
    "非 GitHub 地址直接返回单条直连候选（不套镜像）");
  // 哈希去重
  ok(/sha256\(body\)/.test(reqCode) && /MessageDigest\.getInstance\("SHA-256"\)/.test(reqCode),
    "缓存按**内容**哈希命名（同一份内容被多个 URL 引用时只存一份）");
  // 大小上限
  ok(/MAX_BYTES/.test(reqCode), "有单文件大小上限（防被中间层塞大文件）");
}

{
  // 预抓时机：必须在 install（唯一有网络上下文的入口），不能在注入路径上
  const usCode = us.replace(/\/\/.*$/gm, "").replace(/\/\*[\s\S]*?\*\//g, "");
  const installAt = usCode.indexOf("fun install(");
  const installBody = installAt >= 0 ? usCode.slice(installAt, usCode.indexOf("\n    fun ", installAt + 10)) : "";
  ok(/UserscriptRequire\.fetchAll\(/.test(installBody),
    "@require 在 install() 里预抓（注入是同步的 document-start，那时不可能发网络请求）");
  // 注入路径只读缓存，不抓网络
  const injAt = usCode.indexOf("fun injections(");
  const injBody = injAt >= 0 ? usCode.slice(injAt, usCode.indexOf("\n    fun ", injAt + 10)) : "";
  ok(!/fetchAll|httpGet|openConnection/.test(injBody),
    "注入路径**不发网络请求**（只读缓存）");
  ok(/UserscriptRequire\.read\(/.test(injBody), "注入路径从缓存读 require 正文");
}

{
  // parse：@require / @resource 都要能读，且保持顺序
  const withReq = [
    "// ==UserScript==",
    "// @name  Dep",
    "// @require https://cdn.example/a.js",
    "// @require https://cdn.example/b.js",
    "// @resource css https://cdn.example/x.css",
    "// ==/UserScript==",
    "void 0;",
  ].join("\n");
  const m = parseMeta(withReq);
  eq(m.requires, ["https://cdn.example/a.js", "https://cdn.example/b.js"],
    "parse：多条 @require 按声明顺序读入");
  eq(m.resources.length, 1, "parse：@resource 也读入");
  // 没有时为空（回归）
  const noReq = parseMeta("// ==UserScript==\n// @name X\n// ==/UserScript==");
  eq(noReq.requires, [], "parse：没有 @require 时为空列表");
  //
  // ⚠️ 上面几条验的是 JS 侧 parseMeta（复刻件）。变异测试里把 Kotlin 的
  // `val requires = out["require"]...` 改成 emptyList，它们**照样全绿** ——
  // 与 @grant 那次是同一类错误。所以这里再验一次**真源码**。
  //
  ok(/val requires = out\["require"\]\.orEmpty\(\)\.map \{ it\.trim\(\) \}\.filter \{ it\.isNotEmpty\(\) \}/.test(us),
    "Kotlin parse() 真的从 out[\"require\"] 读 @require（不是空列表）");
  ok(/val resources = out\["resource"\]\.orEmpty\(\)\.map \{ it\.trim\(\) \}\.filter \{ it\.isNotEmpty\(\) \}/.test(us),
    "Kotlin parse() 真的从 out[\"resource\"] 读 @resource");
  ok(/requires = requires,/.test(us) && /resources = resources,/.test(us),
    "Kotlin parse() 把 requires/resources 写进返回的 Meta（算了但没赋值就是白算）");
}

// ══════════════════════════════════════════════════════════════════════════
// GM_setClipboard / GM_openInTab（v3.3 第 5 步）
// ══════════════════════════════════════════════════════════════════════════
console.log("\n── GM_setClipboard / GM_openInTab ──");

{
  const h = harness({
    code: [
      "GM_setClipboard(\"hello\");",
      "GM_openInTab(\"https://example.com/a\", { active: false });",
    ].join("\n"),
  });
  h.ctx.__clip = [];
  h.ctx.__tabs = [];
  h.ctx.DshFolkClip = { set: (text, isHtml) => h.ctx.__clip.push([text, isHtml]) };
  h.ctx.DshFolkTabs = {
    open: (url, active) => { h.ctx.__tabs.push([url, active]); return true; },
    closeLast: () => {},
  };
  run(h.js, h.ctx);
  eq(h.ctx.__clip, [["hello", false]], "GM_setClipboard 走原生桥（纯文本）");
  eq(h.ctx.__tabs, [["https://example.com/a", false]], "GM_openInTab 走宿主标签桥，active 透传");
}

{
  // HTML 类型：info 支持字符串与对象两种写法（TM 都认）
  const h = harness({
    code: [
      "GM_setClipboard(\"<b>x</b>\", \"html\");",
      "GM_setClipboard(\"<i>y</i>\", { type: \"html\" });",
      "GM_setClipboard(\"z\", { mimetype: \"text/html\" });",
    ].join("\n"),
  });
  h.ctx.__clip = [];
  h.ctx.DshFolkClip = { set: (text, isHtml) => h.ctx.__clip.push([text, isHtml]) };
  run(h.js, h.ctx);
  eq(h.ctx.__clip.length, 3, "三次调用都到达桥");
  ok(h.ctx.__clip.every((c) => c[1] === true), "三种写法都被识别为 HTML（字符串 / type / mimetype）");
}

{
  // 桥不在时：setClipboard 退回浏览器 API（不抛），openInTab 返回 closed 句柄
  const h = harness({
    code: [
      "GM_setClipboard(\"x\");",
      "window.__h = GM_openInTab(\"https://example.com\");",
    ].join("\n"),
  });
  h.ctx.__nav = [];
  h.ctx.navigator = { clipboard: { writeText: (t) => h.ctx.__nav.push(t) } };
  run(h.js, h.ctx);
  eq(h.ctx.__nav, ["x"], "没有原生桥时 GM_setClipboard 退回 navigator.clipboard");
  eq(h.ctx.__h.closed, true, "没有标签桥时 GM_openInTab 返回 closed 句柄（不抛）");
  ok(typeof h.ctx.__h.close === "function", "句柄仍有 close 方法（脚本调它不会 TypeError）");
}

{
  // 门控：@grant none 时这两个也不存在
  const h = harness({
    grantNone: true,
    code: "window.__r = { clip: typeof GM_setClipboard, tab: typeof GM_openInTab, gmClip: typeof GM.setClipboard };",
  });
  run(h.js, h.ctx);
  eq(h.ctx.__r.clip, "undefined", "@grant none：GM_setClipboard 不存在");
  eq(h.ctx.__r.tab, "undefined", "@grant none：GM_openInTab 不存在");
  eq(h.ctx.__r.gmClip, "undefined", "@grant none：GM.setClipboard 也不存在");
}

{
  //
  // 新式 GM.* 转发也必须被测 —— 第一版只测了旧式 GM_setClipboard，
  // 变异测试里把 `GM.setClipboard = ...` 整行删掉，门禁照样全绿。
  // 现代脚本多数写 `await GM.setClipboard(...)`，这条转发断了等于能力不存在。
  //
  const h = harness({
    code: [
      "GM.setClipboard(\"via-new\");",
      "window.__p = GM.setClipboard(\"x\");",
      "window.__h = GM.openInTab(\"https://example.com/b\");",
    ].join("\n"),
  });
  h.ctx.__clip = [];
  h.ctx.__tabs = [];
  h.ctx.DshFolkClip = { set: (text, isHtml) => h.ctx.__clip.push([text, isHtml]) };
  h.ctx.DshFolkTabs = {
    open: (url, active) => { h.ctx.__tabs.push([url, active]); return true; },
    closeLast: () => {},
  };
  run(h.js, h.ctx);
  eq(h.ctx.__clip, [["via-new", false], ["x", false]], "GM.setClipboard 转发到同一个实现");
  ok(h.ctx.__p && typeof h.ctx.__p.then === "function", "GM.setClipboard 返回 Promise");
  eq(h.ctx.__tabs.length, 1, "GM.openInTab 转发到同一个实现");
}

{
  // 宿主侧：来源校验 + scheme 限制
  const actCode = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt")
    .replace(/\/\/.*$/gm, "").replace(/\/\*[\s\S]*?\*\//g, "");
  const clipAt = actCode.indexOf("fun setClipboard(");
  const clipBody = clipAt >= 0 ? actCode.slice(clipAt, actCode.indexOf("fun openTab(", clipAt)) : "";
  ok(clipBody.length > 0, "找得到 setClipboard 的函数体");
  ok(/isLoopback\(currentPageUrl\)/.test(clipBody), "setClipboard 自己判来源（不只靠摘桥）");
  const tabAt = actCode.indexOf("fun openTab(");
  const tabBody = tabAt >= 0 ? actCode.slice(tabAt, actCode.indexOf("fun closeLast(", tabAt)) : "";
  ok(tabBody.length > 0, "找得到 openTab 的函数体");
  ok(/isLoopback\(currentPageUrl\)/.test(tabBody), "openTab 自己判来源");
  //
  // ⚠️ 这里**不能**用 actCode（剥过注释的版本）：剥注释的正则会把
  // `startsWith("http://")` 里的 `//` 当成行注释起点，把后半行吃掉。
  // 于是断言永远匹配不到 —— 而它看起来只是在"验证 scheme 限制"。
  //
  // 这正是 check-market.js 上踩过的同一个坑（那里吃掉了 URL 字面量里的 ?q=）。
  // 所以：**含 `//` 的字符串字面量必须在未剥注释的原文上判**。
  //
  const actRaw = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt");
  const tabAtRaw = actRaw.indexOf("fun openTab(");
  const tabBodyRaw = tabAtRaw >= 0 ? actRaw.slice(tabAtRaw, actRaw.indexOf("fun closeLast(", tabAtRaw)) : "";
  ok(tabBodyRaw.length > 0, "找得到 openTab 的原文（未剥注释）");
  ok(/startsWith\("http:\/\/"\)/.test(tabBodyRaw) && /startsWith\("https:\/\/"\)/.test(tabBodyRaw),
    "openTab 只接受 http/https（挡住 javascript:/file:/content:）");
  ok(/store\.select\(prevActive\)/.test(tabBody),
    "active=false 时把活动标签切回去（否则后台打开变成抢焦点）");
}

// ══════════════════════════════════════════════════════════════════════════
// GM_addElement（v3.4 第 5 步）
// ══════════════════════════════════════════════════════════════════════════
console.log("\n── GM_addElement ──");

{
  // ① 两参数形式：GM_addElement(tag, attrs) —— 挂到 head
  const h = harness({
    code: "window.__el = GM_addElement(\"div\", { id: \"x\", class: \"c\" });",
  });
  run(h.js, h.ctx);
  ok(h.ctx.__el && h.ctx.__el.tagName === "div", "两参数形式：创建了 div");
  eq(h.ctx.__el.attrs.id, "x", "属性 id 设上了");
  eq(h.ctx.__el.attrs.class, "c", "属性 class 设上了（走 setAttribute，不是 el.class）");
  eq(h.styles.length, 1, "元素被追加到 head");
}

{
  // ② 三参数形式：GM_addElement(parent, tag, attrs)
  const h = harness({
    code: [
      "window.__parent = { appended: [], appendChild: function(el){ this.appended.push(el); } };",
      "window.__el = GM_addElement(window.__parent, \"span\", { title: \"t\" });",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__el.tagName, "span", "三参数形式：创建了 span");
  eq(h.ctx.__el.attrs.title, "t", "属性设上了");
  eq(h.ctx.__parent.appended.length, 1, "追加到了指定的父节点（不是 head）");
  eq(h.styles.length, 0, "没有误挂到 head");
}

{
  // ③ 字符串 attrs = 文本内容（style/script 的常见写法）
  const h = harness({
    code: "window.__el = GM_addElement(\"style\", \"body{color:red}\")",
  });
  run(h.js, h.ctx);
  eq(h.ctx.__el.textContent, "body{color:red}", "字符串第二参数 -> textContent");
}

{
  // ④ 属性值统一转字符串（与 setAttribute 的语义一致）
  const h = harness({
    code: "window.__el = GM_addElement(\"input\", { maxlength: 10, disabled: true });",
  });
  run(h.js, h.ctx);
  eq(h.ctx.__el.attrs.maxlength, "10", "数字属性被转成字符串");
  eq(h.ctx.__el.attrs.disabled, "true", "布尔属性被转成字符串");
}

{
  // ⑤ 没有 tag 时不抛，返回 null
  const h = harness({ code: "window.__el = GM_addElement(null, null);" });
  run(h.js, h.ctx);
  eq(h.ctx.__el, null, "缺 tag 时返回 null（不抛）");
}

{
  // ⑥ 门控
  const h = harness({
    grantNone: true,
    code: "window.__r = { add: typeof GM_addElement, gmAdd: typeof GM.addElement };",
  });
  run(h.js, h.ctx);
  eq(h.ctx.__r.add, "undefined", "@grant none：GM_addElement 不存在");
  eq(h.ctx.__r.gmAdd, "undefined", "@grant none：GM.addElement 也不存在");
}

{
  // ⑦ 新式转发 + Promise
  const h = harness({
    code: "window.__p = GM.addElement(\"b\", { id: \"n\" });",
  });
  run(h.js, h.ctx);
  ok(h.ctx.__p && typeof h.ctx.__p.then === "function", "GM.addElement 返回 Promise");
  asyncOk(async () => {
    const el = await h.ctx.__p;
    ok(el && el.tagName === "b", "GM.addElement 的 Promise 解析出元素");
    eq(el ? el.attrs.id : null, "n", "属性仍然设上了（转发到同一实现）");
  });
}

// ══════════════════════════════════════════════════════════════════════════
// 新式 GM.* 命名空间（v3.1 第 2 步）
// ══════════════════════════════════════════════════════════════════════════
console.log("\n── 新式 GM.* 命名空间 ──");

{
  // 全部返回 Promise —— 这是现代脚本 await GM.getValue() 的前提。
  const h = harness({
    code: [
      "window.__r = {",
      "  get: GM.getValue(\"nope\", 7) instanceof Promise,",
      "  set: GM.setValue(\"a\", 1) instanceof Promise,",
      "  del: GM.deleteValue(\"a\") instanceof Promise,",
      "  style: GM.addStyle(\"#x{}\") instanceof Promise,",
      "  log: GM.log(\"hi\") instanceof Promise,",
      "  notify: GM.notification(\"t\", \"b\") instanceof Promise",
      "};",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__r.get, true, "GM.getValue 返回 Promise");
  eq(h.ctx.__r.set, true, "GM.setValue 返回 Promise");
  eq(h.ctx.__r.del, true, "GM.deleteValue 返回 Promise");
  eq(h.ctx.__r.style, true, "GM.addStyle 返回 Promise（TM 也是）");
  eq(h.ctx.__r.log, true, "GM.log 返回 Promise");
  eq(h.ctx.__r.notify, true, "GM.notification 返回 Promise");
}

{
  // Promise 里**装的是真值**，不是 undefined（"返回了 Promise"不等于"结果对"）。
  //
  // vm 上下文里的 Promise 回调是**微任务**，同步读不到 —— 所以走 asyncOk 队列，
  // 在脚本末尾统一 await 之后再断言（见 asyncChecks 的说明）。
  const h = harness({
    code: [
      "GM.setValue(\"k\", 99);",
      "window.__p = GM.getValue(\"k\", -1);",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  ok(h.ctx.__p && typeof h.ctx.__p.then === "function", "GM.getValue 给了 thenable");
  asyncOk(async () => {
    const v = await h.ctx.__p;
    eq(v, 99, "GM.getValue 的 Promise 解析出真值（不是 undefined）");
  });
}

{
  // GM.addStyle 的 Promise 解析出**那个 style 元素**（TM 语义：可继续改它）
  const h = harness({ code: "window.__p = GM.addStyle(\"#y{color:blue}\");" });
  run(h.js, h.ctx);
  asyncOk(async () => {
    const el = await h.ctx.__p;
    // 假 DOM 的 createElement 原样保留传入的标签名（真实 DOM 会大写化，但这里不该
    // 依赖那个细节）—— 所以按小写 "style" 判，判的是"拿回来的确实是我们造的元素"。
    ok(el && String(el.tagName).toLowerCase() === "style", "GM.addStyle 解析出 style 元素");
    eq(el ? el.textContent : null, "#y{color:blue}", "style 内容原样");
  });
}

{
  // GM.info 形状对齐 Tampermonkey
  const h = harness({
    code: [
      "window.__r = {",
      "  handler: GM.info.scriptHandler,",
      "  name: GM.info.script.name,",
      "  version: GM.info.script.version,",
      "  dshVersion: GM.info.version,",
      "  legacy: GM_info === GM.info",
      "};",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__r.handler, "DSH-Folk", "GM.info.scriptHandler 有值");
  eq(h.ctx.__r.name, "Demo title", "GM.info.script.name = 脚本标题");
  eq(h.ctx.__r.version, "1.0", "GM.info.script.version = 脚本版本");
  eq(h.ctx.__r.dshVersion, "9.9.9-test", "GM.info.version = 宿主版本（本实现版本）");
  eq(h.ctx.__r.legacy, true, "旧式 GM_info 与新式 GM.info 是同一个对象");
}

{
  // 新式与旧式**共用同一份实现**：通过新式写的，旧式读得到
  const h = harness({
    code: [
      "GM.setValue(\"shared\", \"v\");",
      "window.__legacy = GM_getValue(\"shared\", null);",
    ].join("\n"),
  });
  run(h.js, h.ctx);
  eq(h.ctx.__legacy, "v", "新式 GM.setValue 与旧式 GM_getValue 共享存储（转发而非重写）");
}

console.log("\n── 管线：注入 / 回落 / 桥 / 管理页 ──");

ok(/fun injections\(ctx: Context, url: String\): List<String>/.test(us), "injections 返回**多段**（不是一大段）");
// 注入闸现在只看逐条开关（总开关那一段判断已随逻辑一起删除）。
  ok(!/masterEnabled/.test(us) && /KEY_USERSCRIPTS_ENABLED/.test(us),
    "注入只由逐条开关决定（总开关逻辑已删）");
ok(/\.filter \{ it\.enabled \}/.test(us) && /if \(!applies\(url, meta\)\) return@mapNotNull null/.test(us),
  "逐条过滤：启用的 + 匹配这次 URL 的");
ok(/fun read\(ctx: Context, uri: Uri\): String\?/.test(us), "从 content:// 读文本（文件选择器那条路）");
ok(/if \(on\) next\.add\(id\) else next\.remove\(id\)/.test(us), "启用 = 名单里加/去一个 id");
ok(/File\(d, "\$id\.user\.js"\)\.writeText\(text\)/.test(us) && /setEnabled\(ctx, id, true\)/.test(us),
  "装 = 落一个文件 + 默认启用");
ok(/File\(dir\(ctx\), "\$id\.user\.js"\)\.delete\(\)/.test(us) && /setEnabled\(ctx, id, false\)/.test(us),
  "删 = 删文件 + 从启用名单里去掉");

// ── task-14 #13：装 / 卸 / 更新之后界面自动刷新 ─────────────────────────────
//
// 这条钉的是**响应式信号**，不是"有没有 StateFlow 这个词"。
// 之前真出过的假绿形态：Userscripts 里声明了一个 StateFlow，但 install/remove 里
// 一次都没 emit —— 界面订阅着它，永远等不到变化，用户装完脚本列表还是空的，
// 而断言（只查 StateFlow 出现过）照样绿。
{
  const usCode = us
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .split("\n")
    .map((l) => l.replace(/(^|\s)\/\/.*$/, ""))
    .join("\n");

  // a. 信号本身：StateFlow + 只读视图（asStateFlow 是"外部不能直接改"的保证）。
  ok(/private val _changes = MutableStateFlow\(/.test(usCode),
    "#13 缺 Userscripts._changes（MutableStateFlow）：装/卸/更新后没有可订阅的变更信号");
  ok(/val changes: StateFlow<Long> get\(\) = _changes\.asStateFlow\(\)/.test(usCode),
    "#13 changes 不是 asStateFlow() 暴露的只读 StateFlow（外部能直接改就等于信号没有所有者）");

  // b. 每个改动了落盘状态的原语都必须 emit。**逐个函数体**查，不查全文 ——
  //    全文查的话，只要 setEnabled 里有一次 bump()，install/remove 漏掉也会绿。
  const bodyOf = (name) => {
    const i = usCode.indexOf("fun " + name + "(");
    if (i < 0) return "";
    // 函数体到下一个成员函数声明为止（本文件的原语都是 4 空格缩进的成员函数）
    const rest = usCode.slice(i + 1);
    const m = rest.match(/\n    (?:private |internal |suspend )*fun /);
    return m ? usCode.slice(i, i + 1 + m.index) : usCode.slice(i);
  };
  for (const fn of ["setEnabled", "install", "remove"]) {
    const body = bodyOf(fn);
    ok(body.length > 0, `#13 找不到 Userscripts.${fn}()（断言失去了锚点）`);
    ok(/\bbump\(\)/.test(body),
      `#13 Userscripts.${fn}() 没有 bump()：这条路径改完之后界面不会刷新`);
  }
  // update() 是组合动作（install + remove + setEnabled），不该自己再 bump 一次；
  // 但它的分支必须真的落到上面那些原语上，否则"更新完不刷新"。
  const upd = bodyOf("update");
  ok(/install\(ctx, text/.test(upd) || /remove\(ctx, id\)/.test(upd),
    "#13 Userscripts.update() 没走 install/remove 原语：更新完不会触发任何信号");

  // c. 界面侧必须**订阅**它。只声明信号不订阅 = 白做。
  const scr = screen
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .split("\n")
    .map((l) => l.replace(/(^|\s)\/\/.*$/, ""))
    .join("\n");
  ok(/Userscripts\.changes\.collectAsStateWithLifecycle\(\)/.test(scr),
    "#13 UserscriptsScreen 没订阅 Userscripts.changes：装完/更新完列表不会自动刷新");
  ok(/LaunchedEffect\(scriptChanges\)/.test(scr),
    "#13 订阅到了但没把信号接到重读上（LaunchedEffect 的 key 必须是那个信号）");
  // 重读必须真的重读列表，而不是只把信号收下。
  const le = (() => {
    const i = scr.indexOf("LaunchedEffect(scriptChanges)");
    return i >= 0 ? scr.slice(i, i + 400) : "";
  })();
  ok(/Userscripts\.list\(context\)/.test(le),
    "#13 LaunchedEffect(scriptChanges) 里没有重读 Userscripts.list()：信号收到了但列表不变");

  // d. object 在没有 Activity 时也必须能安全持有：不能持有 Context / Activity 引用。
  //    StateFlow<Long> 只是内存里的一个数字，这条靠"信号的值类型"钉住。
  ok(/MutableStateFlow\(0L\)/.test(usCode),
    "#13 信号不是 MutableStateFlow(0L)：值类型必须是纯数据（持有 Context/Activity 的 object 会泄漏）");
  ok(!/MutableStateFlow<\s*(Context|android\.content\.Context)\s*>/.test(usCode),
    "#13 信号值类型是 Context：Userscripts 是进程级 object，持有 Activity/Context 必然泄漏");
}

// ── 注入管道：内置（WebScripts.kt 的注册表）与导入的脚本走同一条路 ──
const webScripts = read("app/src/main/java/me/bmax/apatch/dsh/WebScripts.kt");

// 集合名可以是 scripts 或 inlinable —— v3.5.0 R1 加了「超过 2MB 的脚本不内联」的过滤，
// 注入用的是过滤后的集合。核心判据是 **forEach + 单条注入**（一段一个脚本），
// 不是那个变量叫什么名字。
ok(/private fun installScripts\(view: WebView, url: String\): Boolean/.test(webui) &&
  /(?:scripts|inlinable)\.forEach \{ WebViewCompat\.addDocumentStartJavaScript\(view, it, rules\) \}/.test(webui),
  "**一段一个脚本**地注册 document-start（一段语法错只毁它自己）");
ok(/private fun injectScriptsNow\(view: WebView\?, url: String\?\)/.test(webui) &&
  /WebScripts\.injections\(this, url, currentInsets\(\)\)\.forEach/.test(webui),
  "document-start 装不上时逐段回落");
// 多标签后调用点改成了多行（传的是**标签自己的**初始地址，不是 Activity 那个 url），
// 断言跟着放宽到「调用点存在且传的是标签地址」——原意（内置与导入共用同一个安装点）不变。
ok(/scriptsInstalled = installScripts\(/.test(webui),
  "安装点存在（内置 + 导入共用一个）");
{
  const a = webui.indexOf("scriptsInstalled = installScripts(");
  const b = webui.indexOf("loadUrl(tabStore?.active?.initialUrl ?: url)");
  ok(a > 0 && b > a, "装在 loadUrl **之前**（document-start 注册只对之后开始的加载生效）");
}
ok(/owner\?\.scriptsInstalled != true && isLoopback\(u\)/.test(webui) && /injectScriptsNow\(view, u\)/.test(webui),
  "onPageStarted 的回落只在回环页面上做");
// 约束变了（浏览器模式）：默认仍钉死回环，**只有**浏览器模式下加载外部站点时才用那一页
// 自己的 origin 规则。两条都要断言 —— 只断言「还有 loopback」会让「外站也用 loopback」
// 这种退步悄悄通过（脚本在人家页面上静默不注入）。
ok(/val rules = if \(browserMode && !loopback\)/.test(webui) &&
  /originRuleFor\(url\)/.test(webui) &&
  /loopbackOriginRules\(url\)[\s\S]{0,40}else\s*\{/.test(webui) ||
  /else \{\s*loopbackOriginRules\(url\)/.test(webui),
  "origin 规则：默认钉死回环；浏览器模式下的外站用该页自己的 origin");
// 外站**不许**注入内置脚本（它们绑 dsh 自己的 DOM，跑在别人页面上只会报错或改坏人家页面）
ok(/browserMode && !loopback\) \{[\s\S]{0,400}Userscripts\.injections\(this, url\)/.test(webui),
  "外站只注入用户脚本，不注入内置脚本");

// ── 内置清单：顺序 / 时机 / 开关映射 / 不受总开关 / 参数通道 ──
{
  const order = [...webScripts.matchAll(/id = "([\w-]+)",[\s\S]{0,200}?asset = "webui-scripts\/([\w.-]+)"/g)]
    .map((m) => m[2]);
  // 只钉「compat 必须第一、blob-download 必须最后」，不钉总数 ——
  // 之前写死 6 条，加一条 blank-guard 就红，而那次改动本身是对的。
  ok(order.length >= 6, `注册表里的内置条数不少于 6（${order.join(" → ")}）`);
  ok(order[0] === "compat.js", "compat 排第一（别的脚本和页面自己都可能用到它补的 API）");
  ok(order[0] === "compat.js", "compat 排第一（它补的 API 别的脚本与页面都要用）");
  ok(order[1] === "inset.js", "inset 排第二（第一帧就要就位，晚一点就是一跳）");

  const runAts = [...webScripts.matchAll(/runAt = RunAt\.(\w+)/g)].map((m) => m[1]);
  // 同样不钉个数：只要求「补 API / 改首帧 / 拦键盘的必须 START」，
  // 「页面就绪后才挂监听的用 END」。判断依据是脚本自己的语义，不是它排第几。
  const endCount = runAts.filter((r) => r === "END").length;
  ok(runAts[0] === "START" && runAts[1] === "START" && runAts[2] === "START",
    "compat / inset / composer 必须是 document-start（补 API、首帧内边距、拦键盘都等不到 onPageFinished）");
  ok(endCount >= 1 && runAts.length - endCount >= 5,
    `END 只给"页面就绪后才挂监听"的脚本（当前 END ${endCount} 条 / START ${runAts.length - endCount} 条）`);

  ok(/if \(!builtinEnabled\(ctx, entry\.id\)\) continue/.test(webScripts),
    "内置逐条过开关（不是一律注入）");
  ok(/"compat" -> DshWebCompat\.shouldInject\(ctx\)/.test(webScripts) &&
    /"composer" -> DshWebCompat\.enterNewline\(ctx\)/.test(webScripts),
    "有开关的那两条映射到既有 pref（与设置页同一处状态）");
  ok(/else -> true/.test(webScripts), "其余四条常开（内边距是布局前提，a11y/blob 补页面缺陷，上传诊断补日志）");

  // 总开关只该关「导入的」那一档：内置绝不能挂在 masterEnabled 上 ——
  // 一个坏脚本把页面弄白时，内边距/无障碍/兼容垫片还得在。
  const beforeImported = webScripts.slice(
    0, webScripts.indexOf("out.addAll(Userscripts.injections(ctx, url))"));
  ok(beforeImported.length > 0 && !/masterEnabled/.test(beforeImported),
    "内置那一段不看用户脚本总开关（总开关是「我装的先别跑」）");
  ok(/out\.addAll\(Userscripts\.injections\(ctx, url\)\)/.test(webScripts),
    "导入的脚本追加在内置之后（用户脚本看到的是已经打过补丁的页面）");

  ok(/const val BUILTIN_PREFIX = "builtin:"/.test(webScripts) &&
    /if \(id\.startsWith\(WebScripts\.BUILTIN_PREFIX\)\) return/.test(us),
    "内置 id 带保留前缀，用户脚本改不动它的开关（setEnabled 直接拒收）");
  // blob 已放宽为 public（:app 要调），但「只有一处实现」这条不变。
  ok(/fun blob\(/.test(us), "内置与导入共用同一个包装（一处实现）");

  const marker = webScripts.match(/PARAM_MARKER = "([^"]+)"/);
  ok(marker !== null && webScripts.includes("text.replace(PARAM_MARKER, value)"),
    "内边距参数：注入前整体替换占位符");
  ok(/if \(!entry\.needsParams\) return text/.test(webScripts) &&
    /if \(!text\.contains\(PARAM_MARKER\)\)/.test(webScripts),
    "只有声明了 needsParams 的条目走替换；换不到就保持正文（全 0，合法 JS）");
  ok((webScripts.match(/needsParams = true/g) || []).length === 1,
    "只有内边距声明需要原生参数（参数通道只有一条）");

  // 管理页：遍历注册表列内置（不写死 5 行），有开关的接同一条 pref，其余显示常开
  ok(/for \(entry in (if \(hideBuiltins\) emptyList\(\) else )?WebScripts\.BUILTINS\)/.test(screen),
    "管理页遍历注册表列内置（不写死 5 行；可以按「隐藏内置」开关条件取值）");
  ok(/DshWebCompat\.setMode\(\s*context,/.test(screen) && /DshWebCompat\.setEnterNewline\(context, on\)/.test(screen),
    "内置那两条开关落到既有 pref（与设置页同一处状态）");
  ok(/(?:Core)?R\.string\.dsh_userscripts_builtin_always_on/.test(screen), "没有开关的显示「常开」");
  ok(/stringResource\(entry\.titleRes\)/.test(screen) && /stringResource\(entry\.summaryRes\)/.test(screen),
    "标题/摘要走字符串资源（内置条目的文案中英都有）");
}
ok(/addJavascriptInterface\(UserscriptBridge\(\), USERSCRIPT_BRIDGE\)/.test(webui), "GM_notification 的桥挂上了");
ok(/private const val USERSCRIPT_BRIDGE = "DshFolkNotify"/.test(webui) &&
  /private inner class UserscriptBridge[\s\S]{0,400}@JavascriptInterface[\s\S]{0,120}fun notify\(/.test(webui),
  "桥类 + 方法（JS 线程进来，转回 UI 线程）");
ok(/runOnUiThread \{ showToast\(this@DshWebUiActivity, body\) \}/.test(webui) &&
  /\.take\(200\)/.test(webui),
  "落到 Toast，且截断长度（一个脚本刷不了屏）");

ok(/const val KEY_USERSCRIPTS_ENABLED = "dsh_userscripts_enabled"/.test(env) &&
    !/KEY_USERSCRIPTS_ON/.test(env),
    "只剩「逐个启用」这一个 prefs 键（总开关键已从 DshEnv 删除）");
ok(/internal fun idOf\(title: String, text: String\): String/.test(us) &&
  /Integer\.toHexString\(text\.hashCode\(\)\)/.test(us),
  "文件名 = 标题 slug + 正文哈希（标题进名字，重装同文即覆盖）");
// 2026-10 起入口在**插件首页**（底栏「插件」那一页）的第二组：用户脚本与 DSH 插件是同一件事
// 的两半（都往容器/页面里塞东西），分成两处入口等于要用户先记住"它在哪一页"。
const pluginHome = fs.readFileSync(
  "app/src/main/java/me/bmax/apatch/ui/screen/DshPluginScreen.kt",
  "utf8",
);
ok(!/UserscriptsScreenDestination/.test(fnScreen),
  "功能页右上角那个入口已撤（入口搬去插件首页，不留第二处）");
ok(/internal fun UserscriptsContent\(/.test(screen) && /UserscriptsContent\(/.test(pluginHome),
  "插件首页与独立页共用同一份正文（UserscriptsContent），不是各写一份");
// 用户：「删除现有插件页与脚本页切换ui，右上角增加一个按钮（原来的商店入口处）供切换
// （插件页，脚本页，扩展页[暂不可用]）」。于是底部那排 FilterChip 撤了，切换器搬进顶栏菜单：
// 三页平级、由同一份 PLUGIN_PAGES 驱动（标题栏与菜单不会再各写一遍 when）。
ok(/private const val GROUP_PLUGINS = "plugins"/.test(pluginHome) &&
  /private const val GROUP_SCRIPTS = "scripts"/.test(pluginHome) &&
  /private const val GROUP_EXTENSIONS = "extensions"/.test(pluginHome) &&
  /private val PLUGIN_PAGES = listOf\([\s\S]{0,400}?PluginPage\(GROUP_EXTENSIONS, (?:Core)?R\.string\.dsh_plugins_extensions\)/.test(pluginHome) &&
  /WallpaperAwareDropdownMenu\(/.test(pluginHome) &&
  /WallpaperAwareDropdownMenuItem\(/.test(pluginHome) &&
  /Icon\(\s*\n?\s*Icons\.Filled\.Segment,\s*\n?\s*contentDescription = stringResource\((?:Core)?R\.string\.dsh_plugins_switch\)/.test(pluginHome) &&
  // 断言「代码里不再有 FilterChip(」而不是「没 import FilterChip」：反向验证时发现，
  // 只查 import 的话，把 chip 行加回来但没加 import（编译期才会报）这条会漏掉。
  !/FilterChip\(/.test(pluginHome) &&
  !/ModuleGroupRow/.test(pluginHome),
  "三页切换在右上角那颗菜单按钮里（原来的 FilterChip 行已撤）：插件 / 用户脚本 / 扩展");
// 扩展页已从「暂不可用」占位升级为真实管理页（App Extensions 落地）：判据改成
// 「渲染 ExtensionsPane + 读真实扩展列表」，占位文案不再是必要条件。
ok(/GROUP_EXTENSIONS -> ExtensionsPane\(/.test(pluginHome) &&
  /ExtensionRegistry\.listInstalled\(/.test(pluginHome),
  "扩展页列真实扩展（不再是「暂不可用」占位）");
// 占位页不该给「点了没反应」的控件：扩展页没有可搜的东西，放大镜就不该在（与那颗
// 「按了没反应的隐藏内置」是同一种毛病）。判据落在 SearchAppBar 的新参数上。
{
  const searchBar = read("app/src/main/java/me/bmax/apatch/ui/component/SearchBar.kt");
  ok(/searchEnabled: Boolean = true/.test(searchBar) && /if \(searchEnabled\) \{/.test(searchBar),
    "SearchAppBar 支持「这一页没有可搜的东西」：不画放大镜");
  // 扩展页从「暂不可用」占位升级为真实管理页之后，它**也有可搜的东西了**（名称/id/说明/能力），
  // 所以三页都能搜。但仍然不许三页共用同一个过滤词：扩展列表来自磁盘、插件列表来自容器 npm、
  // 脚本列表来自 WebScripts，共用会出现「切页后框里还留着上一页的词、结果却是另一份列表」。
  ok(/searchEnabled = true/.test(pluginHome),
    "三页都能搜（扩展页不再是「没有可搜的东西」的占位）");
  ok(/extensionFilter/.test(pluginHome) && /scriptFilter/.test(pluginHome) && /viewModel\.search/.test(pluginHome),
    "三页各用各的过滤词（不共用，避免切页后词与列表错配）");
}
// 用户：「插件页顶栏那颗『隐藏内置』在插件组下按了没反应，修一下，另外隐藏内置时应该换个图标」。
// 该按钮只作用于脚本组那份列表，所以只该在脚本组出现；图标说「按下去会发生什么」。
ok(/if \(group == GROUP_SCRIPTS\) \{\s*\n\s*IconButton\(onClick = \{\s*\n\s*val next = !hideBuiltins/.test(pluginHome) &&
  /if \(hideBuiltins\) Icons\.Outlined\.Visibility\s*\n\s*else Icons\.Outlined\.VisibilityOff/.test(pluginHome),
  "「隐藏内置」只在脚本页显示，且隐藏之后换成「显示」那只眼睛");
// 用户：「默认状态为隐藏内置脚本」—— 内置那几段（只读）不再占着列表顶部。
// 默认值只此一处，改回 false 就是回退这条需求。
ok(/getBoolean\(KEY_USERSCRIPTS_HIDE_BUILTINS, true\)/.test(env),
  "「隐藏内置」的默认值是 true（默认隐藏，想用的人按那只眼睛放出来）");
// 用户：「插件页（插件组）：缺少链接安装按钮，把插件商店的从GitHub链接安装移除」。
const store = read("app/src/main/java/me/bmax/apatch/ui/screen/DshPluginStoreScreen.kt");
ok(/labelRes = (?:Core)?R\.string\.dsh_plugin_install_link/.test(pluginHome) &&
  /showLinkInstall = true/.test(pluginHome) &&
  /DshPluginRepo\.normalizeInstallSpec\(linkInput\)/.test(pluginHome),
  "插件页的 ＋ 里有「从链接安装」（弹窗整段从插件商店搬了过来）");
ok(!/showLinkInstall/.test(store) && !/normalizeInstallSpec/.test(store) &&
  !/dsh_plugin_install_link/.test(store) && !/linkInput/.test(store),
  "插件商店不再有「从 GitHub 链接安装」的入口与弹窗（商店只留看列表/看详情/装）");
// 产品要求变了两次：
//   第一次（用户：「插件脚本页移除右上角商店入口……点击后环绕它显示三个按钮（链接，文件，商店），
//   同时自身变为取消 X 按钮」）：脚本页那三件「从哪装」的事收进右下角那个 ＋。
//   第二次（用户：「3.也要搞插件页的」）：插件页（插件组）照做 —— 顶栏那个商店图标也撤掉，
//   商店与本地 .tgz 一起收进 ＋。
// 于是「＋ 环绕菜单」现在有三处宿主（用户脚本页、插件首页脚本组、插件首页插件组），实现只有一份
// （ui/component/AddMenuFab.kt）。三份各写一遍的话，落点、动效与读屏名很快就会各长各的。
const addMenu = read("app/src/main/java/me/bmax/apatch/ui/component/AddMenuFab.kt");
ok(/internal fun AddMenuFab\(entries: List<AddMenuEntry>\)/.test(addMenu) &&
  /internal class AddMenuEntry\(/.test(addMenu) &&
  /Icons\.Filled\.Add/.test(addMenu) && /Icons\.Filled\.Close/.test(addMenu) &&
  /R\.string\.cancel/.test(addMenu) && /(?:Core)?R\.string\.dsh_add_menu/.test(addMenu) &&
  /ADD_MINI_SIZE/.test(addMenu) && /ADD_RADIUS/.test(addMenu),
  "＋ 环绕菜单只有一份实现：展开绕主按钮铺开、自身变 ✕（读屏名一起换成「取消」）");
// 顶栏不再有商店入口（两组都没有）：商店与安装都在右下角那个 ＋ 里 —— 顶栏再留一份就是同一件事
// 的第二个说法，而用户要撤掉的正是「右上角那个商店入口」。
const pluginTopBar = (() => {
  const a = pluginHome.indexOf("dropdownContent");
  const b = pluginHome.indexOf("floatingActionButton", a);
  return a >= 0 && b > a ? pluginHome.slice(a, b) : "";
})();
ok(pluginTopBar.length > 0 && !/Storefront/.test(pluginTopBar) && !/DshPluginStoreScreenDestination/.test(pluginTopBar),
  "插件首页顶栏已无商店入口（两组的商店都收进右下角 ＋）");
ok(/AddMenuFab\(/.test(pluginHome) &&
  /Icons\.Outlined\.FolderOpen,\s*\n\s*labelRes = (?:Core)?R\.string\.dsh_local_install/.test(pluginHome) &&
  /Icons\.Outlined\.Storefront,\s*\n\s*labelRes = (?:Core)?R\.string\.dsh_plugin_store/.test(pluginHome) &&
  /DshPluginStoreScreenDestination/.test(pluginHome),
  "插件组的 ＋ 里有本地 .tgz 与插件商店两个入口");
// 用户脚本页与插件首页脚本组仍共用同一个包装（三个动作：链接 / 文件 / 商店）
const wrapAt = screen.indexOf("internal fun UserscriptAddFab(");
const wrapEnd = wrapAt > 0 ? screen.indexOf("\n}", wrapAt) : -1;
const addWrap = wrapAt > 0 && wrapEnd > wrapAt ? screen.slice(wrapAt, wrapEnd) : "";
ok(addWrap.length > 0 && /AddMenuFab\(/.test(addWrap) &&
  /requestLink\(\)/.test(addWrap) && /requestLocal\(\)/.test(addWrap) && /onOpenMarket/.test(addWrap),
  "用户脚本页的 ＋ 仍是链接/文件/商店三颗（交给共用的 AddMenuFab）");
ok(/UserscriptAddFab\(/.test(pluginHome) && /AddMenuFab\(/.test(pluginHome) &&
  /onOpenMarket = \{ navigator\.navigate\(ScriptMarketScreenDestination\(initialQuery = ""\)\)( \{ launchSingleTop = true \})? \}/.test(pluginHome),
  "插件首页两组都用同一个 ＋（脚本组三颗、插件组两颗）");
const marketScreen = read("app/src/main/java/me/bmax/apatch/ui/screen/ScriptMarketScreen.kt");
ok(/@Destination<RootGraph>/.test(marketScreen) && /ScriptMarket\./.test(marketScreen) &&
  !/revealMarket/.test(screen) && !/scrollState\.animateScrollTo\(/.test(screen) &&
  !/marketQuery/.test(screen),
  "市场是独立一页（脚本页里既没有页内市场，也没有「把它滚进视野」那套机制）");
// 用户：「商店内移除链接、文件安装方式和按钮」。市场只留网页一键安装 —— 链接弹窗与本地选择器
// 都搬去了用户脚本页那个 ＋（市场页自己不再有这两个入口）。
ok(!/UserscriptLinkInstallDialog/.test(marketScreen) && !/Icons\.Outlined\.FolderOpen/.test(marketScreen) &&
  !/rememberLauncherForActivityResult/.test(marketScreen) && !/showLinkInstall/.test(marketScreen),
  "市场页只剩网页一键安装：链接安装与本地文件安装的入口、弹窗与选择器都已撤");
ok(/filter = scriptFilter/.test(pluginHome) && /val shown = if \(filter\.isBlank\(\)\)/.test(screen),
  "一个搜索栏管两组：脚本那组用它过滤「我装的」");
// 悬浮球里那个入口按用户要求撤掉了 —— 连同它专用的 AppNavigation 一跳。留着反向断言：
// 同一个功能两处表达的旧形态不能再回来（入口只该是插件首页那一组 + 设置搜索）。
const webuiAct = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt");
const mainAct = read("app/src/main/java/me/bmax/apatch/ui/MainActivity.kt");
ok(!/onOpenScripts/.test(webuiAct) && !/Icons\.Outlined\.Extension/.test(webuiAct),
  "WebUI 悬浮球里的用户脚本入口已删（要去那一页走插件首页或设置搜索）");
ok(!/AppNavigation/.test(webuiAct) && !/AppNavigation/.test(mainAct) &&
  !exists("app/src/main/java/me/bmax/apatch/ui/AppNavigation.kt"),
  "连带撤掉 AppNavigation 那一跳：它只为悬浮球而写，没有第二个调用方");
// 用户报「用户脚本的卡片没对齐插件页」：脚本页那一列是带 verticalScroll 的 Column（每行自己加
// padding），插件页是 LazyColumn（contentPadding 左右 16dp + spacedBy 12dp）。所以几何要一对：
// 卡片壳外边距左右 16dp、上下各 6dp（合起来 12dp），形状与底色照抄插件卡片。
const cardAt = screen.indexOf("private fun ScriptCard(");
// 取到下一个 @Composable 为止 = 这个函数的体（不带上后面的 BuiltinRow）
// 注意要带换行的 "@Composable"：参数里的 content: @Composable () -> Unit 也在同一行附近，
// 不带边界会把函数体截断成一行，断言就自己把自己坑了。
const cardEnd = cardAt > 0 ? screen.indexOf("\n@Composable", cardAt + 10) : -1;
const cardBody = cardAt > 0 && cardEnd > cardAt ? screen.slice(cardAt, cardEnd) : "";
ok(cardBody.length > 0 && !/padding\(/.test(cardBody) &&
  /shape = RoundedCornerShape\(20\.dp\)/.test(cardBody) &&
  /secondaryContainer\.copy\(alpha = 0\.2f\)/.test(cardBody),
  "脚本卡片壳与插件卡片同一套几何（边距交给列表 / 20dp 圆角 / secondaryContainer 0.2）");
// 列表度量要跟插件页那一侧一致：LazyColumn + contentPadding 左右 16dp + spacedBy 12dp。
ok(/LazyColumn\(/.test(screen) &&
  /contentPadding = PaddingValues\([\s\S]{0,160}start = 16\.dp[\s\S]{0,120}end = 16\.dp/.test(screen) &&
  /spacedBy\(12\.dp\)/.test(screen),
  "列表容器与插件页同一套（LazyColumn，contentPadding 左右 16dp + 间距 12dp）");
// 不可卸载的内置脚本复用插件页那套标签与措辞（不另造同义串）。
const builtinAt = screen.indexOf("private fun BuiltinRow(");
const builtinEnd = builtinAt > 0 ? screen.indexOf("\n@Composable", builtinAt + 10) : -1;
const builtinRow = builtinAt > 0 && builtinEnd > builtinAt ? screen.slice(builtinAt, builtinEnd) : "";
ok(builtinRow.length > 0 && /(?:Core)?R\.string\.dsh_plugin_builtin_label/.test(builtinRow) &&
  /(?:Core)?R\.string\.dsh_host_plugin_version/.test(builtinRow) && !/autoTag/.test(screen),
  "不可卸载的内置脚本用插件页那套「内置」标签 + 「DSH-Folk 内置 · 不可卸载」措辞");
// 用户报「脚本页缺少更新和移除按钮」+ 要一个脚本详情页。三件事的实质：
// 更新必须知道来源（Script 原来没有来源字段，id 含正文 hash，重新 install 会留下两份），
// 所以来源存 prefs、更新拉新→装新→删旧→搬开关；没有来源的（文件导入/旧版本装的）不假造原地更新。
const userscripts = read("app/src/main/java/me/bmax/apatch/dsh/Userscripts.kt");
const detail = read("app/src/main/java/me/bmax/apatch/ui/screen/ScriptDetailScreen.kt");
ok(/val source: String\? = null/.test(userscripts) &&
  /fun sourceOf\(/.test(userscripts) &&
  /fun update\(ctx: Context, id: String\): UpdateOutcome/.test(userscripts) &&
  /NO_SOURCE/.test(userscripts) && /UP_TO_DATE/.test(userscripts),
  "来源存进 prefs（sourceOf 读回）、更新按 outcome 分流（没来源 → NO_SOURCE，正文没变 → UP_TO_DATE）");
ok(/Icons\.Outlined\.Refresh\b/.test(screen) && /onUpdate/.test(screen) &&
  /onOpen/.test(screen) && /combinedClickable/.test(screen),
  "列表行有「更新」+ 整行进详情（列表仍保留快捷开关）");
// 设计已换：脚本详情**不再是二级目的地**，改成与插件详情（ui/component/DshPluginDetail.kt 的
// DshPluginDetailSheet）同形态的底部弹层。所以旧断言里的「@Destination + scriptId 参数」这条
// 路整个不成立 —— 现在钉三件事：那个 internal 函数在、用的是 ModalBottomSheet、文件里没有
// @Destination（去掉二级目的地这条旧路），以及两个动作的字符串仍在。
// 判据扫剥过注释的正文：KDoc 里正拿 `@Destination ScriptDetailScreen` 当「以前是什么」的反例。
const detailCode = detail.replace(/\/\*[\s\S]*?\*\//g, "").replace(/(^|[^:])\/\/[^\n]*/g, "$1");
ok(/internal fun ScriptDetailSheet\(/.test(detailCode) && /ModalBottomSheet\(/.test(detailCode) &&
  !/@Destination/.test(detailCode) &&
  /(?:Core)?R\.string\.dsh_userscripts_update/.test(detailCode) &&
  /(?:Core)?R\.string\.dsh_userscripts_remove|(?:Core)?R\.string\.dsh_userscripts_delete/.test(detailCode),
  "详情是底部弹层（internal fun ScriptDetailSheet + ModalBottomSheet，不再是二级目的地），层内有更新与移除两个动作");
ok(/heightIn\(max = 320\.dp\)/.test(detail) && /verticalScroll/.test(detail),
  "正文预览限高的同时给了滚动出路（限高不给路会被 check-text-clipping 抓）");
ok((screen.match(/ScriptCard \{/g) || []).length >= 2,
  "内置那几段与「我装的」都用同一个壳（同一页不能一半卡片一半裸行）");
ok(!/Modifier\.fillMaxWidth\(\)\.padding\(start = 16\.dp, end = 16\.dp, top = 8\.dp, bottom = 8\.dp\)/.test(screen) &&
  !/Modifier\.fillMaxWidth\(\)\.padding\(start = 16\.dp, end = 8\.dp, top = 8\.dp, bottom = 8\.dp\)/.test(screen),
  "旧的裸行 padding 形态已不存在（否则就是两套几何并存）");
ok(!/module_userscripts/.test(moduleSrc) && !/onOpenUserscripts/.test(moduleScreen),
  "插件页那张卡已摘掉（没有两处入口各说各话）");

ok(/if \(script\.runAt\.isNotBlank\(\)|runAt = meta\.runAt/.test(us), "管理页拿得到 run-at");
ok(/fun list\(ctx: Context\): List<Script>/.test(us) && /\.sortedBy \{ it\.name \}/.test(us),
  "list 的顺序稳定（按文件名），注入顺序可复现");
ok(/var pendingDelete by remember \{ mutableStateOf<String\?>\(null\) \}/.test(screen) &&
  /AlertDialog\(/.test(screen) && /Userscripts\.remove\(context, deleting\)/.test(screen),
  "删除有确认（脚本是用户的文本，误删没有撤销）");
// 总开关的 UI 从用户脚本页搬到了设置（用户要求删掉脚本页那张卡），所以写调用现在在
  // FunctionSettingsScreen.kt；用户脚本页仍然必须把逐条开关接到引擎，设置页必须同时读与写总开关。
  {
    // 总开关连逻辑一起删掉之后：只剩「脚本页逐条开关接引擎」这一件事要钉。
  {
    // 走 _paths（文件已迁 :ext-userscripts）。
    const lib = read("app/src/main/java/me/bmax/apatch/dsh/Userscripts.kt");
    ok(/Userscripts\.setEnabled\(context, s\.id, want\)/.test(screen) &&
      !/masterEnabled/.test(lib) && !/KEY_USERSCRIPTS_ON/.test(lib),
      "逐条开关（脚本页）接引擎；总开关逻辑已从引擎删除");
  }
  }
// 设计已换：卡片底部「粘贴脚本 / 从文件选」两个按钮撤掉（粘贴那条路整条没了）。
// 用户：「确认脚本安装逻辑：先检测是否与已安装有同名，再读取版本询问用户确认升级/降级，
// 并提供 diff 预览，否则直接提示确认安装」。所以三个入口都不再直接 install，改成：
// prepare（查同名 + 比版本 + 算逐行差异）→ 确认框 → commit（装新的 + 删同名旧的 + 搬开关）。
ok(/Userscripts\.prepare\(context, it\)/.test(screen) &&
  /Userscripts\.prepareFromUrl\(context, url\)/.test(screen) &&
  /UserscriptInstallConfirmHost\(/.test(screen) &&
  !/Userscripts\.install\(/.test(screen),
  "本地文件与链接都先 prepare（查同名/比版本/算差异）再弹确认框，页面里不再直接 install");
{
  const usLib = read("app/src/main/java/me/bmax/apatch/dsh/Userscripts.kt");
  const pendingHost = read("app/src/main/java/me/bmax/apatch/ui/component/UserscriptInstall.kt");
  const marketCode = read("app/src/main/java/me/bmax/apatch/ui/screen/ScriptMarketScreen.kt");
  ok(/fun findByTitle\(/.test(usLib) && /fun prepare\(/.test(usLib) && /fun prepareFromUrl\(/.test(usLib) &&
    /fun commit\(/.test(usLib) && /fun diffLines\(/.test(usLib),
    "引擎侧有 findByTitle / prepare / prepareFromUrl / commit / diffLines 五件事");
  // 比版本这一条要钉「谁大谁小」两个方向：只钉枚举里有 DOWNGRADE 的话，
  // 把比较写反（一律当升级）这种改动抓不住。
  ok(/cmp > 0 -> Change\.UPGRADE/.test(usLib) && /cmp < 0 -> Change\.DOWNGRADE/.test(usLib),
    "比版本：新的大 = UPGRADE、旧的大 = DOWNGRADE（比较器与插件那套共用）");
  ok(/pending\.existing\?\.let \{ if \(it\.id != newId\) remove\(ctx, it\.id\) \}/.test(usLib) &&
    /val wasOn = pending\.existing\?\.let \{ it\.id in enabledIds\(ctx\) \} \?: true/.test(usLib),
    "commit 会删掉同名旧文件并把开关状态搬过去（否则同一个脚本换版本会留两份、注入两遍）");
  ok(/Userscripts\.Change\.DOWNGRADE -> (?:Core)?R\.string\.dsh_userscripts_confirm_downgrade/.test(pendingHost) &&
    /pending\.change == Userscripts\.Change\.DOWNGRADE\) \{/.test(pendingHost) &&
    /dsh_userscripts_confirm_downgrade_warn/.test(pendingHost) &&
    /dsh_userscripts_confirm_diff/.test(pendingHost) &&
    /dsh_userscripts_confirm_replace/.test(pendingHost) &&
    /if \(line\.kind == Userscripts\.DiffLine\.Kind\.SAME\) continue/.test(pendingHost),
    "确认框分安装/升级/降级/重装四种说法，降级另给警告，并逐行列出差异（相同的行跳过）");
  ok(/Userscripts\.prepare\(context, text, source = hit\.codeUrl\)/.test(marketCode) &&
    /UserscriptInstallConfirmHost\(/.test(marketCode) &&
    !/Userscripts\.install\(context,/.test(marketCode),
    "市场点安装也走同一套确认（先拉正文算差异，确认后才落盘）");
}
ok(/Intent\.ACTION_GET_CONTENT/.test(screen) &&
  /Userscripts\.read\(context, uri\)/.test(screen),
  "选文件：ACTION_GET_CONTENT + read(content://)");
// 任务 1 的删除项：卡片底部那两个按钮（粘贴 / 从文件选）连同它们的计数串整条撤掉，页面里
// 不许再引用这几个资源名 —— 留着引用就是「按钮删了、文案还挂在别处」的两套说法。
ok(!/dsh_userscripts_paste/.test(screen) && !/dsh_userscripts_pick/.test(screen) &&
  !/dsh_userscripts_count\b/.test(screen) && !/dsh_userscripts_count_filtered/.test(screen),
  "页面不再引用 dsh_userscripts_paste / _pick / _count / _count_filtered（粘贴与计数那条路已撤）");


// ── 悬浮菜单的画中画（把页面缩成悬浮小窗） ──
//
// 用户要的是「像视频画中画那样把页面缩成小窗」，没有权限时先引导。这里钉五件事：
// 清单开了能力、菜单里有按钮、进得去才进（进不去弹引导）、引导能跳到设置、小窗里不画悬浮球。
{
  const manifest = fs.readFileSync("app/src/main/AndroidManifest.xml", "utf8");
  const activity = read(SRC_WEBUI);
  const zhS = read("app/src/main/res/values-zh-rCN/dsh_strings.xml");
  const enS = read("app/src/main/res/values/dsh_strings.xml");
  const block = manifest.slice(
    manifest.indexOf(".ui.DshWebUiActivity"),
    manifest.indexOf("MTDataFilesWakeUpActivity")
  );
  ok(/android:supportsPictureInPicture="true"/.test(block) &&
    /android:resizeableActivity="true"/.test(block),
    "WebUI 的 Activity 声明了画中画（supportsPictureInPicture + resizeableActivity）");
  ok(/Icons\.Outlined\.PictureInPictureAlt/.test(activity) &&
    /contentDescription = stringResource\((?:Core)?R\.string\.dsh_pip_button\)/.test(activity),
    "悬浮菜单里有画中画按钮（带无障碍名）");
  ok(/private fun enterPip\(\): Boolean/.test(activity) &&
    /return runCatching \{ enterPictureInPictureMode\(pipParams\(autoEnter = true\)\) \}\.getOrDefault\(false\)/.test(activity) &&
    /switchOff = pipSupported\(\) && !pipAllowed\(\)/.test(activity) &&
    /hasSystemFeature\(PackageManager\.FEATURE_PICTURE_IN_PICTURE\)/.test(activity) &&
    /OPSTR_PICTURE_IN_PICTURE/.test(activity) && /unsafeCheckOpNoThrow/.test(activity) &&
    /checkOpNoThrow/.test(activity),
    "以系统的实际答复为准（不预判），并区分「能力不支持」与「本应用开关被关」来写引导");
  ok(/onEnterPip = \{ if \(!enterPip\(\)\) showPipGuide\.value = true \}/.test(activity) &&
    /if \(showPipGuide\.value\) \{\s*\n\s*PipGuideDialog\(/.test(activity),
    "进不去就弹引导，不硬撞");
  // 产品要求变了（用户报「缩成小窗后再点画中画按钮不放大，反而提示被占用」）：画中画里必须
  // **保留**悬浮球，否则小窗里根本没有那个按钮可用；按钮本身改成切换（在 PiP 里点 = 回全屏），
  // 而且这条切换路径不能弹引导（它 return true，不落进 showPipGuide 那条分支）。
  ok(!/if \(!inPip\.value\) \{\s*\n\s*WebUiFloatingBall\(/.test(activity) &&
    /FLAG_ACTIVITY_REORDER_TO_FRONT/.test(activity) &&
    /isInPictureInPictureMode/.test(activity),
    "画中画里保留悬浮球，且画中画按钮是切换（再点回全屏，不弹引导）");
  // 用户报「离开应用后画中画不显示」。根因（代码可证）：suppressAutoPip 一旦被某次失败的
  // 外部跳转立起却没人撤，就会一直压住 onUserLeaveHint；而且 31+ 只靠 setAutoEnterEnabled，
  // ROM 不认时完全没有兜底。现在：所有版本都从 onUserLeaveHint 兜底，且旗子是一次性消费的。
  {
    const at = activity.indexOf("override fun onUserLeaveHint()");
    const hint = at > 0 ? activity.slice(at, at + 2600) : "";
    ok(hint.length > 0 && /!suppressAutoPip/.test(hint) && /suppressAutoPip = false/.test(hint) &&
      !/Build\.VERSION\.SDK_INT < Build\.VERSION_CODES\.S/.test(hint),
      "onUserLeaveHint 在所有版本兜底，且 suppressAutoPip 是一次性消费（不会卡住导致永远不自动进）");
    // 用户：「画中画切换应用时还是不能自动显示」（两个开关都开：滑回桌面能进，切到别的 App 不进）。
    // 根因：31+ 的 auto-enter 是**粘性**的，平台据此认为「系统自己会进」，于是在 Activity
    // pausing 期间把我们的显式请求直接拒掉（AOSP 原话见代码注释）；而系统那次自动进入只覆盖
    // 「滑回桌面」。参照 PiliPlus（它压根不写 setAutoEnterEnabled，只自己发起）。
    // 所以这里必须钉住**顺序**：先关掉粘性参数，再发起请求；onResume 再按开关写回。
    ok(/setPictureInPictureParams\(pipParams\(autoEnter = false\)\)[\s\S]{0,400}?enterPipOnLeave\(\)/.test(hint) &&
      /pipParams\(autoEnter = DshEnv\.webuiPipAuto\(this\)\)/.test(activity),
      "切到别的 App 之前先关掉粘性 auto-enter，再自己发起进小窗（onResume 按开关写回）");
  }
  ok(/setPictureInPictureParams[\s\S]{0,240}Log\.w\(/.test(activity),
    "onResume 那次 setPictureInPictureParams 的异常要写日志，不再静默吞掉");
  // 主开关（用户要求把画中画开关拆成主/副）：主开关默认开；副开关的读值被主开关与住，
  // 所以主开关一关，onResume 的参数与 onUserLeaveHint 两条路都停；按钮也不再画。
  ok(/fun webuiPipMain\(/.test(env) && /KEY_WEBUI_PIP = "webui_pip"/.test(env) &&
    /getBoolean\(KEY_WEBUI_PIP, true\)/.test(env),
    "画中画主开关存在且默认开");
  ok(/fun webuiPipAuto\(ctx: Context\): Boolean/.test(env) && /webuiPipMain\(ctx\)\s*&&/.test(env),
    "副开关（离开时缩成小窗）被主开关与住：主开关一关，自动进入就停");
  ok(/showPip/.test(activity) && /if \(showPip\) \{/.test(activity),
    "主开关关掉时悬浮菜单里不出现画中画按钮");
  ok(/Settings\.ACTION_APPLICATION_DETAILS_SETTINGS/.test(activity),
    "引导里的「去设置」真的能打开应用信息页");
  // 自动进入画中画（用户要的是「离开应用后小窗还在」）：31+ 交给系统（setAutoEnterEnabled +
  // setPictureInPictureParams），31 以下用 onUserLeaveHint 兜底；两条路都必须是**静默**的
  // —— 自动进入时弹引导是错的（用户只是按了 home）。
  ok(/private fun pipParams\(autoEnter: Boolean\): PictureInPictureParams/.test(activity) &&
    /builder\.setAutoEnterEnabled\(autoEnter\)/.test(activity) &&
    /Build\.VERSION\.SDK_INT >= Build\.VERSION_CODES\.S/.test(activity),
    "自动进入走 pipParams(autoEnter)：31+ 才 setAutoEnterEnabled（12 起才有这个 API）");
  ok(/setPictureInPictureParams\(pipParams\(autoEnter = DshEnv\.webuiPipAuto\(this\)\)\)/.test(activity),
    "onResume 里按用户开关把「自动进入」写进参数（这个参数有粘性：关掉时也必须写一次 false）");
  ok(/override fun onUserLeaveHint\(\)/.test(activity) &&
    /enterPip\(\)/.test(activity) &&
    !/onUserLeaveHint\(\)[\s\S]{0,400}showPipGuide\.value = true/.test(activity),
    "30 以下的兜底是 onUserLeaveHint，且自动进入不弹引导（引导只属于手动按钮那条路）");
  // 后台降载（PR #11 + 复核补丁）的三条契约。这不是风格问题：三条里任意一条错了，表现都是
  // 用户侧看得见的「回来以后页面不刷新」或「熄屏了还白跑」。
  ok(/private fun watchingInPip\(\): Boolean =[\s\S]{0,140}isInPictureInPictureMode &&[\s\S]{0,120}isInteractive/.test(activity),
    "暂停守卫是「画中画且屏幕亮着」（熄屏时 PiP 标记仍为 true，只看它会白跑电）");
  ok(/override fun onStart\(\) \{\n        super\.onStart\(\)\n        resumeWebView\(\)\n    \}/.test(activity),
    "onStart 无条件恢复（给它挂守卫，页面回来以后就永不刷新）");
  ok(/webView = this\n[\s\S]{0,500}?resumeWebView\(\)/.test(activity),
    "WebView 创建点补一次恢复（onStart 早于组合时那次会打在 null 上）");
  ok(/if \(!inPip\.value\)/.test(activity) || /isInPictureInPictureMode/.test(activity),
    "已经在画中画时不再触发一次进入");
  ok(/private var suppressAutoPip/.test(activity) &&
    (activity.match(/suppressAutoPip = true/g) || []).length >= 3 &&
    /!suppressAutoPip|&& suppressAutoPip|\|\| suppressAutoPip/.test(activity) &&
    /suppressAutoPip = false/.test(activity),
    "主动跳外部页面（邮件/外链/选文件）时立旗压住自动画中画，回来再撤");
  // 「离开时缩成小窗」开关（默认开）。默认值必须钉住：改成 false 就是静默回退成「不再自动缩」。
  ok(/fun webuiPipAuto\(ctx: Context\): Boolean/.test(env) &&
    /KEY_WEBUI_PIP_AUTO = "webui_pip_auto"/.test(env) &&
    /getBoolean\(KEY_WEBUI_PIP_AUTO, true\)/.test(env),
    "开关存在且默认开（getBoolean 的默认值是 true）");
  ok(/onUserLeaveHint\(\)[\s\S]{0,300}DshEnv\.webuiPipAuto\(this\)/.test(activity),
    "12 以下那条自动路径也读这个开关，关掉后静默不动");
  const funcSettings = read("app/src/main/java/me/bmax/apatch/ui/screen/settings/FunctionSettings.kt");
  const funcScreen = read("app/src/main/java/me/bmax/apatch/ui/screen/settings/FunctionSettingsScreen.kt");
  const registry = read("app/src/main/java/me/bmax/apatch/ui/screen/settings/SettingsRegistry.kt");
  ok(/(?:Core)?R\.string\.dsh_webui_pip_auto\b/.test(funcSettings) && /checked = webuiPipAuto/.test(funcSettings) &&
    /putBoolean\(DshEnv\.KEY_WEBUI_PIP_AUTO, on\)/.test(funcScreen) &&
    /SettingEntry\("function_webui_pip_auto"/.test(registry),
    "开关在设置里可改（写 pref）且能被设置搜索搜到（注册表条目）");
  // 这个开关只管「自动」：手动按钮那条路（enterPip 的函数体）不能读它，否则等于把手动也关了。
  const enterPipAt = activity.indexOf("private fun enterPip(");
  const enterPipEnd = enterPipAt > 0 ? activity.indexOf("\n    }", enterPipAt) : -1;
  const enterPipBody = enterPipAt > 0 && enterPipEnd > enterPipAt ? activity.slice(enterPipAt, enterPipEnd) : "";
  ok(enterPipBody.length > 0 && !/webuiPipAuto/.test(enterPipBody) && /onEnterPip/.test(activity),
    "开关只管「自动」：手动点按钮那条路不看这个开关");
  for (const k of ["dsh_pip_button", "dsh_pip_guide_title", "dsh_pip_guide_text_supported",
                   "dsh_pip_guide_text_unsupported", "dsh_pip_guide_settings"]) {
    ok(zhS.includes('name="' + k + '"') && enS.includes('name="' + k + '"'),
      "文案 " + k + " 中英各一份");
  }
}

//
// ⚠️ 异步断言必须在 process.exit() **之前**跑完。
//
// 本轮已经踩过一次这个坑（#6 那组）：8 条断言追加在了 process.exit(1) 之后，
// 从来没执行过 —— 测试"全绿"而实际什么都没验。所以这里用 IIFE + 顶层 await 的替代：
// 把结束逻辑包进一个 async 函数，等所有 asyncChecks 跑完再 exit。
//
//
// ══════════════════════════════════════════════════════════════════════════
// 占位符自检：blob() 源码里的每个 ${...} 都必须有替换器
// ══════════════════════════════════════════════════════════════════════════
//
// 这是**结构性检查**，比"模板长度 > 500"那种启发式可靠。
//
// 上一轮加 `${requireCode}` 时 harness 不认识它，渲染出的 JS 里留着字面量，
// 而**所有注入体用例照样"通过"** —— 因为它们只是把占位符当普通字符串。
// 这次加 `${WebScriptsMenu.code(...)}` 时同样的问题又出现了一次（渲染出
// "Unexpected token {  "），只是这次被上面那条"注入体语法有效"抓到了。
//
// 判据：从 Kotlin 的 blob() 源码抠出全部 `${...}` 占位符名，
// 与「harness 能处理的那些」做差集。差集非空 = 有人加了占位符但没更新 harness。
//
// ⚠️ 抠取必须跳过字符串字面量与 raw string：占位符体里含 `"""` 与 `{` `}`，
// 朴素配对会在第一个 `}` 处截断（第一版只抠到 9 个而非 31 个）。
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
  // 会在第一个就截断（第一版只扫到 2945 字节，漏掉后面 10 个占位符）。
  const blobAt = us.indexOf("fun blob(");
  const after = us.slice(blobAt + 10);
  const nextMember = after.match(/\n    (?:private )?(?:fun|val) /);
  const blobEnd = nextMember ? blobAt + 10 + nextMember.index : us.length;
  const blobSrc = blobAt >= 0 ? us.slice(blobAt, blobEnd) : "";
  ok(blobSrc.length > 0, "抠得到 blob() 的函数体（占位符自检的落点）");

  const found = extractPlaceholders(blobSrc);
  ok(found.length > 0, "从 blob() 里抠出占位符（" + found.length + " 个）");

  // harness 能处理的那些：与 renderBlob 里的替换逐条对应。
  //
  // ⚠️ 这份清单**必须与 renderBlob 的替换一一对应**。它是手写的，所以下面有一条
  // 反向断言（表里的名字都要在源码里存在）；正向那条（源码里的都要在表里）才是
  // 真正防"加了占位符忘了更新 harness"的那条。
  const handled = new Set([
    "js(id)",
    "js(meta.title.ifBlank { id })",
    "js(meta.version)",
    "js(meta.description)",
    "js(meta.runAt)",
    "js(DSH_INFO_VERSION)",
    "requireCode",
    "code",
    'WebScriptsMenu.code(has("GM_registerMenuCommand"), id)',
  ]);

  const unhandled = [];
  for (const raw of found) {
    const expr = raw.trim();
    if (expr === "") continue; // 注释里举例写的 `${}`，不是真占位符
    if (/^if \(has\("[A-Za-z_]+"\)\)/.test(expr)) continue; // 门控形式由两条正则处理
    if (handled.has(expr)) continue;
    unhandled.push(expr.length > 70 ? expr.slice(0, 70) + "…" : expr);
  }
  ok(
    unhandled.length === 0,
    "blob() 里的每个占位符都有替换器" +
      (unhandled.length
        ? "（缺 " + unhandled.join(" | ") + "：请同步更新 renderBlob，否则注入体会留着字面量）"
        : ""),
  );

  // 反向：清单里的每个名字都必须在源码里真实存在。
  // 防止"清单留着一个源码已删掉的占位符"——那会让下一个人以为它还在用。
  const foundSet = new Set(found.map((s) => s.trim()));
  const stale = [...handled].filter((n) => !foundSet.has(n));
  ok(
    stale.length === 0,
    "替换清单里没有源码已不存在的占位符" + (stale.length ? "（多余 " + stale.join(" | ") + "）" : ""),
  );
}

// GM_registerMenuCommand 的契约断言（Kotlin 侧与 harness 替身各一条）。
{
  ok(/"GM_registerMenuCommand"/.test(us), "GM_CAPABILITIES 里有 GM_registerMenuCommand");
  ok(
    /if \(!granted\) return ""/.test(
      read("ext-userscripts/src/main/java/me/bmax/apatch/dsh/userscripts/WebScriptsMenu.kt"),
    ),
    "WebScriptsMenu.code 在未授权时返回空串（不是桩代码：桩会让特性探测误判为可用）",
  );
  // 门控行为：未授权时不注入任何东西
  const h = harness({ grantNone: true, code: "window.__r = typeof GM_registerMenuCommand;" });
  run(h.js, h.ctx);
  eq(h.ctx.__r, "undefined", "@grant none：GM_registerMenuCommand 不存在");
  // 授权时存在且可注册
  const h2 = harness({
    grants: ["GM_registerMenuCommand"],
    code: [
      "window.__t = typeof GM_registerMenuCommand;",
      "var off = GM_registerMenuCommand(\"do it\", function(){});",
      "window.__off = typeof off;",
    ].join("\n"),
  });
  run(h2.js, h2.ctx);
  eq(h2.ctx.__t, "function", "授权后 GM_registerMenuCommand 存在");
  eq(h2.ctx.__off, "function", "返回注销函数（TM 4.5+ 的约定）");
}

// ── #2 用户脚本自身更新通道 ──
//
// 这条差点漏掉：Worker 报告里说做了，但代码里 `@updateURL` 零命中 ——
// 门禁没覆盖它，所以「报告说做了」和「代码里有」之间没有任何东西兜着。
// 现在钉住三件事：字段存在、解析真的读、优先级正确。
{
  const U = read("ext-userscripts/src/main/java/me/bmax/apatch/dsh/userscripts/Userscripts.kt");
  ok(/val updateUrl: String/.test(U) && /val downloadUrl: String/.test(U),
    "Meta 有 updateUrl / downloadUrl 字段");
  // 解析必须真的从 out 读，而不是留两个永远为空的字段。
  ok(/val updateUrl = first\("updateurl"\)/.test(U),
    "parse 从 @updateURL 读（key 已小写归一）");
  ok(/val downloadUrl = first\("downloadurl"\)/.test(U),
    "parse 从 @downloadURL 读");
  // 优先级：@updateURL > @downloadURL > 记录的来源。
  // 顺序反了的话，从镜像站装的脚本会一直从镜像更新，而作者在源站发了新版 ——
  // 用户看到「已是最新」，实际只是镜像没同步。
  ok(/fun updateChannelOf\(/.test(U), "有 updateChannelOf 统一判据");
  const fnAt = U.indexOf("fun updateChannelOf(");
  // 必须剥注释再比位置：KDoc 里解释了「@updateURL / @downloadURL / source」三者的关系，
  // 直接查原文会命中注释里的 "source"（位置 32），得出「source 排最前」的错误结论。
  // 精确切到函数**表达式结束**（下一行的空行 + 下一个声明），不能按固定长度切：
  // 这个函数是 `fun x(...) = expr` 形式，切 900 字节会把后面整个 matchesAny 包进来，
  // 而它的 KDoc 里有 "source" 这个词 —— 于是位置判定得岀「source 排最前」的错误结论。
  const fnEndMarker = U.indexOf("internal fun matchesAny", fnAt);
  const fnRaw = fnAt >= 0 ? U.slice(fnAt, fnEndMarker > fnAt ? fnEndMarker : fnAt + 400) : "";
  const fnStripped = fnRaw.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");
  // 只看**函数签名之后**的部分（`=` 之后）。
  // 形参里就有 `source: String?`，从函数头开始数会让 "source" 排到最前 —— 那是签名不是逻辑。
  const eqAt = fnStripped.indexOf("=");
  const fnBody = eqAt >= 0 ? fnStripped.slice(eqAt + 1) : fnStripped;
  const iUp = fnBody.indexOf("meta.updateUrl");
  const iDl = fnBody.indexOf("meta.downloadUrl");
  const iSrc = fnBody.indexOf("source");
  ok(iUp >= 0 && iDl > iUp && iSrc > iDl,
    "优先级正确：@updateURL > @downloadURL > source（实际位置 " + iUp + "/" + iDl + "/" + iSrc + "）");
  // update() 必须走 updateChannelOf，不能只认 source。
  // 只认 source 的话，从文件导入的脚本永远「无法更新」，哪怕它自带 @updateURL。
  const updAt = U.indexOf("fun update(ctx: Context, id: String)");
  const updBody = updAt >= 0 ? U.slice(updAt, updAt + 900) : "";
  ok(/updateChannelOf\(/.test(updBody), "update() 走 updateChannelOf（不是只认 source）");
}

// 同步断言在文件顶部已经全部执行完（它们都是立即调用的），所以顺序不受影响：
// 同步结果先输出，异步结果集中在末尾输出。
(async () => {
  if (asyncChecks.length > 0) {
    console.log("\n── 异步断言（Promise 语义）──");
    for (const fn of asyncChecks) {
      try {
        await fn();
      } catch (e) {
        // 断言内部抛异常也要记成失败，而不是让整个脚本崩掉
        // （崩掉的话前面的同步断言结果也一起丢了）。
        ok(false, "异步断言抛异常：" + (e && e.message ? e.message : String(e)));
      }
    }
  }
  console.log(bad === 0 ? `\n全部通过（${n} 项断言）` : `\n${bad}/${n} 项失败`);
  process.exit(bad === 0 ? 0 : 1);
})();

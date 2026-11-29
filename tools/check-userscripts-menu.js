#!/usr/bin/env node
/*
 * GM_registerMenuCommand / 大脚本降级 门禁。
 *
 * ## 它为什么真的执行生成的 JS
 *
 * 契约第四节第 3 条：门禁禁止在测试脚本里手写一份 Kotlin 逻辑的模拟 —— 那等于
 * 「测试在验自己」。所以这里：
 *
 *  1. 从 `WebScriptsMenu.kt` 的源码里**抠出** PRELUDE 原文（不是重写一份）；
 *  2. 模拟 Kotlin 的 `trimIndent()` + `__SCRIPT_ID__` 替换；
 *  3. 用 `node --check` 验语法，再用 `vm` 真跑一遍验行为。
 *
 * 于是「把注册表删掉」「把上报删掉」「把注销改成空实现」这类变异都会真的红。
 */
const fs = require("fs");
const path = require("path");
const vm = require("vm");
const os = require("os");
const { read, exists } = require("./_paths.js");

let n = 0;
let bad = 0;
function ok(cond, msg) {
  n++;
  if (cond) console.log("  \u2713 " + msg);
  else {
    bad++;
    console.log("  \u2717 " + msg);
  }
}

function code(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, "").replace(/(^|[^:])\/\/[^\n]*/g, "$1");
}

const MENU = "ext-userscripts/src/main/java/me/bmax/apatch/dsh/userscripts/WebScriptsMenu.kt";
const SCRIPTS = "ext-userscripts/src/main/java/me/bmax/apatch/dsh/userscripts/WebScripts.kt";

console.log("GM_registerMenuCommand + 大脚本降级");
console.log("");
ok(exists(MENU), "WebScriptsMenu.kt 存在");
ok(exists(SCRIPTS), "WebScripts.kt 存在");

const menuRaw = read(MENU);
const menu = code(menuRaw);
const scripts = code(read(SCRIPTS));

// ─────────────────────────────────────────────────────────────────────────────
// 1) Kotlin 侧契约
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[1] Kotlin 侧契约");

ok(/fun code\s*\(\s*granted\s*:\s*Boolean\s*,\s*scriptId\s*:\s*String\s*\)\s*:\s*String/.test(menu),
  "code(granted: Boolean, scriptId: String): String 签名正确");
ok(/data class MenuCommand/.test(menu), "MenuCommand 数据类存在");
ok(/fun parse\s*\(/.test(menu), "parse() 存在（宿主侧解析上报）");
ok(/fun toJson\s*\(/.test(menu), "toJson() 存在");

// granted=false 必须返回空串（lead 的硬约束 2）
const grantedFalse = menu.match(/if\s*\(\s*!granted\s*\)\s*return\s*""/);
ok(!!grantedFalse, "granted=false 时 return \"\"（空串，不是桩代码）");

// 注释与代码不得漂移。
//
// 这条看起来像文字检查，防的却是真问题：上一版 KDoc 里同时写着
// 「false 时返回空串」和「false 时不能生成空串」，代码按前者实现。
// 下一个人若信了后者去「修正」实现，就会引入真的行为错误 ——
// 「注释说要 A、代码做 B」比没注释更危险。
//
// 做法：关于 granted=false 的描述**只允许出现一处**（两处必然漂移），
// 且不得出现反向措辞。
// 在**剥注释前**的原文上数：要数的正是 KDoc 内容，剥掉就什么也不剩了。
// 只数「描述 false 时行为」的句子，不数 @param 的签名行（那行只是说参数含义）。
const behaviorMentions = (menuRaw.match(/false\s*时(?:返回|不能生成|不要返回|必须返回)/g) || []).length;
ok(
  behaviorMentions === 1,
  "关于 granted=false 行为的中文描述只有一处（实际 " + behaviorMentions + " 处）"
);

// 用**原文**判，不能用剥注释后的 `menu` —— 要检查的正是注释内容，剥完就没了。
// 这正是契约第四节第 4 条的反面用法：反向断言要剥注释，但「检查注释本身」不能剥。
const reverseWording = /不能生成空串|不要返回空串|必须返回桩|不能返回空串/;
ok(!reverseWording.test(menuRaw), "KDoc 不含与实现相反的描述（如「不能生成空串」）");

// 代码侧确认没有桩代码路径：granted=false 时不得返回任何非空字面量
const codeFnBody = (menu.match(/fun code\s*\([\s\S]*?\n    \}/) || [""])[0];
ok(
  !/if\s*\(\s*!granted\s*\)\s*return\s*"[^"]+"/.test(codeFnBody),
  "granted=false 时没有返回非空桩代码"
);

// ─────────────────────────────────────────────────────────────────────────────
// 2) 生成的 JS 不含 Kotlin 模板起始符（lead 的硬约束 1）
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[2] 生成的 JS 不得含 Kotlin 模板起始符");

const preludeMatch = menuRaw.match(/private val PRELUDE = """([\s\S]*?)"""\.trimIndent\(\)/);
ok(!!preludeMatch, "能从源码抠出 PRELUDE 原文");

let js = "";
if (preludeMatch) {
  js = preludeMatch[1].replace(/^\n+/, "").replace(/\n+$/, "");
  const lines = js.split("\n");
  const indents = lines.filter((l) => l.trim()).map((l) => l.match(/^ */)[0].length);
  const min = Math.min(...indents);
  js = lines.map((l) => l.slice(min)).join("\n");
}

const DOLLAR_BRACE = "$" + "{";
ok(js.length > 0, "PRELUDE 非空（" + js.length + " 字节）");
ok(!js.includes(DOLLAR_BRACE), "PRELUDE 不含 Kotlin 模板起始符（美元+左花括号）");

// 只查 PRELUDE 原文不够：变异可以在**别处**拼出这个序列（例如
// `var id = ... + "$" + "{x}"`）。必须查 `code()` 的整个函数体。
const codeFn = menu.match(/fun code\s*\([\s\S]*?\n    \}/);
ok(!!codeFn, "找到 code() 函数体");
if (codeFn) {
  // 去掉 PRELUDE 引用那一行，剩下的拼接代码里不得出现该序列
  const body = codeFn[0].replace(/PRELUDE/g, "");
  ok(!body.includes(DOLLAR_BRACE), "code() 的其余拼接代码也不含该序列");
}
ok(!js.includes("__SCRIPT_ID__") === false || js.includes("__SCRIPT_ID__"), "占位符 __SCRIPT_ID__ 存在于模板中");

// ─────────────────────────────────────────────────────────────────────────────
// 3) 真跑：语法 + 行为
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[3] 真跑生成的 JS（语法 + 行为）");

const runnable = js.replace(/__SCRIPT_ID__/g, "script-abc");

// 语法：写临时文件后 node --check
const tmp = path.join(os.tmpdir(), "dsh-menu-prelude-" + process.pid + ".js");
fs.writeFileSync(tmp, runnable, "utf8");
let syntaxOk = true;
try {
  require("child_process").execFileSync(process.execPath, ["--check", tmp], { stdio: "pipe" });
} catch (e) {
  syntaxOk = false;
  console.log("      " + String(e.stderr || e.message).split("\n").slice(0, 4).join("\n      "));
}
ok(syntaxOk, "生成的 JS 通过 node --check");

// 行为：vm 里真跑
const reports = [];
const w = { DshFolkMenu: { set(j) { reports.push(JSON.parse(j)); } } };
w.window = w;
const ctx = vm.createContext({ window: w, console, JSON, Object, String });
let evalOk = true;
try { vm.runInContext(runnable, ctx); } catch (e) { evalOk = false; console.log("      " + e.message); }
ok(evalOk, "生成的 JS 能在 vm 里求值");

ok(typeof ctx.GM_registerMenuCommand === "function", "GM_registerMenuCommand 已定义");
ok(typeof ctx.GM_unregisterMenuCommand === "function", "GM_unregisterMenuCommand 已定义");

const fired = [];
const un1 = ctx.GM_registerMenuCommand("Say hi", () => fired.push("hi"));
ctx.GM_registerMenuCommand("Do work", () => fired.push("work"));
ok(reports.length === 2, "每次注册都上报（" + reports.length + " 次）");
const last = reports[reports.length - 1] || [];
ok(last.length === 2, "上报清单含 2 条");
ok(last[0] && last[0].caption === "Say hi", "caption 正确传递");
ok(last[0] && last[0].scriptId === "script-abc", "scriptId 已注入（" + (last[0] && last[0].scriptId) + "）");
ok(last[0] && last[1] && last[0].id !== last[1].id, "菜单 id 唯一");

ok(typeof un1 === "function", "register 返回注销函数（TM 4.5 约定）");
un1();
const afterUn = reports[reports.length - 1] || [];
ok(afterUn.length === 1, "注销后清单剩 1 条（实际 " + afterUn.length + "）");

ok(typeof w.__dshMenuInvoke === "function", "__dshMenuInvoke 回调入口已挂载");
const workId = afterUn[0] && afterUn[0].id;
ok(w.__dshMenuInvoke(workId) === true, "触发已注册命令返回 true");
ok(fired.length === 1 && fired[0] === "work", "确实执行了脚本函数");
ok(w.__dshMenuInvoke("missing") === false, "触发不存在的 id 返回 false");

// 桥缺失时不得崩（上报是唯一允许静默的地方）
const w2 = {}; w2.window = w2;
const ctx2 = vm.createContext({ window: w2, console, JSON, Object, String });
let bridgeThrew = false;
try { vm.runInContext(runnable, ctx2); ctx2.GM_registerMenuCommand("x", () => {}); } catch (e) { bridgeThrew = true; }
ok(!bridgeThrew, "桥不存在时注册不抛异常");

try { fs.unlinkSync(tmp); } catch (e) { /* ignore */ }

// ─────────────────────────────────────────────────────────────────────────────
// 4) 大脚本降级
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[4] 大脚本检测与降级");

ok(/const val MAX_INLINE_BYTES\s*=\s*2\s*\*\s*1024\s*\*\s*1024/.test(scripts), "MAX_INLINE_BYTES = 2MB");
ok(/fun needsFileLoad\s*\(\s*code\s*:\s*String\s*\)\s*:\s*Boolean/.test(scripts), "needsFileLoad 签名正确");

// 真实表达式：必须按 UTF-8 字节数比较，不能按 length（字符数）
const nfl = scripts.match(/fun needsFileLoad[\s\S]*?\n    \}/);
ok(!!nfl, "找到 needsFileLoad 函数体");
ok(nfl && /toByteArray\s*\(\s*Charsets\.UTF_8\s*\)\s*\.size/.test(nfl[0]),
  "needsFileLoad 按 UTF-8 字节数判断（不是 code.length）");
ok(nfl && !/code\.length\s*>/.test(nfl[0]), "没有用 code.length 比较（中文字符会漏判）");

ok(/fun splitTooLarge\s*\(/.test(scripts), "splitTooLarge 存在");
ok(/fun tooLargeMessage\s*\(\s*bytes\s*:\s*Long\s*\)/.test(scripts), "tooLargeMessage 存在");

// ── 调用点 ──
//
// 上面那几条只证明"符号存在"。而这三个函数曾经**全部零调用** ——
// 检测逻辑写好了，注入管道根本没接，6MB 脚本照样静默失败。
// 契约铁律 1：查真实调用点，不查符号存在。这已经是第 4 次复发。
const MAIN = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt");
const mainCode = MAIN.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");

ok(/WebScripts\.needsFileLoad\(/.test(mainCode),
  "installScripts 真的调了 needsFileLoad（不是只有定义）");
ok(/WebScripts\.MAX_INLINE_BYTES/.test(mainCode),
  "UI 侧真的读了 MAX_INLINE_BYTES（用于提示文案）");

// 过滤后的集合必须真的被用于注入 —— 只算不注入等于没接。
ok(/inlinable\.forEach\s*\{\s*WebViewCompat\.addDocumentStartJavaScript/.test(mainCode),
  "注入用的是过滤后的 inlinable，而不是原始的 scripts");

// 跳过的数量必须被上报（静默跳过是本项最初要解决的问题）。
// 查**数量**而不是存在：注入管道有两处（新建 WebView 与 setBridgesFor），
// 只删一处时另一处仍然匹配，"存在"判据会漏抓。
ok((mainCode.match(/reportTooLargeScripts\(/g) || []).length >= 2,
  "跳过数有上报（定义 + 调用；静默跳过 = 用户以为脚本写错了）");

// ── 菜单桥 ──
//
// GM_registerMenuCommand 的页面侧实现存在，但宿主如果没挂 DshFolkMenu 桥，
// 脚本能"注册"、宿主看不见 —— 功能等于不存在。这一条必须查**挂桥调用点**。
// 同样查数量：挂桥有两处（新建 + setBridgesFor 的 origin 隔离重建），
// 少挂一处会让「进外站再回来」之后菜单桥消失。
const menuBridgeCalls = (mainCode.match(/addJavascriptInterface\(\s*MenuBridge\(\s*\),\s*MENU_BRIDGE\s*\)/g) || []).length;
ok(menuBridgeCalls >= 2,
  "宿主在两处都挂了 DshFolkMenu 桥（实到 " + menuBridgeCalls + " 处；没有它菜单命令功能完全不存在）");
ok(/WebScriptsMenu\.parse\(/.test(mainCode),
  "桥里真的调了 WebScriptsMenu.parse（不是只挂了空桥）");

// ─────────────────────────────────────────────────────────────────────────────
// 汇总（exit 必须在断言之后）
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
if (bad === 0) {
  console.log("全部通过（" + n + " 项）");
  process.exit(0);
} else {
  console.log("失败 " + bad + " / " + n + " 项");
  process.exit(1);
}

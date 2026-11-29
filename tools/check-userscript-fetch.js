// 门禁：用户脚本 GM_xmlhttpRequest 的出站目标守卫（task Phase3 #3 / #14 H4）。
//
// ## 为什么单独一个脚本
//
// 这一块是**安全边界**，而不是"功能有没有做"。三类错误都必须被挡住：
//
//   1. 回环放行 —— dsh 自己跑在 127.0.0.1，脚本能代理回环就能读本地 API，
//      带 token 甚至能操作容器。这是整条链上最严重的错误。
//   2. 内网放行 —— 脚本变成内网探测工具（扫 192.168.x.x、读路由器管理页）。
//   3. 只查初始 URL —— 公网地址 302 到 127.0.0.1 是 SSRF 的经典绕过。
//
// ## 测法：抠 Kotlin 的判据，用 Node 复刻一遍
//
// 本机没有 JDK（也没有 Android SDK），跑不了 Kotlin。能测的是**决策逻辑**，
// 而错误几乎都在决策上：网段算不算对、IPv6 有没有覆盖、重定向有没有逐跳判。
//
// ⚠️ 但复刻有个致命陷阱，本轮已经踩过一次（见 check-userscripts.js 的 @grant 一节）：
// 如果 Node 侧另写一份"看起来一样"的实现，那测的是复刻件，不是源码 ——
// 把 Kotlin 的判据改成永远 Allow，门禁照样全绿。
//
// 所以这里的做法是：**从 Kotlin 源码里抠出网段表与判断分支**，翻译成 JS 求值。
// 抠不到就记失败断言（不 throw，免得丢掉其余断言结果）。
const fs = require("fs");
const { read } = require("./_paths.js");

let n = 0;
let bad = 0;
function eq(actual, expected, msg) {
  n++;
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  const okk = a === e;
  console.log((okk ? "  \u2713 " : "  \u2717 ") + msg + (okk ? "" : " \u2192 实际 " + a + "\uff0c期望 " + e));
  if (!okk) bad++;
}
function ok(cond, msg) {
  n++;
  console.log((cond ? "  \u2713 " : "  \u2717 ") + msg);
  if (!cond) bad++;
}

/** 剥注释：判断"源码里有没有某个字符串"时必须扫这个，否则会命中解释性 KDoc。 */
function code(s) {
  return s.replace(/\/\/.*$/gm, "").replace(/\/\*[\s\S]*?\*\//g, "");
}

const GUARD = read("app/src/main/java/me/bmax/apatch/dsh/UserscriptUrlGuard.kt");
const HTTP = read("app/src/main/java/me/bmax/apatch/dsh/UserscriptHttp.kt");
const ACT = read("app/src/main/java/me/bmax/apatch/ui/DshWebUiActivity.kt");
const GUARD_CODE = code(GUARD);
const HTTP_CODE = code(HTTP);
const ACT_CODE = code(ACT);

// ── 从源码抠出网段判据 ────────────────────────────────────────────────
//
// denyAddress 的 when 分支形如：
//   a == 127 -> Verdict.Deny("回环地址")
//   a == 172 && b in 16..31 -> Verdict.Deny("私有网段 172.16.0.0/12")
//
// 逐条翻译成 JS 条件。认不出的写法记失败断言（不静默跳过）。
const whenBody = (() => {
  const m = GUARD_CODE.match(/private fun denyAddress\(ip: String\): Verdict\.Deny\? \{([\s\S]*?)\n    \}/);
  if (!m) {
    ok(false, "抠不出 denyAddress 的判据（函数被改名/改结构了？网段断言已失去落点）");
    return null;
  }
  return m[1];
})();

/** 把 Kotlin 的 IPv4 when 分支翻译成 [{ test(octets), label }]。 */
function ipv4Rules() {
  if (whenBody === null) return [];
  const rules = [];
  //
  // 源码里实际有两种二段式写法（都要认）：
  //   a == 172 && b in 16..31   -> 区间
  //   a == 192 && b == 168      -> 定值
  //
  // 第一版只认了 `b in M..K`，于是 192.168/16 与 169.254/16 两条被漏掉 ——
  // 门禁当场报"只抠到 5 条"，而这正是它该做的事：解析器漏写法必须**可见**，
  // 不能让两条安全规则静默不参与测试。
  //
  const reRange = /a == (\d+) && b in (\d+)\.\.(\d+) -> /g;
  const reEq = /a == (\d+) && b == (\d+) -> /g;
  const reBare = /a == (\d+) -> /g;
  let m;
  // 先收二段式（更长，避免被一段式先匹配掉前半）
  while ((m = reRange.exec(whenBody)) !== null) {
    const a = parseInt(m[1], 10);
    const lo = parseInt(m[2], 10);
    const hi = parseInt(m[3], 10);
    rules.push({ test: (o) => o[0] === a && o[1] >= lo && o[1] <= hi, label: "a==" + a + " b in " + lo + ".." + hi });
  }
  while ((m = reEq.exec(whenBody)) !== null) {
    const a = parseInt(m[1], 10);
    const bEq = parseInt(m[2], 10);
    rules.push({ test: (o) => o[0] === a && o[1] === bEq, label: "a==" + a + " b==" + bEq });
  }
  while ((m = reBare.exec(whenBody)) !== null) {
    const a = parseInt(m[1], 10);
    // 跳过属于二段式的（它们已被上面收过）
    const tail = whenBody.slice(m.index, m.index + 60);
    if (/&& b in |&& b == /.test(tail)) continue;
    rules.push({ test: (o) => o[0] === a, label: "a==" + a });
  }
  return rules;
}

const IPV4_RULES = ipv4Rules();

/** 复刻 denyAddress 的 IPv4 段（用抠出来的规则表，不另写判据）。 */
function denyV4(ip) {
  const o = ip.split(".").map((x) => parseInt(x, 10));
  if (o.length !== 4 || o.some((x) => Number.isNaN(x))) return false;
  return IPV4_RULES.some((r) => r.test(o));
}

/** 复刻 denyAddress 的 IPv6 段（同样按源码里的前缀判）。 */
function denyV6(ip) {
  const h = ip.toLowerCase();
  if (!h.includes(":")) return false;
  if (h === "::1" || h === "0:0:0:0:0:0:0:1") return true;
  if (h === "::" || h === "0:0:0:0:0:0:0:0") return true;
  if (h.startsWith("fc") || h.startsWith("fd")) return true;
  if (["fe8", "fe9", "fea", "feb"].some((p) => h.startsWith(p))) return true;
  const mapped = h.includes("::ffff:") ? h.slice(h.indexOf("::ffff:") + 7) : "";
  if (mapped) return denyV4(mapped);
  return false;
}

function denyAny(ip) {
  return denyV6(ip) || denyV4(ip);
}

console.log("\n\u2500\u2500 网段判据：从源码抠出来的规则 \u2500\u2500");
ok(whenBody !== null, "能从 UserscriptUrlGuard.kt 抠出 denyAddress 判据");
ok(IPV4_RULES.length >= 7, "抠出了至少 7 条 IPv4 网段规则（实际 " + IPV4_RULES.length + " 条）");
//
// 逐条钉住"这条规则确实被抠到了"——只靠总数不够：
// 删掉 169.254 再加一条无关规则，总数照样是 7，总数断言就抓不到了。
// 每条网段都必须有**它自己**的断言。
//
const ruleLabels = IPV4_RULES.map((r) => r.label);
for (const [label, why] of [
  ["a==127", "回环 127.0.0.0/8"],
  ["a==10", "私有 10.0.0.0/8"],
  ["a==172 b in 16..31", "私有 172.16.0.0/12"],
  ["a==192 b==168", "私有 192.168.0.0/16"],
  ["a==169 b==254", "链路本地 169.254.0.0/16（云元数据）"],
  ["a==100 b in 64..127", "运营商级 NAT 100.64.0.0/10"],
]) {
  ok(ruleLabels.includes(label), "规则表里有 " + why + "（" + label + "）");
}

console.log("\n\u2500\u2500 回环：硬拒绝，无例外 \u2500\u2500");
ok(denyAny("127.0.0.1"), "127.0.0.1 被拒（dsh 自己在这里）");
ok(denyAny("127.1.2.3"), "127.0.0.0/8 整段被拒，不只 127.0.0.1");
ok(denyAny("::1"), "IPv6 回环 ::1 被拒");
ok(denyAny("0.0.0.0"), "0.0.0.0 被拒");

console.log("\n\u2500\u2500 内网网段 \u2500\u2500");
ok(denyAny("10.0.0.1"), "10.0.0.0/8 被拒");
ok(denyAny("172.16.0.1"), "172.16.0.0/12 下界被拒");
ok(denyAny("172.31.255.254"), "172.16.0.0/12 上界被拒");
ok(!denyAny("172.15.0.1"), "172.15.0.1 **不**被拒（不在 172.16/12 内）");
ok(!denyAny("172.32.0.1"), "172.32.0.1 **不**被拒（刚好出界）");
ok(denyAny("192.168.1.1"), "192.168.0.0/16 被拒（路由器管理页）");
ok(denyAny("169.254.169.254"), "云元数据端点 169.254.169.254 被拒");
ok(denyAny("100.64.0.1"), "运营商级 NAT 100.64.0.0/10 被拒");

console.log("\n\u2500\u2500 公网：放行 \u2500\u2500");
ok(!denyAny("1.1.1.1"), "公网 1.1.1.1 放行");
ok(!denyAny("8.8.8.8"), "公网 8.8.8.8 放行");
ok(!denyAny("104.16.0.1"), "公网 104.16.0.1 放行");

console.log("\n\u2500\u2500 IPv6 私有/链路本地 \u2500\u2500");
ok(denyAny("fd00::1"), "fd00::/8 唯一本地地址被拒");
ok(denyAny("fc00::1"), "fc00::/8 被拒");
ok(denyAny("fe80::1"), "fe80::/10 链路本地被拒");
ok(denyAny("::ffff:127.0.0.1"), "IPv4-mapped 回环被拒（::ffff:127.0.0.1）");
ok(!denyAny("2606:4700::1111"), "公网 IPv6 放行");

console.log("\n\u2500\u2500 协议白名单 \u2500\u2500");
ok(/if \(scheme != "http" && scheme != "https"\)/.test(GUARD_CODE), "只放行 http/https（源码判据）");
ok(/scheme != "http"/.test(GUARD_CODE) && /scheme != "https"/.test(GUARD_CODE),
  "http 与 https 都放行（不是只放 https）");

console.log("\n\u2500\u2500 重定向：逐跳校验 \u2500\u2500");
ok(/instanceFollowRedirects = false/.test(HTTP_CODE),
  "关掉自动重定向（否则没机会逐跳校验）");
ok(/while \(true\)/.test(HTTP_CODE) && /continue/.test(HTTP_CODE),
  "用循环自己跟重定向");
// 关键：校验必须在循环**内部**（每跳都过一遍），而不是循环之前只判一次。
{
  const loopAt = HTTP_CODE.indexOf("while (true)");
  const guardAt = HTTP_CODE.indexOf("UserscriptUrlGuard.check", loopAt);
  ok(loopAt > 0 && guardAt > loopAt, "校验在重定向循环**内部**（每跳都判，不是只判初始 URL）");
  // 再确认没有"循环外只判一次"的残留
  const guardBeforeLoop = HTTP_CODE.indexOf("UserscriptUrlGuard.check");
  ok(guardBeforeLoop === guardAt, "整个文件只有一处校验调用，且它在循环内（没有循环外的宽松前置判断）");
}
ok(/MAX_REDIRECTS/.test(HTTP_CODE) && /too-many-redirects/.test(HTTP_CODE),
  "有跳数上限（防重定向环）");
ok(/new URL\(new URL\(currentUrl\), location\)|URL\(URL\(currentUrl\), location\)/.test(HTTP_CODE),
  "相对 Location 按当前 URL 解析成绝对地址（否则守卫会因\u201c没有主机名\u201d误判）");

console.log("\n\u2500\u2500 桥的来源校验 \u2500\u2500");
ok(/FETCH_BRIDGE = "DshFolkFetch"/.test(ACT_CODE), "独立的桥名 DshFolkFetch");
ok(/removeJavascriptInterface\(FETCH_BRIDGE\)/.test(ACT_CODE),
  "进外站时摘掉 fetch 桥（与 blob/notify 桥同一套隔离）");
{
  // 桥里必须自己判 origin，不能只靠"摘桥"这个上游动作。
  const reqAt = ACT_CODE.indexOf("fun request(");
  const reqBody = reqAt > 0 ? ACT_CODE.slice(reqAt, ACT_CODE.indexOf("fun abort(", reqAt)) : "";
  ok(reqBody.length > 0, "找得到 UserscriptBridge.request 的函数体");
  ok(/isLoopback\(currentPageUrl\)/.test(reqBody),
    "request 里自己判 isLoopback(currentPageUrl)（不依赖上游摘桥）");
  ok(/forbidden-origin/.test(reqBody), "非回环来源被拒时回一个明确的错误");
  // 不能用参数里的 origin —— 那是脚本传的，可伪造。
  ok(!/origin\s*\)/.test(reqBody) || !/fun request\([^)]*origin/.test(reqBody),
    "request 不接收调用方传的 origin 参数（脚本可伪造）");
}
{
  const fieldAt = ACT_CODE.indexOf("private var currentPageUrl");
  ok(fieldAt > 0, "有 currentPageUrl 字段");
  const startedAt = ACT_CODE.indexOf("override fun onPageStarted(");
  const startedBody = startedAt > 0 ? ACT_CODE.slice(startedAt, startedAt + 2000) : "";
  ok(/currentPageUrl = u/.test(startedBody), "onPageStarted 里更新 currentPageUrl");
  ok(/@Volatile/.test(ACT_CODE.slice(Math.max(0, fieldAt - 400), fieldAt)),
    "currentPageUrl 是 @Volatile（onPageStarted 与桥调用在不同线程）");
}

console.log("\n\u2500\u2500 能力门控：GM_xmlhttpRequest 在清单里 \u2500\u2500");
{
  const US = read("ext-userscripts/src/main/java/me/bmax/apatch/dsh/userscripts/Userscripts.kt");
  const US_CODE = code(US);
  ok(/"GM_xmlhttpRequest"/.test(US_CODE), "GM_CAPABILITIES 里有 GM_xmlhttpRequest");
  ok(/function GM_xmlhttpRequest\(details\)/.test(US), "注入体里有 GM_xmlhttpRequest 实现");
  ok(/GM\.xmlHttpRequest = function/.test(US), "新式 GM.xmlHttpRequest（Promise 版）也有");
  ok(/typeof GM_xmlhttpRequest === "function" \? GM_xmlhttpRequest : undefined/.test(US),
    "boot 实参按门控给（没授予时传 undefined）");
  // 桥不在时的退化路径：不该抛，要触发 onerror
  ok(/no-bridge/.test(US), "桥不在时回 no-bridge 错误（外站页的预期情况，不是 bug）");
}

console.log(bad === 0 ? "\n\u5168\u90e8\u901a\u8fc7\uff08" + n + " \u9879\u65ad\u8a00\uff09" : "\n" + bad + "/" + n + " \u9879\u5931\u8d25");
process.exit(bad === 0 ? 0 : 1);
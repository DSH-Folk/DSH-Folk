#!/usr/bin/env node
/*
 * H3 内建 CDP 转发器门禁（DshCdpBridge）。
 *
 * ## 为什么这个 check 要查「调用点」而不是「符号存在」
 *
 * 3.4.0 的血泪（契约第四节第 1 条）：`spaceGateBeforeInstall` 在文件里出现 5 次
 * （定义 1 + 调用 2 + 注释 2），`indexOf` 命中定义，把**调用**删掉断言照样通过。
 *
 * 所以本脚本对每一处关键行为都断言「调用点存在且参数正确」，并且对
 * 「不该出现」的东西（0.0.0.0、token 进日志）用**剥注释后**的代码判断。
 *
 * ## 它守的是什么
 *
 * CDP 转发器把 WebView 的完整控制权（读页面含登录态、注入 JS、截屏）暴露到一个
 * 回环端口上。写错一个地方就是安全漏洞，而不是体验问题。四条不可退让的约束：
 *
 * 1. 只绑 127.0.0.1 —— 绑 0.0.0.0 等于把控制权交给整个局域网；
 * 2. 必须有 token，且用定长比较；
 * 3. token 绝不进日志；
 * 4. 鉴权必须发生在连 WebView **之前**（顺序反了 token 就形同虚设）。
 */
const fs = require("fs");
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

/**
 * 剥注释。**只用于「不该出现 X」与「结构判断」**。
 *
 * 含 `//` 的字符串字面量必须用 [read] 的原文判断（见 _paths.js 的团队知识），
 * 所以凡是涉及 URL、正则的地方本脚本一律用原文。
 */
function code(src) {
  return src
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/(^|[^:])\/\/[^\n]*/g, "$1");
}

console.log("H3 内建 CDP 转发器");

const BRIDGE = "app/src/main/java/me/bmax/apatch/dsh/DshCdpBridge.kt";
const INSTALL = "app/src/main/java/me/bmax/apatch/dsh/DshRuntimeInstall.kt";

ok(exists(BRIDGE), "DshCdpBridge.kt 存在");
ok(exists(INSTALL), "DshRuntimeInstall.kt 存在");

const bridgeRaw = read(BRIDGE);
const bridge = code(bridgeRaw);
const installRaw = read(INSTALL);
const install = code(installRaw);

// ─────────────────────────────────────────────────────────────────────────────
// 1) 只绑回环：必须 bind 到 127.0.0.1，且端口是 0（系统分配）
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[1] 只绑 127.0.0.1 + 系统分配端口");

// 查真实调用点：bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
const bindRe = /bind\s*\(\s*InetSocketAddress\s*\(\s*InetAddress\.getByName\s*\(\s*"127\.0\.0\.1"\s*\)\s*,\s*0\s*\)\s*\)/;
ok(bindRe.test(bridge), "ServerSocket 绑定 127.0.0.1 且端口传 0（系统分配）");

// 反向断言：不许出现 0.0.0.0 / 通配地址。剥注释后判断，避免 KDoc 里
// 「绝不绑 0.0.0.0」这句解释性文字把它判成假红（契约第四节第 4 条）。
ok(!/0\.0\.0\.0/.test(bridge), "代码里不出现 0.0.0.0（只绑回环）");
ok(!/InetAddress\.getByName\s*\(\s*"0\.0\.0\.0"\s*\)/.test(bridge), "不按 0.0.0.0 建地址");
ok(!/\bport\s*=\s*\d{2,5}\b/.test(bridge.replace(/PORT_BASE\s*=\s*\d+/g, "")), "没有硬编码监听端口");

// 回环守卫：Android 上回环接口所有 App 共享，仅靠 bind 不够
ok(/isLoopbackAddress/.test(bridge), "逐连接校验 remote.isLoopbackAddress（回环守卫）");
ok(/respondDenied\s*\(\s*s\s*,\s*"loopback_only"\s*\)/.test(bridge), "非回环来源被拒绝并回 loopback_only");

// ─────────────────────────────────────────────────────────────────────────────
// 2) token：生成、定长比较、且绝不进日志
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[2] token 生成 / 比较 / 不进日志");

ok(/SecureRandom\s*\(\s*\)/.test(bridge), "token 用 SecureRandom 生成（不是 Random / 时间戳）");
ok(/ByteArray\s*\(\s*32\s*\)/.test(bridge), "token 至少 32 字节（256 bit）");
// 不能只查「MessageDigest.isEqual 出现过」：
// 变异 `return (provided == expected).also { if (false) MessageDigest.isEqual(...) }`
// 里符号还在，但真正的比较已经换成 String 相等（有时序差）。
// 所以要断言：tokenMatches 的函数体**直接 return** 它。
const tokenFnMatch = bridge.match(/private fun tokenMatches[\s\S]*?\n    \}/);
const tokenFn = tokenFnMatch ? tokenFnMatch[0] : "";
ok(
  /return\s+MessageDigest\.isEqual\s*\(/.test(tokenFn),
  "tokenMatches 直接 return MessageDigest.isEqual(...)（不是只在某处提到它）"
);
ok(!/return\s+\(?\s*provided\s*==\s*expected/.test(tokenFn), "token 比较没用 String 的 == （避免时序差）");

// 真实调用点：鉴权判断必须真的被 if 用到，而不是只定义了一个 tokenMatches
ok(/if\s*\(\s*!\s*tokenMatches\s*\(/.test(bridge), "tokenMatches 被 if 调用（鉴权真的生效）");

// token 不进日志：Log.* 的实参里不许出现 token 变量
const logLines = bridge.split("\n").filter((l) => /\bLog\.[dwiev]\s*\(/.test(l));
const tokenInLog = logLines.filter((l) => /\btoken\b|\bcdpToken\b/i.test(l));
ok(tokenInLog.length === 0, "没有任何一行日志引用 token（共 " + logLines.length + " 行日志）");
if (tokenInLog.length) {
  for (const l of tokenInLog) console.log("      " + l.trim());
}

// ─────────────────────────────────────────────────────────────────────────────
// 3) 鉴权顺序：必须在连 WebView 之前
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[3] 鉴权先于连 WebView（顺序错了 token 形同虚设）");

const idxTokenCheck = bridge.indexOf("tokenMatches(");
const idxConnect = bridge.search(/connectWebView\s*\(\s*\)/);
ok(idxTokenCheck > 0, "找到 tokenMatches 调用");
ok(idxConnect > 0, "找到 connectWebView 调用");
// 注意：tokenMatches 的定义也在文件里，这里比较的是 handle() 内的顺序。
// 用「最后一个 tokenMatches 调用」与「最后一个 connectWebView 调用」比，
// 因为定义在前、调用在后。
// 只比「最后一次出现」不够：变异在 token 校验之后立刻插一句 connectWebView()，
// 真正那次调用仍在更后面，lastIndexOf 依然满足顺序。
// 正确做法：取 handle() 函数体，断言 connectWebView 的**首次调用**出现在 token 校验之后，
// 且 token 校验之前一次都没有。
const handleMatch = bridge.match(/private fun handle\(socket: Socket\)[\s\S]*?\n    \}/);
const handleBody = handleMatch ? handleMatch[0] : "";
ok(handleBody.length > 0, "找到 handle() 函数体");
const hToken = handleBody.indexOf("!tokenMatches(");
const hConnect = handleBody.search(/=\s*connectWebView\s*\(\s*\)/);
ok(hToken > 0, "handle() 里校验 token");
ok(hConnect > 0, "handle() 里调用 connectWebView()");
ok(
  hToken < hConnect,
  "handle() 内 token 校验在 connectWebView 之前（" + hToken + " < " + hConnect + "）"
);
// 反向：token 校验之前不许出现任何 connectWebView 调用
ok(
  handleBody.slice(0, hToken).indexOf("connectWebView") < 0,
  "token 校验之前没有任何 connectWebView 调用（鉴权不可能被绕过）"
);

// ─────────────────────────────────────────────────────────────────────────────
// 4) 抽象命名空间 socket
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[4] 连抽象命名空间 socket");

ok(/LocalSocketAddress\.Namespace\.ABSTRACT/.test(bridge), "用 Namespace.ABSTRACT 连抽象 socket");
ok(/webview_devtools_remote_/.test(bridge), "socket 名前缀是 webview_devtools_remote_");
ok(/Process\.myPid\s*\(\s*\)/.test(bridge), "socket 名用 Process.myPid()（不是猜的 pid）");

// ─────────────────────────────────────────────────────────────────────────────
// 5) fs-bridge.json 契约：cdpPort / cdpToken 仅在调试开启时写入
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[5] fs-bridge.json 写入契约");

ok(/obj\.put\s*\(\s*"cdpPort"/.test(install), "writeFsBridgeConfig 写 cdpPort");
ok(/obj\.put\s*\(\s*"cdpToken"/.test(install), "writeFsBridgeConfig 写 cdpToken");

// 真实调用点：这两个 put 必须在 if (socket.isNotEmpty()) 之内 ——
// 契约要求「调试关着时这两个键整个不出现」。只查符号存在会漏掉这个。
const idxSocketIf = install.indexOf('if (socket.isNotEmpty())');
const idxCdpPortPut = install.indexOf('obj.put("cdpPort"');
ok(idxSocketIf > 0, "找到 if (socket.isNotEmpty()) 分支");
ok(
  idxCdpPortPut > idxSocketIf,
  "cdpPort 的写入在 socket.isNotEmpty() 分支内（" + idxSocketIf + " < " + idxCdpPortPut + "）"
);

// 调试关闭时不能写空值：不允许 put("cdpPort", 0) 这类写法
ok(!/put\s*\(\s*"cdpPort"\s*,\s*0\s*\)/.test(install), "不写 cdpPort=0（缺键表示没启用）");
ok(!/put\s*\(\s*"cdpToken"\s*,\s*""\s*\)/.test(install), "不写空 cdpToken");

// writeFsBridgeConfig 的签名必须带两个可空参数（契约第二节）
ok(
  /internal fun writeFsBridgeConfig\s*\([^)]*cdpPort\s*:\s*Int[^)]*cdpToken\s*:\s*String[^)]*\)/.test(install),
  "writeFsBridgeConfig 签名含 cdpPort: Int 与 cdpToken: String"
);

// 真实调用点：syncWith 必须被调用（转发器状态与文件内容绑死）
ok(/DshCdpBridge\.syncWith\s*\(/.test(install), "writeFsBridgeConfig 内调用 DshCdpBridge.syncWith（真实调用点）");

// ─────────────────────────────────────────────────────────────────────────────
// 6) 启停：关掉调试要 stop()，不能只 start
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[6] 启停对称（关掉调试必须真的停）");

ok(/fun syncWith\s*\(/.test(bridge), "DshCdpBridge.syncWith 存在");
ok(/DshEnv\.webviewDebug\s*\(/.test(bridge), "syncWith 用 DshEnv.webviewDebug 判开关（与宿主同一判据）");

// 真实调用点：未开启分支里必须调用 stop()
const syncBody = bridge.slice(bridge.indexOf("fun syncWith"));
const notWanted = syncBody.indexOf("if (!wanted)");
ok(notWanted > 0, "syncWith 里有 if (!wanted) 分支");
// 只断言「分支里出现 stop()」不够：变异成 `if (false) stop()` 时它照样出现。
// 必须断言 stop() **被 port != 0 守卫着** —— 那才是「真的会停」的表达式。
const wantedBranch = syncBody.slice(notWanted, notWanted + 220);
ok(
  /if\s*\(\s*port\s*!=\s*0\s*\)\s*stop\s*\(\s*\)/.test(wantedBranch),
  "未开启时按 port != 0 守卫调用 stop()（不是无条件/死代码）"
);
ok(!/if\s*\(\s*false\s*\)\s*stop/.test(syncBody), "没有 if (false) stop() 这类死代码");

// ─────────────────────────────────────────────────────────────────────────────
// 6b) Host 钉成本桥地址：Chromium 用它拼 webSocketDebuggerUrl
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[6b] Host 改写（决定 /json/list 返回的 WebSocket URL 指向哪里）");

ok(/prepareForwardHead/.test(bridge), "存在 prepareForwardHead");
// 不能只查「字符串出现过」：变异把 `keep.add("Host: ...")` 换成 `keep.add(line)`
// （即保留客户端原值）时，那句补 Host 的代码里仍然含同样的字符串 —— 断言照样通过。
// 所以要取 Host 分支的**函数体**，断言它 add 的是改写值、不是原 line。
const pfFn = (bridge.match(/private fun prepareForwardHead[\s\S]*?\n    \}/) || [""])[0];
ok(pfFn.length > 0, "找到 prepareForwardHead 函数体");
const hostBranch = (pfFn.match(/if\s*\(name\.equals\("Host"[\s\S]*?continue\s*\}/) || [""])[0];
ok(hostBranch.length > 0, "找到 Host 分支");
ok(
  /keep\.add\s*\(\s*"Host: 127\.0\.0\.1:"\s*\+\s*port\s*\)/.test(hostBranch),
  "Host 分支里 add 的是改写值 127.0.0.1:<port>"
);
ok(
  !/keep\.add\s*\(\s*line\s*\)/.test(hostBranch),
  "Host 分支没有原样保留客户端 Host（keep.add(line)）"
);
ok(
  /if\s*\(\s*!hostReplaced\s*\)\s*keep\.add\s*\(\s*"Host: 127\.0\.0\.1:"/.test(bridge),
  "客户端没发 Host 时补一个（缺了它拼不出完整 URL）"
);
// 真实调用点：handle() 必须用 prepareForwardHead，而不是旧的 stripTokenHeader
ok(/val forwardHead = prepareForwardHead\(lines\)/.test(bridge), "handle() 调用 prepareForwardHead（真实调用点）");
ok(!/stripTokenHeader/.test(bridge), "旧的 stripTokenHeader 已不存在（改名后没有残留）");

// ─────────────────────────────────────────────────────────────────────────────
// 7) 双向转发的收尾：任一端断开要关掉两端
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
console.log("[7] 双向管道收尾");

ok(/pumpAsync\s*\(/.test(bridge), "pumpAsync 存在");
const pumpCalls = (bridge.match(/pumpAsync\s*\(/g) || []).length;
ok(pumpCalls >= 3, "pumpAsync 被调用两次 + 定义一次（实际 " + pumpCalls + " 处）");
ok(/CountDownLatch/.test(bridge), "用 CountDownLatch 协调两个方向（任一端结束就收尾）");
ok(/done\.countDown\s*\(\s*\)/.test(bridge), "结束时 countDown");
ok(/done\.await\s*\(\s*\)/.test(bridge), "等待管道结束");

// ─────────────────────────────────────────────────────────────────────────────
// 汇总（必须在最后，且 exit 在断言之后 —— 契约第四节第 2 条）
// ─────────────────────────────────────────────────────────────────────────────
console.log("");
if (bad === 0) {
  console.log("全部通过（" + n + " 项）");
  process.exit(0);
} else {
  console.log("失败 " + bad + " / " + n + " 项");
  process.exit(1);
}

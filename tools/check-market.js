#!/usr/bin/env node
/**
 * 脚本市场（GreasyFork）的门禁。
 *
 * ## 为什么要钉死这些形状
 *
 * 这个市场是**照着实测的 API 形状**写的（`curl` 摸过每一个字段、每一种外壳）。它最大的
 * 风险不是"连不上"，而是"照着想当然的 API 改一行"：
 *
 * - `greasyfork.org/…/scripts.json` 每个都是 **308** 跳转，`HttpURLConnection` 对 308
 *   的支持随版本而变 → 必须直连 `api.greasyfork.org`；
 * - 响应有两种外壳：`{"query":[…]}` 与翻过 2000 条窗口时的**裸 `[]`**；
 * - 字段名**不是** `author` / `installs` / `code_url_ssl`（这三个都是"想当然"），而是
 *   `users[0].name` / `total_installs` / `code_url`；
 * - locale 走 URL **路径**，写错整页 406；
 * - 热门（`sort=total_installs`）**不能带空的 `q=`**：`?q=&sort=…` 实测 **HTTP 400**，
 *   把 `q` **整个省略**才是 200（#17：直接打开市场热门列表必然失败）。
 *
 * 另外两条是安全/可用性判据：安装地址必须是 **https + greasyfork 的域**（`code_url`
 * 来自网络响应，被换掉就等于把任意 URL 拉进来）；正文必须含 `==UserScript==`（服务端
 * 出错会回 HTML，装进去只是一段跑不起来的 JS）。
 */
const fs = require("fs");
// 走 _paths：ScriptMarket.kt 已迁入 :ext-userscripts（Checkpoint 2），
// 直接 fs.readFileSync 旧路径会 ENOENT。
const { read } = require("./_paths.js");

const ROOT = __dirname + "/..";
const MARKET = read("app/src/main/java/me/bmax/apatch/dsh/ScriptMarket.kt");
// 多源改造之后，来源相关的实现分散在三个文件里（见 ScriptSource 的 KDoc）：
//  - ScriptMarket.kt      HTTP、大小上限、错误分类、来源注册表、fetch 的白名单
//  - ScriptCatSource.kt   国内默认可用的来源
//  - GreasyForkSource.kt  原唯一来源，保留为备用
// 断言要跟着读全，否则"把基址改回 greasyfork.org"这类错就检不出来了。
const SOURCE_CAT = read("app/src/main/java/me/bmax/apatch/dsh/userscripts/ScriptCatSource.kt");
const SOURCE_GF = read("app/src/main/java/me/bmax/apatch/dsh/userscripts/GreasyForkSource.kt");
const ALL_SOURCES = MARKET + "\n" + SOURCE_CAT + "\n" + SOURCE_GF;

/**
 * 抹掉 Kotlin 注释，只留代码。
 *
 * 断言必须落在**代码**上。热门那段的 KDoc 里专门写着「曾经写成 `?q=&sort=…`，实测 400」
 * 作为反例 —— 不抹注释的话，「热门不该带 q」这条反向断言会被自己的文档判红。
 *
 * 必须是逐字符扫描，**不能用正则**：URL 字面量里的 `https://…?q=` 含双斜杠，
 * 而"行注释正则"会把双斜杠之后整行当注释抹掉，正好把要检的 `q=` 一起吃掉 ——
 * 于是「ScriptMarket.popular 里自己拼了一份带 q= 的 URL」这个真实复发形态会**假绿**
 * （已用变异测试确认过）。字符串字面量里的双斜杠不是注释。
 */
function codeOf(src) {
  let out = "";
  let i = 0;
  const n = src.length;
  let block = 0; // 块注释嵌套深度（Kotlin 允许嵌套）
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
    if (c === "/" && c2 === "/") {
      while (i < n && src[i] !== "\n") { out += " "; i++; }
      continue;
    }
    if (c === "/" && c2 === "*") { block++; out += "  "; i += 2; continue; }
    // 字符串字面量整段保留（含转义）；里面出现的 // 与 /* 都不是注释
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

// GreasyFork 的两条路径要**分开**断言。
//
// 这是 #17 的根因：原来只有一条整文件正则 `scripts\.json\?q=`，它被 searchUrl 满足，
// 于是 popularUrl 里那个空 `q=` 一路绿着上线 —— 而真机上热门列表直接 400。
// 按函数名切一刀，让"搜索带 q / 热门不带 q"各自落在自己的函数体上。
//
// 切不出来就当场抛（带着"该改哪个标记"的信息），而不是让后面的 `.split` 抛
// "Cannot read properties of undefined" —— 那种报错会让人去查断言逻辑，
// 而真正的原因只是有人重命名了函数。宁可吵，不可静默。
function slice(src, from, to, what) {
  const a = src.indexOf(from);
  const b = a < 0 ? -1 : src.indexOf(to, a + from.length);
  if (a < 0 || b < 0) {
    throw new Error(
      "[check-market] 切不出「" + what + "」：在源码里找不到 " +
      JSON.stringify(a < 0 ? from : to) +
      "。函数改名/挪走之后要同步更新这里的切片标记，否则热门那几条断言会失去落点。",
    );
  }
  return codeOf(src.slice(a + from.length, b));
}
const GF_SEARCH_CODE = slice(SOURCE_GF, "override fun searchUrl(", "fun popularUrl(", "GreasyFork.searchUrl");
const GF_POPULAR_CODE = slice(SOURCE_GF, "fun popularUrl(", "override fun parse(", "GreasyFork.popularUrl");
// ScriptMarket.popular() 的分支：ScriptCat 走自己的 search，GreasyFork 走 popularUrl。
// 两条路径都要覆盖到 —— 只在 GreasyForkSource 里修、ScriptMarket 那边复制一份旧 URL 的话，
// 用户看到的仍然是 400。
const MK_POPULAR_CODE = slice(MARKET, "fun popular(", "CODE_URL_RE", "ScriptMarket.popular");
const SCREEN = fs.readFileSync(
  require("path").join(ROOT, "app/src/main/java/me/bmax/apatch/ui/screen/ScriptMarketScreen.kt"),
  "utf8",
);

let n = 0;
let bad = 0;
function ok(cond, label) {
  n++;
  console.log("  " + (cond ? "✓" : "✗") + " " + label);
  if (!cond) bad++;
}

console.log("\n── 端点与外壳 ──");
{
  ok(/const val API = "https:\/\/api\.greasyfork\.org"/.test(MARKET),
    "直连 api.greasyfork.org（greasyfork.org 的每个 .json 都是 308）");
  // 注意别写成 /greasyfork\.org\//：API 基址末尾**没有**斜杠（路径是拼上去的），
  // 要求斜杠的话这行永远绿，"把基址改回 greasyfork.org" 这个错就漏了。
  ok(!/https:\/\/greasyfork\.org[\/"]/.test(MARKET),
    "不再出现 greasyfork.org 的 API 基址（安装地址来自响应的 code_url）");
  // q 与 per_page 是 GreasyFork 的参数；ScriptCat 用 keyword 与 pageSize。
  // 两个都要在，因为它们是两个来源各自的正确写法 —— 只留一个说明另一个写错了。
  //
  // 断言落在 searchUrl 的**函数体**上（GF_SEARCH_CODE），不再是整个文件：
  // 整文件正则会被 popularUrl 里任何一个 `q=` 满足，那正是 #17 漏网的方式。
  ok(/scripts\.json\?q=/.test(GF_SEARCH_CODE) && /per_page=/.test(GF_SEARCH_CODE),
    "GreasyFork 搜索带 q 与 per_page（默认 100/上限 200，我们只要一页）");
  ok(/keyword=/.test(SOURCE_CAT) && /pageSize=/.test(SOURCE_CAT),
    "ScriptCat 搜索带 keyword 与 pageSize（实测参数名，写错会被当成浏览）");

  // ── #17：热门不能带空的 q= ──────────────────────────────────────────
  //
  // 这是本轮修的那个线上故障：`?q=&sort=total_installs&…` 实测 **HTTP 400**，而
  // `?sort=total_installs&…`（**省略** q）返回 200，且与 `q=*` 的结果逐条相同。
  // 于是"从「脚本市场」按钮直接进来"这条最常走的路 —— 首屏就是热门 —— 必然失败。
  ok(!/[?&]q=/.test(GF_POPULAR_CODE),
    "GreasyFork 热门不带 q=（空 q= 实测 400，是整个 #17 的根因）");
  ok(/scripts\.json\?sort=total_installs/.test(GF_POPULAR_CODE) && /per_page=/.test(GF_POPULAR_CODE),
    "GreasyFork 热门 = scripts.json?sort=total_installs + page + per_page（排序参数紧跟 ?）");
  // 排序参数丢了的话，接口照样 200，但返回的是"最近更新"而不是"安装量"——
  // 首页会变成一堆刚发布、没人验证过的脚本，而且没有任何报错提示。
  ok(/sort=total_installs/.test(GF_POPULAR_CODE) && /page=/.test(GF_POPULAR_CODE),
    "热门仍带 sort=total_installs 与 page（丢 sort 会静默退化成「最近更新」）");
  // 两条路径都要修到：ScriptMarket.popular() 在 GreasyFork 源上转发到 popularUrl，
  // 若那边自己复制了一份旧 URL 串，只改 GreasyForkSource 是不够的。
  ok(/GreasyForkSource\.popularUrl\(/.test(MK_POPULAR_CODE),
    "ScriptMarket.popular() 的 GreasyFork 分支走 popularUrl（不自己拼 URL）");
  ok(!/[?&]q=/.test(MK_POPULAR_CODE),
    "ScriptMarket.popular() 里也没有裸的空 q=（否则复制一份旧 URL 就绕过了上面的修复）");
  ok(/ScriptCatSource\.id/.test(MK_POPULAR_CODE) && /searchFrom\(ctx, ScriptCatSource/.test(MK_POPULAR_CODE),
    "ScriptCat 源仍走它自己的 search（它用 keyword，没有 total_installs 排序）");
  // PER_PAGE 已放宽为 public（:app 的界面要读它，跨模块 internal 不可见）。
  ok(/const val PER_PAGE = 20/.test(MARKET) && /ScriptMarket\.PER_PAGE/.test(SCREEN),
    "页大小是一个常量，界面判断「还有下一页」用的是同一个（两处写死必然写歪）");
  ok(/is JSONObject -> root\.optJSONArray\("query"\)/.test(MARKET) &&
    /is JSONArray -> root/.test(MARKET),
    "两种外壳都认：对象里的 query，以及裸数组（翻过 2000 条窗口时）");
  ok(/else -> throw MarketException\(Fail\.CONTENT\)/.test(MARKET),
    "两种都不是 → CONTENT 失败（不是静默空列表：空列表会被当成「没有结果」）");
}

console.log("\n── 字段名：实测出来的那三个 ──");
{
  ok(/optString\("code_url"\)/.test(MARKET), "安装地址读 code_url");
  ok(/optLong\("total_installs"\)/.test(MARKET), "安装量读 total_installs");
  ok(/optJSONArray\("users"\)/.test(MARKET), "作者读 users[0].name（API 没有 author 字段）");
  for (const ghost of ["author", "installs", "code_url_ssl", "slug", "updated_at"]) {
    ok(!new RegExp('opt(String|Long|JSONArray|JSONObject)\\("' + ghost + '"').test(MARKET),
      `没有读不存在的字段 ${ghost}`);
  }
  ok(/code\.isBlank\(\)/.test(MARKET) && /continue/.test(MARKET),
    "缺 code_url 的条目跳过（点了「安装」也没东西可拉）");
}

console.log("\n── locale：走路径，写错 406 ──");
{
  ok(/if \(lang !in LOCALES\) return "en"/.test(MARKET),
    "不认得的语言一律 en（写错 locale 会让整页 406，比回退成英文糟得多）");
  ok(/"zh" -> "zh-CN"/.test(MARKET) && /"pt" -> "pt-BR"/.test(MARKET),
    "zh/pt 用带地区的写法（GreasyFork 认的正是这两个）");
  ok(/configuration\.locales\[0\]\.language/.test(MARKET),
    "语言取自当前 resources 的配置（跟随应用内语言），不是 JVM 默认");
}

console.log("\n── 安装地址与正文：两条硬约束 ──");
{
  ok(/url\.protocol == "https"/.test(MARKET) || /url\.protocol != "https"/.test(MARKET),
    "只收 https");
  // 白名单必须从**已注册来源**派生，不能写死 greasyfork。
  //
  // 写死的话换源之后每个脚本都会被自己的 fetch 拒掉，而报错说"内容异常"，
  // 看起来像脚本坏了 —— 实际是白名单没跟着换源走。
  ok(/SOURCES\.any \{ it\.owns\(/.test(MARKET),
    "fetch 的域白名单从 SOURCES 派生（写死 greasyfork 会让换源后全部装不上）");
  // 每个来源自己声明 owns()，宿主不再集中维护域名清单。
  ok(/override fun owns\(url: String\)/.test(SOURCE_CAT) && /override fun owns\(url: String\)/.test(SOURCE_GF),
    "每个来源都实现了 owns()");
  ok(/host == "scriptcat\.org" \|\| host\.endsWith\("\.scriptcat\.org"\)/.test(SOURCE_CAT),
    "ScriptCat 的 owns() 认 scriptcat.org 及其子域");
  ok(/body\.contains\("==UserScript=="\)/.test(MARKET),
    "正文必须含 ==UserScript==（服务端出错时回的是 HTML/JSON）");
}

console.log("\n── 别把页面按住 ──");
{
  ok(/connectTimeout = 8_000/.test(MARKET) && /readTimeout = 20_000/.test(MARKET),
    "超时短（市场是页面上的一块，不是一屏）");
  ok(/MAX_BYTES = 2 \* 1024 \* 1024/.test(MARKET) && /MarketException\(Fail\.SIZE\)/.test(MARKET),
    "响应有硬上限，超了报 SIZE（截断的 JS 比报错更难查）");
  ok(/disconnect\(\)/.test(MARKET), "读完就断开");
  // 版本号改走 KernelEnv（ScriptMarket 已迁 :ext-userscripts，够不着 :app 的 BuildConfig）。
  ok(/KernelEnv\.appVersionName/.test(MARKET), "给一个可辨识的 UA（GreasyFork 只要求 Crawl-delay: 1）");
}

console.log("\n── 接线：状态在原生侧，装完回到同一套列表 ──");
{
  // 包路径已变（ScriptMarket 迁 :ext-userscripts）。
  ok(/import me\.bmax\.apatch\.dsh\.userscripts\.ScriptMarket/.test(SCREEN) &&
    /ScriptMarket\.search\(context, marketQuery\.trim\(\), next\)/.test(SCREEN),
    "界面调 search（原生 HTTP —— WebView 坏掉时这一页还能用）");
  // 用户：「确认脚本安装逻辑：先检测是否与已安装有同名，再读取版本询问用户确认升级/降级，
  // 并提供 diff 预览，否则直接提示确认安装」。市场这条同理：fetch 回来的正文先过 prepare
  // （查同名 / 比版本 / 算逐行差异），用户点头之后才由 commit 落盘。
  ok(/val text = ScriptMarket\.fetch\(context, hit\.codeUrl\)/.test(SCREEN) &&
    /Userscripts\.prepare\(context, text, source = hit\.codeUrl\)/.test(SCREEN) &&
    /UserscriptInstallConfirmHost\(/.test(SCREEN) &&
    !/Userscripts\.install\(context, ScriptMarket/.test(SCREEN),
    "市场装的是 fetch 回来的正文，但先走 prepare（同名/版本/diff），确认后才落盘");
  ok(/withContext\(Dispatchers\.IO\)/.test(SCREEN),
    "网络与落盘都在 IO 线程（首屏不该被一次搜索卡住）");
  ok(/reload\(\)/.test(SCREEN) && /scripts\.any \{ it\.title == hit\.name \}/.test(SCREEN),
    "装完刷新列表，并标出已装的（同一个名字就是同一条）");
  ok(/script/.test(MARKET) && !/WebView/.test(MARKET),
    "市场不碰 WebView（这一页的全部意义就是坏脚本时还能进来）");
}

console.log(bad === 0 ? `\n全部通过（${n} 项断言）` : `\n${bad}/${n} 项失败`);
process.exit(bad === 0 ? 0 : 1);

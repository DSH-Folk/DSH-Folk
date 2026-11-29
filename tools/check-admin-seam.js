#!/usr/bin/env node
/**
 * `AdminSeam` 契约与宿主实现的一致性门禁。
 *
 * ## 为什么需要它
 *
 * v3.5.0 的 `dsh-minimal-shell` 要通过 `AdminSeam` 完全自实现管理页。
 * 这带来一个**只有编译期才能发现**的风险：接口在 `:ext-api`、实现在 `:app`，
 * 两边任何一个方法签名漂移，本机都编译不出来（没有 JDK），只能等 CI 红。
 *
 * 而 CI 红一次要几分钟，且报错在几百行 Kotlin 里。这个门禁把「接口与实现是否对得上」
 * 提前到本地、秒级。
 *
 * ## 检查什么
 *
 * 1. **接口的每个抽象方法，实现里都有 override**（反之亦然）
 * 2. **实现不复刻宿主判据**：启停判据必须调 `ExtensionEngine.needsRestart`，
 *    不能在 `HostAdminSeam` 里自己比对 `bootLoadedIds`
 * 3. **`SeamProvider` 与 `SeamRegistry` 都暴露了 admin**
 * 4. **可空性一致**：`SeamProvider.admin` 与 `SeamRegistry.admin()` 都可空
 *
 * ## 自我约束
 *
 * 不在这里复刻任何 Kotlin 逻辑。只做**符号集合比对**与**调用点检查**。
 */
const fs = require("fs");
const path = require("path");

const ROOT = path.resolve(__dirname, "..");
const SEAM_DIR = path.join(ROOT, "ext-api/src/main/java/me/bmax/apatch/dsh/ext/seam");
const HOST_DIR = path.join(ROOT, "app/src/main/java/me/bmax/apatch/dsh/ext/seam");

let n = 0;
let bad = 0;
function ok(cond, msg) {
  n++;
  if (cond) console.log("  OK   " + msg);
  else { bad++; console.log("  FAIL " + msg); }
}

/** 剥掉注释 —— 该文件族的 KDoc 大量引用方法名，不剥会误判。 */
function stripComments(s) {
  return s.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");
}

/** 把宿主源码（core-kernel + app，排除 HostSettingsSeam 自身）拼起来，用于查字面量。 */
function grepHostSources() {
  const roots = [
    path.join(ROOT, "core-kernel/src/main/java"),
    path.join(ROOT, "app/src/main/java"),
  ];
  const out = [];
  const walk = (dir) => {
    let ents;
    try { ents = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const e of ents) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.endsWith(".kt") && e.name !== "HostSettingsSeam.kt") {
        try { out.push(fs.readFileSync(p, "utf8")); } catch { /* 读不到就跳过 */ }
      }
    }
  };
  roots.forEach(walk);
  return out.join("\n");
}

function read(p) {
  if (!fs.existsSync(p)) return null;
  return stripComments(fs.readFileSync(p, "utf8"));
}

console.log("");
console.log("-- 契约文件存在 --");
{
  const iface = read(path.join(SEAM_DIR, "AdminSeam.kt"));
  ok(iface !== null, "AdminSeam.kt 存在");
  const impl = read(path.join(HOST_DIR, "HostAdminSeam.kt"));
  ok(impl !== null, "HostAdminSeam.kt 存在");
  const settings = read(path.join(HOST_DIR, "HostSettingsSeam.kt"));
  ok(settings !== null, "HostSettingsSeam.kt 存在");

  if (iface && impl) {
    // 接口里的抽象方法名（fun xxx(...) 后面没有 { 的就是抽象的）。
    // 只取 interface AdminSeam { ... } 这一块，避免把同文件的 data class 算进来。
    const start = iface.indexOf("interface AdminSeam {");
    const block = start >= 0 ? iface.slice(start) : "";
    const ifaceMethods = [...block.matchAll(/\bfun\s+([a-zA-Z][\w]*)\s*\(/g)].map((m) => m[1]);
    // suspend fun 与普通 fun 都匹配；去重。
    const want = [...new Set(ifaceMethods)];
    ok(want.length >= 10, "接口方法数合理（" + want.length + " 个）—— 太少说明提取失败");

    const missing = want.filter((m) => !new RegExp("override\\s+(suspend\\s+)?fun\\s+" + m + "\\s*\\(").test(impl));
    ok(
      missing.length === 0,
      "实现覆盖了全部接口方法" + (missing.length ? "；缺：" + missing.join(", ") : ""),
    );

    // 反向：实现里不能有接口没有的 override（那说明实现写了接口没声明的方法，编译不过）
    const implMethods = [...impl.matchAll(/override\s+(?:suspend\s+)?fun\s+([a-zA-Z][\w]*)\s*\(/g)].map((m) => m[1]);
    const extra = [...new Set(implMethods)].filter((m) => !want.includes(m));
    ok(
      extra.length === 0,
      "实现没有多余方法" + (extra.length ? "；多出：" + extra.join(", ") : ""),
    );
  }
}

console.log("");
console.log("-- 不复刻宿主判据 --");
{
  const impl = read(path.join(HOST_DIR, "HostAdminSeam.kt"));
  if (impl) {
    // 启停判据只有一份：ExtensionEngine.needsRestart。
    // 如果实现里出现 bootLoadedIds / sessionMutated，说明有人在复刻判据 ——
    // 那必然与宿主页面给出不同结论。
    ok(
      /ExtensionEngine\.needsRestart\s*\(/.test(impl),
      "启停判据调用 ExtensionEngine.needsRestart（不是自己算）",
    );
    ok(
      !/bootLoadedIds|sessionMutated|toggleNeedsRestart/.test(impl),
      "实现里没有复刻 bootLoadedIds / sessionMutated 判据",
    );
    // 更新检查必须走 ExtensionMarket，不能自己发 HTTP。
    ok(
      /ExtensionMarket\.checkUpdates\s*\(/.test(impl),
      "更新检查走 ExtensionMarket.checkUpdates（复用镜像回退 + SHA-256）",
    );
    // 重启必须走 AppRestart，不能自己 startActivity + exitProcess。
    ok(
      /AppRestart\.restart\s*\(/.test(impl),
      "重启走 AppRestart（与扩展页同一条路）",
    );
    ok(
      !/exitProcess|killProcess/.test(impl),
      "实现里没有自己杀进程",
    );
  }
}

console.log("");
console.log("-- Seam 接入 --");
{
  const provider = read(path.join(SEAM_DIR, "SeamProvider.kt"));
  ok(provider !== null, "SeamProvider.kt 存在");
  if (provider) {
    // 必须**可空**：宿主没就绪时给 null 让扩展降级，而不是崩。
    ok(/val\s+admin\s*:\s*AdminSeam\?/.test(provider), "SeamProvider.admin 是可空的 AdminSeam?");
  }

  const registry = read(path.join(SEAM_DIR, "SeamRegistry.kt"));
  ok(registry !== null, "SeamRegistry.kt 存在");
  if (registry) {
    ok(/fun\s+admin\s*\(\s*\)\s*:\s*AdminSeam\?/.test(registry), "SeamRegistry.admin() 返回可空");
  }

  const hostProvider = read(path.join(HOST_DIR, "HostSeamProvider.kt"));
  ok(hostProvider !== null, "HostSeamProvider.kt 存在");
  if (hostProvider) {
    ok(/override\s+val\s+admin\s*:\s*AdminSeam\?\s*=\s*HostAdminSeam\s*\(/.test(hostProvider),
      "HostSeamProvider 把 admin 接到 HostAdminSeam");

  // 所有 SeamProvider 实现都必须补 admin —— 接口新增抽象属性时最容易漏的就是兜底实现。
  // 漏了会编译失败，但本机无 JDK，只能等 CI。
  const impls = [
    ["HostSeamProvider.kt", hostProvider],
    ["SeamRegistry.UnavailableProvider", registry],
  ];
  for (const [name, src] of impls) {
    ok(
      !!src && /override\s+val\s+admin\s*:/.test(src),
      name + " 补了 admin（接口新增抽象属性时兜底实现最易漏）",
    );
  }

  // admin() 的实现不能引用不存在的辅助函数。
  // 这条是真踩到的：我写了 providerOrNull() 但忘了定义它，kt-lint 查不出（它只看词法），
  // 只有编译才会报 unresolved reference —— 而本机没有编译器。
  if (registry) {
    const refs = [...registry.matchAll(/\b([a-z][A-Za-z0-9_]*)\s*\(\s*\)/g)].map((m) => m[1]);
    const defined = new Set([
      ...[...registry.matchAll(/fun\s+([a-zA-Z][\w]*)\s*\(/g)].map((m) => m[1]),
      "toString", "hashCode", "equals", "requireProvider",
    ]);
    const suspicious = [...new Set(refs)].filter(
      (f) => !defined.has(f) && /^provider/.test(f),
    );
    ok(
      suspicious.length === 0,
      "admin() 没有引用未定义的 provider 辅助函数" +
        (suspicious.length ? "；可疑：" + suspicious.join(", ") : ""),
    );
  }
  }
}

console.log("");
console.log("-- SettingsSeam 键映射 --");
{
  const iface = read(path.join(SEAM_DIR, "AdminSeam.kt"));
  const impl = read(path.join(HOST_DIR, "HostSettingsSeam.kt"));
  if (iface && impl) {
    const keysBlock = iface.slice(iface.indexOf("object SettingsKeys {"));
    const keys = [...keysBlock.matchAll(/const\s+val\s+([A-Z][A-Z0-9_]*)\s*=/g)].map((m) => m[1]);
    ok(keys.length >= 5, "SettingsKeys 定义了 " + keys.length + " 个键");

    // 每个键都必须在实现里被映射（prefKeyOf 或 when 分支里出现）。
    // 必须查 prefKeyOf 的**函数体内**，不能查全文：
    // `SettingsKeys.PORT` 在 typeOf 里也出现，删掉 prefKeyOf 的映射后全文仍能匹配 ——
    // 只查「出现过」会漏抓，而漏掉的正是「这个键根本存不进去」这个 bug。
    const fnStart = impl.indexOf("private fun prefKeyOf");
    const fnEnd = fnStart >= 0 ? impl.indexOf("override fun get", fnStart) : -1;
    const prefBody = fnStart >= 0 && fnEnd > fnStart ? impl.slice(fnStart, fnEnd) : "";
    ok(prefBody.length > 100, "prefKeyOf 函数体提取成功（" + prefBody.length + " 字节）");
    // 两类键要分开查：
    //  - 走 prefKeyOf 的：纯值存储，映射到 prefs 键
    //  - 走 get/set 特判的：有专用存取函数（browserMode 的判据比 prefs 里那个布尔复杂）
    // 任何一个键只要**在 prefKeyOf 或 get/set 的 when 分支里**出现就算被处理。
    const getStart = impl.indexOf("override fun get(");
    const setEnd = impl.indexOf("override fun typeOf(");
    const accessBody = getStart >= 0 && setEnd > getStart ? impl.slice(getStart, setEnd) : "";
    ok(accessBody.length > 100, "get/set 函数体提取成功（" + accessBody.length + " 字节）");
    const missing = keys.filter(
      (k) =>
        !new RegExp("SettingsKeys\\." + k + "\\b").test(prefBody) &&
        !new RegExp("SettingsKeys\\." + k + "\\b").test(accessBody),
    );
    ok(
      missing.length === 0,
      "每个键都被实现处理" + (missing.length ? "；未处理：" + missing.join(", ") : ""),
    );

    // typeOf 必须覆盖所有键（否则扩展做表单校验时会拿到 null）。
    ok(/override\s+fun\s+typeOf\s*\(/.test(impl), "实现了 typeOf");

  // 设置键的**存储位置**必须与宿主真实读取处一致。
  //
  // 这是真踩到的：我把 MIRROR 映射到自造的 `dsh_mirror` 键，而宿主 DshSource 读的是
  // `DshEnv.KEY_RACE_MIRRORS`（JSON 数组）。两边键不同 → 扩展里改了下载源，宿主那边
  // 毫无反应，且不报任何错。这类「写进没人读的键」是最难查的一类 bug。
  if (impl) {
    // 不允许出现自造的、宿主 DshEnv 里没有的 prefs 键常量。
    const selfMade = [...impl.matchAll(/const\s+val\s+KEY_[A-Z_]+\s*=\s*"([^"]+)"/g)].map((m) => m[1]);
    // 判据是「这个字符串字面量在宿主代码里出现过」，不是「在 DshEnv 里定义过」——
    // 主题相关的键（theme_mode / dynamic_color）定义在 :app 的 ThemeStore 里，
    // 不在 DshEnv。只看 DshEnv 会假红。
    const hostSrc = grepHostSources();
    const unknown = selfMade.filter((k) => !hostSrc.includes('"' + k + '"'));
    ok(
      unknown.length === 0,
      "没有自造的 prefs 键（宿主 DshEnv 里查得到）" +
        (unknown.length ? "；未登记：" + unknown.join(", ") : ""),
    );
  }
  }
}

console.log("");
if (bad > 0) {
  console.log(bad + " 项失败（共 " + n + " 项）");
  process.exit(1);
}
console.log("全部通过（" + n + " 项断言）");
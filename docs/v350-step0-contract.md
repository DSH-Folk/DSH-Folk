# v3.5.0 Step 0 契约（Lead 锁定，Worker 只读不改）

本文件是 6 路 Worker 的**共同前提**。任何 Worker 都不要修改本文件，也不要修改
`ext-api/src/main/java/me/bmax/apatch/dsh/ext/seam/AdminSeam.kt` —— 那是锁定的接口。

## 一、`AdminSeam`（已落地）

文件：`ext-api/src/main/java/me/bmax/apatch/dsh/ext/seam/AdminSeam.kt`
接入：`SeamProvider.admin: AdminSeam?`（可空，宿主未就绪时为 null）

类型：
- `ExtAdminItem(id, name, version, description, installed, enabled, loaded, needsRestart, declaredCaps, hasCode)`
- `ScriptAdminItem(id, title, version, runAt, enabled, hasUpdateChannel, matches)`
- `PluginAdminItem(name, version, declared, weeklyDownloads, stars, latestVersion)`
- `SettingsSeam.get/set/typeOf` + `SettingsKeys` 常量

方法：`listExtensions / setExtensionEnabled / uninstallExtension / checkExtensionUpdates /
installExtension / restartApp / listScripts / setScriptEnabled / uninstallScript /
checkScriptUpdates / updateScript / listPlugins / installPlugin / uninstallPlugin / settings`

### 三条硬约定

1. **`needsRestart` 由宿主算，扩展不许复刻判据。**
   宿主用 `ExtensionEngine.needsRestart`（`(id in bootLoadedIds) != newEnabled || id in sessionMutated`）。
   复刻会造出「扩展说待重启、宿主说不用」的矛盾。

2. **所有 `suspend` 方法都可能耗时**（扫目录、发网络）。扩展必须放 IO 线程。

3. **`setExtensionEnabled` 的返回值就是「是否需要重启」**，不要自己再判断一次。

## 二、`fs-bridge.json` 新增字段（已锁定，由 Worker C 写入）

现有格式（`DshRuntimeInstall.writeFsBridgeConfig`）：
```json
{"port":3080,"token":"<hex>","webviewSocket":"webview_devtools_remote_<pid>"}
```

**新增两个字段**：
```json
{"port":3080,"token":"<hex>","webviewSocket":"...","cdpPort":39217,"cdpToken":"<hex>"}
```

规则：
- `cdpPort` / `cdpToken` **仅在 WebView 调试开启时写入**，关闭时**移除这两个键**
  （与 `webviewSocket` 同一策略：不写空值，让 CLI 能区分「没启用」和「启用但坏了」）
- `cdpPort` 由系统分配（绑 `127.0.0.1:0` 后读 `localPort`），不是固定值
- `cdpToken` 每次启动重新生成，**绝不打印进日志**
- 写入方：Worker C 的 `DshCdpBridge`。但 `writeFsBridgeConfig` 在
  `DshRuntimeInstall.kt` 里，Worker C 需要**扩展这个函数的签名**，加两个可空参数

## 三、文件所有权（零重叠，违反即冲突）

| Worker | 独占文件 |
|---|---|
| **A** | `app/.../ui/DshWebUiActivity.kt`、`app/.../ui/WebUiBrowserBar.kt`、`app/.../dsh/DownloadsDir.kt`、下载记录 UI |
| **B** | `app/.../ui/screen/HomeDsh.kt`、`app/.../ui/screen/DshPluginScreen.kt`、`app/.../dsh/ext/ExtensionMarket.kt`、`app/.../ui/component/ExtensionMarketSheet.kt`、`ext-userscripts/.../Userscripts.kt`、`app/.../ui/screen/AboutScreen.kt`、`README.md`、`README.en.md` |
| **C** | **新增** `app/.../dsh/DshCdpBridge.kt`、**新增** `ext-userscripts/.../WebScripts.kt`、`core-kernel/.../DshHostPrompt.kt`、`app/.../dsh/DshRuntimeInstall.kt`（仅 writeFsBridgeConfig） |
| **D** | `dsh-folk-plugins/extensions/dsh-minimal-shell/**`、`index.json` 对应条目 |
| **E** | `dsh-folk-plugins/extensions/dsh-browser-bridge/**`、`tools/check-browser-bridge.js`（插件仓） |
| **F** | `dsh-folk-plugins/extensions/dsh-desktop-pet/**`、`index.json` 对应条目 |

**Lead 独占**：`ext-api/**`（契约）、`tools/check-*.js`（主仓门禁）、版本号与 changelog、两仓提交与推送。

Worker 若要改不属于自己的文件，**先回报，不要直接改**。

## 四、门禁铁律（3.4.0 的血泪）

所有新增/修改的 `tools/check-*.js` 必须满足：

1. **查真实调用点，不查符号定义存在**
   反例：`spaceGateBeforeInstall` 在文件里出现 5 次（定义 1 + 调用 2 + 注释 2），
   `indexOf` 找到定义，把调用删掉断言照样通过。

2. **所有断言必须在 `process.exit` 之前**
   反例：我自己写的 #6 断言追加在 `process.exit(1)` 之后，从未执行，6 个变异全漏。

3. **门禁必须读真实 Kotlin/JS 源码，禁止在测试脚本里手写模拟实现**
   反例：`check-userscripts` 第一版在 JS 侧另写了一份 Kotlin 逻辑的模拟，
   把实现改成「永远返回全部」，门禁照样全绿 —— **测试在验自己**。

4. **反向断言（"不该出现 X"）必须剥注释再判**
   反例：KDoc 里引用了被修掉的旧代码作为反例，用原文判断会假红。

5. **变异测试必须做**，并在报告里给出「捕获 N/M」的实际数字。

## 五、参考项目

`dsh-pet-luotianyi-main/lib/client.js` 已解压到 **`/tmp/petref/dsh-pet-luotianyi-main/`**
（Worker F 需要，其他 Worker 用不到）。

已核对的动画参数（与规划一致）：
```
idle  3.2s ease-in-out infinite : 0%/100% translateY(0) rotate(-1deg) → 50% translateY(-7px) rotate(1.2deg)
sleep 3.6s ease-in-out infinite : 0%/100% translateY(0) scale(1) → 50% translateY(-3px) scale(.985)
                                  filter: brightness(.82) saturate(.9)
happy .9s ease-out              : 0%(0,1,1) 18%(-18px,.95,1.07) 38%(0,1.06,.9) 55%(-9px,1,1) 72%(0,1.03,.96) 100%(0,1,1)
pop   .18s ease-out             : opacity 0→1, translateY 8px→0, scale .9→1
pop2  .18s ease-out             : opacity 0→1, translateY 8px→0, scale .96→1
zzz   2.4s ease-in-out infinite : 0%(opacity 0, y+4px) 40%(opacity 1) 100%(opacity 0, y-8px)
rise  1.1s ease-out forwards    : 0%(opacity 0, y0, scale .6) 12%(opacity 1) 100%(opacity 0, y-58px, dx, scale .7, rot)
sp    0.7s linear infinite      : 0deg → 360deg
```

气泡尖角：`.dsh-pet-bubble:after` 用 8px 透明边框 + `border-top-color:#fff` 做底部居中三角。
动作栏：`top:100%; margin-top:14px; left:50%`，一行不换行（`flex-wrap:nowrap`）。

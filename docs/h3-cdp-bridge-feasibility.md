# H3 调研：浏览器桥免 ADB 内建转发器可行性

## 结论

**可行，且仓库里已有同构先例（`DshFsBridge`）。** 建议实现。

## 现状

WebView 的 DevTools 通道是 Chromium 创建的**抽象命名空间 Unix socket**，
名为 `webview_devtools_remote_<pid>`（`DshWebUiActivity.kt:814` 写入设置）。

抽象 socket **没有文件系统路径**，所以不能当普通文件打开，也不能直接 HTTP 访问。
当前 `dsh-browser-bridge` 因此要求用户先跑：

```
adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>
```

这有三个问题：
1. 需要 adb（普通用户没有）；
2. pid 每次启动都变，`adb forward` 每次都要重跑；
3. 桥的 JS 侧拿到 socket 名后只能 `fail()` 提示用户去转发（`BrowserBridgeExtension.kt:184-190`），
   等于这个功能对非开发者不可用。

## 为什么在 App 进程内可行

关键事实：**抽象 socket 的访问控制是按 UID 的，不是按进程的。**

WebView 运行在应用自己的进程里，那个 socket 属于本应用 UID。
所以同进程（或同 UID 的任何进程）可以连上它 —— 这正是 `adb forward` 能工作的原因
（adbd 以 shell/root 身份转发，而 shell 通常有权限）。

同 UID 内更直接：用 `android.net.LocalSocket` 连
`LocalSocketAddress(name, Namespace.ABSTRACT)` 即可，**不需要任何权限、不需要 root、不需要 adb**。

## 现成先例

`app/src/main/java/me/bmax/apatch/dsh/DshFsBridge.kt` 已经做过完全同构的事：

```kotlin
ServerSocket().apply {
    reuseAddress = true
    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
}
Thread({ acceptLoop(srv) }, "dsh-fs-bridge").apply { isDaemon = true; start() }
```

带 token 鉴权、只绑回环、守护线程、有 stop()。所以「App 内监听 127.0.0.1」这条路
在本仓库**已被验证可行**，不是理论推演。

## 最小安全实现

新增一个 `DshCdpBridge`（与 `DshFsBridge` 并列）：

1. `ServerSocket` 绑 `127.0.0.1:0`（**端口 0 = 让系统分配**，避免撞端口；
   拿到实际端口后再写进 `fs-bridge.json` 供桥使用）。
2. 每个进来的连接，`LocalSocket` 连 `webview_devtools_remote_<myPid>`，双向 pipe。
   CDP 是纯字节流，做**透明转发**即可，不需要解析 WebSocket 帧。
3. 鉴权：**必须**带 token（复用 `DshFsBridge` 的做法）。
   没有 token 的 CDP 转发 = 本机任何 App 都能控制我们的 WebView（读页面、注入 JS、拿 cookie）。
4. 只绑 `127.0.0.1`，不绑 `0.0.0.0`。
5. 只在「设置里开了 WebView 调试」时才启动 —— 与现状的开关保持一致，不新增默认开启面。

## 必须写清的取舍

- **这是本机任意 App 可达的端口**。token 是唯一屏障，所以 token 必须是密码学随机、
  每次启动重新生成、且不出现在日志里（`DshFsBridge` 已有这套纪律）。
- **CDP 能力等于完全控制 WebView**：能读页面内容（含登录态）、注入脚本、截屏。
  所以默认关闭、开启时给出明确警示，与现有的 `DshEnv.webviewDebug` 语义一致。
- 不做「自动发现 pid」以外的智能：pid 变了就重写配置，桥每次读配置。

## 不建议的做法

- ❌ 绑 `0.0.0.0`：等于把 WebView 控制权暴露到局域网。
- ❌ 无 token：本机任何 App 可连。
- ❌ 在容器里跑转发器：容器看不到宿主 UID 的抽象 socket。

## 对 `dsh-browser-bridge` 的改动

JS 侧把「检测到 socket 但需要 adb forward → fail」改成「读配置里的 `cdpPort` →
直接 `--endpoint http://127.0.0.1:<port>`」，`adb forward` 降级为**可选的手动路径**
（用户想从电脑连时仍可用）。

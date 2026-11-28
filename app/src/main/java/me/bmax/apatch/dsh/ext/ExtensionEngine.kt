package me.bmax.apatch.dsh.ext

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * 扩展系统的编排器：唯一负责「加载哪些、加载成没成、怎么全部关掉」。
 *
 * 加载策略三条：
 * 1. **安全模式短路**：熔断后一个都不加载（[ExtensionSafetyGuard]）；
 * 2. **失败隔离**：单个扩展加载/onLoad 失败只记日志并跳过，不影响其它扩展与宿主启动；
 * 3. **全量卸载**：停用 / 移除 / 熔断时把所有注册（SPI/Hook/UI/启动管线）一并撤掉，
 *    否则会留下指向已卸载扩展的悬空回调 —— 那是崩溃的常见来源。
 */
object ExtensionEngine {

    private val loaded = ConcurrentHashMap<String, DshExtension>()

    /** 本次进程是否已经 bootstrap 过（宿主 onCreate 只该调一次）。 */
    @Volatile
    private var bootstrapped = false

    /** 已加载的扩展 id（界面/诊断用）。 */
    val loadedIds: Set<String> get() = loaded.keys.toSet()

    /**
     * **进程启动时**加载成功的扩展 id 快照，此后不再变。
     *
     * ## 为什么需要它
     *
     * 扩展的启用/停用要重启才真正生效。界面必须能告诉用户"这个开关还没生效"，
     * 而判断依据只能是"现在启用的状态" vs "进程启动时到底加载了谁" ——
     * 用 [loadedIds] 不行：它是活的，停用时会立刻变，两者永远相等，界面看不出差异。
     *
     * 快照在 [bootstrap] 结束时一次性写入，之后只读。
     */
    @Volatile
    var bootLoadedIds: Set<String> = emptySet()
        private set

    /**
     * 本次会话内被**安装 / 更新 / 卸载**过的扩展 id。
     *
     * 这三种操作也会让"已落盘的状态"与"内存里跑的东西"分叉，但分叉方式与启停不同：
     * 新装的扩展还没被加载过（不在 [bootLoadedIds] 里），卸载的扩展文件已删。
     * 单靠 bootLoadedIds 与 enabled 比较判不出这些情况，所以单独记一份。
     *
     * 只在内存里：进程重启后自然清空，那时所有状态都已经一致了。
     */
    private val sessionMutated = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 本次会话内装/更/卸过的扩展 id 快照（给界面判断「待重启」用）。 */
    val sessionMutatedIds: Set<String> get() = sessionMutated.toSet()

    /** 记一次会话内变更（安装/更新/卸载成功后调用）。 */
    fun markSessionMutated(id: String) {
        sessionMutated.add(id)
    }

    /**
     * 撤掉一次会话内变更标记。
     *
     * 只有一种场景会用到：会话内装过、但用户随即把它**卸掉 / 停用**了 ——
     * 那时磁盘上已经没有它（或它已是停用），内存里也没有它，重启不会让任何事发生。
     * 标记留着，卡片就会永远挂着「待重启」，而用户照着重启一次什么都不会变 ——
     * 一个永远不兑现的提示比没有提示更糟。
     */
    fun clearSessionMutated(id: String) {
        sessionMutated.remove(id)
    }

    /**
     * 启停这一下要不要弹「需要重启」—— **唯一基准是启动快照**。
     *
     * `(id in bootLoadedIds) != newEnabled` 读作「重启会不会改变它的运行状态」：
     *  - 相等 → 重启前后一样，没有任何东西要生效，**不提示**；
     *  - 不等 → 重启才会真的把它加载 / 卸掉，**提示**。
     *
     * 为什么必须只由它决定（真机踩过的两处反转，两个方向都错）：
     * 1. **停用不弹窗**：启动时加载过、现在停用 —— 它**还在内存里跑着**，
     *    不提示就等于告诉用户「已经关掉了」，而它其实一直活着。
     * 2. **关了再开又弹窗**：停用后又打开 = 状态回到启动时的原样，它从启动起
     *    就没停过 —— 这时弹窗会逼用户为一个什么都没变的操作重启。
     *    把 [sessionMutatedIds] 掺进这条判据就会在这里误弹（装过的扩展被关掉再打开，
     *    标记仍在，于是"改了但没生效"永远为真）。
     *
     * 所以：装/更/卸的标记**不参与**这个判定，它只影响卡片上的「待重启」标签
     * （见 [needsRestart]）—— 两件事的判据分开，才不会互相污染。
     */
    fun toggleNeedsRestart(id: String, newEnabled: Boolean): Boolean =
        (id in bootLoadedIds) != newEnabled

    /**
     * 某个扩展是否「改了但还没生效」（卡片「待重启」标签的判据）。
     *
     * 两项取或，没有第三项：
     * 1. **启停分叉**：[toggleNeedsRestart] —— 进程启动时的加载状态与现在落盘的 enabled 不一致；
     * 2. **装/更/卸**：本次会话动过它的文件。
     *
     * 第 1 项在用户来回切回原状态时自动消解（改回原样就等于没改）；
     * 第 2 项不会自己消解 —— 装过就是装过，必须重启才能让新代码跑起来。
     * 例外是「装完又卸掉 / 停用」（见 [clearSessionMutated]）：那时调用方会主动撤标记。
     */
    fun needsRestart(id: String, enabled: Boolean): Boolean =
        toggleNeedsRestart(id, enabled) || id in sessionMutated

    /**
     * 启动时加载所有「已启用且没被熔断」的扩展。
     *
     * 由 APatchApp.onCreate 在 [ExtensionSafetyGuard.checkAndEnforce] 之后调用。
     * 全程不抛异常：扩展系统坏掉也不能让 App 起不来。
     */
    fun bootstrap(ctx: Context) {
        if (bootstrapped) return
        bootstrapped = true
        runCatching {
            // 诊断日志：扩展「装了但没生效」时，这几行是唯一能区分
            // 「没启用 / 熔断拦了 / 加载失败 / 加载了但界面没接」的依据。
            val all = ExtensionRegistry.listInstalled(ctx)
            ExtLog.info(
                "bootstrap：已安装 " + all.size + " 个（" +
                    all.joinToString { it.id + (if (it.enabled) "=启用" else "=停用") } + "）",
            )
            if (ExtensionSafetyGuard.isSafeMode(ctx)) {
                // 只进 logcat：dsh.log 属于 dsh 运行时自己的启动日志，用户会去读它
                ExtLog.log(
                    "安全模式，跳过全部第三方扩展；原因=" +
                        ExtensionSafetyGuard.reason.ifEmpty {
                            ExtensionSafetyGuard.findKillSwitch(ctx)?.absolutePath ?: "(未知)"
                        },
                )
                return
            }
            // 装宿主 seam 默认实现 —— 必须排在**任何扩展 onLoad 之前**。
            //
            // 扩展在 onLoad 里就会通过 host.seam 取能力。晚装的话它拿到的是
            // HostSeams 的 fallback 分支（每次 new 一个），虽然能用，
            // 但扩展注册的替换实现不会生效（总线里还没有宿主那份，resolve 语义不一致）。
            //
            // 用 dirOf(ctx, "host") 当目录：宿主实现不属于任何扩展，
            // 给它一个独立目录，避免和真实扩展 id 撞车。
            runCatching {
                me.bmax.apatch.dsh.ext.seam.SeamRegistry.setFallbackContext(ctx)
                me.bmax.apatch.dsh.ext.seam.SeamRegistry.install(ctx, me.bmax.apatch.dsh.ext.seam.HostSeamProvider(ctx))
                // 「已引导过」的落盘实现：prefs 文件名是宿主细节，
                // 不该写进 :ext-api（那会把它固化成公共契约）。
                ExtensionBootPipeline.setBootstrappedRecorder {
                    ctx.getSharedPreferences("dsh_ext_state", Context.MODE_PRIVATE)
                        .edit().putBoolean("bootstrapped", true).apply()
                }
            }.onFailure {
                ExtLog.log("装宿主 seam 失败（扩展仍可走反射）：" + (it.message ?: it.javaClass.simpleName))
            }

            val records = all.filter { it.enabled && it.installed }
            if (records.isEmpty()) {
                ExtLog.info("没有启用的扩展")
                ExtensionBootPipeline.markBootstrapped()
                return
            }
            for (rec in records) {
                val ext = ExtensionLoader.boot(ctx, rec) ?: continue
                loaded[rec.id] = ext
                // 广播"这个扩展被启用了"。
                // 放在 boot 成功之后而不是循环开头：加载失败的扩展没有"启用"可言，
                // 提前发会让订阅者以为它在跑。
                me.bmax.apatch.dsh.ext.seam.HostEvents.extensionEnabled(rec.id)
            }
            ExtensionBootPipeline.markBootstrapped()
            // 写快照：此后 loadedIds 再怎么变，这份"启动时到底跑了谁"都不动。
            bootLoadedIds = loaded.keys.toSet()
            ExtLog.info("已加载 " + loaded.size + " 个扩展")
            // 运行时如果已经装好，立刻通知一次：扩展靠这个时机往容器里装命令。
            // 没装好就等 install 完成时的那次通知（见 notifyContainerReady）。
            notifyContainerReady(ctx)
            // 启动管线第一段就在此时跑（APP_CREATE 阶段）
            ExtensionBootPipeline.run(ExtensionBootPipeline.Stage.APP_CREATE)
        }.onFailure {
            ExtLog.log("bootstrap 异常（已忽略）：" + (it.message ?: it.javaClass.simpleName))
        }
    }

    /**
     * 通知所有已加载的扩展「容器就绪了」。
     *
     * 两个调用点：启动时运行时已就绪、以及运行时安装/重装完成之后。
     * 幂等由扩展自己保证（见 [DshExtension.onContainerReady] 的约定）——
     * 宿主不做去重，因为"重装运行时"本来就该让扩展重新装一遍命令。
     */
    fun notifyContainerReady(ctx: Context) {
        if (!me.bmax.apatch.dsh.DshEnv.isRuntimeInstalled(ctx)) return
        // 先广播事件，再逐个回调扩展。
        //
        // 顺序：事件是"发生了"的通知（订阅者可能不止扩展），回调是"轮到你了"。
        // 广播在前，订阅者就能在扩展自己的 onContainerReady 之前先知道容器已就绪。
        me.bmax.apatch.dsh.ext.seam.HostEvents.containerReady(
            me.bmax.apatch.dsh.DshEnv.rootfs(ctx).absolutePath,
        )
        for ((id, ext) in loaded) {
            runCatching {
                ext.onContainerReady(ExtensionHostImpl(id, ctx.applicationContext, capsOf(ctx, id)))
            }.onFailure {
                ExtLog.log("[" + id + "] onContainerReady 抛异常（已忽略）：" + it.message)
            }
        }
    }

    /** 取某个扩展声明的能力（重装 host 时要用）。 */
    private fun capsOf(ctx: Context, id: String): List<String> =
        runCatching {
            ExtensionLayout.manifestOf(ctx, id).takeIf { it.isFile }
                ?.readText(Charsets.UTF_8)
                ?.let { ExtensionManifest.parse(it)?.declaredCaps }
                ?: emptyList()
        }.getOrDefault(emptyList())

    /**
     * 本次进程**真的加载过**它吗（决定卸载要不要提示重启）。
     *
     * 必须在 [unload] **之前**调用：unload 会把它从 [loaded] 里摘掉，之后再问就永远是 false。
     *
     * 判据是 [bootLoadedIds]（运行期没有热加载，加载只发生在 bootstrap），
     * 再并上活的 [loadedIds] 兜住将来可能出现的运行期加载。
     */
    fun wasLoadedInSession(id: String): Boolean = id in bootLoadedIds || id in loadedIds

    /** 卸载单个扩展（停用/移除时先调它，再改注册表）。 */
    fun unload(ctx: Context, id: String) {
        runCatching {
            loaded.remove(id)?.let { ext ->
                runCatching { ext.onUnload() }.onFailure {
                    ExtLog.log("[" + id + "] onUnload 抛异常（已忽略）")
                }
            }
            ExtensionServiceRegistry.unregisterAll(id)
            ExtensionHookRegistry.unregisterAll(id)
            ExtensionUiRegistry.unregisterAll(id)
            ExtensionBootPipeline.unregisterAll(id)
            // 摘掉这个扩展挂的全局悬浮窗。
            // 不摘的话，扩展卸载后窗口还留在屏幕上，而它已经没有任何代码在跑 ——
            // 用户点它、拖它都没有反应，只能重启手机。这类"僵尸悬浮窗"是最难解释的故障。
            me.bmax.apatch.dsh.ext.seam.GlobalOverlayHost.hideAllOf(id)
            // 容器命令按落盘的归属标记收回：进程可能重启过，内存里没有记录，
            // 只有标记文件能告诉宿主"这些命令是它装的"。
            AppExtensionContainer.removeAllOf(ctx, id)
            me.bmax.apatch.dsh.ext.seam.HostEvents.extensionDisabled(id)
            ExtLog.info("已卸载：" + id)
        }
    }

    /** 卸载全部（安全模式 / 用户一键禁用时用）。 */
    fun unloadAll(ctx: Context) {
        for (id in loaded.keys.toList()) unload(ctx, id)
        ExtensionServiceRegistry.clearAll()
        ExtensionHookRegistry.clearAll()
        ExtensionUiRegistry.clearAll()
        ExtensionBootPipeline.clearAll()
    }

    /**
     * 用户点了「禁用全部扩展并重启」/ 崩溃页自救按钮。
     *
     * 先落标志文件（保证下次冷启动仍然安全），再卸载内存里的全部扩展。
     */
    fun disableAllAndLatch(ctx: Context, why: String) {
        runCatching {
            ExtensionSafetyGuard.latch(ctx, why, writeMarker = true)
            unloadAll(ctx)
        }
    }

    /** 重新启用：清掉标志文件，等下次冷启动重新加载（运行期不做热加载 —— 会引入状态不一致）。 */
    fun reEnable(ctx: Context) {
        ExtensionSafetyGuard.clearSafeMode(ctx)
        ExtLog.info("已允许扩展，重启 App 后生效")
    }
}

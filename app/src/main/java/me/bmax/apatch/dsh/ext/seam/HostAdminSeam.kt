package me.bmax.apatch.dsh.ext.seam

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.bmax.apatch.dsh.ext.ExtensionEngine
import me.bmax.apatch.dsh.ext.ExtensionMarket
import me.bmax.apatch.dsh.ext.ExtensionRecord
import me.bmax.apatch.dsh.DshPluginRepo
import me.bmax.apatch.dsh.ext.ExtensionRegistry
import me.bmax.apatch.dsh.userscripts.Userscripts
import me.bmax.apatch.ui.AppRestart

/**
 * 宿主对 [AdminSeam] 的实现：把「扩展自实现管理页」要的能力接到宿主已有的实现上。
 *
 * ## 这个类的全部价值在于**不重复实现判据**
 *
 * 极简壳要自己画管理页，最容易走错的一步是「在扩展里再算一遍」——
 * 比如自己读 prefs 判断启用状态、自己比对 `bootLoadedIds` 判断要不要重启。
 * 那样必然和宿主页面打架：两边对同一个扩展给出不同结论，用户不知道该信谁。
 *
 * 所以这里每个方法都直接调宿主**已经在用的**那套：
 * - 启停判据 → [ExtensionEngine.needsRestart]（3.4.0 修过两处反转的状态机）
 * - 更新检查 → [ExtensionMarket.checkUpdates]（镜像回退 + SHA-256）
 * - 安装/卸载 → [ExtensionRegistry]
 * - 重启 → [AppRestart]（与扩展页的「重启应用」同一条路）
 *
 * ## 为什么 admin 可空而这里不返回 null
 *
 * [SeamProvider.admin] 声明为可空，是为了让「宿主还没拿到 Context」时扩展能降级。
 * 而 [HostSeamProvider] 在构造时就已经有 Context，所以这里永远给实例。
 */
internal class HostAdminSeam(private val ctx: Context) : AdminSeam {

    private val app: Context get() = ctx.applicationContext

    // ── 扩展 ──

    override suspend fun listExtensions(): List<ExtAdminItem> = withContext(Dispatchers.IO) {
        val records = runCatching { ExtensionRegistry.listInstalled(app) }.getOrDefault(emptyList())
        records.map { it.toAdminItem() }.sortedBy { it.name.lowercase() }
    }

    /**
     * 把一个 [ExtensionRecord] 转成扩展看得见的形状。
     *
     * `needsRestart` 用 [ExtensionEngine.needsRestart] 算，**不在这里复刻判据**：
     * 那个函数是 3.4.0 修过两处反转之后的版本，复刻一遍就会重新引入 bug。
     *
     * 入参传的是**当前** enabled：问的是「按现在的状态，要不要重启才生效」。
     * 这正是管理页卡片上「待重启」标签要的答案。
     */
    private fun ExtensionRecord.toAdminItem(): ExtAdminItem = ExtAdminItem(
        id = id,
        name = manifest.name,
        version = manifest.version,
        description = manifest.description,
        installed = installed,
        enabled = enabled,
        loaded = ExtensionEngine.wasLoadedInSession(id),
        needsRestart = ExtensionEngine.needsRestart(id, enabled),
        declaredCaps = manifest.declaredCaps,
        hasCode = manifest.hasCode,
    )

    override suspend fun setExtensionEnabled(id: String, enabled: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            // 顺序不能反：先落 prefs，再算「要不要重启」。
            // 反过来的话算的是**改之前**的状态，于是刚装未加载的扩展会被误报「需重启」——
            // 因为那时 bootLoadedIds 里没有它，而 enabled 还是旧值 false，两者相等 → 判「不用重启」。
            ExtensionRegistry.setEnabled(app, id, enabled)
            ExtensionEngine.needsRestart(id, enabled)
        }

    override suspend fun uninstallExtension(id: String): Boolean = withContext(Dispatchers.IO) {
        // 目录不存在时 remove 返回 false。那不是失败，只是没什么可卸的 ——
        // 所以这里原样透传 false，而不是抛异常。
        runCatching { ExtensionRegistry.remove(app, id) }.getOrDefault(false)
    }

    override suspend fun checkExtensionUpdates(): Map<String, String> = withContext(Dispatchers.IO) {
        // 失败就抛：网络问题必须让用户知道，不能当成「都是最新」。
        // 那会让用户以为扩展生态停更了，而实际是自己网络不通。
        val report = ExtensionMarket.checkUpdates(app).getOrThrow()
        report.updates.associate { it.entry.id to it.entry.version }
    }

    override suspend fun installExtension(id: String): String = withContext(Dispatchers.IO) {
        // 从已知目录里找这一条。目录为空（没检查过更新）时先拉一次 ——
        // 否则用户点「更新」会得到一个「目录里没有这个扩展」的莫名错误。
        val entries = ExtensionMarket.lastIndex().ifEmpty {
            ExtensionMarket.fetchIndex().getOrThrow()
        }
        val entry = entries.firstOrNull { it.id == id }
            ?: throw IllegalStateException(
                "扩展目录里没有 " + id + "：可能是索引还没拉到，或该扩展已从市场下架",
            )
        ExtensionMarket.install(app, entry).getOrThrow().version
    }

    override fun restartApp() {
        // 与扩展页的「重启应用」走同一条路：NEW_TASK | CLEAR_TASK 重建 + exitProcess(0)。
        // 扩展侧拿不到 Activity，所以必须由宿主代劳。
        AppRestart.restart(app)
    }

    // ── 用户脚本 ──

    override suspend fun listScripts(): List<ScriptAdminItem> = withContext(Dispatchers.IO) {
        runCatching {
            Userscripts.list(app).map { s ->
                ScriptAdminItem(
                    id = s.id,
                    title = s.title,
                    version = s.version,
                    runAt = s.runAt,
                    enabled = s.enabled,
                    source = s.source,
                    matches = s.matches,
                )
            }
        }.getOrDefault(emptyList())
    }

    override suspend fun setScriptEnabled(id: String, enabled: Boolean) {
        withContext(Dispatchers.IO) { Userscripts.setEnabled(app, id, enabled) }
    }

    override suspend fun uninstallScript(id: String) {
        withContext(Dispatchers.IO) { Userscripts.remove(app, id) }
    }

    override suspend fun updateScript(id: String): ScriptUpdateResult = withContext(Dispatchers.IO) {
        // 原样映射 Userscripts 的枚举：那边已经是「三种失败分开」的形状，
        // 这里不要合并成布尔再让扩展去猜。
        when (Userscripts.update(app, id)) {
            Userscripts.UpdateOutcome.NO_SOURCE -> ScriptUpdateResult.NO_SOURCE
            Userscripts.UpdateOutcome.FETCH_FAILED -> ScriptUpdateResult.FETCH_FAILED
            Userscripts.UpdateOutcome.UP_TO_DATE -> ScriptUpdateResult.UP_TO_DATE
            Userscripts.UpdateOutcome.UPDATED -> ScriptUpdateResult.UPDATED
        }
    }

    // ── 容器内插件 ──

    override suspend fun listPlugins(): List<PluginAdminItem> = withContext(Dispatchers.IO) {
        // 容器内插件由 dsh 自己管理（pnpm），宿主只读它落下来的清单。
        // 拿不到就返回空表：管理页显示「暂无插件」比崩掉好。
        runCatching {
            DshPluginRepo.listInstalled().map { p ->
                PluginAdminItem(
                    // id 而不是 pkg 做 key：目录里没登记 npm 的条目 pkg 为空（1284/2495 条如此），
                    // 用 pkg 当 key 会让一半条目撞成空字符串。
                    name = p.id,
                    version = p.installedVersion.ifEmpty { p.version },
                    // 「声明了才会被 dsh 加载」—— 这就是 DshPlugin.enabled 的含义
                    // （包名在 profile package.json 的 dsh.profile.bundles 里）。
                    declared = p.enabled,
                    weeklyDownloads = p.downloads.takeIf { it >= 0 },
                    stars = p.stars.takeIf { it >= 0 },
                    latestVersion = p.version.takeIf { it.isNotEmpty() && it != p.installedVersion },
                )
            }
        }.getOrDefault(emptyList())
    }

    override suspend fun installPlugin(name: String, version: String?): String =
        withContext(Dispatchers.IO) {
            // 装的是**目录里的**那一条（要它的 installSpec），不是凭名字拼包名 ——
            // 目录里没登记 npm 的条目 installSpec 是 github:owner/name，
            // 凭名字拼会装错东西。
            val spec = DshPluginRepo.listInstalled()
                .firstOrNull { it.id == name }
                ?.installSpec
                .orEmpty()
            if (spec.isBlank()) {
                throw IllegalStateException(
                    "插件 " + name + " 没有可用的安装规格（installSpec 为空），无法安装",
                )
            }
            DshPluginRepo.install(spec, version.orEmpty()).trim()
        }

    override suspend fun uninstallPlugin(name: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            DshPluginRepo.uninstall(name)
            true
        }.getOrDefault(false)
    }
    // ── 设置 ──

    override val settings: SettingsSeam = HostSettingsSeam(ctx)
}
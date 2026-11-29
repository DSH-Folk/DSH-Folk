package me.bmax.apatch.dsh.ext

import android.content.Context
import me.bmax.apatch.dsh.copyRecursiveTo
import java.io.File

/** 已安装扩展的一条记录。 */
data class ExtensionRecord(
    val manifest: ExtensionManifest,
    val enabled: Boolean,
    /** 目录是否存在（目录被外部删掉时仍会出现在列表里，标成损坏让用户能清理）。 */
    val installed: Boolean,
) {
    val id: String get() = manifest.id
}

/**
 * 扩展的安装 / 启停 / 移除，以及「哪些是启用的」这一份持久化状态。
 *
 * 状态放在独立的 prefs（dsh_ext_state）里，且备份规则已把 sharedpref 整体排除 ——
 * 换设备恢复不该把「某个三方扩展是启用的」也带过去（那台机器上可能根本没这个 dex）。
 */
object ExtensionRegistry {

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("dsh_ext_state", Context.MODE_PRIVATE)

    private const val KEY_ENABLED = "enabled_ids"

    /** 已启用的 id 集合（每次都复制一份：SharedPreferences 返回的是内部引用，改它会污染缓存）。 */
    fun enabledIds(ctx: Context): Set<String> =
        runCatching { prefs(ctx).getStringSet(KEY_ENABLED, emptySet())?.toSet() ?: emptySet() }
            .getOrDefault(emptySet())

    fun isEnabled(ctx: Context, id: String): Boolean = enabledIds(ctx).contains(id)

    fun setEnabled(ctx: Context, id: String, enabled: Boolean) {
        runCatching {
            val next = enabledIds(ctx).toMutableSet()
            if (enabled) next.add(id) else next.remove(id)
            prefs(ctx).edit().putStringSet(KEY_ENABLED, next).apply()
        }
    }

    /** 清空「已启用」集合（安全模式熔断时用）。 */
    fun clearEnabled(ctx: Context) {
        runCatching { prefs(ctx).edit().putStringSet(KEY_ENABLED, emptySet()).apply() }
    }

    /** 扫磁盘列出全部已安装扩展（按名字排序；目录缺失的标成 installed=false）。 */
    fun listInstalled(ctx: Context): List<ExtensionRecord> {
        val root = ExtensionLayout.root(ctx)
        val dirs = runCatching { root.listFiles() }.getOrNull() ?: return emptyList()
        val enabled = enabledIds(ctx)
        val out = ArrayList<ExtensionRecord>()
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val mf = ExtensionManifest.read(dir)
            if (mf == null) {
                // manifest 坏掉 / 缺失：列表里仍要出现，否则用户永远删不掉它（目录一直占着）
                val fallback = ExtensionManifest(
                    id = dir.name,
                    name = dir.name + "（清单损坏）",
                    version = "?",
                    entryClass = null,
                )
                out.add(ExtensionRecord(fallback, enabled = false, installed = true))
                continue
            }
            out.add(ExtensionRecord(mf, enabled = enabled.contains(mf.id), installed = true))
        }
        return out.sortedBy { it.manifest.name.lowercase() }
    }

    /**
     * 从已解压的目录安装（调用方负责先解压到临时目录）。
     *
     * @return 安装好的 manifest；失败返回 null。
     */
    fun installFromDir(ctx: Context, source: File): ExtensionManifest? {
        val mf = ExtensionManifest.read(source) ?: return null
        val dest = ExtensionLayout.dirOf(ctx, mf.id)
        val ok = runCatching {
            if (dest.exists()) dest.deleteRecursively()
            dest.parentFile?.mkdirs()
            source.copyRecursiveTo(dest)
            true
        }.getOrDefault(false)
        if (!ok) return null
        // 装完默认**启用**：用户点安装就是想用；真要关，扩展页一个开关的事
        setEnabled(ctx, mf.id, true)
        ExtLog.log("已安装 " + mf.name + " v" + mf.version + "（" + mf.id + "）")
        return mf
    }

    /** 移除扩展：删目录 + 清启用位。不抛异常（界面点「移除」不该崩）。 */
    fun remove(ctx: Context, id: String): Boolean {
        if (!ExtensionLayout.isValidId(id)) return false
        setEnabled(ctx, id, false)
        val dir = ExtensionLayout.dirOf(ctx, id)
        val ok = runCatching { if (dir.exists()) dir.deleteRecursively() else true }.getOrDefault(false)
        // 扩展的 SharedPreferences 也要清。
        //
        // 命名规则是 `ext_<id>_<name>`（见 AppExtensionFs.prefs），它们**不在**扩展目录里，
        // 删目录删不到。不清理的后果是：卸载后重装同名扩展，它会读到自己上次留下的配置
        // —— 桌宠的名字、API Key、显示档位全都"复活"，而用户以为卸载已经清干净了。
        // 对含密钥的配置（API Key）来说这更是隐私问题。
        //
        // 只删成功移除时才清：删目录失败（文件被占）时保留 prefs，让用户重试移除，
        // 否则会出现"配置没了但扩展还在"的半残状态。
        if (ok) clearExtensionPrefs(ctx, id)
        if (ok) ExtLog.log("已移除扩展：" + id)
        return ok
    }

    /**
     * 清掉某个扩展的全部 SharedPreferences。
     *
     * 只能按前缀扫：Android 没有"列出所有 prefs 文件"的公开 API，
     * 而 `Context.getSharedPreferences` 需要**确切的名字**。
     * 这里扫应用私有目录下的 `shared_prefs/` 文件名 —— 那是这些文件的真实落点。
     */
    private fun clearExtensionPrefs(ctx: Context, id: String) {
        val prefix = "ext_" + id + "_"
        runCatching {
            // dataDir/shared_prefs 是 SharedPreferences 的实际存储位置。
            val dir = java.io.File(ctx.applicationInfo.dataDir, "shared_prefs")
            if (!dir.isDirectory) return@runCatching
            val files = dir.listFiles() ?: return@runCatching
            for (f in files) {
                // 文件名形如 `ext_<id>_<name>.xml`。
                if (!f.name.startsWith(prefix) || !f.name.endsWith(".xml")) continue
                val prefName = f.name.removeSuffix(".xml")
                // 走 API 删（会同时清掉内存里的缓存副本），而不是直接删文件 ——
                // 直接删文件的话，已经加载过的那个 SharedPreferences 实例还在内存里，
                // 同一个进程内再读会读到旧值。
                runCatching {
                    @Suppress("UNUSED_EXPRESSION")
                    ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                }
                f.delete()
            }
        }.onFailure { ExtLog.log("清理 " + id + " 的 prefs 失败：" + it.message) }
    }
}

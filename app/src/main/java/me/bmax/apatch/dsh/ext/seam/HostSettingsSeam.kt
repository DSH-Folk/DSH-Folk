package me.bmax.apatch.dsh.ext.seam

import android.content.Context
import me.bmax.apatch.dsh.DshEnv
import me.bmax.apatch.dsh.DshSource

/**
 * 宿主对 [SettingsSeam] 的实现：把 [SettingsKeys] 的键映射到宿主真实的 prefs 键。
 *
 * ## 为什么要这层映射而不是让扩展直接读 prefs
 *
 * 因为**有些设置项不只是存个值**。比如 `browserMode` 的读写要走
 * [DshEnv.setBrowserMode] —— 它将来可能带副作用（通知监听者、重建 Activity）。
 * 扩展绕过它直接写 prefs，值是对了，但副作用没发生，表现为「设置改了但不生效」。
 *
 * 所以这里分两类：
 * - **有专用存取函数的**（browserMode / webviewDebug）→ 走函数
 * - **纯值存储的** → 直接读 prefs
 *
 * ## 键名映射集中在这一处
 *
 * 扩展只认 [SettingsKeys] 的常量，宿主改内部键名时只改这个文件。
 */
internal class HostSettingsSeam(private val ctx: Context) : SettingsSeam {

    private val app: Context get() = ctx.applicationContext
    private val prefs get() = app.getSharedPreferences(DshEnv.PREF, Context.MODE_PRIVATE)

    /** 契约键 → prefs 键。没登记的键返回 null（[get] 会因此返回 null）。 */
    private fun prefKeyOf(key: String): String? = when (key) {
        SettingsKeys.PORT -> DshEnv.KEY_PORT
        SettingsKeys.RUNTIME_VERSION -> DshEnv.KEY_RUNTIME_VERSION
        SettingsKeys.AUTOSTART -> KEY_AUTOSTART
        SettingsKeys.THEME_MODE -> KEY_THEME_MODE
        SettingsKeys.DYNAMIC_COLOR -> KEY_DYNAMIC_COLOR
        SettingsKeys.MIRRORS -> DshEnv.KEY_RACE_MIRRORS
        else -> null
    }

    override fun get(key: String): Any? = when (key) {
        // browserMode 有专用读取函数，走它而不是直读 prefs：
        // 它的判据是「用户开了 || 有扩展要求浏览器模式」，比 prefs 里那个布尔值复杂。
        SettingsKeys.BROWSER_MODE -> DshEnv.browserMode(app)
        // 只读：它由「有已启用扩展声明 host:webview-debug」推导，不是用户开关。
        // 直接写 prefs 会和 ExtensionCaps 打架（用户改了开关，下次能力重算又被覆盖）。
        SettingsKeys.WEBVIEW_DEBUG -> DshEnv.webviewDebug(app)
        // 镜像勾选走 DshSource：它做了「老设置迁移」和「过滤已下线线路」，
        // 自己读 prefs 会绕过这两件事，表现为用户升级后勾选被无声重置。
        SettingsKeys.MIRRORS -> DshSource.enabledMirrors()
        else -> {
            val k = prefKeyOf(key) ?: return null
            // 类型由键决定，所以这里要按类型读。用 all 里查一次，避免 guess 错类型抛
            // ClassCastException（SharedPreferences 的类型不匹配会直接抛）。
            prefs.all[k]
        }
    }

    override fun set(key: String, value: Any?) {
        when (key) {
            SettingsKeys.MIRRORS -> {
                @Suppress("UNCHECKED_CAST")
                val ids = (value as? Set<String>)
                    ?: throw IllegalArgumentException("mirrors 需要 Set<String>，收到 " + typeName(value))
                DshSource.setEnabledMirrors(ids)
            }
            SettingsKeys.WEBVIEW_DEBUG ->
                throw IllegalArgumentException(
                    "webviewDebug 是只读推导值（由已启用扩展的 host:webview-debug 声明决定），" +
                        "不能直接写。请通过扩展能力授权流程改变它。",
                )
            SettingsKeys.BROWSER_MODE -> {
                val on = value as? Boolean
                    ?: throw IllegalArgumentException("browserMode 需要 Boolean，收到 " + typeName(value))
                DshEnv.setBrowserMode(app, on)
            }
            else -> {
                val k = prefKeyOf(key)
                    ?: throw IllegalArgumentException("未知设置键：" + key + "（见 SettingsKeys）")
                val e = prefs.edit()
                when (value) {
                    null -> e.remove(k)
                    is Boolean -> e.putBoolean(k, value)
                    is Int -> e.putInt(k, value)
                    is String -> e.putString(k, value)
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        e.putStringSet(k, value.filterIsInstance<String>().toSet())
                    }
                    else -> throw IllegalArgumentException(
                        "设置 " + key + " 不支持类型 " + typeName(value) +
                            "（只支持 Boolean / Int / String / Set<String>）",
                    )
                }
                e.apply()
            }
        }
    }

    override fun typeOf(key: String): SettingsType? = when (key) {
        SettingsKeys.BROWSER_MODE, SettingsKeys.AUTOSTART, SettingsKeys.DYNAMIC_COLOR ->
            SettingsType.BOOLEAN
        SettingsKeys.PORT, SettingsKeys.THEME_MODE -> SettingsType.INT
        SettingsKeys.RUNTIME_VERSION -> SettingsType.STRING
        // 镜像是集合，不是单个字符串 —— 宿主那边存的是「启用哪些线路」的 JSON 数组。
        SettingsKeys.MIRRORS -> SettingsType.STRING_SET
        else -> null
    }

    private fun typeName(v: Any?): String = if (v == null) "null" else v::class.java.simpleName

    private companion object {
        // 这些在 DshEnv 里没有公开常量，键名以设置页实际写入的为准。
        // 写在这里而不是抄进契约，是因为它们属于宿主内部实现细节。
        const val KEY_AUTOSTART = "dsh_autostart"
        const val KEY_THEME_MODE = "theme_mode"
        // 宿主真实键（app/src/main/java/me/bmax/apatch/ui/theme/Theme.kt）。
        // 我原来写的是 "dynamic_color"，全仓不存在 —— 写进一个没人读的键，
        // 表现为「扩展里改了取色开关，主题毫无变化，且不报错」。
        const val KEY_DYNAMIC_COLOR = "use_system_color_theme"
    }
}
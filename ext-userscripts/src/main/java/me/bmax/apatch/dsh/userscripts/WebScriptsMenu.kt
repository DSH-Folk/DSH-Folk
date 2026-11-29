package me.bmax.apatch.dsh.userscripts

import org.json.JSONArray
import org.json.JSONObject

/**
 * `GM_registerMenuCommand` / `GM_unregisterMenuCommand` 的 JS 侧实现生成器。
 *
 * ## 为什么单独一个文件、而不是塞进 prelude 字符串
 *
 * prelude 是 `Userscripts.kt` 里一个巨大的字符串模板（[Userscripts] 的 `userscriptPrelude`），
 * 每加一段就要动那个文件。菜单这块逻辑最重（注册表、去重、跨页面存活判断、桥上报），
 * 塞进去会让那个模板更难读，也没法单独测。
 *
 * 这里只负责**生成一段 JS**，由 prelude 用一行引用：
 *
 * ```kotlin
 * ${WebScriptsMenu.code(has("GM_registerMenuCommand"), id)}
 * ```
 *
 * 于是这段逻辑可以脱离 WebView 单独跑测试（`tools/check-userscripts-menu.js` 真的
 * `node --check` 它、并调用它验证行为）。
 *
 * ## 两个硬约束（对接方 `blob()` 的模板要求）
 *
 * 1. **生成的 JS 里绝不能出现 Kotlin 模板起始符**（美元符号紧跟左花括号）。
 *    这段字符串会被直接嵌进 `blob()` 的 raw string `${...}` 里，出现那个序列会被 Kotlin
 *    当成嵌套模板求值 —— 编译期报「unresolved reference」或更糟：静默替换成别的值。
 *    本文件的 JS **一处都没用模板字符串**，全部走字符串拼接；`tools/check-userscripts-menu.js`
 *    会反向断言这一点（剥注释后仍不得出现）。
 * 2. **`granted == false` 时返回空串**（不是返回一段「不挂载」的桩代码）。
 *    语义靠「prelude 里根本没有这个函数」来实现 —— 与油猴一致：未 `@grant` 时
 *    `typeof GM_registerMenuCommand === "undefined"`。返回桩代码会让特性探测误判为可用，
 *    脚本据此走一条本该走不到的分支。
 *
 * ## 语义：菜单项属于「页面」，不属于「宿主」
 *
 * `GM_registerMenuCommand(caption, fn)` 的 `fn` 是**页面里的函数对象**。宿主的管理页在
 * 另一个 Activity/WebView，它根本拿不到那个函数。所以只有一条路：
 *
 * 1. 页面把「有哪几条菜单」上报给宿主（`DshFolkMenu.register`）—— 只为**显示**；
 * 2. 用户在管理页点了某条 → 宿主回到**那个页面**去触发 → 页面执行 `fn`。
 *
 * 由此推出两个必须写清的边界：
 *
 * - **页面不在，菜单就点不了**。这不是缺陷，是语义决定的。宿主必须**明确禁用**该菜单项
 *   并说明原因，而不是让用户点了没反应 —— 静默失败是这套系统里最贵的错误。
 * - **同一脚本可能在多个标签里各注册一份**。菜单 id 由脚本 id + 序号组成，宿主按
 *   `(scriptId, id)` 去重，显示一条，触发时发给「最近活跃的那个匹配页面」。
 */
object WebScriptsMenu {

    /** 宿主侧收到的一条菜单项。 */
    data class MenuCommand(
        /** 脚本 id（与 `Userscripts` 里的一致）。 */
        val scriptId: String,
        /** 脚本内唯一：注册顺序编号。 */
        val id: String,
        /** 用户看到的文字（脚本给的 caption）。 */
        val caption: String,
    )

    /**
     * 生成菜单支持的 JS。
     *
     * @param granted 脚本是否 `@grant GM_registerMenuCommand`。
     *   **false 时返回空串**（与类 KDoc 的第 2 条约束一致）：不注入任何东西，于是
     *   `typeof GM_registerMenuCommand === "undefined"`，与油猴在未 grant 时的行为一致。
     *   给桩代码会让特性探测误判为可用，脚本据此走一条本该走不到的分支。
     * @param scriptId 脚本 id，用于宿主侧按脚本分组显示
     */
    fun code(granted: Boolean, scriptId: String): String {
        if (!granted) return ""
        return PRELUDE.replace("__SCRIPT_ID__", jsString(scriptId))
    }

    /**
     * 把字符串安全地嵌进 JS 单引号字面量。
     *
     * 脚本 id 是「标题 + 正文哈希」，可能含引号、反斜杠、换行（用户标题里什么都有）。
     * 不转义就会把生成的 JS 变成语法错 —— 而语法错的表现是**整个 prelude 挂掉**，
     * 所有脚本一起失效。
     */
    private fun jsString(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\u2028' -> sb.append("\\u2028")   // JS 里这两个也算换行，会破坏字面量
                '\u2029' -> sb.append("\\u2029")
                else -> if (c.code < 0x20) {
                    sb.append("\\u").append(String.format("%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        return sb.toString()
    }

    /**
     * 宿主侧解析桥上报的菜单列表。
     *
     * 容错优先：单条格式不对就跳过那一条，不让整个列表解析失败 ——
     * 菜单是辅助功能，为一条坏数据让全部菜单消失不值得。
     *
     * @return 解析出的条目；完全无法解析时返回空列表
     */
    fun parse(json: String?): List<MenuCommand> {
        if (json.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = ArrayList<MenuCommand>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val scriptId = o.optString("scriptId", "")
            val id = o.optString("id", "")
            val caption = o.optString("caption", "")
            if (scriptId.isBlank() || id.isBlank() || caption.isBlank()) continue
            out.add(MenuCommand(scriptId, id, caption))
        }
        return out
    }

    /** 序列化成桥可传的 JSON（宿主→页面不需要，但测试与落盘需要）。 */
    fun toJson(items: List<MenuCommand>): String {
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("scriptId", it.scriptId)
                    .put("id", it.id)
                    .put("caption", it.caption),
            )
        }
        return arr.toString()
    }

    /**
     * JS 片段。`__SCRIPT_ID__` 由 [code] 替换。
     *
     * ## 为什么要维护一个注册表而不是直接存函数
     *
     * 因为宿主需要「知道有哪几条」。只把函数放进闭包，页面自己能用，但管理页看不到。
     * 注册表同时承担两件事：给宿主上报清单、给回调按 id 找回函数。
     *
     * ## 为什么上报失败不能影响注册
     *
     * 桥在旧内核 / 桥未注入时可能不存在。那时脚本自己的菜单逻辑仍应工作（它至少能在
     * 页面内被 `GM_registerMenuCommand` 的返回值注销），只是管理页看不到。
     * 把上报包在 try 里，失败静默 —— 这是唯一可以静默的地方，因为用户在页面里的操作
     * 不受影响。
     */
    private val PRELUDE = """
  // ── GM_registerMenuCommand / GM_unregisterMenuCommand ────────────────
  //
  // 语义见 WebScriptsMenu 的 KDoc：菜单项属于页面，宿主只负责显示与转发触发。
  var __dshMenuSeq = 0;
  var __dshMenuTable = Object.create(null);
  var __dshMenuScript = '__SCRIPT_ID__';

  function __dshMenuReport(){
    try {
      if (!window.DshFolkMenu || typeof window.DshFolkMenu.set !== "function") return;
      var list = [];
      for (var k in __dshMenuTable) {
        if (!Object.prototype.hasOwnProperty.call(__dshMenuTable, k)) continue;
        list.push({ scriptId: __dshMenuScript, id: k, caption: __dshMenuTable[k].caption });
      }
      window.DshFolkMenu.set(JSON.stringify(list));
    } catch (e) { /* 桥不可用：页面内逻辑不受影响，管理页看不到而已 */ }
  }

  function GM_registerMenuCommand(caption, fn, accessKey){
    var id = "m" + (++__dshMenuSeq);
    __dshMenuTable[id] = { caption: String(caption == null ? "" : caption), fn: fn, accessKey: accessKey };
    __dshMenuReport();
    // 返回注销函数：Tampermonkey 从 4.5 起就是这么约定的，脚本会拿它去 unregister。
    return function(){ GM_unregisterMenuCommand(id); };
  }

  function GM_unregisterMenuCommand(id){
    if (id && __dshMenuTable[id]) { delete __dshMenuTable[id]; __dshMenuReport(); }
  }

  // 宿主回调入口：管理页点了某条 → 原生桥 → 这里 → 执行脚本注册的函数。
  // 找不到（页面已换、脚本已注销）就静默返回 false，由宿主那边负责提示。
  window.__dshMenuInvoke = function(id){
    try {
      var e = __dshMenuTable[id];
      if (!e || typeof e.fn !== "function") return false;
      e.fn();
      return true;
    } catch (err) {
      try { console.error("[userscript] menu command failed:", err); } catch (e2) {}
      return false;
    }
  };
""".trimIndent()
}
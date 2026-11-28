package me.bmax.apatch.dsh.workflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置样例与 DSL 文档必须与当前 schema 一致。
 *
 * ## 为什么需要这条测试
 *
 * 真实事故（2026-11）：`WorkflowSchema.SCHEMA_VERSION` 已经抬到 3，而
 * `DshRuntimeScripts` 里的三份样例、`WORKFLOW_DSL_DOC`、以及容器里那份
 * `dsh-folk-workflow.mjs` 的 FORMAT 全都还写着 `schemaVersion: 1`。
 *
 * 后果不是崩溃，而是**照着文档做一定失败**：
 *  - 用户按 `dsh-workflow sample minimal` 建流程 → 校验器判「旧格式，已失效」；
 *  - 容器里的 AI 按 FORMAT 生成定义 → 同样被拒；
 *  - 而错误信息说"版本不对"，看起来像用户填错了字段，不像我们的文档过期了。
 *
 * 这类漂移**不会自己暴露**：文档和样例不会被编译器检查，也没有别的测试读它们。
 * 唯一的防线就是这条：把样例真的喂给校验器，红了就说明有人改了 schema 却没改文档。
 *
 * ## 为什么需要 org.json 的真实实现
 *
 * `WorkflowModels` 的解析全靠 `org.json.JSONObject`，而它是 **Android SDK 内置**的 ——
 * 在 JVM 单测里只有空桩，所有方法返回 null/0。不补依赖的话，
 * `definitionFromJson` 一律返回 null，测试报"样例解析失败"，
 * 而样例本身完全合法。`build.gradle.kts` 里的 `testImplementation(libs.json)`
 * 就是为此加的：**删了它这条测试会以误导性的方式失败**。
 *
 * ## 为什么断言在 ext-workflow 而不是 :app
 *
 * 样例字符串在 `:app` 的 `DshRuntimeScripts` 里，而 `:app` 没有 JVM 单测基础设施
 * （它是 Android 应用模块，跑单测要 Robolectric）。这里改用**源码级**断言：
 * 直接读那份 Kotlin 源文件，把每份样例的 JSON 抠出来再校验。
 *
 * 代价是依赖文件路径与样例的写法，所以路径解析失败时要**明确报错**，
 * 不能静默跳过 —— 静默跳过等于这条测试不存在。
 */
class WorkflowSamplesVersionTest {

    /**
     * 读出 `DshRuntimeScripts.kt` 里的全部样例。
     *
     * 样例在源码里的形状是：
     * ```
     *     "minimal" to """/n        { "schemaVersion": 3, ... }
     *     """.trimIndent(),
     * ```
     * 用正则抠出每一对「名字 → JSON 文本」。
     */
    private fun readSamples(): Map<String, String> {
        val src = findRuntimeScripts()
        val re = Regex(
            "\"([a-z0-9-]+)\" to \"\"\"([\\s\\S]*?)\"\"\"",
            RegexOption.IGNORE_CASE,
        )
        val out = LinkedHashMap<String, String>()
        for (m in re.findAll(src)) {
            val name = m.groupValues[1]
            val body = m.groupValues[2]
            // 只收看起来像流程定义的块（含 schemaVersion），避免误抓别的多行字符串
            if (body.contains("schemaVersion") && body.contains("\"nodes\"")) {
                // 源码里那个 D 占位（美元符加花括号包住 D）是 Kotlin 字符串模板拼接，
                // 直接拿源码文本去 JSON.parse 会炸（它不是合法 JSON 转义），而这份测试读的
                // 正是源码，所以必须在这里还原。
                //
                // 运行期真实值是单个美元符。样例为什么这么写：Kotlin raw string 里
                // 遇到美元符紧跟花括号就会当成模板求值，想写字面量只能把美元符单独拼进去。
                // 下面这行也必须用拼接，直接写会被当成模板求值。
                out[name] = body.trim().replace("$" + "{D}", "$")
            }
        }
        // 空结果必须立刻炸，而且要说清是"抠取失效"而不是"样例没了"。
        //
        // 真机上踩过：正则少写一个引号，一份都匹配不到，于是所有断言都在空集合上
        // 空转 —— "数量等于 4" 失败、"v3-wiring 存在" 失败，看起来像样例被删了，
        // 实际是这条测试自己坏了。断言信息把人引向了错误的方向。
        if (out.isEmpty()) {
            throw AssertionError(
                "一份样例都没抠到 —— 是这里的正则失效了，不是样例没了。" +
                    "样例在源码里的形状是：\"name\" to \"\"\"...\"\"\"，" +
                    "改过样例写法就要同步改这条正则。",
            )
        }
        return out
    }

    /** 找到 `DshRuntimeScripts.kt`。找不到就抛 —— 静默跳过会让这条测试形同虚设。 */
    private fun findRuntimeScripts(): String {
        val rel = "app/src/main/java/me/bmax/apatch/dsh/DshRuntimeScripts.kt"
        // 测试的工作目录是模块目录（ext-workflow/），要往上找到仓库根
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            val f = java.io.File(dir, rel)
            if (f.isFile) return f.readText()
            dir = dir.parentFile
        }
        throw AssertionError(
            "找不到 $rel（从 " + java.io.File(".").absolutePath + " 往上都没找到）。" +
                "如果文件搬了家，请同步更新这条测试的路径 —— 不要改成跳过。",
        )
    }

    @Test
    fun `内置样例都还在`() {
        val samples = readSamples()
        // 数量与名字都盯住：数量不对说明抠取正则失效了（而不是"样例变少了"），
        // 名字不对说明有人删了样例却没同步这条测试。
        assertTrue(
            "只读到 " + samples.size + " 份样例，实际应有 4 份：" + samples.keys,
            samples.size == 4,
        )
        for (name in listOf("minimal", "dsh-ready", "variables", "v3-wiring")) {
            assertTrue("缺少样例 $name", samples.containsKey(name))
        }
    }

    @Test
    fun `v3 接线样例演示了 compute 与数据边`() {
        // 前三份样例是 v1 时代就有的形状（只有 flow 边、只有 shell/dsh/notify）。
        // 光看它们学不到 v3 的两件新事：纯计算动作、以及数据边怎么把值喂给下游。
        // 这条测试盯着那份专门演示用的样例，防止它被"顺手简化"成普通流程。
        val samples = readSamples()
        val wiring = samples["v3-wiring"] ?: throw AssertionError("缺 v3-wiring 样例")
        val def = definitionFromJson(wiring) ?: throw AssertionError("v3-wiring 解析失败")

        val hasCompute = def.nodes.any { it.config["action"] == "compute" }
        assertTrue("v3-wiring 里没有 compute 动作节点", hasCompute)

        val dataEdges = def.edges.filter { it.kind == WorkflowEdgeKind.DATA }
        assertTrue("v3-wiring 里没有数据边（kind=data）", dataEdges.isNotEmpty())
        // 数据边必须两端都填了针脚，否则它只是条画错的线
        for (e in dataEdges) {
            assertTrue("数据边 " + e.from + "->" + e.to + " 缺 fromPin", e.fromPin.isNotEmpty())
            assertTrue("数据边 " + e.from + "->" + e.to + " 缺 toPin", e.toPin.isNotEmpty())
        }
    }

    @Test
    fun `每份样例都能解析成定义`() {
        for ((name, json) in readSamples()) {
            val def = definitionFromJson(json)
            assertNotNull("样例 $name 解析失败（JSON 结构不合法）", def)
        }
    }

    @Test
    fun `每份样例的 schemaVersion 都是当前版本`() {
        // 这是这次事故的直接防线：样例写着 v1、schema 是 v3 时立刻红。
        for ((name, json) in readSamples()) {
            val def = definitionFromJson(json) ?: continue
            assertEquals(
                "样例 $name 的 schemaVersion 是 ${def.schemaVersion}，当前要求 " +
                    WorkflowSchema.SCHEMA_VERSION + "。改了 schema 就必须同步改样例。",
                WorkflowSchema.SCHEMA_VERSION,
                def.schemaVersion,
            )
        }
    }

    @Test
    fun `每份样例都通过校验器`() {
        // 允许的能力集取全集：样例是给用户抄的，不该因为「这台设备没开某个能力」而红。
        // 与 WorkflowBridge 的真实调用保持一致（它也是 Cap.entries 全集）。
        // Cap 定义在 :core-kernel 的 NativeCap.kt（包 me.bmax.apatch.dsh），
        // 不是 :app 的 DshNativeBridge —— 后者在单测里够不着。
        val allCaps = me.bmax.apatch.dsh.Cap.entries.map { it.id }.toSet()
        for ((name, json) in readSamples()) {
            val def = definitionFromJson(json) ?: continue
            val result = WorkflowValidator.validate(def, allCaps)
            assertEquals(
                "样例 $name 校验未通过：" + result.errors.joinToString(" | "),
                0,
                result.errors.size,
            )
        }
    }

    @Test
    fun `样例里不再出现旧 schemaVersion`() {
        // 比"样例版本正确"更狠一层：源码里任何 schemaVersion: 1 / 2 的字面量都算残留。
        // 文档（WORKFLOW_DSL_DOC）和 FORMAT 也在这份源码/资产里，一并被这条盯住。
        val src = findRuntimeScripts()
        for (old in listOf(1, 2)) {
            assertFalse(
                "DshRuntimeScripts.kt 里还有 schemaVersion: $old 的字面量 —— " +
                    "样例或文档没同步到 v" + WorkflowSchema.SCHEMA_VERSION,
                src.contains("\"schemaVersion\": $old,") || src.contains("\"schemaVersion\": $old\n"),
            )
        }
    }
}

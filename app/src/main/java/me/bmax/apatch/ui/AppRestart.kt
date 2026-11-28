package me.bmax.apatch.ui

import android.content.Context
import android.content.Intent
import kotlin.system.exitProcess

/**
 * 主动重启应用。
 *
 * ## 为什么需要单独一个入口
 *
 * 扩展的启用/停用/安装/更新/卸载都要重启才生效，而重启这件事原本只写在
 * [CrashHandleActivity] 里 —— 那是**崩溃自救**路径，语义是"禁掉所有扩展再重启"。
 * 扩展操作完想重启时复制那段代码，迟早会有人把 `disableAllAndLatch` 一起复制过去，
 * 那就变成"装个扩展把所有扩展都禁了"。
 *
 * ## 为什么这样重启不会被误判成崩溃
 *
 * 崩溃熔断走的是 `Thread.setDefaultUncaughtExceptionHandler` → `ExtensionSafetyGuard.noteCrash`。
 * 这里用的是 `exitProcess(0)`：**正常退出码，不经过异常处理器**，所以
 *  - 不会记一次扩展崩溃；
 *  - 不会累计 `CRASH_COUNT_KEY`，也就不会在连续操作几次后被判成崩溃循环；
 *  - 不会弹崩溃页。
 *
 * 换句话说"主动重启安全"不是靠某个标志位绕过去，而是它本来就没走那条路。
 * 这一点很关键：如果将来有人把这里改成抛异常来退出，熔断就会被误触发。
 *
 * ## 为什么先 startActivity 再 exitProcess
 *
 * 进程一退就没人再拉起界面了，必须趁还活着把启动意图交给系统。
 * `NEW_TASK | CLEAR_TASK` 保证新起的是干净的一摞任务 —— 旧界面（含弹窗、底部弹层）
 * 不会留在返回栈里，用户按返回不会退回一个已经失效的界面状态。
 */
object AppRestart {

    /**
     * 重启到主界面。
     *
     * @param context 任意 context（内部会取 applicationContext，不会泄漏 Activity）
     */
    fun restart(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        // startActivity 失败也不能让进程活着：那样用户会停在一个"点了重启但什么都没发生"
        // 的界面上。所以失败时仍然退出 —— 下次冷启动至少是干净状态。
        runCatching { app.startActivity(intent) }
        exitProcess(0)
    }
}

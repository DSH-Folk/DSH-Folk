package me.bmax.apatch.dsh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.bmax.apatch.R
import me.bmax.apatch.util.appString
import me.bmax.apatch.util.appLaunchIntent
import me.bmax.apatch.res.R as CoreR

/**
 * DSH 前台服务：让 `dsh web` 常驻，通知条显示状态并提供「停止」。
 *
 * 必须是前台服务：Android 会在应用切后台后冻结/回收普通进程，而我们启动的
 * proot + node 是本进程的子进程，进程被杀 WebUI 就断。
 */
class HarnessService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        createChannel()
        DshRuntime.attach(applicationContext)
        startForeground(NOTIFICATION_ID, buildNotification(statusText(DshRuntime.state.value.phase)))
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 比对用本 APK 的 action（按包名拼，见 [actionStop]）：写死字面量会让 debug 版
        // 与正式版的「停止」互相不认，通知栏那颗停止按钮就点不动。
        if (intent?.action == actionStop(this)) {
            DshRuntime.stopServer()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        // 自启那一路可以只「占住位置」不拉容器：通知栏出现、进程预热、点一下就能开始，
        // 但不烧开机那几秒 CPU、也不常驻一份 Node 内存。见 [DshAutostart.startContainer]。
        //
        // 注意判的是 intent 的 action 而不是「进程是不是刚起来」：系统按 START_STICKY
        // 重建服务时给的 intent 是 null，那种情况应当照常拉起 —— 容器本来在跑，是被杀的。
        val fromAutostart = intent?.action == actionAutostart(this)
        // HOLD：自动化工作流长跑期间把进程钉住用的。它**不**顺带拉容器 —— 纯 shell 的工作流
        // 不该因为自己存在就启动一整套 DSH（需要 DSH 的工作流由 trigger 节点自己要求）。
        val fromHold = intent?.action == actionHold(this)
        val wantContainer = when {
            fromHold -> false
            fromAutostart -> DshAutostart.startContainer(applicationContext)
            else -> true
        }
        if (wantContainer && DshRuntime.state.value.phase != DshPhase.RUNNING) {
            DshRuntime.bootstrap()
        }
        notifyNow()
        // START_STICKY：被系统回收后自动重建，服务里再判断要不要重新拉起
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        DshRuntime.stopServer()
        super.onDestroy()
    }

    private fun observeState() {
        scope.launch {
            DshRuntime.state.map { it.phase }.distinctUntilChanged().collect { phase ->
                notify(statusText(phase))
            }
        }
    }

    private fun notifyNow() = notify(statusText(DshRuntime.state.value.phase))

    private fun notify(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    /**
     * 通知条文案。走资源：通知会一直挂在状态栏，是最显眼的一处 UI。
     *
     * 必须用 [appString] 而不是 Service 自己的 `getString` —— Service 的 Context 与
     * Application 一样不受应用内语言影响（API 33 以下 setApplicationLocales 只改
     * Activity 的 Configuration）。界面切成英文后通知栏还是中文，就是这里。
     */
    private fun statusText(phase: DshPhase): String = when (phase) {
        DshPhase.RUNNING -> appString(
            CoreR.string.dsh_notif_running,
            "http://127.0.0.1:${DshRuntime.state.value.port}",
        )
        // 准备中与启动中在通知栏上用同一句「正在启动」：用户不需要区分这两个内部阶段，
        // 界面上的「准备中…」已经给足反馈了。
        DshPhase.PREPARING, DshPhase.STARTING -> appString(CoreR.string.dsh_notif_starting)
        DshPhase.DOWNLOADING, DshPhase.EXTRACTING -> appString(CoreR.string.dsh_notif_installing)
        DshPhase.ERROR -> appString(CoreR.string.dsh_notif_error)
        DshPhase.NOT_READY -> appString(CoreR.string.dsh_notif_stopped)
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            appString(CoreR.string.dsh_notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = appString(CoreR.string.dsh_notif_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, appLaunchIntent(this), PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, HarnessService::class.java).apply { action = actionStop(this@HarnessService) },
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(appString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, appString(CoreR.string.dsh_notif_stop_action), stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "dsh_harness"
        const val NOTIFICATION_ID = 1001

        /**
         * action 的**后缀**（不含包名）。
         *
         * 为什么不再是一个完整的字面量：原来的三个 action 都写死成
         * `"top.funcun.dshfolk.action.*"`，而 action 名字本身不参与任何解析 —— 它只是
         * 一个字符串标签。真正需要它的是「谁去启动这个服务」，而启动方有三路：本应用
         * 自己（[start] / [hold] / [autostart]）、root 脚本（`am -a <action>`）、以及
         * **共存版**（正式版与 debug 版同装时，两个 APK 各有自己的 HarnessService）。
         *
         * 写死包名的后果是：debug 版（applicationId 是 top.funcun.folkpatch.debug）自启动
         * 时 root 脚本打的仍是正式版那个 action，于是**把正式版的服务拉起来**（或谁也拉不
         * 起来，因为组件名虽然对、action 却是另一套）。这不是安全问题，而是「装了 debug
         * 版却启动了 release 版容器」这种最难查的错位。
         *
         * 所以 action 一律由 [action] 按 `context.packageName` 拼出来。**不能**写成
         * `const val`：const 要求编译期常量，读不了运行时包名。改成函数之后，
         * 三处启动方各自传自己的 Context，自然就指向自己那个 APK 的服务。
         */
        private const val ACTION_STOP_SUFFIX = ".action.STOP_HARNESS"
        private const val ACTION_AUTOSTART_SUFFIX = ".action.AUTOSTART"
        private const val ACTION_HOLD_SUFFIX = ".action.HOLD_HARNESS"

        /** 把 action 后缀拼成**本 APK** 的完整 action（见 [ACTION_STOP_SUFFIX] 的说明）。 */
        private fun action(context: Context, suffix: String): String =
            context.packageName + suffix

        /** 停止用的 action。 */
        fun actionStop(context: Context): String = action(context, ACTION_STOP_SUFFIX)

        /**
         * 自启动专用的 action。
         *
         * 存在的理由只有一个：让 [onStartCommand] 分得清「用户点了启动」和「开机自动起来」，
         * 后者才受「是否同时拉起容器」那个开关约束。完整 action 会被 [DshAutostart] 填进
         * `assets/dsh-folk-autostart.sh` 的 `__ACTION__` 占位符（root 脚本用 `am -a` 传它）。
         */
        fun actionAutostart(context: Context): String = action(context, ACTION_AUTOSTART_SUFFIX)

        /**
         * 「只占住进程」专用 action：自动化工作流开始跑时用它。
         *
         * 为什么需要第三种：工作流可能只是几条容器命令，此时把它按普通 `start` 起来会顺带
         * `bootstrap()` 一整套 DSH（下载/启动/占内存），而用户根本没要那个；按 `AUTOSTART`
         * 起又要读「自启是否连容器一起拉起」那个用户开关，语义也不对。HOLD 的语义只有一条：
         * 进程别被系统回收掉，容器的事一概不碰。
         */
        fun actionHold(context: Context): String = action(context, ACTION_HOLD_SUFFIX)

        fun start(context: Context) {
            context.startForegroundService(Intent(context, HarnessService::class.java))
        }

        /** 工作流运行期间把进程钉住（见 [actionHold]）。 */
        fun hold(context: Context) {
            context.startForegroundService(
                Intent(context, HarnessService::class.java).apply { action = actionHold(context) }
            )
        }

        /** 自启动路径专用入口（广播 / 无障碍两条都走它；root 脚本走 `am` 直接指同一个 action）。 */
        fun autostart(context: Context) {
            context.startForegroundService(
                Intent(context, HarnessService::class.java).apply { action = actionAutostart(context) }
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, HarnessService::class.java).apply { action = actionStop(context) }
            )
        }
    }
}

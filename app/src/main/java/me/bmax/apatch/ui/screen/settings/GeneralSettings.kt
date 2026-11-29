package me.bmax.apatch.ui.screen.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import me.bmax.apatch.util.ui.showToast
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ramcosta.composedestinations.generated.destinations.LanguagePickerScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import me.bmax.apatch.APApplication
import me.bmax.apatch.R
import me.bmax.apatch.ui.component.ExpressiveCard
import me.bmax.apatch.ui.component.UpdateChannelPicker
import me.bmax.apatch.ui.component.ExtensionSettingItems
import me.bmax.apatch.ui.component.SplicedColumnGroup
import me.bmax.apatch.ui.component.ToggleSettingCard
import me.bmax.apatch.ui.component.UpdateDialog
import me.bmax.apatch.ui.component.rememberLoadingDialog
import me.bmax.apatch.util.*
import me.bmax.apatch.ui.screen.settings.general.*
import me.bmax.apatch.res.R as CoreR

@Composable
fun GeneralSettingsContent(
    snackBarHost: SnackbarHostState,
    flat: Boolean = false,
    highlightKey: String? = null,
    navigator: DestinationsNavigator,
) {
    val context = LocalContext.current
    val prefs = APApplication.sharedPreferences
    val scope = rememberCoroutineScope()
    val loadingDialog = rememberLoadingDialog()

    val languageTitle = stringResource(id = R.string.settings_app_language)
    val languageValue = remember {
        val locale = AppCompatDelegate.getApplicationLocales()[0]
        if (locale == null) {
            context.getString(R.string.system_default)
        } else {
            val languageTag = locale.toLanguageTag()
            val languages = context.resources.getStringArray(R.array.languages)
            val languagesValues = context.resources.getStringArray(R.array.languages_values)

            // Prefer an exact match, then a bare language-code match
            // (e.g. "id" for "id-ID"), otherwise fall back to the raw tag.
            var index = languagesValues.indexOf(languageTag)
            if (index < 0) {
                index = languagesValues.indexOf(languageTag.substringBefore('-'))
            }
            if (index >= 0) languages[index] else languageTag
        }
    }

    val updateTitle = stringResource(id = R.string.settings_check_update)

    val autoUpdateTitle = stringResource(id = R.string.settings_auto_update_check)
    val autoUpdateSummary = stringResource(id = R.string.settings_auto_update_check_summary)

    val channelTitle = stringResource(id = R.string.settings_update_channel)
    // GitHub 令牌：卡片标题 + 打码后的当前值（null = 未配置）。
    val githubTokenTitle = stringResource(R.string.settings_github_token)
    val githubTokenSummary = stringResource(R.string.settings_github_token_summary)
    var githubTokenMasked by remember { mutableStateOf(GithubTokenStore.masked(context)) }
    val showGithubTokenDialog = remember { mutableStateOf(false) }
    val channelSummary = stringResource(id = R.string.settings_update_channel_summary)

    val launcherIconTitle = stringResource(id = R.string.settings_alt_icon)
    val launcherIconSummary = stringResource(id = R.string.alt_icon_summary)

    val appTitleTitle = stringResource(id = R.string.settings_app_title)
    var currentAppTitle by remember { mutableStateOf(AppTitle.normalize(prefs.getString("app_title", AppTitle.DEFAULT))) }
    val appTitleLabel = if (currentAppTitle == AppTitle.CUSTOM) {
        remember { prefs.getString("custom_app_title", "DSH-Folk") } ?: stringResource(R.string.app_title_custom)
    } else {
        stringResource(AppTitle.labelRes(currentAppTitle))
    }

    val customAppTitleTitle = stringResource(id = R.string.settings_custom_app_title)
    var currentCustomAppTitle by remember { mutableStateOf(prefs.getString("custom_app_title", "DSH-Folk") ?: "DSH-Folk") }

    val desktopAppNameTitle = stringResource(id = R.string.desktop_app_name)
    var currentDesktopAppName by remember { mutableStateOf(prefs.getString("desktop_app_name", "DSH-Folk") ?: "DSH-Folk") }

    val dpiTitle = stringResource(id = R.string.settings_app_dpi)
    val currentDpiVal = DPIUtils.currentDpi
    val dpiValue = if (currentDpiVal == DPIUtils.DEFAULT_DPI) stringResource(id = R.string.system_default) else "${DPIUtils.getDpiFriendlyName(currentDpiVal)} ($currentDpiVal DPI)"

    val logTitle = stringResource(id = R.string.send_log)

    val folkXEngineTitle = stringResource(id = R.string.settings_folkx_engine_title)
    val folkXEngineSummary = stringResource(id = R.string.settings_folkx_engine_summary)

    val predictiveBackTitle = stringResource(id = R.string.settings_predictive_back)
    val predictiveBackSummary = stringResource(id = R.string.settings_predictive_back_summary)

    val showUpdateDialog = remember { mutableStateOf(false) }
    // 检查结果带到对话框：应用内更新要用它的 apkUrl / sha256 / notes
    val updateStatus = remember { mutableStateOf<UpdateChecker.Status?>(null) }
    val showAppTitleDialog = remember { mutableStateOf(false) }
    val showCustomAppTitleDialog = remember { mutableStateOf(false) }
    val showDesktopAppNameDialog = remember { mutableStateOf(false) }
    val showDpiDialog = remember { mutableStateOf(false) }
    val showFolkXAnimationTypeDialog = remember { mutableStateOf(false) }
    val showFolkXAnimationSpeedDialog = remember { mutableStateOf(false) }
    val showLogTrimDialog = remember { mutableStateOf(false) }
    val showLogWindowDialog = remember { mutableStateOf(false) }
    var logWindowIndex by remember { mutableStateOf(0f) }

    val useAltIcon = remember { mutableStateOf(prefs.getBoolean(LauncherIconUtils.KEY_USE_ALT_ICON, false)) }
    var autoUpdateCheck by remember { mutableStateOf(prefs.getBoolean("auto_update_check", true)) }
    // 更新通道：原来是一个布尔（收/不收测试版），三通道之后布尔表达不了，改用枚举。
    // 首次读取时 UpdateChannel.read 会把旧布尔键迁移过来，存量测试版用户不会掉回正式版。
    var updateChannel by remember { mutableStateOf(UpdateChannel.read(context)) }
    val showChannelPicker = remember { mutableStateOf(false) }
    var folkXEngineEnabled by remember { mutableStateOf(prefs.getBoolean("folkx_engine_enabled", true)) }
    var currentType by remember { mutableStateOf(prefs.getString("folkx_animation_type", "linear") ?: "linear") }
    var currentSpeed by remember { mutableStateOf(prefs.getFloat("folkx_animation_speed", 1.0f)) }
    var predictiveBackEnabled by remember { mutableStateOf(prefs.getBoolean("predictive_back_enabled", true)) }

    // 采集并分享日志（两级对话框确认时间窗口后调用）。
    // 空间不足预警（H6）：采集**之前**先问用户，而不是采到一半 ENOSPC 把已采的全废掉。
    //
    // 为什么不用 AlertDialog 直接在协程里弹：Compose 的弹窗必须是组合期的状态。
    // 这里只放一个「待确认的窗口」，真正的 AlertDialog 挂在下面组合里。
    var pendingBugreportWindow by remember { mutableStateOf<LogWindow?>(null) }
    var bugreportSpace by remember { mutableStateOf<Pair<Long, Long>?>(null) }

    // 采集失败只提示，不让异常穿出协程把应用带走：真机上报过 EACCES 崩溃，
    // 用户看到的是「点发送日志 → 应用闪退」，比「这次没采到」糟糕得多。
    //
    // 抽成具名 lambda 是为了让「预警后用户坚持继续」那条路能直接调它，
    // 而不是把同一段逻辑抄两遍（抄了就会漂）。**声明在 collectAndShare 之前**：
    // Kotlin 的局部 val 不能前向引用，顺序反了就是编译错。
    val collectAndShareNow: (LogWindow) -> Unit = { window ->
        scope.launch {
            val bugreport = loadingDialog.withLoading {
                withContext(Dispatchers.IO) { runCatching { getBugreportFile(context, window) }.getOrNull() }
            }
            if (bugreport == null) {
                showToast(context, CoreR.string.dsh_log_collect_failed)
                return@launch
            }
            // authority 取运行时包名（context.packageName），不要用 BuildConfig.APPLICATION_ID：
            // manifest 里声明的是 `${applicationId}.fileprovider`，而共存版（正式版与 debug 版
            // 同装）下两者可能不同，拼错就是一个没有 provider 声明的 authority ——
            // getUriForFile 抛 IllegalArgumentException，用户看到的是「点发送日志 → 闪退」。
            //
            // 外面再包一层 runCatching：采集已经成功、只差换 URI 却闪退，用户就白等了一次采集
            // （那份 gzip 已经写好了）。失败按「这次没采到」提示，与上面那条同口径。
            val uri: Uri = runCatching {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    bugreport
                )
            }.getOrNull() ?: run {
                showToast(context, CoreR.string.dsh_log_collect_failed)
                return@launch
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uri)
                type = "application/gzip"
                clipData = android.content.ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(
                    shareIntent,
                    context.getString(R.string.send_log)
                )
            )
        }
    }

    // 带空间预检的入口（H6）：先问、再采。
    //
    // 为什么预警和采集是两个 lambda：预警要等用户在弹窗里做决定，
    // 而采集是同步一段跑完的。混在一起就得在协程里挂一个 suspend 等 UI 回调，
    // 那既难读又容易泄漏（用户退出页面后协程还挂着）。
    val collectAndShare: (LogWindow) -> Unit = { window ->
        scope.launch {
            val free = withContext(Dispatchers.IO) { bugreportFreeBytes(context) }
            if (free in 1 until BUGREPORT_MIN_FREE_BYTES) {
                // 不够：记下这次要采的窗口，弹预警，等用户决定。
                // 用户选「仍然继续」时走 collectAndShareNow —— 兜底仍是真实的写盘失败。
                bugreportSpace = free to BUGREPORT_MIN_FREE_BYTES
                pendingBugreportWindow = window
            } else {
                collectAndShareNow(window)
            }
        }
    }

    // 空间不足预警框（H6）。文案要说清「要多少 / 有多少 / 还差多少」——
    // 只说「空间不足」用户不知道要清多少，只能说"我去清一下"然后回来再撞一次。
    val spaceWarn = bugreportSpace
    if (spaceWarn != null) {
        val (freeBytes, needBytes) = spaceWarn
        val toMb = { v: Long -> v / 1024 / 1024 }
        AlertDialog(
            onDismissRequest = {
                bugreportSpace = null
                pendingBugreportWindow = null
            },
            title = { Text(stringResource(CoreR.string.dsh_space_title)) },
            text = {
                Text(
                    stringResource(
                        CoreR.string.dsh_space_bugreport_body,
                        toMb(needBytes),
                        toMb(freeBytes),
                        (toMb(needBytes) - toMb(freeBytes)).coerceAtLeast(1),
                    ),
                )
            },
            confirmButton = {
                // 「去清理」：跳到应用详情页（用户在那里能清缓存/卸载）。
                TextButton(onClick = {
                    bugreportSpace = null
                    pendingBugreportWindow = null
                    runCatching {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + context.packageName),
                            ),
                        )
                    }
                }) { Text(stringResource(CoreR.string.dsh_space_go_clean)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    // 「先不采」：什么都不做。**不**在空间不够时偷偷继续 ——
                    // 那样用户会等半天拿到一份残缺的报告。
                    bugreportSpace = null
                    pendingBugreportWindow = null
                }) { Text(stringResource(CoreR.string.dsh_space_cancel_bugreport)) }
            },
        )
    }

    SplicedColumnGroup(flat = flat, highlightKey = highlightKey) {

        item(key = "general_language") {
            ExpressiveCard(flat = flat, onClick = { navigator.navigate(LanguagePickerScreenDestination) { launchSingleTop = true } }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = languageTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = languageValue,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_check_update") {
            ExpressiveCard(flat = flat, onClick = {
                scope.launch {
                    loadingDialog.show()
                    val status = UpdateChecker.checkManually(channel = updateChannel)
                    loadingDialog.hide()
                    when {
                        status.hasUpdate -> {
                            // 把结果带给对话框：它据此决定能不能走应用内更新
                            updateStatus.value = status
                            showUpdateDialog.value = true
                        }
                        // 查不到不能报「已是最新」：那是一句肯定的错误结论。
                        // 匿名 GitHub API 只有 60/h，插件商店那边也在用，烧完就查不动了
                        status.failure != null -> showToast(context, R.string.update_check_failed)
                        else -> showToast(context, R.string.update_latest)
                    }
                }
            }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.Update, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = updateTitle,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        item(key = "general_auto_update") {
            ToggleSettingCard(
            flat = flat,
            icon = Icons.Filled.Autorenew,
            title = autoUpdateTitle,
            description = autoUpdateSummary,
            checked = autoUpdateCheck,
            onCheckedChange = {
                autoUpdateCheck = it
                prefs.edit { putBoolean("auto_update_check", it) }
            }
        )
        }

        // 原来是「接收测试版更新」开关。三通道之后开关表达不了（Beta 与 Alpha 都是"开"），
        // 改成一张可点的卡片：点开弹通道选择面板，卡片副标题直接显示当前通道。
        item(key = "general_update_channel") {
            ExpressiveCard(flat = flat, onClick = { showChannelPicker.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Science,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = channelTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(updateChannel.labelRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (updateChannel == UpdateChannel.ALPHA) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }

        // ── GitHub 令牌 ──
        //
        // 放在「更新通道」正下方：它解决的是同一类问题（更新检查打 GitHub API），
        // 用户撞了限流会先来这里找。
        item(key = "general_github_token") {
            ExpressiveCard(flat = flat, onClick = { showGithubTokenDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = githubTokenTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            // 已配置时显示打码后的令牌：让用户确认"配的是哪一个"，
                            // 又不会把完整凭据画在屏幕上（截图发出去就等于泄露）。
                            text = githubTokenMasked ?: githubTokenSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "general_folkx_engine") {
            ToggleSettingCard(
            flat = flat,
            icon = Icons.Filled.AutoAwesome,
            title = folkXEngineTitle,
            description = folkXEngineSummary,
            checked = folkXEngineEnabled,
            onCheckedChange = {
                folkXEngineEnabled = it
                prefs.edit().putBoolean("folkx_engine_enabled", it).apply()
            }
        )
        }

        item(key = "general_folkx_animation_type", visible = folkXEngineEnabled) {
            val animationTypeLabel = when (currentType) {
                "linear" -> R.string.settings_folkx_animation_linear
                "spatial" -> R.string.settings_folkx_animation_spatial
                "fade" -> R.string.settings_folkx_animation_fade
                "vertical" -> R.string.settings_folkx_animation_vertical
                "diagonal" -> R.string.settings_folkx_animation_diagonal
                else -> R.string.settings_folkx_animation_linear
            }

            ExpressiveCard(flat = flat, onClick = { showFolkXAnimationTypeDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.Animation, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.settings_folkx_animation_type),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(animationTypeLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_folkx_animation_speed", visible = folkXEngineEnabled) {
            ExpressiveCard(flat = flat, onClick = { showFolkXAnimationSpeedDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.settings_folkx_animation_speed),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${currentSpeed}x",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_predictive_back", visible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ToggleSettingCard(
            flat = flat,
            icon = Icons.Filled.ArrowBack,
                title = predictiveBackTitle,
                description = predictiveBackSummary,
                checked = predictiveBackEnabled,
                onCheckedChange = {
                    predictiveBackEnabled = it
                    prefs.edit { putBoolean("predictive_back_enabled", it) }
                    (context as? Activity)?.recreate()
                }
            )
        }

        item(key = "general_alt_icon") {
            ToggleSettingCard(
            flat = flat,
            icon = Icons.Filled.Android,
            title = launcherIconTitle,
            description = launcherIconSummary,
            checked = useAltIcon.value,
            onCheckedChange = {
                prefs.edit { putBoolean(LauncherIconUtils.KEY_USE_ALT_ICON, it) }
                LauncherIconUtils.updateLauncherState(context)
                useAltIcon.value = it
            }
        )
        }

        item(key = "general_app_title") {
            ExpressiveCard(flat = flat, onClick = { showAppTitleDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.Label, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = appTitleTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = appTitleLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_custom_app_title", visible = currentAppTitle == AppTitle.CUSTOM) {
            ExpressiveCard(flat = flat, onClick = { showCustomAppTitleDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = customAppTitleTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = currentCustomAppTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_desktop_app_name") {
            ExpressiveCard(flat = flat, onClick = { showDesktopAppNameDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = desktopAppNameTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = currentDesktopAppName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_dpi") {
            ExpressiveCard(flat = flat, onClick = { showDpiDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.FormatSize, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = dpiTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = dpiValue,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "general_send_log") {
            ExpressiveCard(flat = flat, onClick = { showLogTrimDialog.value = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(imageVector = Icons.Filled.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = logTitle,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

    }

    if (showUpdateDialog.value) {
        UpdateDialog(
            onDismiss = { showUpdateDialog.value = false },
            onUpdate = {
                showUpdateDialog.value = false
                UpdateChecker.openUpdateUrl(context)
            },
            status = updateStatus.value,
        )
    }

    if (showAppTitleDialog.value) {
        AppTitleChooseDialog(showAppTitleDialog) { newTitle ->
            currentAppTitle = newTitle
        }
    }

    if (showChannelPicker.value) {
        UpdateChannelPicker(
            current = updateChannel,
            onDismiss = { showChannelPicker.value = false },
            onPick = { picked ->
                updateChannel = picked
                UpdateChannel.write(context, picked)
                showChannelPicker.value = false
            },
        )
    }

    if (showGithubTokenDialog.value) {
        GithubTokenDialog(
            onDismiss = { showGithubTokenDialog.value = false },
            onSaved = {
                // 存完重读打码值：卡片上要立刻反映"配上了/清掉了"，
                // 不能等下次进页面。
                githubTokenMasked = GithubTokenStore.masked(context)
                showGithubTokenDialog.value = false
            },
        )
    }

    if (showCustomAppTitleDialog.value) {
        CustomAppTitleDialog(showCustomAppTitleDialog, snackBarHost) { newTitle ->
            currentCustomAppTitle = newTitle
        }
    }

    if (showDesktopAppNameDialog.value) {
        DesktopAppNameChooseDialog(showDesktopAppNameDialog) { newName ->
            currentDesktopAppName = newName
        }
    }

    if (showDpiDialog.value) {
        DpiChooseDialog(showDpiDialog)
    }

    if (showFolkXAnimationTypeDialog.value) {
        FolkXAnimationTypeDialog(showFolkXAnimationTypeDialog) { newType ->
            currentType = newType
        }
    }

    if (showFolkXAnimationSpeedDialog.value) {
        FolkXAnimationSpeedDialog(showFolkXAnimationSpeedDialog) { newSpeed ->
            currentSpeed = newSpeed
        }
    }

    if (showLogTrimDialog.value) {
        AlertDialog(
            onDismissRequest = { showLogTrimDialog.value = false },
            title = { Text(stringResource(CoreR.string.dsh_log_trim_title)) },
            text = { Text(stringResource(CoreR.string.dsh_log_trim_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showLogTrimDialog.value = false
                    showLogWindowDialog.value = true
                }) {
                    Text(stringResource(CoreR.string.dsh_log_trim_yes))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showLogTrimDialog.value = false
                    collectAndShare(LogWindow.All)
                }) {
                    Text(stringResource(CoreR.string.dsh_log_trim_all))
                }
            },
        )
    }

    if (showLogWindowDialog.value) {
        val levels = listOf(LogWindow.M10, LogWindow.M30, LogWindow.H1, LogWindow.H12, LogWindow.All)
        val currentLevel = levels[logWindowIndex.toInt().coerceIn(0, levels.size - 1)]
        AlertDialog(
            onDismissRequest = { showLogWindowDialog.value = false },
            title = { Text(stringResource(CoreR.string.dsh_log_window_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(currentLevel.labelRes),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = logWindowIndex,
                        onValueChange = { logWindowIndex = it },
                        valueRange = 0f..4f,
                        steps = 3,
                    )
                    // 归档是要发给别人的，用户点「发送」之前得知道里面有什么。以前这里只有
                    // 时间窗口，于是"报告里含能力调用记录"只在文件头里写着 —— 那句是给读
                    // 报告的人看的，不是给做决定的人看的。
                    Text(
                        text = stringResource(CoreR.string.dsh_log_window_includes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogWindowDialog.value = false
                    val lv = levels[logWindowIndex.toInt().coerceIn(0, levels.size - 1)]
                    collectAndShare(lv)
                }) {
                    Text(stringResource(R.string.send_log))
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogWindowDialog.value = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }


    // 扩展注册到这个分类的设置项。
    //
    // 宿主自带条目原样保留、扩展条目追加在末尾 —— 不把 93 条改造成数据驱动，
    // 因为每条都带着自己的状态与确认流程（生物识别、DPI 重启、更新通道二次确认…），
    // 塞进通用渲染器会让它长成一个 if-else 怪物。详见 ExtensionSettingItems 的说明。
    ExtensionSettingItems(
        category = me.bmax.apatch.dsh.ext.ExtensionUiRegistry.SettingsCategory.GENERAL,
        flat = flat,
        highlightKey = highlightKey,
    )
}

/**
 * GitHub 令牌输入弹窗。
 *
 * 三个要点：
 *  1. **不回显已存的值**：输入框永远从空开始。回显等于把完整凭据重新画到屏幕上，
 *     而用户改令牌时本来就是整条替换，不需要看到旧的。
 *  2. **明确建议只读令牌**：读权限就够用（我们只读 Releases / metadata），
 *     写权限对这个功能没有任何用处，多给的每一分权限都是纯风险。
 *  3. **留一个清除入口**：令牌会过期、会被吊销，用户需要一个"我不用了"的动作，
 *     否则只能重装应用。
 */
@Composable
private fun GithubTokenDialog(
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val hasToken = remember { GithubTokenStore.hasToken(context) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_github_token)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.settings_github_token_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; failed = false },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.settings_github_token_hint)) },
                    isError = failed,
                )
                if (failed) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_github_token_save_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.settings_github_token_readonly_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (GithubTokenStore.save(context, text)) onSaved() else failed = true
                },
                enabled = text.isNotBlank(),
            ) { Text(stringResource(R.string.settings_github_token_save)) }
        },
        dismissButton = {
            Row {
                if (hasToken) {
                    TextButton(onClick = {
                        GithubTokenStore.clear(context)
                        onSaved()
                    }) {
                        Text(
                            text = stringResource(R.string.settings_github_token_clear),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.update_channel_cancel))
                }
            }
        },
    )
}
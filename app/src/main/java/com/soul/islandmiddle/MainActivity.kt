package com.soul.islandmiddle

import android.os.Build
import android.os.Bundle
import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.OnBackCompletedFallback
import androidx.navigationevent.OnBackInvokedDefaultInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.rememberNavigationRailState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.libxposed.service.XposedService
import java.util.concurrent.TimeUnit

private const val REMOTE_CONFIG_GROUP = "config"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ProvideNavigationEventOwner {
                IslandMiddleApp()
            }
        }
    }
}

@Composable
private fun ProvideNavigationEventOwner(content: @Composable () -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    val owner = remember {
        val dispatcher = NavigationEventDispatcher(
            onBackCompletedFallback = OnBackCompletedFallback {
                activity.onBackPressedDispatcher.onBackPressed()
            }
        )
        object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher: NavigationEventDispatcher = dispatcher
        }
    }
    DisposableEffect(owner) {
        val dispatcher = owner.navigationEventDispatcher
        val input = if (Build.VERSION.SDK_INT >= 33) {
            OnBackInvokedDefaultInput(activity.onBackInvokedDispatcher)
        } else {
            null
        }
        if (input != null) dispatcher.addInput(input)
        onDispose {
            if (input != null) dispatcher.removeInput(input)
            dispatcher.dispose()
        }
    }
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
        content()
    }
}

private sealed class DialogInfo {
    data class NoRoot(val message: String) : DialogInfo()
    data class ConfirmKill(val rootInfo: String) : DialogInfo()
}

private enum class Tab(val title: String, val subtitle: String) {
    Home("主页", "开关、状态与强停操作"),
    SystemUi("SystemUI", "让 SystemUI 也走折叠屏"),
    About("关于", "应用信息、原理与说明")
}

@Composable
private fun IslandMiddleApp() {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as ComponentActivity).window
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = true
        }
    }

    MiuixTheme {
        val context = view.context
        val scope = rememberCoroutineScope()
        // libxposed API 102：本地 SharedPreferences 只服务 UI；SystemUI 侧 Hook 通过
        // RemotePreferences 读取，每次写入 enabled/device_mode 后同步过去。
        val prefs = remember {
            context.getSharedPreferences("config", Context.MODE_PRIVATE)
        }
        val app = remember(context) { context.applicationContext as IslandApp }
        var xposedService by remember { mutableStateOf<XposedService?>(null) }

        fun syncRemoteConfig(service: XposedService?) {
            if (service == null) return
            try {
                service.getRemotePreferences(REMOTE_CONFIG_GROUP).edit()?.apply {
                    putBoolean("enabled", prefs.getBoolean("enabled", true))
                    putString("device_mode", prefs.getString("device_mode", "phone") ?: "phone")
                    putBoolean("systemui_fold", prefs.getBoolean("systemui_fold", false))
                    apply()
                }
            } catch (_: Throwable) {
                // 框架未就绪时保持默认值，下一次服务绑定会重试。
            }
        }

        DisposableEffect(app) {
            val listener = IslandApp.ServiceStateListener { service ->
                xposedService = service
                if (service != null) syncRemoteConfig(service)
            }
            app.addServiceStateListener(listener, notifyImmediately = true)
            onDispose { app.removeServiceStateListener(listener) }
        }

        var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", true)) }
        var deviceMode by remember { mutableStateOf(prefs.getString("device_mode", "phone") ?: "phone") }
        var systemUiFold by remember { mutableStateOf(prefs.getBoolean("systemui_fold", false)) }
        var checking by remember { mutableStateOf(false) }
        var statusText by remember { mutableStateOf("") }
        var dialog by remember { mutableStateOf<DialogInfo?>(null) }
        var page by remember { mutableIntStateOf(0) }
        var debugLog by remember { mutableStateOf(prefs.getString("debug_log", "") ?: "") }

        // 玻璃（HyperOS 4 风格）参数：顶栏/底栏的模糊强度与着色，改动后只重算受影响的玻璃面。
        val glassSettings = remember(prefs) {
            UiGlassSettings(
                enabled = prefs.getBoolean(PREF_GLASS_ENABLED, DEFAULT_GLASS_ENABLED),
                transparency = prefs.getLong(PREF_GLASS_TRANSPARENCY, DEFAULT_GLASS_TRANSPARENCY),
                blurRadius = prefs.getLong(PREF_GLASS_BLUR_RADIUS, DEFAULT_GLASS_BLUR_RADIUS),
            )
        }

        fun appendDebug(msg: String) {
            val ts = java.text.SimpleDateFormat(
                "HH:mm:ss",
                java.util.Locale.getDefault()
            ).format(java.util.Date())
            val merged = (if (debugLog.isBlank()) "" else debugLog + "\n") + "$ts  $msg"
            val capped = merged.lines().takeLast(150).joinToString("\n")
            debugLog = capped
            prefs.edit().putString("debug_log", capped).apply()
        }

        fun onEnabledChange(value: Boolean) {
            enabled = value
            prefs.edit().putBoolean("enabled", value).apply()
            syncRemoteConfig(xposedService)
            statusText = if (value) "已开启，强停 SystemUI 后生效" else "已关闭，强停 SystemUI 后生效"
            appendDebug("启用 Hook → $value（已写入 config）")
        }

        fun onDeviceModeChange(value: String) {
            deviceMode = value
            prefs.edit().putString("device_mode", value).apply()
            syncRemoteConfig(xposedService)
            statusText = "已切换为${if (value == "fold") "折叠屏逻辑" else "手机逻辑"}，强停 SystemUI 后生效"
            appendDebug("设备逻辑 → ${if (value == "fold") "折叠屏(fold)" else "手机(phone)"}（已写入 config）")
        }

        fun onSystemUiFoldChange(value: Boolean) {
            systemUiFold = value
            prefs.edit().putBoolean("systemui_fold", value).apply()
            syncRemoteConfig(xposedService)
            statusText = "SystemUI 折叠逻辑已${if (value) "开启" else "关闭"}，强停 SystemUI 后生效"
            appendDebug("SystemUI 折叠 → $value（已写入 config）")
        }

        fun onGlassEnabledChange(value: Boolean) {
            glassSettings.enabled = value
            prefs.edit().putBoolean(PREF_GLASS_ENABLED, value).apply()
            appendDebug("玻璃效果 → $value（已写入 config）")
        }

        fun onGlassBlurChange(value: Long) {
            glassSettings.blurRadius = value
            prefs.edit().putLong(PREF_GLASS_BLUR_RADIUS, value).apply()
        }

        fun onGlassTransparencyChange(value: Long) {
            glassSettings.transparency = value
            prefs.edit().putLong(PREF_GLASS_TRANSPARENCY, value).apply()
        }

        fun startCheckSu() {
            if (checking) return
            checking = true
            statusText = "正在检测 su…"
            appendDebug("开始检测 su…")
            scope.launch {
                val result = withContext(Dispatchers.IO) { checkSu() }
                checking = false
                dialog = if (result.first) {
                    statusText = "已检测到 root"
                    DialogInfo.ConfirmKill(result.second)
                } else {
                    statusText = "未检测到可用 su"
                    DialogInfo.NoRoot(result.second)
                }
                appendDebug(
                    if (result.first) "su 检测成功：${result.second.replace("\n", " | ")}"
                    else "su 检测失败：${result.second.replace("\n", " | ")}"
                )
            }
        }

        fun doKill() {
            statusText = "正在强停 SystemUI…"
            appendDebug("开始强停 SystemUI…")
            scope.launch {
                val r = withContext(Dispatchers.IO) { killSystemUi() }
                statusText =
                    if (r.first) "已强停 SystemUI，Hook 将重载" else "强停失败：${r.second}"
                Toast.makeText(context, statusText, Toast.LENGTH_SHORT).show()
                appendDebug(
                    if (r.first) "强停 SystemUI 成功"
                    else "强停 SystemUI 失败：${r.second}"
                )
            }
        }

        fun refreshDebug() {
            val dataDir = context.applicationInfo.dataDir
            val prefsFile = java.io.File(dataDir, "shared_prefs/config.xml")
            appendDebug("—— App 视角 ——")
            appendDebug("dataDir=$dataDir")
            appendDebug("prefsFile=${prefsFile.absolutePath}")
            appendDebug("prefsFile.exists=${prefsFile.exists()} len=${prefsFile.length()}")
            appendDebug("prefs.all=${prefs.all}")
            appendDebug(
                "shared_prefs.list=" +
                    (java.io.File(dataDir, "shared_prefs").listFiles()
                        ?.joinToString { it.name } ?: "(空)")
            )
            try {
                val marker = java.io.File(context.filesDir, "diag_marker.txt")
                marker.writeText("marker ${java.util.Date()}")
                appendDebug("已写入标记文件：${marker.absolutePath} exists=${marker.exists()}")
            } catch (t: Throwable) {
                appendDebug("写入标记文件失败：$t")
            }
            // 决定性测试 1：SharedPreferences 同步 commit 是否落盘
            val commitOk = prefs.edit().putString("test_commit", "ok").commit()
            appendDebug(
                "commit=$commitOk file.exists=${prefsFile.exists()} len=${prefsFile.length()}"
            )
            // 决定性测试 2：直接 File 写 shared_prefs 目录是否成功
            try {
                val direct = java.io.File(dataDir, "shared_prefs/direct_test.txt")
                direct.writeText("direct ${System.currentTimeMillis()}")
                appendDebug(
                    "direct.write exists=${direct.exists()} len=${direct.length()} " +
                        "shared_prefs.list=" +
                        (java.io.File(dataDir, "shared_prefs").listFiles()
                            ?.joinToString { it.name } ?: "(空)")
                )
            } catch (t: Throwable) {
                appendDebug("direct.write 失败：$t")
            }
            appendDebug(
                "开始刷新诊断…（Hook=${if (enabled) "开" else "关"}，" +
                    "逻辑=${if (deviceMode == "fold") "折叠屏" else "手机"}）"
            )
            scope.launch {
                val text = withContext(Dispatchers.IO) { collectDiagnostics() }
                appendDebug(text)
            }
        }

        fun copyDebug() {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("IslandMiddle debug", debugLog))
            Toast.makeText(context, "调试日志已复制", Toast.LENGTH_SHORT).show()
        }

        fun clearDebug() {
            debugLog = ""
            prefs.edit().remove("debug_log").apply()
            Toast.makeText(context, "调试日志已清空", Toast.LENGTH_SHORT).show()
        }

        val isLargeScreen = LocalConfiguration.current.screenWidthDp >= 600
        val tab = Tab.entries[page]
        val info = dialog
        val destinations = remember {
            Tab.entries.map { BottomDestination(it.title, tabIcon(it)) }
        }
        // 录制层与玻璃面必须互为兄弟：页面内容录进 backdrop，顶栏/底栏留在 Scaffold 槽里采样它，
        // 否则会变成"采样自己"的环。玻璃关闭或 AGSL 不可用时 backdrop 为 null，全部回退实色。
        val backdrop = rememberPageBackdrop(glassSettings)
        // 宽屏侧边栏形变状态；小屏也创建（rememberSaveable 无副作用），但不参与布局。
        val railState = rememberRailState()
        val useGlassRail = isLargeScreen && backdrop != null
        val scrollBehavior = MiuixScrollBehavior()
        val scrollModifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)

        // 外层 Box：让 Glass rail 成为 Scaffold 的兄弟节点并绘制在其后，从而浮在顶栏之上。
        // 录制层仍在 Scaffold content 内，rail 不进入被采样子树，无采样环。
        Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                IslandTopBar(
                    title = tab.title,
                    subtitle = tab.subtitle,
                    scrollBehavior = scrollBehavior,
                    backdrop = backdrop,
                    // 走 root 检测 + 确认框流程，确认后才强停 SystemUI 重载 Hook。
                    onRestartSystemUi = ::startCheckSu,
                )
            },
            bottomBar = {
                if (!isLargeScreen) {
                    IslandBottomBar(
                        destinations = destinations,
                        selectedIndex = page,
                        onSelect = { page = it },
                        backdrop = backdrop,
                    )
                }
            }
        ) { padding ->
            // 先整屏录一层不透明底片，再把内容按 bar 高度内缩 —— 顶栏/底栏按各自坐标在底片上
            // 采样，不会被 padding 挖出一块空白。GlassNavigationRail 必须留在录制层之外。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .recordPage(backdrop)
                    .background(MiuixTheme.colorScheme.background)
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    if (useGlassRail) {
                        // Glass rail 是 overlay：页面按形变进度让出起始侧，背景仍铺满整屏供采样。
                        PageBody(
                            page = page,
                            modifier = Modifier.fillMaxSize().railContentClearance(railState),
                            scrollModifier = scrollModifier,
                            glassSettings = glassSettings,
                            onGlassEnabledChange = ::onGlassEnabledChange,
                            onGlassBlurChange = ::onGlassBlurChange,
                            onGlassTransparencyChange = ::onGlassTransparencyChange,
                            enabled = enabled,
                            onEnabledChange = ::onEnabledChange,
                            deviceMode = deviceMode,
                            onDeviceModeChange = ::onDeviceModeChange,
                            systemUiFold = systemUiFold,
                            onSystemUiFoldChange = ::onSystemUiFoldChange,
                            checking = checking,
                            statusText = statusText,
                            onStartCheck = ::startCheckSu,
                            debugLog = debugLog,
                            onRefreshDebug = ::refreshDebug,
                            onCopyDebug = ::copyDebug,
                            onClearDebug = ::clearDebug
                        )
                    } else if (isLargeScreen) {
                        // glass 关闭或 AGSL 不支持：回退为普通 rail，占布局宽度。
                        Row(modifier = Modifier.fillMaxSize()) {
                            val fallbackRailState = rememberNavigationRailState()
                            NavigationRail(state = fallbackRailState) {
                                Tab.entries.forEachIndexed { index, item ->
                                    NavigationRailItem(
                                        selected = page == index,
                                        onClick = { page = index },
                                        icon = tabIcon(item),
                                        label = item.title
                                    )
                                }
                            }
                            PageBody(
                                page = page,
                                modifier = Modifier.weight(1f).fillMaxSize(),
                                scrollModifier = scrollModifier,
                                glassSettings = glassSettings,
                                onGlassEnabledChange = ::onGlassEnabledChange,
                                onGlassBlurChange = ::onGlassBlurChange,
                                onGlassTransparencyChange = ::onGlassTransparencyChange,
                                enabled = enabled,
                                onEnabledChange = ::onEnabledChange,
                                deviceMode = deviceMode,
                                onDeviceModeChange = ::onDeviceModeChange,
                                systemUiFold = systemUiFold,
                                onSystemUiFoldChange = ::onSystemUiFoldChange,
                                checking = checking,
                                statusText = statusText,
                                onStartCheck = ::startCheckSu,
                                debugLog = debugLog,
                                onRefreshDebug = ::refreshDebug,
                                onCopyDebug = ::copyDebug,
                                onClearDebug = ::clearDebug
                            )
                        }
                    } else {
                        PageBody(
                            page = page,
                            modifier = Modifier.fillMaxSize(),
                            scrollModifier = scrollModifier,
                            glassSettings = glassSettings,
                            onGlassEnabledChange = ::onGlassEnabledChange,
                            onGlassBlurChange = ::onGlassBlurChange,
                            onGlassTransparencyChange = ::onGlassTransparencyChange,
                            enabled = enabled,
                            onEnabledChange = ::onEnabledChange,
                            deviceMode = deviceMode,
                            onDeviceModeChange = ::onDeviceModeChange,
                            systemUiFold = systemUiFold,
                            onSystemUiFoldChange = ::onSystemUiFoldChange,
                            checking = checking,
                            statusText = statusText,
                            onStartCheck = ::startCheckSu,
                            debugLog = debugLog,
                            onRefreshDebug = ::refreshDebug,
                            onCopyDebug = ::copyDebug,
                            onClearDebug = ::clearDebug
                        )
                    }
                }
            }

            OverlayDialog(
                show = info != null,
                title = when (info) {
                    is DialogInfo.NoRoot -> "未检测到 Root"
                    is DialogInfo.ConfirmKill -> "已检测到 Root"
                    null -> ""
                },
                summary = when (info) {
                    is DialogInfo.NoRoot -> info.message
                    is DialogInfo.ConfirmKill ->
                        "将执行 su -c killall com.android.systemui\n确认强停吗？\n\n${info.rootInfo}"
                    null -> ""
                },
                onDismissRequest = { dialog = null }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (info is DialogInfo.ConfirmKill) {
                        TextButton(text = "取消", onClick = { dialog = null })
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(
                            text = "强停",
                            onClick = {
                                dialog = null
                                doKill()
                            }
                        )
                    } else {
                        TextButton(text = "知道了", onClick = { dialog = null })
                    }
                }
            }
        }

        // Glass rail 置于 Scaffold 之后绘制：浮在顶栏之上，整块面板可点击；
        // 同时仍在录制层子树之外，采样页面底片而不采样自身。
        if (useGlassRail) {
            IslandNavigationRail(
                destinations = destinations,
                selectedIndex = page,
                onSelect = { page = it },
                backdrop = backdrop,
                state = railState,
            )
        }
        }
    }
}

private fun tabIcon(tab: Tab) = when (tab) {
    Tab.Home -> MiuixIcons.Home
    Tab.SystemUi -> MiuixIcons.Settings
    Tab.About -> MiuixIcons.Info
}

@Composable
private fun PageBody(
    page: Int,
    modifier: Modifier,
    scrollModifier: Modifier,
    glassSettings: UiGlassSettings,
    onGlassEnabledChange: (Boolean) -> Unit,
    onGlassBlurChange: (Long) -> Unit,
    onGlassTransparencyChange: (Long) -> Unit,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    deviceMode: String,
    onDeviceModeChange: (String) -> Unit,
    systemUiFold: Boolean,
    onSystemUiFoldChange: (Boolean) -> Unit,
    checking: Boolean,
    statusText: String,
    onStartCheck: () -> Unit,
    debugLog: String,
    onRefreshDebug: () -> Unit,
    onCopyDebug: () -> Unit,
    onClearDebug: () -> Unit
) {
    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                // 把滚动量交给顶栏，驱动 GlassTopAppBar 的大标题折叠与渐进模糊。
                .then(scrollModifier)
                .verticalScroll(rememberScrollState())
        ) {
            AnimatedContent(
                targetState = page,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "page"
            ) { target ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    when (target) {
                        0 -> HomePage(
                            glassSettings = glassSettings,
                            onGlassEnabledChange = onGlassEnabledChange,
                            onGlassBlurChange = onGlassBlurChange,
                            onGlassTransparencyChange = onGlassTransparencyChange,
                            enabled = enabled,
                            onEnabledChange = onEnabledChange,
                            deviceMode = deviceMode,
                            onDeviceModeChange = onDeviceModeChange,
                            systemUiFold = systemUiFold,
                            checking = checking,
                            statusText = statusText,
                            onStartCheck = onStartCheck,
                            debugLog = debugLog,
                            onRefreshDebug = onRefreshDebug,
                            onCopyDebug = onCopyDebug,
                            onClearDebug = onClearDebug
                        )
                        1 -> SystemUiPage(
                            systemUiFold = systemUiFold,
                            onSystemUiFoldChange = onSystemUiFoldChange,
                            deviceMode = deviceMode
                        )
                        else -> AboutPage()
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionCard(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (title != null) {
        SmallTitle(text = title)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        content()
    }
}

@Composable
private fun StatusRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .padding(top = 6.dp)
                .background(valueColor, CircleShape)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = value,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HomePage(
    glassSettings: UiGlassSettings,
    onGlassEnabledChange: (Boolean) -> Unit,
    onGlassBlurChange: (Long) -> Unit,
    onGlassTransparencyChange: (Long) -> Unit,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    deviceMode: String,
    onDeviceModeChange: (String) -> Unit,
    systemUiFold: Boolean,
    checking: Boolean,
    statusText: String,
    onStartCheck: () -> Unit,
    debugLog: String,
    onRefreshDebug: () -> Unit,
    onCopyDebug: () -> Unit,
    onClearDebug: () -> Unit
) {
    SectionCard(title = "开关") {
        SwitchPreference(
            checked = enabled,
            onCheckedChange = onEnabledChange,
            title = "启用 Hook",
            summary = if (enabled) "保持开启，强停或重启 SystemUI 后生效"
            else "已停用，下次 SystemUI 启动不再注入",
            insideMargin = PaddingValues(20.dp, 10.dp)
        )
    }

    SectionCard(title = "设备逻辑") {
        RadioButtonPreference(
            title = "手机逻辑",
            summary = "灵动岛按手机形态显示与动画",
            selected = deviceMode != "fold",
            onClick = { onDeviceModeChange("phone") },
            insideMargin = PaddingValues(20.dp, 10.dp)
        )
        HorizontalDivider()
        RadioButtonPreference(
            title = "折叠屏逻辑",
            summary = "按折叠屏大屏形态显示灵动岛",
            selected = deviceMode == "fold",
            onClick = { onDeviceModeChange("fold") },
            insideMargin = PaddingValues(20.dp, 10.dp)
        )
    }

    SectionCard(title = "状态") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            StatusRow(
                label = "Hook 开关",
                value = if (enabled) "已启用" else "已停用",
                valueColor = if (enabled) MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            HorizontalDivider()
            StatusRow(
                label = "设备逻辑",
                value = if (deviceMode == "fold") "折叠屏逻辑" else "手机逻辑",
                valueColor = MiuixTheme.colorScheme.primary
            )
            HorizontalDivider()
            StatusRow(
                label = "SystemUI 逻辑",
                value = if (systemUiFold || deviceMode == "fold") "折叠屏逻辑" else "手机逻辑",
                valueColor = if (systemUiFold || deviceMode == "fold") MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            HorizontalDivider()
            StatusRow(
                label = "操作结果",
                value = statusText.ifEmpty { "暂无" },
                valueColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
    }

    SectionCard(title = "快捷操作") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(
                text = "以 root 强停 SystemUI，使模块 Hook 立即重新加载。",
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onStartCheck,
                enabled = !checking,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = ButtonDefaults.buttonColorsPrimary()
            ) {
                Text(
                    text = if (checking) "检测 su 中…" else "强停 SystemUI",
                    fontSize = MiuixTheme.textStyles.title3.fontSize
                )
            }
        }
    }

    SectionCard(title = "外观") {
        SwitchPreference(
            checked = glassSettings.enabled,
            onCheckedChange = onGlassEnabledChange,
            title = "玻璃效果",
            summary = if (glassSettings.enabled) {
                "顶栏与底栏采样页面内容做真模糊（HyperOS 4 风格）"
            } else {
                "已关闭，顶栏与底栏回退为不透明实色"
            },
            insideMargin = PaddingValues(20.dp, 10.dp)
        )
        if (glassSettings.enabled && isRuntimeShaderSupported()) {
            HorizontalDivider()
            SliderPreference(
                value = glassSettings.blurRadius.toFloat(),
                onValueChange = { onGlassBlurChange(it.toLong()) },
                title = "模糊强度",
                valueText = "${glassSettings.blurRadius}dp",
                valueRange = MIN_GLASS_BLUR_RADIUS.toFloat()..MAX_GLASS_BLUR_RADIUS.toFloat(),
                steps = (MAX_GLASS_BLUR_RADIUS - MIN_GLASS_BLUR_RADIUS).toInt(),
                insideMargin = PaddingValues(20.dp, 10.dp)
            )
            HorizontalDivider()
            SliderPreference(
                value = glassSettings.transparency.toFloat(),
                onValueChange = { onGlassTransparencyChange(it.toLong()) },
                title = "玻璃透明度",
                summary = "数值越大越通透，玻璃上的着色越弱",
                valueText = "${glassSettings.transparency}%",
                valueRange = 0f..MAX_GLASS_TRANSPARENCY.toFloat(),
                steps = MAX_GLASS_TRANSPARENCY.toInt(),
                insideMargin = PaddingValues(20.dp, 10.dp)
            )
        }
    }

    SectionCard(title = "调试") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(text = "刷新诊断", onClick = onRefreshDebug)
                TextButton(
                    text = "复制",
                    onClick = onCopyDebug,
                    enabled = debugLog.isNotBlank()
                )
                TextButton(
                    text = "清空",
                    onClick = onClearDebug,
                    enabled = debugLog.isNotBlank()
                )
            }
            HorizontalDivider()
            Spacer(modifier = Modifier.height(10.dp))
            SelectionContainer {
                Text(
                    text = debugLog.ifBlank {
                        "暂无调试信息。点击「刷新诊断」读取系统属性、SystemUI 状态与 LSPosed 模块日志。"
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }

    SectionCard(title = "生效方式") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            numberedItem("1", "保持「启用 Hook」开关开启")
            numberedItem("2", "在「设备逻辑」中选择手机或折叠屏")
            numberedItem("3", "强停 SystemUI 后 Hook 重载，或等待系统自动重启")
            numberedItem("4", "LSPosed 作用域须勾选 SystemUI")
        }
    }

    SectionCard(title = "环境依赖") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            numberedItem("1", "LSPosed 已激活本模块")
            numberedItem("2", "Hyper OS 3 及以上系统版本")
            numberedItem("3", "settings get global support_dynamic_island 返回 1")
            numberedItem("4", "强停按钮需要 su（KernelSU / Magisk 等）")
        }
    }
}

@Composable
private fun SystemUiPage(
    systemUiFold: Boolean,
    onSystemUiFoldChange: (Boolean) -> Unit,
    deviceMode: String
) {
    SectionCard(title = "SystemUI 折叠屏") {
        SwitchPreference(
            checked = systemUiFold,
            onCheckedChange = onSystemUiFoldChange,
            title = "SystemUI 也走折叠屏",
            summary = if (systemUiFold)
                "SystemUI 读取折叠屏参数，强停后生效"
            else
                "独立于灵动岛；岛仍按主页的设备逻辑显示",
            insideMargin = PaddingValues(20.dp, 10.dp)
        )
    }

    SectionCard(title = "当前组合") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            StatusRow(
                label = "灵动岛逻辑",
                value = if (deviceMode == "fold") "折叠屏" else "手机",
                valueColor = if (deviceMode == "fold") MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            HorizontalDivider()
            StatusRow(
                label = "SystemUI 逻辑",
                value = if (systemUiFold || deviceMode == "fold") "折叠屏" else "手机",
                valueColor = if (systemUiFold || deviceMode == "fold") MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
    }

    SectionCard(title = "说明") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(
                text = "主页选「折叠屏逻辑」时，SystemProperties 的 hook 已是进程级，" +
                    "MiuiConfigs.IS_FOLD 在类初始化时就会读到折叠值。但控制中心横屏是否按平板" +
                    "布局，取决于硬件折叠状态（平板上永远是未展开），所以还需要本开关：它会在 " +
                    "SystemUI 侧伪造已展开状态，让控制中心横屏走平板大屏布局。与岛的模式独立，" +
                    "岛仍按主页选择的手机/折叠逻辑显示。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "改完后请强停 SystemUI（主页快捷操作）让 Hook 重新读取配置。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
    }
}

@Composable
private fun numberedItem(number: String, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Text(
            text = number,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.primary,
            modifier = Modifier.width(20.dp)
        )
        Text(
            text = text,
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AboutPage() {
    val context = LocalContext.current
    val appInfo = remember(context) {
        val pm = context.packageManager
        val pkg = context.packageName
        val pi = pm.getPackageInfo(pkg, 0)
        val version = pi.versionName ?: "?"
        val versionCode = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode
        Triple(version, versionCode, pkg)
    }

    SectionCard {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
            Text(
                text = "Island Middle",
                style = MiuixTheme.textStyles.title2,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "LSPosed 模块，让平板灵动岛走手机 / 折叠屏路径。",
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }

    SectionCard(title = "应用信息") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            StatusRow(
                label = "版本",
                value = "${appInfo.first} (${appInfo.second})",
                valueColor = MiuixTheme.colorScheme.primary
            )
            HorizontalDivider()
            StatusRow(
                label = "包名",
                value = appInfo.third,
                valueColor = MiuixTheme.colorScheme.primary
            )
            HorizontalDivider()
            StatusRow(
                label = "作用域",
                value = "com.android.systemui",
                valueColor = MiuixTheme.colorScheme.primary
            )
            HorizontalDivider()
            StatusRow(
                label = "框架",
                value = "libxposed API 102",
                valueColor = MiuixTheme.colorScheme.primary
            )
        }
    }

    SectionCard(title = "原理") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            bulletItem("拦截 ro.build.characteristics（单参 / 两参），兜底写入 MiuiConfigs.IS_PAD = false")
            bulletItem("Hook 插件 CommonUtils.getIS_TABLET 与 isDynamicIslandPadNoPropOnce，强制返回 false")
            bulletItem("折叠屏模式伪造 persist.sys.muiltdisplay_type=2、multi_display_type=0x13，并强制 IS_FOLD / IS_FOLDABLE = true")
            bulletItem("使灵动岛缩小态与展开态都走手机 / 折叠屏逻辑")
        }
    }

    SectionCard(title = "说明") {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            bulletItem("仅处理给定 MiuiSystemUI / 插件逻辑，不改包签名")
            bulletItem("岛窗口由 miui.systemui.plugin 绘制，本模块在 SystemUI 进程内影响插件分支")
        }
    }
}

@Composable
private fun bulletItem(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .padding(top = 7.dp)
                .background(MiuixTheme.colorScheme.primary, CircleShape)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f)
        )
    }
}

private data class CmdResult(val ok: Boolean, val out: String, val err: String)

private fun execSu(command: String, timeoutMs: Long = 5000): CmdResult {
    return try {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
        val out = StringBuilder()
        val err = StringBuilder()
        val tOut = Thread {
            try {
                process.inputStream.bufferedReader().use { out.append(it.readText()) }
            } catch (_: Throwable) {
            }
        }
        val tErr = Thread {
            try {
                process.errorStream.bufferedReader().use { err.append(it.readText()) }
            } catch (_: Throwable) {
            }
        }
        tOut.start()
        tErr.start()
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            tOut.join(500)
            tErr.join(500)
            return CmdResult(false, out.toString(), "超时 ${timeoutMs}ms，已终止")
        }
        tOut.join(1000)
        tErr.join(1000)
        CmdResult(process.exitValue() == 0, out.toString(), err.toString())
    } catch (t: Throwable) {
        CmdResult(false, "", t.message ?: t.toString())
    }
}

private fun collectDiagnostics(): String {
    val sb = StringBuilder()
    fun su(cmd: String): String {
        val r = execSu(cmd)
        return if (r.ok) {
            r.out.trim().ifBlank { "(空)" }
        } else {
            "失败: " + (r.err.ifBlank { r.out }).trim().take(300)
        }
    }
    sb.append("SystemUI PID: ").append(su("pidof com.android.systemui")).append('\n')
    sb.append("muiltdisplay_type: ").append(su("getprop persist.sys.muiltdisplay_type")).append('\n')
    sb.append("multi_display_type: ").append(su("getprop persist.sys.multi_display_type")).append('\n')
    sb.append("ro.build.characteristics: ").append(su("getprop ro.build.characteristics")).append('\n')
    sb.append("—— su 视角的数据目录 ——\n")
    sb.append(
        su(
            "ls -la /data/user/0/io.github.yuelingyl.islandmiddle/shared_prefs/ " +
                "/data/user/0/io.github.yuelingyl.islandmiddle/files/ 2>&1"
        )
    ).append('\n')
    // libxposed API 102：Hook 侧读的是框架托管的 RemotePreferences(group=config)，
    // App 侧 shared_prefs/config.xml 只是本地副本，不再依赖全局可读文件。
    sb.append("—— 配置通道 ——\n")
    sb.append("local: shared_prefs/config.xml (MODE_PRIVATE)\n")
    sb.append("hook: XposedService RemotePreferences(group=config)\n")
    sb.append("—— 模块关键日志 ——\n")
    // libxposed API 102 的日志走 LSPosedFramework 标签，格式：
    //   (com.android.systemui)[io.github.yuelingyl.islandmiddle,IslandMiddle,<id>,0,1] device mode = fold
    // 旧格式 "IslandMiddle: xxx" 已不存在，必须按新格式抓，否则诊断里这块是空的。
    sb.append(
        su(
            "grep -h -E 'IslandMiddle.*(loaded in|device mode|fold props|fold state|isFolded|forced|hooked|hooks installed|setScale|swallowed)' " +
                "/data/adb/lspd/log/modules_*.log 2>/dev/null | " +
                "sed -E 's/.*IslandMiddle,[^]]*] //' | tail -40"
        )
    )
    return sb.toString()
}

private fun checkSu(): Pair<Boolean, String> {
    val paths = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su",
        "/data/adb/ksu/bin/busybox", "/data/adb/magisk"
    )
    val pathHit = paths.filter { java.io.File(it).exists() }
    val r = execSu("id")
    val ok = r.ok && r.out.contains("uid=0")
    val info = buildString {
        append("uid: ").append(
            r.out.lineSequence().firstOrNull { it.contains("uid=") } ?: (r.err.ifBlank { "unknown" })
        )
        if (pathHit.isNotEmpty()) append("\n路径: ").append(pathHit.joinToString())
        if (r.err.isNotBlank()) append("\nerr: ").append(r.err.trim().take(120))
    }
    return ok to info
}

private fun killSystemUi(): Pair<Boolean, String> {
    val commands = listOf(
        "killall com.android.systemui",
        "pkill -9 -f com.android.systemui || kill -9 \$(pidof com.android.systemui)"
    )
    val logs = mutableListOf<String>()
    for (cmd in commands) {
        val r = execSu(cmd)
        logs += "[cmd] exit=${if (r.ok) 0 else 1} ${cmd}\nout=${r.out.trim().take(200)} err=${r.err.trim().take(200)}"
        if (r.ok) {
            return true to logs.joinToString("\n")
        }
        if (r.err.contains("超时", ignoreCase = true)) break
    }
    return false to logs.joinToString("\n")
}

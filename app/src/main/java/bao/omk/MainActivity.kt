package bao.omk

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import bao.omk.config.Config
import bao.omk.BuildConfig
import androidx.compose.material3.Surface
import bao.omk.installer.ApkResolver
import bao.omk.installer.Shell
import bao.omk.ui.theme.BaoTheme
import bao.omk.ui.theme.motionTween
import bao.omk.ui.theme.LocalMotionMillis
import kotlinx.coroutines.Dispatchers
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val refreshTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 上次安装若被系统杀进程，缓存里可能留下 APK，启动时扫掉残留
        ApkResolver.sweepCache(this)
        val activity = this
        setContent {
            // 读一次版本号：主题或动画速度变化时，整棵树跟着重组
            val prefsVersion = UiPrefs.version
            val systemDark = isSystemInDarkTheme()
            val dark = remember(prefsVersion, systemDark) {
                when (Config.themeMode(activity)) {
                    "light" -> false
                    "dark" -> true
                    else -> systemDark
                }
            }
            val dynamicColor = remember(prefsVersion) {
                Config.bool(activity, Config.DYNAMIC_COLOR)
            }
            val seed = remember(prefsVersion) { Color(Config.seedColor(activity)) }
            val motionMillis = remember(prefsVersion) {
                Config.motionDurationMs(activity)
            }
            CompositionLocalProvider(LocalMotionMillis provides motionMillis) {
                BaoTheme(
                    darkTheme = dark,
                    dynamicColor = dynamicColor,
                    seedColor = seed,
                ) {
                    AppRoot(refreshTick.intValue)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTick.intValue++
    }
}

/** 主题/动画速度改动后，靠这个版本号触发整棵树重组，避免重建 Activity */
private object UiPrefs {
    var version by mutableIntStateOf(0)

    fun bump() {
        version++
    }
}

/**
 * 底部导航 + 路由栈，形态参考 KernelSU 管理器：一级页挂底部导航，
 * 容器色 surfaceContainer，选中项高亮，切页走 pager 动画而不是直接换内容。
 */
/** 一级页（主页/设置）与二级页平级存在，靠栈决定返回 */
private sealed class Route(val title: String, val topLevel: Boolean = false) {
    data object Home : Route("BaoInstall", topLevel = true)
    data object Settings : Route("设置", topLevel = true)
    data object General : Route("通用")
    data object ColorOS : Route("系统适配")
    data object AppSettings : Route("应用设置")
    data object About : Route("关于")

    val level: Int get() = if (topLevel) 0 else 1
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(tick: Int) {
    val motion = LocalMotionMillis.current
    val stack = remember { mutableStateListOf<Route>(Route.Home) }
    val current = stack.last()

    fun go(route: Route) {
        if (route.topLevel) {
            stack.clear()
            stack.add(route)
        } else {
            stack.add(route)
        }
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    // 只有二级页才拦返回键，一级页交回系统
    BackHandler(enabled = !current.topLevel) { back() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(current.title)
                        // 只在 Debug 包的主页标题右侧标注，Release 不会出现
                        if (BuildConfig.DEBUG && current == Route.Home) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    "Debug",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    AnimatedVisibility(
                        visible = !current.topLevel,
                        enter = expandHorizontally(motionTween<IntSize>(motion)) +
                            fadeIn(motionTween(motion)),
                        exit = shrinkHorizontally(motionTween<IntSize>(motion)) +
                            fadeOut(motionTween(motion)),
                    ) {
                        IconButton(onClick = { back() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回",
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            // 关键：外框高度固定为导航栏高度，导航只在框内滑进滑出。
            // 如果让它参与布局（有/无），Scaffold 的 innerPadding 会随之变化，
            // 内容就会被"顶"上去，表现出来就是抖动。
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(80.dp),
            ) {
                AnimatedVisibility(
                    visible = current.topLevel,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically(motionTween(motion)) { it } +
                        fadeIn(motionTween(motion)),
                    exit = slideOutVertically(motionTween(motion)) { it } +
                        fadeOut(motionTween(motion)),
                ) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        listOf(
                            Route.Home to Icons.Filled.Home,
                            Route.Settings to Icons.Filled.Settings,
                        ).forEach { (route, icon) ->
                            val selected = current == route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { if (!selected) go(route) },
                                icon = { Icon(icon, contentDescription = route.title) },
                                label = {
                                    Text(
                                        if (route == Route.Home) "主页" else "设置",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        AnimatedContent(
            targetState = current,
            transitionSpec = {
                val fade = motionTween<Float>(motion)
                val slide = motionTween<IntOffset>(motion)
                if (targetState.topLevel != initialState.topLevel) {
                    // 一级之间切换：不滑动，避免"跨页"错觉
                    fadeIn(fade) togetherWith fadeOut(fade)
                } else {
                    val dir = if (targetState.level > initialState.level) 1 else -1
                    (slideInHorizontally(slide) { it / 6 * dir } + fadeIn(fade)) togetherWith
                        (slideOutHorizontally(slide) { -it / 6 * dir } + fadeOut(fade))
                }
            },
            label = "route",
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) { route ->
            when (route) {
                Route.Home -> HomePage(tick)
                Route.Settings -> SettingsRoot { go(it) }
                Route.General -> SubPage(onBack = { back() }) { GeneralPage() }
                Route.ColorOS -> SubPage(onBack = { back() }) { ColorOSPage() }
                Route.AppSettings -> SubPage(onBack = { back() }) { AppSettingsPage() }
                Route.About -> SubPage(onBack = { back() }) { AboutPage() }
            }
        }
    }
}

/** 设置一级页：只有分组条目 */
@Composable
private fun SettingsRoot(onOpen: (Route) -> Unit) {
    SubPage(onBack = {}) {
        Spacer(Modifier.height(8.dp))
        SettingsCard {
            ListRow(
                icon = Icons.Filled.Settings,
                title = "通用",
            ) { onOpen(Route.General) }
            HorizontalDivider()
            ListRow(
                icon = Icons.Filled.Build,
                title = "系统适配",
            ) { onOpen(Route.ColorOS) }
            HorizontalDivider()
            ListRow(
                icon = Icons.Filled.Create,
                title = "应用设置",
            ) { onOpen(Route.AppSettings) }
        }

        Spacer(Modifier.height(12.dp))

        SettingsCard {
            ListRow(
                icon = Icons.Filled.Info,
                title = "关于",
            ) { onOpen(Route.About) }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ColorOSPage() {
    var showRestartHint by remember { mutableStateOf(false) }

    SettingsCard {
        ToggleRow(
            title = "放行 ColorOS 安装拦截",
            desc = "跳过 ColorOS「登录 OPPO 账号才能继续安装」这一拦截。非 ColorOS 机型可关闭，不影响使用。",
            key = Config.PASS_INTERCEPT,
            onChanged = { showRestartHint = true },
        )
    }

    if (showRestartHint) {
        RestartHintDialog { showRestartHint = false }
    }

}

/**
 * 二级页外壳：统一内边距与滚动，并支持右滑返回
 * （右滑是"回上一级"，不是切换一级页）
 */
@Composable
private fun SubPage(
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backThreshold = with(LocalDensity.current) { 72.dp.toPx() }
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Column(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, delta ->
                        dragAccum = (dragAccum + delta).coerceAtLeast(0f)
                    },
                    onDragEnd = {
                        if (dragAccum > backThreshold) onBack()
                        dragAccum = 0f
                    },
                    onDragCancel = { dragAccum = 0f },
                )
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        content = content,
    )
}

@Composable
private fun HomePage(tick: Int) {
    val ctx = LocalContext.current

    var rootAvailable by remember(tick) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(tick) {
        rootAvailable = withContext(Dispatchers.IO) { Shell.hasRoot(ctx) }
    }

    // Hook 启动后会来 provider 取配置（系统就绪后补读），取一次就写时间戳，
    // 这就是"模块真的在 system_server 里跑着"的证据
    // 时间戳只代表"最近一次读到配置"，超过 6 小时不再宣称生效
    val moduleActive = remember(tick) {
        val seenAt = Config.hookSeenAt(ctx)
        seenAt > 0L && System.currentTimeMillis() - seenAt < 6 * 60 * 60 * 1000L
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            ctx.startActivity(
                Intent(ctx, InstallActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        StatusCard(rootAvailable = rootAvailable, moduleActive = moduleActive)

        Spacer(Modifier.height(16.dp))

        Button(
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("选择安装包") }
    }
}

/**
 * 状态卡：参考 KernelSU 主页 StatusCard 的做法——
 * 正常用 secondaryContainer、异常用 errorContainer，内容色由 contentColorFor 推导，
 * 左侧图标表达三态（检测中 / 正常 / 异常）。
 */
@Composable
private fun StatusCard(
    rootAvailable: Boolean?,
    moduleActive: Boolean,
) {
    val loading = rootAvailable == null
    val healthy = rootAvailable == true && moduleActive

    val container = when {
        loading -> MaterialTheme.colorScheme.surfaceContainer
        healthy -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val content = if (loading) MaterialTheme.colorScheme.onSurface else contentColorFor(container)

    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    color = content,
                )
            } else {
                Icon(
                    imageVector = if (healthy) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
            }

            Spacer(Modifier.width(16.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        loading -> "检测中…"
                        healthy -> "运行正常"
                        else -> "需要处理"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        loading -> "正在检查 Root 与模块状态"
                        healthy -> "Root 可用 · 模块生效"
                        else -> buildList {
                            if (rootAvailable != true) add("Root 不可用")
                            if (!moduleActive) add("模块未生效")
                        }.joinToString(" · ")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = content.copy(alpha = 0.75f),
                )
            }
        }

        if (!loading && !healthy) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
                if (!moduleActive) {
                    Text(
                        "在 LSPosed 中启用本模块，作用域勾选「系统框架」，然后重启手机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = content.copy(alpha = 0.85f),
                    )
                }
                if (rootAvailable == false) {
                    Text(
                        "本应用强制要求 Root，未获得授权时无法安装。",
                        style = MaterialTheme.typography.bodySmall,
                        color = content.copy(alpha = 0.85f),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AboutPage() {
    val ctx = LocalContext.current
    val version = remember {
        runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull()
    }
    val icon = remember { ctx.applicationInfo.loadIcon(ctx.packageManager) }

    Column(Modifier.fillMaxWidth()) {
        // 头部：居中大图标 + 名称 + 版本（KernelSU / InstallerX 都是这个结构）
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                bitmap = icon.toBitmap(192, 192).asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(18.dp)),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                "BaoInstall",
                style = MaterialTheme.typography.headlineSmall,
            )
            if (!version.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "版本 $version",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(28.dp))

        SettingsCard {
            ListRow(
                title = "GitHub",
                leading = {
                    Icon(
                        painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                },
            ) { openUrl(ctx, GITHUB_URL) }
        }

        Spacer(Modifier.height(12.dp))

        SettingsCard {
            ListRow(
                icon = Icons.Filled.Person,
                title = "开发者",
                summary = "本应用的作者与维护者",
                trailing = {},
            )
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.dev_avatar),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape),
                )
                Spacer(Modifier.width(14.dp))
                Text("芝士🧀雪豹", style = MaterialTheme.typography.bodyLarge)
                // 推到行尾，和右侧开关/箭头对齐
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = { openUrl(ctx, GITHUB_URL) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = "GitHub 主页",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

private const val GITHUB_URL = "https://github.com/MeiYueKing/BaoInstall"

private fun openUrl(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

@Composable
private fun GeneralPage() {
    val ctx = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }
    var showInstallerDialog by remember { mutableStateOf(false) }
    var rootCommand by remember { mutableStateOf(Config.rootCommand(ctx)) }
    var showRestartHint by remember { mutableStateOf(false) }
    var installUi by remember(UiPrefs.version) { mutableStateOf(Config.installUi(ctx)) }
    val liveSupported = remember { InstallLiveService.isAvailable() }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // 系统仍不放行时用 Toast 说明，不弹虚拟弹窗
        if (!InstallLiveService.canPromote(ctx)) {
            Toast.makeText(
                ctx,
                "系统未授予流体云权限，安装进度将以普通通知展示",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    val installerMode = remember(UiPrefs.version) { Config.installerMode(ctx) }
    val installerPkg = remember(UiPrefs.version) { Config.installerPackage(ctx) }
    val installerLabel = installerPkg.ifBlank { "自定义包名" }

    Column {
        SettingsCard {
            ToggleRow(
                title = "接管系统安装入口",
                key = Config.TAKEOVER,
                onChanged = { showRestartHint = true },
            )
            HorizontalDivider()
            ToggleRow(
                title = "允许降级安装",
                key = Config.DOWNGRADE,
            )
            HorizontalDivider()
            ToggleRow(
                title = "安全校验",
                desc = "复制到缓存后比对原文件与副本的 SHA-256，能发现读取过程被截断或篡改。" +
                    "超过 800MB 的包只核对长度（回读整包太慢），并做结构与 CRC 检查。",
                key = Config.SECURITY_VERIFY,
            )
            // 设备不支持流体云（非 Android 16 / 系统未开放 Live Updates）时整项不出现
            if (liveSupported) {
                HorizontalDivider()
                DropdownRow(
                    title = "安装方式",
                    selected = installUi,
                    options = listOf("dialog" to "弹窗", "live" to "流体云"),
                    onSelect = { value ->
                        Config.setInstallUi(ctx, value)
                        installUi = value
                        UiPrefs.bump()
                        if (value == "live") requestLivePermissions(ctx, notifLauncher)
                    },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        SettingsCard {
            DropdownRow(
                title = "安装源伪装",
                selected = installerMode,
                options = listOf(
                    "none" to "不伪装",
                    "play" to "Google Play",
                    "system" to "系统安装器",
                    "custom" to installerLabel,
                ),
                onSelect = { value ->
                    Config.setInstallerMode(ctx, value)
                    UiPrefs.bump()
                    if (value == "custom") showInstallerDialog = true
                },
            )
        }

        Spacer(Modifier.height(12.dp))

        SettingsCard {
            ListRow(
                icon = Icons.Filled.Lock,
                title = "Root 命令",
                summary = rootCommand.ifBlank { "自动检测" },
            ) { showDialog = true }
        }
    }

    if (showRestartHint) {
        RestartHintDialog { showRestartHint = false }
    }


    if (showInstallerDialog) {
        TextInputDialog(
            title = "自定义安装源",
            description = "填安装器包名，例如 com.android.vending。留空表示不伪装。",
            initial = Config.installerPackage(ctx),
            placeholder = "com.example.installer",
            onDismiss = { showInstallerDialog = false },
            onConfirm = { value ->
                Config.setInstallerPackage(ctx, value)
                Config.setInstallerMode(ctx, if (value.isBlank()) "none" else "custom")
                UiPrefs.bump()
                showInstallerDialog = false
            },
        )
    }

    if (showDialog) {
        RootCommandDialog(
            initial = rootCommand,
            onDismiss = { showDialog = false },
            onConfirm = { value ->
                Config.setRootCommand(ctx, value)
                Shell.invalidateRootCache()
                rootCommand = value
                showDialog = false
            },
        )
    }
}

@Composable
private fun AppSettingsPage() {
    val ctx = LocalContext.current
    val theme = remember(UiPrefs.version) { Config.themeMode(ctx) }
    val speed = remember(UiPrefs.version) { Config.speedMode(ctx) }
    var cacheBytes by remember { mutableStateOf(-1L) }
    var cacheTick by remember { mutableIntStateOf(0) }
    var showPalette by remember { mutableStateOf(false) }
    val motion = LocalMotionMillis.current
    val dynamicColor = remember(UiPrefs.version) { Config.bool(ctx, Config.DYNAMIC_COLOR) }
    val seedColor = remember(UiPrefs.version) { Config.seedColor(ctx) }

    LaunchedEffect(cacheTick) {
        cacheBytes = withContext(Dispatchers.IO) { dirSize(ctx.cacheDir) }
    }

    SettingsCard {
        DropdownRow(
            title = "应用主题",
            selected = theme,
            options = listOf("auto" to "自动", "light" to "浅色", "dark" to "暗色"),
            onSelect = {
                Config.setThemeMode(ctx, it)
                UiPrefs.bump()
            },
        )
        HorizontalDivider()
        DropdownRow(
            title = "动画速度",
            selected = speed,
            options = listOf("fast" to "快", "normal" to "适中", "slow" to "慢"),
            onSelect = {
                Config.setSpeedMode(ctx, it)
                UiPrefs.bump()
            },
        )
    }

    // 主题色单独成组：和「应用主题」「动画速度」不是一类东西
    Spacer(Modifier.height(16.dp))
    Text(
        "主题色",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )

    SettingsCard {
        // 当前主题色
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (dynamicColor) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color(seedColor)
                        }
                    ),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("当前主题色", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (dynamicColor) "跟随壁纸" else "#%06X".format(seedColor and 0xFFFFFF),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider()

        ToggleRow(
            title = "壁纸取色",
            desc = "关闭后可自己挑主题色",
            key = Config.DYNAMIC_COLOR,
        )

        AnimatedVisibility(
            visible = !dynamicColor,
            enter = expandVertically(motionTween<IntSize>(motion)) + fadeIn(motionTween(motion)),
            exit = shrinkVertically(motionTween<IntSize>(motion)) + fadeOut(motionTween(motion)),
        ) {
            Column {
                HorizontalDivider()
                Column(Modifier.padding(vertical = 14.dp)) {
                    Text("自定义主题色", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PRESET_COLORS.forEach { argb ->
                            val picked = argb == seedColor
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .clickable {
                                        Config.setSeedColor(ctx, argb)
                                        UiPrefs.bump()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (picked) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }

                        // 自定义：进色环
                        Box(
                            Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                    shape = CircleShape,
                                )
                                .clickable { showPalette = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = "自定义颜色",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showPalette) {
        ColorWheelDialog(
            initial = seedColor,
            onSelect = {
                Config.setSeedColor(ctx, it)
                UiPrefs.bump()
                showPalette = false
            },
            onDismiss = { showPalette = false },
        )
    }

    Spacer(Modifier.height(12.dp))

    SettingsCard {
        ListRow(
            title = "清理缓存",
            summary = if (cacheBytes < 0) "计算中…" else formatBytes(cacheBytes),
        ) {
            ApkResolver.sweepStaleInbox(ctx)
            cacheTick++
        }
    }
}

/**
 * 色环取色：角度是色相，半径是饱和度，下方滑块调明度。
 * 比一排色块更接近"颜料盘"的直觉——想把颜色变淡就往圆心拖。
 */
@Composable
private fun ColorWheelDialog(
    initial: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val start = remember {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initial, it) }
    }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var saturation by remember { mutableFloatStateOf(start[1].coerceIn(0.08f, 1f)) }
    var value by remember { mutableFloatStateOf(start[2].coerceIn(0.35f, 1f)) }
    var showHexInput by remember { mutableStateOf(false) }
    val picked = Color.hsv(hue, saturation, value)

    fun update(position: Offset, width: Int, height: Int) {
        val radius = minOf(width, height) / 2f
        if (radius <= 0f) return
        val dx = position.x - width / 2f
        val dy = position.y - height / 2f
        val distance = hypot(dx, dy).coerceAtMost(radius)
        saturation = (distance / radius).coerceIn(0.02f, 1f)
        hue = ((Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() + 360f) % 360f)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义颜色") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(220.dp)
                        .pointerInput(Unit) {
                            detectTapGestures { update(it, size.width, size.height) }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { update(it, size.width, size.height) },
                                onDrag = { change, _ ->
                                    update(change.position, size.width, size.height)
                                },
                            )
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val radius = size.minDimension / 2f
                        drawCircle(
                            brush = Brush.sweepGradient(
                                listOf(
                                    Color.hsv(0f, 1f, 1f),
                                    Color.hsv(60f, 1f, 1f),
                                    Color.hsv(120f, 1f, 1f),
                                    Color.hsv(180f, 1f, 1f),
                                    Color.hsv(240f, 1f, 1f),
                                    Color.hsv(300f, 1f, 1f),
                                    Color.hsv(360f, 1f, 1f),
                                )
                            ),
                            radius = radius,
                        )
                        // 圆心到边缘：白 → 原色，形成饱和度
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(Color.White, Color.White.copy(alpha = 0f)),
                                center = center,
                                radius = radius,
                            ),
                            radius = radius,
                        )
                        if (value < 1f) {
                            drawCircle(
                                Color.Black.copy(alpha = (1f - value) * 0.85f),
                                radius = radius,
                            )
                        }
                        val angle = Math.toRadians(hue.toDouble())
                        val point = Offset(
                            x = center.x + cos(angle).toFloat() * saturation * radius,
                            y = center.y + sin(angle).toFloat() * saturation * radius,
                        )
                        drawCircle(Color.White, radius = 10f, center = point, style = Stroke(3f))
                        drawCircle(
                            Color.Black.copy(alpha = 0.35f),
                            radius = 12f,
                            center = point,
                            style = Stroke(1.5f),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(picked),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "#%06X".format(picked.toArgb() and 0xFFFFFF),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // 长按色值手动输入，省得在色环上一点点找
                        modifier = Modifier.pointerInput(Unit) {
                            detectTapGestures(onLongPress = { showHexInput = true })
                        },
                    )
                }

                Slider(
                    value = value,
                    onValueChange = { value = it },
                    valueRange = 0.35f..1f,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelect(picked.toArgb()) }) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )

    if (showHexInput) {
        TextInputDialog(
            title = "输入颜色代码",
            description = "支持 #RRGGBB 或 RRGGBB",
            initial = "#%06X".format(picked.toArgb() and 0xFFFFFF),
            placeholder = "#6750A4",
            onDismiss = { showHexInput = false },
            onConfirm = { input ->
                parseHexColor(input)?.let { argb ->
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(argb, hsv)
                    hue = hsv[0]
                    saturation = hsv[1].coerceIn(0.02f, 1f)
                    value = hsv[2].coerceIn(0.05f, 1f)
                }
                showHexInput = false
            },
        )
    }
}

/** 解析 #RRGGBB / RRGGBB，非法输入返回 null */
private fun parseHexColor(input: String): Int? {
    val clean = input.trim().removePrefix("#")
    if (clean.length != 6) return null
    val rgb = clean.toLongOrNull(16) ?: return null
    return (0xFF000000L or rgb).toInt()
}

/** 主题色预设，第 5 个位置留给「自定义」（进色环） */
private val PRESET_COLORS: List<Int> = listOf(
    0xFF6750A4L, 0xFF1B6EF3L, 0xFF00838FL, 0xFF2E7D32L,
    0xFFE8710AL, 0xFFC62828L,
).map { it.toInt() }

/** 递归统计目录占用；目录不存在按 0 算 */
private fun dirSize(dir: File): Long =
    if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.1f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** 点击整行，在行下方弹出下拉菜单（不是居中对话框） */
@Composable
private fun DropdownRow(
    title: String,
    selected: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selected }?.second ?: options.first().second

    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                current,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }

        // 锚点放在行尾，菜单就从右侧展开（空间不够时会自动往左收）
        Box(Modifier.align(Alignment.TopEnd)) {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
            options.forEach { (value, label) ->
                DropdownMenuItem(
                    text = {
                        Text(
                            label,
                            color = if (value == selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    trailingIcon = {
                        if (value == selected) {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                )
                }
            }
        }
    }
}

@Composable
private fun RootCommandDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    TextInputDialog(
        title = "Root 命令",
        description = "留空则自动探测（su、/system/bin/su 等）。某些 ROM 需要 suu -c 这类自定义前缀。",
        initial = initial,
        placeholder = "例如：suu -c",
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

/** 单行文本输入弹窗，Root 命令与自定义安装源共用 */
@Composable
private fun TextInputDialog(
    title: String,
    description: String,
    initial: String,
    placeholder: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = { Text(placeholder) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()) }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 流体云需要的权限：通知 + 提升为实时通知（后者是 Android 16 新增的运行时权限） */
private fun requestLivePermissions(
    ctx: android.content.Context,
    launcher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
) {
    val required = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            add("android.permission.POST_PROMOTED_NOTIFICATIONS")
        }
    }
    val missing = required.filter {
        ContextCompat.checkSelfPermission(ctx, it) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    if (missing.isNotEmpty()) launcher.launch(missing.toTypedArray())
}

/** 接管入口、放行拦截这两个开关由 system_server 侧生效，必须重启 */
@Composable
private fun RestartHintDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("需要重启") },
        text = {
            Text("这个开关作用在系统框架进程里，改动要重启手机后才会生效。")
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
}

@Composable
private fun ListRow(
    title: String,
    summary: String? = null,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(16.dp))
        } else if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else {
            Text(
                "›",
                fontSize = 22.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    key: String,
    desc: String? = null,
    onChanged: ((Boolean) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var checked by remember { mutableStateOf(Config.bool(ctx, key)) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (desc != null) {
                Text(
                    desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = {
                checked = it
                Config.setBool(ctx, key, it)
                UiPrefs.bump()
                onChanged?.invoke(it)
            },
        )
    }
}

package bao.omk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.widget.Toast
import androidx.core.graphics.drawable.toBitmap
import bao.omk.BuildConfig
import bao.omk.config.Config
import bao.omk.installer.ApkResolver
import bao.omk.installer.InstallEngine
import bao.omk.installer.InstallJob
import bao.omk.installer.InstallOutcome
import bao.omk.installer.InstallProgress
import bao.omk.installer.PackageInspector
import bao.omk.installer.PackageMeta
import android.os.SystemClock
import bao.omk.installer.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 流体云安装：用 Android 16 的 Live Updates（`Notification.ProgressStyle`）承载整个过程。
 *
 * 四个阶段全部在通知里完成，没有界面：
 * 1. 读取安装包
 * 2. 是否安装（带「取消 / 安装」按钮）
 * 3. 安装中（进度）
 * 4. 结果（成功带「打开」，5 秒后自动收起；失败常驻并显示原因）
 */
class InstallLiveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var files: List<File> = emptyList()
    private var meta: PackageMeta? = null
    /**
     * 任务状态机。解析/复制阶段也必须占锁——之前只靠 installing，
     * 解析期间来第二个请求会直接 resetTask() 覆盖第一个任务。
     */
    private enum class TaskState { IDLE, PREPARING, READY, INSTALLING }

    private val stateLock = Any()

    @Volatile
    private var state = TaskState.IDLE

    /** 当前安装协程，取消时要真的取消掉，不能只弹个通知 */
    private var installJob: Job? = null

    /** 图标解码一次就够，别在每次进度刷新时重做 */
    private var iconBitmap: Bitmap? = null
    /** 进度没变化就不重复发通知 */
    private var lastProgressKey: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_INSTALL -> {
                synchronized(stateLock) {
                    if (state != TaskState.READY || files.isEmpty()) return START_NOT_STICKY
                    state = TaskState.INSTALLING
                }
                installJob = scope.launch { runInstall() }
                return START_NOT_STICKY
            }

            ACTION_DISMISS -> {
                stopEverything()
                return START_NOT_STICKY
            }

            ACTION_CANCEL -> {
                cancelInstall()
                return START_NOT_STICKY
            }
        }

        // 同一时刻只允许一个任务：上一单还在装就直接告知，不要覆盖它的状态
        synchronized(stateLock) {
            if (state != TaskState.IDLE) {
                Toast.makeText(this, "已有安装任务在进行中", Toast.LENGTH_SHORT).show()
                return START_NOT_STICKY
            }
            state = TaskState.PREPARING
        }
        // 进入新任务前，inbox 里的一切都是上一轮遗留（状态机保证此刻没有任务在跑）
        ApkResolver.cleanupAllTasks(this)
        // 上一单的 files / meta / 图标 / 进度必须清干净，
        // 否则新任务会沿用旧包的信息（典型表现：通知里图标还是上一个应用）
        resetTask()

        // 首次进入：先满足前台服务契约，再读包
        startForeground(NOTIFICATION_ID, readingNotification(null))
        // 复制 1.5GB 也要几十秒，这期间同样会被冻结，看门狗必须从任务一开始就盯着
        startFreezeWatchdog()
        val uris = collectUris(intent)
        if (uris.isEmpty()) {
            stopEverything()
            return START_NOT_STICKY
        }
        scope.launch { prepare(uris) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---------- 流程 ----------

    private suspend fun prepare(uris: List<Uri>) {
        try {
            var lastPercent = -1
            // 复制是纯阻塞 I/O，超时/取消不会自动生效，这里把取消转成异常抛出去
            val currentJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            val resolved = withTimeoutOrNull(5 * 60 * 1000L) {
                withContext(Dispatchers.IO) {
                ApkResolver.resolve(
                    ctx = this@InstallLiveService,
                    uris = uris,
                    onCopyProgress = { copied, total ->
                        if (total > 0) {
                            val percent = (copied * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                notify(readingNotification(percent))
                            }
                        }
                    },
                    onCheck = {
                        if (currentJob?.isActive == false) {
                            throw kotlinx.coroutines.CancellationException("任务已取消")
                        }
                    },
                )
                }
            }
            if (resolved == null) {
                showFailure("读取安装包超时（5 分钟），请重试")
                return
            }
            if (resolved.isEmpty()) {
                showFailure("没有解析到可安装的 APK")
                return
            }
            files = resolved
            // 解析 APK 也可能被冻结卡住，给个上限，不要把通知永远停在 100%
            meta = withTimeoutOrNull(60_000) {
                withContext(Dispatchers.IO) {
                    PackageInspector.inspect(this@InstallLiveService, resolved.first(), resolved.size)
                }
            }
            synchronized(stateLock) { state = TaskState.READY }
            notify(confirmNotification())
        } catch (t: Throwable) {
            // 读不到文件（比如 scoped storage 限制）不能把进程带崩
            showFailure(t.message ?: "无法读取安装包")
        }
    }

    private suspend fun runInstall() {
        try {
            doInstall()
        } catch (c: kotlinx.coroutines.CancellationException) {
            // 服务被回收/任务被覆盖时协程会被取消，这不是安装失败，
            // 不要因此弹一条 "Job was cancelled"，也不要把状态卡死在 installing
            throw c
        } catch (t: Throwable) {
            showFailure(describeFailure(t))
        } finally {
            synchronized(stateLock) { state = TaskState.IDLE }
        }
    }

    /**
     * 安装本身走已验证的阻塞式 su（弹窗模式用的就是它，没出过问题）。
     *
     * 之前把 pm 放进 setsid 出去的子 shell，install-write 会报
     * "Failed transaction (2147483646)"（系统 API 事务被拒），所以不再那么做。
     * 冻结问题换成另一种解法：单独起一个 root 看门狗，每秒把本应用的
     * cgroup.freeze 写回 0。看门狗在 root cgroup 里，不受应用冻结影响。
     */
    private suspend fun doInstall() {
        notify(installingNotification(InstallProgress(InstallProgress.Stage.WRITING)))
        val outcome = try {
            val job = InstallJob(
                files = files,
                packageName = meta?.packageName,
                downgrade = Config.bool(this, Config.DOWNGRADE),
            )
            InstallEngine.install(this, job) { progress ->
                val key = "${progress.stage}-${progress.writtenSplits}/${progress.totalSplits}-${progress.fraction}"
                if (key != lastProgressKey) {
                    lastProgressKey = key
                    notify(installingNotification(progress))
                }
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            InstallOutcome(false, describeFailure(t), "root", 0)
        }

        ApkResolver.cleanupTask(files)
        ApkResolver.cleanupLastTask()
        recordLastInstall(outcome)
        if (outcome.success) showSuccess() else showFailure(outcome.message)
    }

    /**
     * 冻结看门狗：每秒 `echo 0 > cgroup.freeze`。
     * 它自己跑在 root cgroup（0::/），应用被冻结时它照常运行，
     * 从而让应用的协程和通知一直活着。
     */
    private var watchdogFlag: File? = null

    private fun startFreezeWatchdog() {
        val flag = File(cacheDir, "freeze_watchdog.stop")
        flag.delete()
        watchdogFlag = flag
        // 只杀带 bao_wd_loop 标记的旧看门狗。
        // 用 [b] 的写法让 pkill 自身命令行不匹配，避免把自己的父 shell 一起杀掉
        Shell.su(this, "pkill -f 'bao_wd_[l]oop' >/dev/null 2>&1; true")
        val uid = applicationInfo.uid
        val script = buildString {
            append("# bao_wd_loop\n")
            append("i=0\n")
            append("while [ \$i -lt 1800 ]; do ")
            append("[ -f ").append(Shell.quote(flag.absolutePath)).append(" ] && exit 0; ")
            // 应用进程不在了就没必要继续解冻
            append("[ -d /proc/").append(android.os.Process.myPid()).append(" ] || exit 0; ")
            append("( echo 0 > /sys/fs/cgroup/apps/uid_").append(uid).append("/cgroup.freeze ) 2>/dev/null; ")
            append("sleep 1; i=\$((i+1)); done")
        }
        Shell.suDetached(this, script, "/dev/null")
    }

    private fun stopFreezeWatchdog() {
        runCatching { watchdogFlag?.createNewFile() }
        watchdogFlag = null
    }

    private fun cancelInstall() {
        stopFreezeWatchdog()
        // 先明确告诉用户"正在取消"，大包删除要几秒，不能静默消失
        notify(cancellingNotification())
        val taskFiles = files
        // 真正取消：协程 + 正在跑的 su 命令 + 未提交的会话
        installJob?.cancel()
        installJob = null
        scope.launch {
            withContext(Dispatchers.IO) {
                Shell.abortRunning()
                // files 可能还没赋值（读取阶段取消），所以两条路都清
                ApkResolver.cleanupTask(taskFiles)
                ApkResolver.cleanupLastTask()
            }
            delay(400)
            stopEverything()
            resetTask()
        }
    }

    private fun cancellingNotification(): Notification =
        baseBuilder("正在取消安装…", "正在取消安装")
            .setStyle(
                Notification.ProgressStyle()
                    .setProgressIndeterminate(true)
                    .setStyledByProgress(true),
            )
            .setRequestPromotedOngoing(true)
            .setShortCriticalText("取消中")
            .build()

    private suspend fun showSuccess() {
        stopFreezeWatchdog()
        // 结果仍在胶囊里显示：保持 promoted + ongoing，5 秒后再收
        notify(successNotification())
        delay(5_000)
        stopEverything()
        resetTask()
    }

    private fun showFailure(reason: String) {
        synchronized(stateLock) { state = TaskState.IDLE }
        stopFreezeWatchdog()
        notifyResult(failureNotification(reason))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        resetTask()
    }

    // ---------- 通知 ----------

    private fun baseBuilder(title: String, text: String? = null): Notification.Builder {
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_blank)
            .setContentTitle(title)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (text != null) builder.setContentText(text)
        largeIcon()?.let { builder.setLargeIcon(it) }
        return builder
    }

    private fun readingNotification(percent: Int?): Notification =
        baseBuilder(
            "正在读取安装包…",
            if (percent != null) "正在读取安装包 $percent%" else "正在读取安装包",
        )
            .setStyle(
                if (percent != null) {
                    Notification.ProgressStyle()
                        .setProgress(percent.coerceIn(0, 100))
                        .setStyledByProgress(true)
                } else {
                    Notification.ProgressStyle()
                        .setProgressIndeterminate(true)
                        .setStyledByProgress(true)
                },
            )
            .setRequestPromotedOngoing(true)
            .setShortCriticalText("读取中")
            .build()

    private fun confirmNotification(): Notification {
        val label = meta?.label ?: "该应用"
        val text = meta?.let { m ->
            listOfNotNull(
                m.versionName?.let { "版本 $it" },
                if (m.isUpgrade) "覆盖安装" else null,
            ).joinToString(" · ").ifBlank { null }
        }
        return baseBuilder("是否安装「$label」", text)
            .setStyle(
                Notification.ProgressStyle()
                    .setProgress(0)
                    .setStyledByProgress(true),
            )
            .setRequestPromotedOngoing(true)
            .setShortCriticalText("待确认")
            .addAction(action("安装", ACTION_INSTALL, 1))
            .addAction(action("取消", ACTION_CANCEL, 2))
            .build()
    }

    /** 文案与进度和弹窗模式完全一致：写入 → 正在写入 x/y；commit → 正在安装… */
    private fun installingNotification(progress: InstallProgress): Notification {
        val label = meta?.label ?: "应用"
        val text = when {
            progress.stage == InstallProgress.Stage.COMMITTING -> "正在安装…"
            progress.totalSplits > 1 -> "正在写入 ${progress.writtenSplits}/${progress.totalSplits}"
            else -> "正在写入…"
        }
        val percent = progress.fraction?.let { (it * 100).toInt() }
        val style = Notification.ProgressStyle().setStyledByProgress(true)
        if (percent != null) {
            style.setProgress(percent.coerceIn(0, 100))
        } else {
            style.setProgressIndeterminate(true)
        }
        return baseBuilder("正在安装「$label」", text)
            .setStyle(style)
            .setRequestPromotedOngoing(true)
            .setShortCriticalText("安装中")
            // 大包要几分钟，装到一半也得能停
            .addAction(action("取消", ACTION_CANCEL, 4))
            .build()
    }

    /** 只保留一份"最近一次安装"的记录，方便出问题时直接看 */
    private fun recordLastInstall(outcome: InstallOutcome) {
        if (!BuildConfig.DEBUG_LOG) return
        runCatching {
            val dir = getExternalFilesDir(null) ?: return
            File(dir, "last_install.txt").writeText(
                buildString {
                    appendLine("time=" + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(java.util.Date()))
                    appendLine("package=" + (meta?.packageName ?: "?"))
                    appendLine("label=" + (meta?.label ?: "?"))
                    appendLine("success=" + outcome.success)
                    appendLine("channel=" + outcome.channel)
                    appendLine("elapsedMs=" + outcome.elapsedMs)
                    appendLine("message=" + outcome.message)
                },
            )
        }
    }

    /** 协程被取消不是安装本身的错，别把 "Job was cancelled" 直接抛给用户 */
    private fun describeFailure(t: Throwable): String = when (t) {
        is kotlinx.coroutines.CancellationException -> "安装被中断（应用被系统回收或任务被新的安装覆盖）"
        else -> t.message ?: "安装失败"
    }

    /** 清空上一单的所有状态 */
    private fun resetTask() {
        files = emptyList()
        meta = null
        iconBitmap = null
        lastProgressKey = null
    }

    private fun largeIcon(): Bitmap? {
        iconBitmap?.let { return it }
        val bitmap = meta?.icon?.let { runCatching { it.toBitmap(96, 96) }.getOrNull() }
        iconBitmap = bitmap
        return bitmap
    }

    private fun successNotification(): Notification {
        val label = meta?.label ?: "应用"
        val b = baseBuilder("$label 安装成功", "点击打开")
            .setOngoing(true)
            .setStyle(
                Notification.ProgressStyle()
                    .setProgress(100)
                    .setStyledByProgress(true),
            )
            .setRequestPromotedOngoing(true)
            .setShortCriticalText("已安装")
        launchIntent()?.let { b.addAction(Notification.Action.Builder(null, "打开", it).build()) }
        b.addAction(action("关闭", ACTION_DISMISS, 4))
        return b.build()
    }

    private fun failureNotification(reason: String): Notification {
        val label = meta?.label ?: "应用"
        // 失败也要走胶囊：promoted + ongoing + ProgressStyle 三个都留着，
        // 只给一个「关闭」，否则用户没法把这条常驻通知去掉
        return baseBuilder("$label 安装失败", reason)
            .setOngoing(true)
            .setStyle(
                Notification.ProgressStyle()
                    .setProgress(0)
                    .setStyledByProgress(true),
            )
            .setRequestPromotedOngoing(true)
            .setShortCriticalText("安装失败")
            .addAction(action("关闭", ACTION_DISMISS, 5))
            .build()
    }

    private fun action(title: String, action: String, requestCode: Int): Notification.Action {
        val intent = Intent(this, InstallLiveService::class.java).setAction(action)
        val pending = PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(null, title, pending).build()
    }

    /** 安装成功后「打开」的目标 */
    private fun launchIntent(): PendingIntent? {
        val pkg = meta?.packageName ?: return null
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            this,
            3,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notify(notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    /** 结果通知单独一个 id，不和前台服务的通知捆绑 */
    private fun notifyResult(notification: Notification) {
        getSystemService(NotificationManager::class.java)
            .notify(RESULT_NOTIFICATION_ID, notification)
    }

    private fun stopEverything() {
        synchronized(stateLock) { state = TaskState.IDLE }
        stopFreezeWatchdog()
        stopForeground(STOP_FOREGROUND_REMOVE)
        // 结果通知是独立 id，也要一起收掉，否则点「关闭」只关了前台那条
        getSystemService(NotificationManager::class.java).apply {
            cancel(NOTIFICATION_ID)
            cancel(RESULT_NOTIFICATION_ID)
        }
        stopSelf()
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "流体云安装",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "用流体云承载安装流程"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun collectUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = mutableListOf<Uri>()
        intent.data?.let { uris += it }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris += it }
            }
        }
        return uris.distinct()
    }

    companion object {
        private const val CHANNEL_ID = "install_live"
        private const val NOTIFICATION_ID = 2001
        private const val RESULT_NOTIFICATION_ID = 2002

        private const val ACTION_INSTALL = "bao.omk.action.LIVE_INSTALL"
        private const val ACTION_CANCEL = "bao.omk.action.LIVE_CANCEL"
        private const val ACTION_DISMISS = "bao.omk.action.LIVE_DISMISS"

        private const val MIME = "application/vnd.android.package-archive"

        /** 服务是否在运行：弹窗关闭时用它判断能否清空 inbox */
        @Volatile
        var isRunning = false
            private set

        /** 设备是否具备流体云能力（Android 16 的 Live Updates） */
        fun isAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

        /** 系统是否允许本应用把通知提升为流体云；未授权时只能以普通常驻通知展示 */
        fun canPromote(ctx: Context): Boolean {
            if (!isAvailable()) return false
            val manager = ctx.getSystemService(NotificationManager::class.java) ?: return false
            return runCatching { manager.canPostPromotedNotifications() }.getOrDefault(false)
        }

        /** 没有通知权限时流体云什么都看不到，此时必须回落到弹窗 */
        fun notificationsAllowed(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
            return ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }

        fun start(ctx: Context, uris: List<Uri>) {
            if (uris.isEmpty()) return
            val first = uris.first()
            val intent = Intent(ctx, InstallLiveService::class.java).apply {
                setDataAndType(first, MIME)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (uris.size > 1) {
                    val clip = ClipData.newRawUri("uris", first)
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    clipData = clip
                }
            }
            ctx.startForegroundService(intent)
        }
    }
}

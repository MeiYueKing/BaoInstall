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
import androidx.core.graphics.drawable.toBitmap
import bao.omk.config.Config
import bao.omk.installer.ApkResolver
import bao.omk.installer.InstallEngine
import bao.omk.installer.InstallJob
import bao.omk.installer.InstallProgress
import bao.omk.installer.PackageInspector
import bao.omk.installer.PackageMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private var installing = false

    /** 图标解码一次就够，别在每次进度刷新时重做 */
    private var iconBitmap: Bitmap? = null
    /** 进度没变化就不重复发通知 */
    private var lastProgressKey: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_INSTALL -> {
                if (!installing && files.isNotEmpty()) {
                    installing = true
                    scope.launch { runInstall() }
                }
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

        // 首次进入：先满足前台服务契约，再读包
        startForeground(NOTIFICATION_ID, readingNotification())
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
            val resolved = withContext(Dispatchers.IO) {
                ApkResolver.resolve(this@InstallLiveService, uris)
            }
            if (resolved.isEmpty()) {
                showFailure("没有解析到可安装的 APK")
                return
            }
            files = resolved
            meta = withContext(Dispatchers.IO) {
                PackageInspector.inspect(this@InstallLiveService, resolved.first(), resolved.size)
            }
            notify(confirmNotification())
        } catch (t: Throwable) {
            // 读不到文件（比如 scoped storage 限制）不能把进程带崩
            showFailure(t.message ?: "无法读取安装包")
        }
    }

    private suspend fun runInstall() {
        try {
            doInstall()
        } catch (t: Throwable) {
            showFailure(t.message ?: "安装失败")
        }
    }

    private suspend fun doInstall() {
        notify(installingNotification(InstallProgress(InstallProgress.Stage.WRITING)))
        val job = InstallJob(
            files = files,
            packageName = meta?.packageName,
            downgrade = Config.bool(this, Config.DOWNGRADE),
        )
        val outcome = InstallEngine.install(this, job) { progress ->
            val key = "${progress.stage}-${progress.writtenSplits}/${progress.totalSplits}-${progress.fraction}"
            if (key != lastProgressKey) {
                lastProgressKey = key
                notify(installingNotification(progress))
            }
        }
        ApkResolver.cleanupCache(this)

        if (outcome.success) showSuccess() else showFailure(outcome.message)
    }

    private fun cancelInstall() {
        // 先明确告诉用户"正在取消"，大包删除要几秒，不能静默消失
        notify(cancellingNotification())
        scope.launch {
            withContext(Dispatchers.IO) { ApkResolver.cleanupCache(this@InstallLiveService) }
            delay(400)
            stopEverything()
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
        // 结果仍在胶囊里显示：保持 promoted + ongoing，5 秒后再收
        notify(successNotification())
        delay(5_000)
        stopEverything()
    }

    private fun showFailure(reason: String) {
        notifyResult(failureNotification(reason))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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

    private fun readingNotification(): Notification =
        baseBuilder("正在读取安装包…", "正在读取安装包")
            .setStyle(
                Notification.ProgressStyle()
                    .setProgressIndeterminate(true)
                    .setStyledByProgress(true),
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
            .build()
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
        return baseBuilder("$label 安装失败", reason)
            .setOngoing(false)
            .setAutoCancel(true)
            .setShortCriticalText("安装失败")
            .setStyle(Notification.BigTextStyle().bigText(reason))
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
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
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

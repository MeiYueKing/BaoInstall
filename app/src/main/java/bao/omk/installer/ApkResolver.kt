package bao.omk.installer

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.OpenableColumns
import bao.omk.util.Log
import java.security.MessageDigest
import bao.omk.config.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipFile

/**
 * 把外部 Uri（content:// 或 file://）统一落成可读的本地文件。
 * 支持 .apk、.apks、.xapk、.apkm 以及普通 zip 里的多个 apk。
 *
 * 所有落盘都带大小上限：入口 Uri 是外部应用给的，
 * 不做限制的话一个 zip 炸弹或无限流就能把手机存储写满。
 */
object ApkResolver {

    private const val INBOX = "inbox"

    /**
     * 没有固定的大小上限，改为按剩余空间动态计算：
     * 安装要占两份空间——我们缓存里一份，pm 的 staging 目录（/data/app/vmdl*）一份，
     * 所以只取可用空间的 40%，剩下的留给 pm。
     * ABS_MAX 只是防止剩余空间极大时无节制复制。
     */
    private const val SPACE_RATIO = 0.4
    private const val ABS_MAX_BYTES = 8L * 1024 * 1024 * 1024

    /** 分包数量上限，防止构造上万个条目的压缩包 */
    private const val MAX_ENTRIES = 200

    /** 最近一次解析用的任务目录：取消时可能 files 还没赋值，靠它兜底清理 */
    @Volatile
    private var lastTaskDir: File? = null

    /** 一次最多接收的 Uri 数量 */
    private const val MAX_URIS = 20

    /** 超过这个体积不再做"读回副本再算哈希"，1.5GB 读一遍在低电量/冻结下会拖很久 */
    private const val HASH_READBACK_LIMIT = 800L * 1024 * 1024

    fun resolve(
        ctx: Context,
        uris: List<Uri>,
        onCopyProgress: ((copied: Long, total: Long) -> Unit)? = null,
        onCheck: (() -> Unit)? = null,
    ): List<File> {
        // 每次解析独立目录：并行任务不会互相删文件，失败时也只清自己的
        val dir = File(File(ctx.cacheDir, INBOX), UUID.randomUUID().toString().take(8))
        dir.mkdirs()
        lastTaskDir = dir
        sweepStaleInbox(ctx)

        val collected = mutableListOf<File>()
        var budget = cacheBudget(ctx)

        if (uris.size > MAX_URIS) {
            error("一次最多选择 $MAX_URIS 个安装包（本次 ${uris.size} 个），请分批安装")
        }
        uris.forEach { uri ->
            val name = displayName(ctx, uri) ?: "package.apk"
            val file = copyTo(ctx, uri, dir, name, budget, onCopyProgress, onCheck)
            budget -= file.length()
            if (file.name.endsWith(".apk", ignoreCase = true) || !looksLikeZip(file)) {
                collected += file
            } else {
                val extracted = unzipApks(file, File(dir, "unz_" + UUID.randomUUID()), budget)
                budget -= extracted.sumOf { it.length() }
                collected += extracted
            }
        }
        val result = collected.distinct()
        // 多个包必须属于同一个应用，否则会把两个独立 APK 塞进同一个会话
        validatePackageSet(ctx, result)
        // 结构检查（空壳包 / 缺 manifest / CRC 损坏）——属于「读取安装包」的一部分
        if (Config.securityVerify(ctx)) {
            result.firstNotNullOfOrNull { ApkVerify.check(it) }?.let { reason ->
                result.forEach { it.delete() }
                error("安装包检查未通过：$reason")
            }
        }
        return try {
            orderBaseFirst(ctx, filterSplits(ctx, result))
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    /**
     * 清掉 inbox 下所有任务目录。
     * 只在"确认当前没有任何任务在跑"的地方调用（服务进入新任务前）。
     */
    fun cleanupAllTasks(ctx: Context) {
        runCatching {
            val inbox = File(ctx.cacheDir, INBOX)
            val dirs = inbox.listFiles().orEmpty()
            val ok = dirs.count { it.deleteRecursively() }
            // 容器目录本身也收掉，下次解析会重新建
            if (inbox.exists() && inbox.list()?.isEmpty() != false) inbox.delete()
            if (Log.ENABLED) Log.i("ApkResolver", "cleanupAllTasks: ${dirs.size} 个目录，删除 $ok 个")
        }
        lastTaskDir = null
    }

    /** 清掉最近一次任务的目录（文件可能还在写，也可能 files 压根没赋值） */
    fun cleanupLastTask() {
        val dir = lastTaskDir ?: return
        lastTaskDir = null
        if (dir.parentFile?.name == INBOX) runCatching { dir.deleteRecursively() }
    }

    /** 落地的多个包必须同属一个应用：包名一致、只有一个主包、分包名不重复 */
    private fun validatePackageSet(ctx: Context, files: List<File>) {
        if (files.size <= 1) return
        val infos = files.map { file ->
            runCatching {
                ctx.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            }.getOrNull()
        }
        val names = infos.mapNotNull { it?.packageName }.distinct()
        if (names.size > 1) {
            error("选中的安装包属于不同应用（${names.joinToString()}），请分别安装")
        }
        val baseCount = infos.count { it?.splitNames.isNullOrEmpty() }
        if (baseCount > 1) error("包含多个主包，无法合并成一次安装")
        // 只有 base 才能创建安装会话；只有 split 的输入应当在这里就拦住
        if (baseCount == 0) error("缺少主包（base.apk），无法安装")
        val splitNames = infos.flatMap { it?.splitNames?.toList().orEmpty() }
        if (splitNames.size != splitNames.distinct().size) error("存在重复的分包名，安装包可能已损坏")
    }

    /** 清掉上一次进程被杀留下的残留目录（只处理 1 小时前的，避免误删正在用的） */
    fun sweepStaleInbox(ctx: Context) {
        runCatching {
            val cutoff = System.currentTimeMillis() - 10 * 60 * 1000L
            val inbox = File(ctx.cacheDir, INBOX)
            inbox.listFiles()?.forEach { if (it.lastModified() < cutoff) it.deleteRecursively() }
            // 崩溃/被杀时留下的命令脚本
            ctx.cacheDir.listFiles { f -> f.name.startsWith("BAOCMD_") }
                ?.forEach { if (it.lastModified() < cutoff) it.delete() }
        }
    }

    /** 本次可用预算：缓存目录所在分区剩余空间的 40% */
    private fun cacheBudget(ctx: Context): Long {
        val usable = runCatching {
            StatFs(ctx.cacheDir.absolutePath).availableBytes
        }.getOrDefault(0L)
        // 拿不到可用空间时不能当成"空间充足"：退回一个保守上限，宁可拒大包也不写满分区
        if (usable <= 0L) {
            if (Log.ENABLED) Log.i("ApkResolver", "无法获取可用空间，退回保守预算 512MB")
            return 512L * 1024 * 1024
        }
        return minOf(ABS_MAX_BYTES, (usable * SPACE_RATIO).toLong())
    }

    private val ABI_TOKENS = listOf(
        "arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86", "mips64", "mips",
    )

    private val DENSITY_DPI = linkedMapOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640,
        "nodpi" to 0,
    )

    /**
     * 分包筛选。
     *
     * .xapk / .apks 里常同时包含多个 ABI 的 config split，
     * 全部塞进同一个 session 会被 PMS 以"split 与设备不兼容"直接拒装。
     * 密度分包同理：同一类型的 config split 只能有一个。
     */
    private fun filterSplits(ctx: Context, files: List<File>): List<File> {
        if (files.size <= 1) return files
        val base = files.filter { isBaseApk(ctx, it) }
        val rest = files.filterNot { it in base }
        if (rest.isEmpty()) return files

        val deviceAbis = Build.SUPPORTED_ABIS.map { it.replace('-', '_').lowercase() }
        val deviceDensity = deviceDensityToken(ctx)

        val abiPool = mutableListOf<File>()
        val densityPool = mutableListOf<File>()
        val others = mutableListOf<File>()

        rest.forEach { file ->
            val abi = abiTokenOf(ctx, file)
            when {
                abi != null -> abiPool += file
                densityTokenOf(ctx, file) != null -> densityPool += file
                else -> others += file
            }
        }

        val keptAbi = when {
            abiPool.isEmpty() -> emptyList()
            else -> {
                // 按 Build.SUPPORTED_ABIS 的顺序取第一个匹配，多个 ABI split 只能留一个
                val best = deviceAbis.firstNotNullOfOrNull { abi ->
                    abiPool.firstOrNull { abiTokenOf(ctx, it) == abi }
                }
                // 一个都不匹配说明这个包不支持本机，硬塞一个只会导致 INSTALL_FAILED_NO_MATCHING_ABIS
                if (best == null) error("安装包里的 ABI 分包与本机都不匹配（设备支持 ${deviceAbis.joinToString()}）")
                listOf(best)
            }
        }

        val keptDensity = when {
            densityPool.size <= 1 -> densityPool
            else -> (densityPool.filter { densityTokenOf(ctx, it) == deviceDensity } +
                densityPool.filter { densityTokenOf(ctx, it) == "nodpi" }).distinct().ifEmpty {
                // 没有完全匹配就取最接近的一档，nodpi 始终保留
                val closest = densityPool
                    .filter { densityTokenOf(ctx, it) != "nodpi" }
                    .minByOrNull { dpiDistance(it, ctx) }
                listOfNotNull(closest) + densityPool.filter { densityTokenOf(ctx, it) == "nodpi" }
            }
        }

        val dropped = files.size - (base.size + keptAbi.size + keptDensity.size + others.size)
        if (dropped > 0 && Log.ENABLED) {
            Log.i("ApkResolver", "已按设备筛选掉 $dropped 个不兼容分包")
        }
        return base + keptAbi + keptDensity + others
    }

    private fun splitTokenOf(ctx: Context, file: File): String = runCatching {
        ctx.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?.splitNames?.firstOrNull()
            ?: file.name
    }.getOrDefault(file.name).lowercase()

    /**
     * 取分包名里出现的"完整密度档位"。
     * 不能直接用 contains：xhdpi 里包含 hdpi，xxhdpi 里又包含 xhdpi，会跨档误匹配。
     * 这里按分隔符切词后做等值比较。
     */
    private fun densityTokenOf(ctx: Context, file: File): String? {
        val parts = splitTokenOf(ctx, file)
            .split('_', '-', '.', '/')
            .filter { it.isNotBlank() }
        return parts.firstOrNull { DENSITY_DPI.containsKey(it) }
    }

    /** 同理，ABI token 也要精确匹配，避免 armeabi 命中 armeabi_v7a 之外的歧义 */
    private fun abiTokenOf(ctx: Context, file: File): String? {
        val parts = splitTokenOf(ctx, file)
            .split('_', '-', '.', '/')
            .filter { it.isNotBlank() }
            .toMutableList()
        // arm64_v8a / armeabi_v7a 这类是两段，拼起来再比
        val joined = parts.zipWithNext { a, b -> "${a}_$b" }
        return (joined + parts).firstOrNull { it in ABI_TOKENS }
    }

    private fun deviceDensityToken(ctx: Context): String {
        val dpi = ctx.resources.displayMetrics.densityDpi
        return DENSITY_DPI.entries
            .filter { it.value > 0 }
            .minByOrNull { kotlin.math.abs(it.value - dpi) }!!
            .key
    }

    private fun dpiDistance(file: File, ctx: Context): Int {
        val token = densityTokenOf(ctx, file)
        val value = token?.let { DENSITY_DPI[it] } ?: 640
        return kotlin.math.abs(value - ctx.resources.displayMetrics.densityDpi)
    }

    /** 只清掉某个任务自己的目录（解析时建的 UUID 子目录） */
    fun cleanupTask(files: List<File>) {
        val dirs = files.mapNotNull { it.parentFile }.distinct()
            .filter { it.parentFile?.name == INBOX }
        dirs.forEach { dir ->
            val ok = runCatching { dir.deleteRecursively() }.getOrDefault(false)
            if (Log.ENABLED) Log.i("ApkResolver", "cleanupTask: ${dir.name} 删除=$ok 剩余=${dir.list()?.size ?: -1}")
        }
    }

    /**
     * 清掉落地的安装包。三处调用：解析前、安装结束（finally）、应用启动时扫一遍，
     * 保证即使上次安装到一半进程被杀，也不会把 APK 一直留在缓存里。
     */
    fun cleanupCache(ctx: Context) {
        runCatching { File(ctx.cacheDir, INBOX).deleteRecursively() }
    }

    /**
     * 应用启动时扫一遍残留：上次安装若被系统杀进程，缓存里会留下 APK。
     * 安装过程中用户切回主界面的窗口极窄，这里直接全清，逻辑更简单。
     */
    fun sweepCache(ctx: Context) {
        // 只清过期目录：正在安装的任务目录不能被别人的清理删掉
        sweepStaleInbox(ctx)
    }

    private fun displayName(ctx: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun copyTo(
        ctx: Context,
        uri: Uri,
        dir: File,
        name: String,
        limit: Long,
        onCopyProgress: ((Long, Long) -> Unit)? = null,
        onCheck: (() -> Unit)? = null,
    ): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "package.apk" }
        val target = File(dir, UUID.randomUUID().toString().take(8) + "_" + safe)
        val input = when (uri.scheme) {
            "file" -> File(uri.path!!).inputStream()
            else -> ctx.contentResolver.openInputStream(uri)
        } ?: error("无法读取安装包：$uri")

        val expected = declaredSize(ctx, uri)
        // 复制的同时算源文件哈希；开关关闭时不算，省一次遍历
        val verify = Config.securityVerify(ctx)
        val digest = if (verify) MessageDigest.getInstance("SHA-256") else null
        val copied = input.use { ins ->
            target.outputStream().use { out ->
                copyLimited(ins, out, limit) { buffer, length, copied ->
                    digest?.update(buffer, 0, length)
                    // 复制进度：1.5GB 的包要几十秒，没有百分比用户会以为卡死
                    onCopyProgress?.invoke(copied, if (expected > 0) expected else -1L)
                    // 每 64KB 检查一次取消：纯阻塞 I/O 不会自己响应协程取消
                    onCheck?.invoke()
                }
            }
        }

        // 参考 InstallerX 的做法：校验长度，防止 provider 给的流被截断或中途变更
        if (expected >= 0 && copied != expected) {
            target.delete()
            error("安装包读取不完整（期望 $expected 字节，实际 $copied 字节）")
        }

        // 安全校验：把复制好的文件再读一遍，哈希必须与源文件一致
        if (digest != null && target.length() > HASH_READBACK_LIMIT) {
            // 体积太大，跳过回读；复制本身已经算过源文件哈希，长度也已核对
            if (Log.ENABLED) Log.i("ApkResolver", "跳过回读校验：${target.length() / 1024 / 1024}MB")
        } else if (digest != null) {
            val sourceHash = digest.digest().toHex()
            val cachedHash = sha256(target)
            if (sourceHash != cachedHash) {
                target.delete()
                error(
                    "安装包校验失败：缓存副本与原文件不一致" +
                        "（原 $sourceHash，副本 $cachedHash）",
                )
            }
        }
        return target
    }

    /** provider 声明的文件大小；拿不到返回 -1 */
    private fun declaredSize(ctx: Context, uri: Uri): Long {
        if (uri.scheme == "file") {
            return runCatching { File(uri.path!!).length() }.getOrDefault(-1L)
        }
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun looksLikeZip(file: File): Boolean = runCatching {
        file.inputStream().use { s ->
            val head = ByteArray(2)
            s.read(head) == 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        }
    }.getOrDefault(false)

    private fun unzipApks(archive: File, dest: File, budget: Long): List<File> {
        dest.mkdirs()
        val out = mutableListOf<File>()
        var remaining = budget
        ZipFile(archive).use { zip ->
            val apkEntries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                .toList()
            // 超限直接拒绝：悄悄截断会装上一个缺分包的应用
            if (apkEntries.size > MAX_ENTRIES) {
                error("安装包内分包数量超过上限（${apkEntries.size} > $MAX_ENTRIES）")
            }
            apkEntries.forEach { entry ->
                if (remaining <= 0) error("安装包超过总大小限制")
                // 只取文件名避免路径穿越；同名条目加序号，防止 arm/base.apk 覆盖 x86/base.apk
                var target = File(dest, File(entry.name).name)
                if (target.exists()) {
                    val base = target.nameWithoutExtension
                    val ext = target.extension
                    var i = 2
                    while (target.exists()) {
                        target = File(dest, "${base}_$i" + if (ext.isEmpty()) "" else ".$ext")
                        i++
                    }
                }
                zip.getInputStream(entry).use { ins ->
                    target.outputStream().use { outStream ->
                        remaining -= copyLimited(ins, outStream, remaining)
                    }
                }
                out += target
            }
        }
        return out
    }

    private fun copyLimited(
        input: InputStream,
        output: OutputStream,
        limit: Long,
        onChunk: ((ByteArray, Int, Long) -> Unit)? = null,
    ): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) error("安装包超过大小限制（${limit / 1024 / 1024}MB）")
            output.write(buffer, 0, read)
            onChunk?.invoke(buffer, read, total)
        }
        return total
    }

    /** 读文件算 SHA-256，用于校验缓存副本 */
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = ins.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** base.apk 必须在第一个写入会话，否则 install-write 会失败 */
    private fun orderBaseFirst(ctx: Context, files: List<File>): List<File> {
        if (files.size <= 1) return files
        val base = files.firstOrNull { isBaseApk(ctx, it) }
        return if (base == null) files else listOf(base) + files.filter { it != base }
    }

    private fun isBaseApk(ctx: Context, file: File): Boolean = runCatching {
        val info = ctx.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        info != null && info.splitNames.isNullOrEmpty()
    }.getOrDefault(false)
}

package bao.omk.installer

import android.content.Context
import android.os.SystemClock
import bao.omk.config.Config

/**
 * root shell 封装。只用于 pm 命令，不做任何长驻服务。
 *
 * root 命令不一定是 "su"：Magisk / KernelSU / APatch 都在 /system/bin/su 放了入口，
 * 但有些 ROM 在 /system/xbin/su、/sbin/su，userdebug 构建干脆 `adb root` 后 shell 就是 root，
 * 也有 ROM 要求 "suu -c" 这类自定义命令。
 * 因此优先级是：用户自定义 → 已是 root → 常见 su 路径。
 */
object Shell {

    data class Result(val code: Int, val out: String, val err: String) {
        val ok: Boolean get() = code == 0
        val merged: String get() = (out + err).trim()
    }

    /** 各 root 方案的常见入口，按命中概率排序 */
    private val SU_PREFIXES = listOf(
        listOf("su", "-c"),
        listOf("/system/bin/su", "-c"),
        listOf("/system/xbin/su", "-c"),
        listOf("/sbin/su", "-c"),
        listOf("/debug_ramdisk/su", "-c"),
        listOf("/data/adb/ksu/bin/su", "-c"),
        listOf("/data/adb/ap/bin/su", "-c"),
    )

    private var detected = false
    /** null 表示没有可用 root；空列表表示当前进程本身就是 root */
    private var prefix: List<String>? = null
    private var checkedAt = 0L
    private var lastCustom = ""

    fun hasRoot(ctx: Context): Boolean {
        val custom = Config.rootCommand(ctx).trim()
        val now = SystemClock.elapsedRealtime()
        if (detected && custom == lastCustom && now - checkedAt < 30_000) return prefix != null
        prefix = detect(custom)
        lastCustom = custom
        detected = true
        checkedAt = now
        return prefix != null
    }

    fun invalidateRootCache() {
        detected = false
        prefix = null
        lastCustom = ""
        checkedAt = 0L
    }

    private fun detect(custom: String): List<String>? {
        // 用户指定的命令优先；但失败仍然回落自动探测，避免填错一次就彻底不能用
        if (custom.isNotEmpty()) {
            val parts = custom.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (parts.isNotEmpty() && canRoot(parts)) return parts
        }

        // 已经是 root（userdebug / adb root / 部分 AOSP 设备）
        val direct = exec(listOf("sh", "-c", "id -u"))
        if (direct.ok && direct.out.trim() == "0") return emptyList()

        // 逐个试 su 入口
        for (candidate in SU_PREFIXES) {
            if (canRoot(candidate)) return candidate
        }
        return null
    }

    private fun canRoot(launcher: List<String>): Boolean {
        val result = exec(launcher + "id -u")
        return result.ok && result.out.trim() == "0"
    }

    /** 执行 root 命令。 */
    /**
     * 执行 root 命令。
     *
     * @param timeoutMs 超时后先杀本进程能杀的那一层，再交给 root 按标记清理整条子进程链。
     */
    fun su(ctx: Context, script: String, timeoutMs: Long = 60_000L): Result {
        if (!hasRoot(ctx)) return Result(-1, "", "未获得 Root 权限")
        val launcher = prefix ?: return Result(-1, "", "未获得 Root 权限")
        // 脚本写到独立文件再用 sh 执行：KernelSU 的 su 会直接 exec 命令，
        // 命令串本身不一定留在命令行里，靠文件路径做标记才能被 pkill 命中
        val marker = "BAOCMD_" + java.util.UUID.randomUUID().toString().replace("-", "").take(8)
        val file = java.io.File(ctx.cacheDir, "$marker.sh")
        return try {
            file.writeText(script)
            val cmd = "sh " + quote(file.absolutePath)
            val argv = if (launcher.isEmpty()) listOf("sh", "-c", cmd) else launcher + cmd
            exec(argv, timeoutMs, marker, file.absolutePath)
        } catch (t: Throwable) {
            Result(-1, "", t.message ?: "命令执行失败")
        } finally {
            runCatching { file.delete() }
        }
    }

    private class Running(val marker: String, val process: Process, val scriptPath: String?)

    @Volatile
    private var running: Running? = null

    /**
     * 终止当前命令。
     *
     * 本进程只能杀掉自己 fork 的那一层（su 提权后是 root，本进程无权直接 kill），
     * 所以先 destroyForcibly，再用 root 执行 pkill 把整条子进程链带走。
     */
    fun abortRunning() {
        val r = running ?: return
        running = null
        runCatching { r.process.destroyForcibly() }
        killByMarker(r.marker, r.scriptPath)
    }

    /** 交给 root 杀掉带该标记的整条命令链 */
    private fun killByMarker(marker: String, scriptPath: String? = null) {
        val launcher = prefix ?: return
        // 用 [x] 让 pkill 自身的命令行不匹配，避免把执行 pkill 的 shell 一起杀掉
        val pattern = if (marker.length > 8) {
            marker.substring(0, 8) + "[" + marker[8] + "]" + marker.substring(9)
        } else {
            marker
        }
        // 先按脚本路径精确杀，再按标记兜底
        val target = scriptPath ?: marker
        val cmd = "pkill -9 -f " + quote(target) + " >/dev/null 2>&1; " +
            "pkill -9 -f " + quote(pattern) + " >/dev/null 2>&1; true"
        val argv = if (launcher.isEmpty()) listOf("sh", "-c", cmd) else launcher + cmd
        runQuiet(argv)
    }

    /** 不参与 running 跟踪的短命令（用于收尾清理） */
    private fun runQuiet(argv: List<String>): Result = try {
        val process = ProcessBuilder(argv).start()
        val out = StringBuilder()
        val t = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { out.appendLine(it) }
            }
        }
        t.isDaemon = true
        t.start()
        val finished = process.waitFor(8_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly()
        t.join(1_000)
        Result(if (finished) process.exitValue() else -1, out.toString(), "")
    } catch (t: Throwable) {
        Result(-1, "", t.message ?: "清理命令失败")
    }

    private fun exec(
        argv: List<String>,
        timeoutMs: Long = 60_000L,
        marker: String? = null,
        scriptPath: String? = null,
    ): Result = try {
        val process = ProcessBuilder(argv).start()
        if (marker != null) running = Running(marker, process, scriptPath)
        val out = StringBuilder()
        val err = StringBuilder()
        // 进程被 kill 时 read 会抛 InterruptedIOException，线程里没人接就整个进程崩，
        // 所以两个读流线程必须自己兜住
        val t1 = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { out.appendLine(it) }
            }
        }
        val t2 = Thread {
            runCatching {
                process.errorStream.bufferedReader().forEachLine { err.appendLine(it) }
            }
        }
        t1.isDaemon = true
        t2.isDaemon = true
        t1.start()
        t2.start()
        val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        running = null
        if (!finished) {
            runCatching { process.destroyForcibly() }
            if (marker != null) killByMarker(marker, scriptPath)
            Result(-1, out.toString(), "命令执行超时（${timeoutMs / 1000} 秒），已终止")
        } else {
            t1.join(3_000)
            t2.join(3_000)
            Result(process.exitValue(), out.toString(), err.toString())
        }
    } catch (t: Throwable) {
        Result(-1, "", t.message ?: "命令执行失败")
    }


    /**
     * 以 root 启动一个脱离本进程的脚本，立即返回。
     *
     * ColorOS 会把本应用整个 uid 的 cgroup 冻结（cgroup.freeze=1），
     * 冻结后应用里等待 pm 的线程和 pm 子进程一起停摆。脚本用 setsid 脱离会话，
     * 由 init 接管，安装能在应用被冻结的情况下继续跑完。
     */
    fun suDetached(ctx: Context, script: String, logPath: String): Result {
        if (!hasRoot(ctx)) return Result(-1, "", "未获得 Root 权限")
        val launcher = prefix ?: return Result(-1, "", "未获得 Root 权限")
        val wrapped = "nohup setsid sh -c " + quote(script) +
            " > " + quote(logPath) + " 2>&1 < /dev/null &"
        val argv = if (launcher.isEmpty()) listOf("sh", "-c", wrapped) else launcher + wrapped
        return exec(argv)
    }

    fun quote(path: String): String = "'" + path.replace("'", "'\\''") + "'"
}

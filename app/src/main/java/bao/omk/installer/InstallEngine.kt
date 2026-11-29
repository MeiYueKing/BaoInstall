package bao.omk.installer

import android.content.Context
import bao.omk.config.Config
import kotlinx.coroutines.delay
import java.io.File

data class InstallJob(
    val files: List<File>,
    val packageName: String?,
    val downgrade: Boolean,
    /** 目标用户：默认跟随当前运行环境（工作资料/多用户下不会是 0） */
    val userId: Int = android.os.Process.myUserHandle().hashCode(),
)

data class InstallOutcome(
    val success: Boolean,
    val message: String,
    val channel: String,
    val elapsedMs: Long,
)

/**
 * 安装进度。
 *
 * 分两段是因为耗时结构如此：install-write 只是把字节写进会话（很快），
 * 真正慢的是 install-commit —— 校验签名、解析、dexopt 都在那一步。
 * 如果只按"分包数"算百分比，单个 APK 时会在写入完成的瞬间就显示 100%，
 * 然后卡着不动，看起来像卡死。
 */
data class InstallProgress(
    val stage: Stage,
    val writtenBytes: Long = 0,
    val totalBytes: Long = 0,
    val writtenSplits: Int = 0,
    val totalSplits: Int = 0,
) {
    enum class Stage { WRITING, COMMITTING }

    /** 写入阶段的比例；commit 阶段返回 null（表示无法给出确定进度） */
    val fraction: Float?
        get() = if (stage == Stage.WRITING && totalBytes > 0) {
            (writtenBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        } else null
}

/**
 * 安装调度。本应用强制要求 Root + LSPosed，没有无 Root 的降级通道：
 * 缺少 Root 时直接失败并明确告知，不做"看起来能装其实装不上"的兜底。
 */
object InstallEngine {

    suspend fun install(
        ctx: Context,
        job: InstallJob,
        onProgress: (InstallProgress) -> Unit = {},
    ): InstallOutcome {
        // ColorOS 随时可能把应用冻上，冻结窗口里 binder 调用会失败
        // （Failed transaction）。这类失败是瞬时的，重建会话重试一次基本就过。
        var outcome: InstallOutcome
        try {
            outcome = runOnce(ctx, job, onProgress)
            if (!outcome.success && outcome.message.isTransientFailure()) {
                delay(800)
                outcome = runOnce(ctx, job, onProgress)
            }
        } finally {
            // 成功、失败、协程被取消都要清，且只清本任务目录
            ApkResolver.cleanupTask(job.files)
        }
        record(ctx, job, outcome)
        return outcome
    }

    private suspend fun runOnce(
        ctx: Context,
        job: InstallJob,
        onProgress: (InstallProgress) -> Unit,
    ): InstallOutcome = try {
        RootAuthorizer().install(ctx, job, onProgress)
    } catch (c: kotlinx.coroutines.CancellationException) {
        // 取消不是安装失败，必须原样抛出，否则会破坏协程取消语义
        throw c
    } catch (t: Throwable) {
        InstallOutcome(
            success = false,
            message = "安装异常：${t.message}",
            channel = RootAuthorizer.CHANNEL,
            elapsedMs = 0,
        )
    }

    /** 只在"系统把进程冻了一下"这类瞬时故障上重试，真正的安装错误不重试 */
    private fun String.isTransientFailure(): Boolean =
        contains("Failed transaction") || contains("error: closed") || contains("Broken pipe")

    private fun record(ctx: Context, job: InstallJob, outcome: InstallOutcome) {
        val name = job.packageName ?: job.files.firstOrNull()?.name ?: "未知"
        val text = buildString {
            append(if (outcome.success) "成功" else "失败")
            append(" · ").append(name)
            append(" · ").append(outcome.channel).append("通道")
            append(" · ").append(outcome.elapsedMs).append("ms")
            // 成功不用再重复一句"安装成功"，失败才需要原因
            if (!outcome.success) append(" · ").append(outcome.message)
        }
        Config.setLastResult(ctx, text)
    }
}

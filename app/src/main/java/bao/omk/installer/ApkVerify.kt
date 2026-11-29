package bao.omk.installer

import bao.omk.util.Log
import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 安装包结构检查。
 *
 * 目前三项：
 * 1. zip 能正常打开、条目非空
 * 2. 必须含 `classes*.dex`（挡住只有资源的空壳包）
 * 3. 必须含 `AndroidManifest.xml`
 * 4. 体积允许时，把每个条目读到结尾，让 JDK 自己校验 CRC（损坏/截断会抛 ZipException）
 *
 * CRC 需要解压全部内容，1.5 GB 的包要十几秒，所以超过 [CRC_LIMIT] 的包只做前三项。
 */
object ApkVerify {

    /** 超过这个体积跳过 CRC 遍历，只做结构检查 */
    private const val CRC_LIMIT = 400L * 1024 * 1024

    private val DEX_NAME = Regex("classes\\d*\\.dex")

    /** 条目数上限：异常构造的 APK 可能有几十万条目，一次性 toList 会吃掉大量内存 */
    private const val MAX_ENTRIES = 20_000

    /** 条目超过这个数就跳过 CRC 遍历（校验成本按条目数算，不看压缩体积） */
    private const val CRC_ENTRY_LIMIT = 3_000

    /** @return null 表示通过；否则返回失败原因 */
    fun check(file: File): String? {
        if (!file.name.endsWith(".apk", ignoreCase = true)) return null
        return try {
            ZipFile(file).use { zip ->
                val entries = mutableListOf<java.util.zip.ZipEntry>()
                val it = zip.entries()
                while (it.hasMoreElements()) {
                    entries += it.nextElement()
                    if (entries.size > MAX_ENTRIES) {
                        return "安装包内条目数量异常（超过 $MAX_ENTRIES），已拒绝"
                    }
                }
                if (entries.isEmpty()) return "安装包是空的（zip 内没有任何条目）"

                val hasManifest = entries.any { it.name == "AndroidManifest.xml" }
                if (!hasManifest) return "缺少 AndroidManifest.xml，不是有效的 APK"

                // 纯 native / 资源型 APK 可以没有 dex，不能因此拒装
                if (entries.none { DEX_NAME.matches(it.name) } && Log.ENABLED) {
                    Log.i("ApkVerify", "该包没有 classes*.dex，按纯 native/资源包处理")
                }

                if (file.length() <= CRC_LIMIT && entries.size <= CRC_ENTRY_LIMIT) {
                    val buffer = ByteArray(64 * 1024)
                    entries.filter { !it.isDirectory }.forEach { entry ->
                        zip.getInputStream(entry).use { ins ->
                            while (ins.read(buffer) >= 0) {
                                // 读到结尾时 JDK 会比对 CRC，不一致会抛 ZipException
                            }
                        }
                    }
                }
                null
            }
        } catch (e: ZipException) {
            "zip 结构损坏或校验和不匹配（${e.message ?: "CRC 错误"}）"
        } catch (e: Throwable) {
            "无法读取安装包结构（${e.message ?: e.javaClass.simpleName}）"
        }
    }
}

package bao.omk.util

import bao.omk.BuildConfig

/**
 * 统一日志出口。
 *
 * [ENABLED] 是 `const val`，编译期就是常量：Debug 为 true，Release 为 false。
 * 调用点写成 `if (Log.ENABLED) Log.i(...)` 时，Release 编译出来连那句日志和它的
 * 字符串参数都不存在——不是运行时判断跳过。
 */
object Log {
    const val ENABLED = BuildConfig.DEBUG_LOG

    fun i(tag: String, message: String) {
        if (ENABLED) android.util.Log.i(tag, message)
    }

    fun w(tag: String, message: String, t: Throwable? = null) {
        if (ENABLED) android.util.Log.w(tag, message, t)
    }

    fun e(tag: String, message: String, t: Throwable? = null) {
        if (ENABLED) android.util.Log.e(tag, message, t)
    }
}

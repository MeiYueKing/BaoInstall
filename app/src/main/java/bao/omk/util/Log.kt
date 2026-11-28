package bao.omk.util

import bao.omk.BuildConfig

/**
 * 统一日志出口。
 *
 * 开关来自 BuildConfig.DEBUG_LOG：Debug 包为 true，Release 包为 false。
 * Release 里这个常量为 false，R8 会把整条调用链裁掉，既不输出也不占体积。
 */
object Log {
    private val enabled = BuildConfig.DEBUG_LOG

    fun i(tag: String, message: String) {
        if (enabled) android.util.Log.i(tag, message)
    }

    fun w(tag: String, message: String, t: Throwable? = null) {
        if (enabled) android.util.Log.w(tag, message, t)
    }

    fun e(tag: String, message: String, t: Throwable? = null) {
        if (enabled) android.util.Log.e(tag, message, t)
    }
}

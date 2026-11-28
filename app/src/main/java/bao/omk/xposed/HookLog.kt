package bao.omk.xposed

import bao.omk.util.Log
import de.robv.android.xposed.XposedBridge

object HookLog {
    const val TAG = "BaoInstaller"

    inline fun i(msg: String) {
        if (Log.ENABLED) XposedBridge.log("$TAG: $msg")
    }

    inline fun e(msg: String, t: Throwable? = null) {
        if (Log.ENABLED) {
            XposedBridge.log("$TAG: $msg")
            if (t != null) XposedBridge.log(t)
        }
    }
}

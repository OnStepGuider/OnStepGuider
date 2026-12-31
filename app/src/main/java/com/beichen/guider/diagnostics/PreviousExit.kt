package com.beichen.guider.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build

/** 只在用户预览闪退报告时查询本应用的退出分类。不要读取 description、进程轨迹或系统日志。 */
internal enum class PreviousExit(val title: String) {
    CRASH("应用崩溃"), NATIVE("原生代码崩溃"), ANR("应用无响应"), MEMORY("系统内存不足");

    companion object {
        fun classify(reason: Int, ageMs: Long): PreviousExit? {
            if (ageMs !in 0..86_400_000L) return null
            return when (reason) {
                ApplicationExitInfo.REASON_CRASH -> CRASH
                ApplicationExitInfo.REASON_CRASH_NATIVE -> NATIVE
                ApplicationExitInfo.REASON_ANR -> ANR
                ApplicationExitInfo.REASON_LOW_MEMORY -> MEMORY
                else -> null
            }
        }

        fun read(context: Context): PreviousExit? {
            if (Build.VERSION.SDK_INT < 30) return null
            return try {
                val manager = context.getSystemService(ActivityManager::class.java) ?: return null
                val previous = manager.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                    .firstOrNull { it.processName == context.packageName } ?: return null
                classify(previous.reason, System.currentTimeMillis() - previous.timestamp)
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}

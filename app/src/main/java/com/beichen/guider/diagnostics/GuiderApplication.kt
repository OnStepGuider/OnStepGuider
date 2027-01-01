package com.beichen.guider.diagnostics

import android.app.Application

class GuiderApplication : Application() {
    internal val crashes by lazy { CrashArchive(noBackupFilesDir) }

    override fun onCreate() {
        super.onCreate()
        BugReportLog.start()
        com.beichen.guider.observing.PhoneThermals.start(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler() ?: return
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "unknown"
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(previous) {
            crashes.capture(it, version, BugReportLog.current)
        })
    }
}

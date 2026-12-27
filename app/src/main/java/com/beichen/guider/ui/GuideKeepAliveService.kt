package com.beichen.guider.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.beichen.guider.R
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.GuideDiagnostics
import com.beichen.guider.guide.GuideState

/** 仅保障正在进行的 USB 导星会话。设备和导星引擎仍由主页管理，进程被杀后不自动重开。 */
class GuideKeepAliveService : Service() {
    companion object {
        private const val CHANNEL = "uvc_guiding"
        private const val NOTIFICATION = 4101
        private const val LOCK_MS = 10 * 60_000L
        private const val CHECK_MS = 3_000L

        @Volatile private var wakeLock: PowerManager.WakeLock? = null
        internal val holdsWakeLock get() = wakeLock?.isHeld == true

        /** 在用户从前台开始 UVC 任务时调用。返回值仅表示系统是否接受了启动请求。 */
        fun start(context: Context): Boolean = try {
            val request = Intent(context, GuideKeepAliveService::class.java)
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                context.startForegroundService(request) else context.startService(request)
            started != null
        } catch (e: RuntimeException) {
            GuideDiagnostics.emit("guide_service") { "state=start_failed\terror=${e.javaClass.simpleName}" }
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuideKeepAliveService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var renewAt = 0L
    private var lastTitle: String? = null
    private val checkSession = Runnable { update() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.removeCallbacks(checkSession)
        update()
        return START_NOT_STICKY
    }

    private fun update() {
        val title = when (Core.engine?.state) {
            GuideState.CALIBRATING -> "UVC 导星 · 正在校准"
            GuideState.ACQUIRING -> "UVC 导星 · 正在锁星"
            GuideState.GUIDING -> if (FrameHub.isStreamFresh()) "UVC 导星中" else "UVC 导星 · 等待相机画面"
            GuideState.STAR_LOST -> "UVC 导星 · 正在重新锁星"
            GuideState.ASSISTANT -> "UVC 导星助手测量中"
            GuideState.IDLE, GuideState.ERROR, null -> null
        }
        try {
            // 启动请求与停止可能交错。首次仍立即提升前台，再结束已失效的会话。
            if (lastTitle == null || (title != null && title != lastTitle)) {
                showStatus(title ?: "UVC 导星已结束")
                lastTitle = title
            }
            if (title == null) {
                stopSelf()
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (now >= renewAt || wakeLock?.isHeld != true) {
                if (wakeLock == null) {
                    val power = getSystemService(POWER_SERVICE) as PowerManager
                    wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OnStepGuider:UvcGuiding")
                        .apply { setReferenceCounted(false) }
                    GuideDiagnostics.emit("guide_service") { "state=foreground" }
                }
                // 只保 CPU，不点亮屏幕。会话可能持续整夜，定时续期使异常路径也有释放上限。
                wakeLock?.acquire(LOCK_MS)
                renewAt = now + LOCK_MS / 2
            }
            handler.postDelayed(checkSession, CHECK_MS)
        } catch (e: RuntimeException) {
            GuideDiagnostics.emit("guide_service") { "state=failed\terror=${e.javaClass.simpleName}" }
            Toast.makeText(this, "无法保持后台导星，请让应用留在前台并保持亮屏", Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun showStatus(title: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && lastTitle == null) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "UVC 导星状态", NotificationManager.IMPORTANCE_LOW
            ))
        }
        val openTask = Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val returnToTask = PendingIntent.getActivity(
            this, 0, openTask,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_brand)
            .setContentTitle(title)
            .setContentText("点按返回工作台查看状态或停止任务")
            .setContentIntent(returnToTask)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION, notification, type)
    }

    // stopWithTask 使划掉最近任务也走销毁路径，不保留后台相机会话。
    override fun onDestroy() {
        handler.removeCallbacks(checkSession)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        GuideDiagnostics.emit("guide_service") { "state=stopped" }
        super.onDestroy()
    }
}

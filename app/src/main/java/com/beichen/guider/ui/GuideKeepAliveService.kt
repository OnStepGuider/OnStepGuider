package com.beichen.guider.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import com.beichen.guider.guide.GuideDiagnostics
import com.beichen.guider.observing.GuideNotice
import com.beichen.guider.observing.notice
import com.beichen.guider.observing.observing
import com.beichen.guider.util.Prefs

/** 仅保障正在进行的 USB 导星会话。设备和导星引擎仍由主页管理，进程被杀后不自动重开。 */
class GuideKeepAliveService : Service() {
    companion object {
        private const val CHANNEL = "uvc_guiding"
        private const val NOTIFICATION = 4101
        private const val LOCK_MS = 10 * 60_000L
        private const val CHECK_MS = 1_000L
        internal val basicNotice = GuideNotice("USB 导星服务运行中", "点按返回工作台")

        @Volatile private var wakeLock: PowerManager.WakeLock? = null
        internal val holdsWakeLock get() = wakeLock?.isHeld == true

        // 服务与 Activity 在同一进程的主线程运行。只把当前请求交给服务，不持久化设备或重开任务。
        private var requested: UsbGuideSession.Request? = null

        internal fun start(context: Context, session: UsbGuideSession.Request): Boolean {
            requested = session
            val accepted = try {
                val request = Intent(context, GuideKeepAliveService::class.java)
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    context.startForegroundService(request) else context.startService(request)
                started != null
            } catch (e: RuntimeException) {
                GuideDiagnostics.emit("guide_service") { "state=start_failed\terror=${e.javaClass.simpleName}" }
                false
            }
            if (!accepted) requested = null
            return accepted
        }

        internal fun toggleCapture(sessionKey: String, id: String, revision: Long): Boolean {
            if (sessionKey != requested?.notificationKey || Core.engine?.state?.observing != true) return false
            return ObservationFeed.active?.toggle(id, revision) == true
        }

        fun stop(context: Context) {
            requested = null
            context.stopService(Intent(context, GuideKeepAliveService::class.java))
        }
    }

    private var session: UsbGuideSession.Request? = null
    private val prefs by lazy { Prefs(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var renewAt = 0L
    private var lastNotice: GuideNotice? = null
    private var lastKey: String? = null
    private var promotionAllowed = false
    private var waitingForPermission = false
    private val checkSession = Runnable { update() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.removeCallbacks(checkSession)
        session = requested
        update()
        return START_NOT_STICKY
    }

    private fun update() {
        val active = session?.takeIf { it === requested }
        val name = active?.source?.label ?: "USB"
        try {
            val feed = ObservationFeed.active?.takeIf { active != null && Core.engine?.state?.observing == true }
            // 关闭实时读数时仍必须保留前台服务的基础通知，不能丢掉 USB 连接和唤醒锁。
            val key = active?.notificationKey?.takeIf { prefs.guideLiveUpdates }
            val notice = when {
                feed == null -> null
                key == null -> basicNotice
                else -> feed.read().notice(name, System.nanoTime() / 1_000_000L)
            }
            // 启动请求与停止可能交错。首次仍立即提升前台，再结束已失效的会话。
            if (lastNotice == null || (notice != null && (waitingForPermission ||
                    notice != lastNotice || lastKey != key))) {
                showStatus(notice ?: GuideNotice("USB 导星已结束", "点按返回工作台"), key)
            }
            if (notice == null) {
                stopSelf()
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (now >= renewAt || wakeLock?.isHeld != true) {
                if (wakeLock == null) {
                    val power = getSystemService(POWER_SERVICE) as PowerManager
                    wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OnStepGuider:UsbGuiding")
                        .apply { setReferenceCounted(false) }
                }
                // 只保 CPU，不点亮屏幕。会话可能持续整夜，定时续期使异常路径也有释放上限。
                wakeLock?.acquire(LOCK_MS)
                if (renewAt == 0L) GuideDiagnostics.emit("guide_service") { "state=foreground\tsource=$name" }
                renewAt = now + LOCK_MS / 2
            }
            handler.postDelayed(checkSession, CHECK_MS)
        } catch (e: RuntimeException) {
            GuideDiagnostics.emit("guide_service") { "state=failed\terror=${e.javaClass.simpleName}" }
            android.util.Log.w("GuideKeepAlive", "无法保持后台导星", e)
            reportLoss()
            stopSelf()
        }
    }

    private fun reportLoss() {
        val lost = session?.takeIf { it === requested } ?: return
        requested = null
        lost.onLost()
    }

    private fun showStatus(notice: GuideNotice, key: String?) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val starting = lastNotice == null
        if (starting && Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "USB 导星状态", NotificationManager.IMPORTANCE_LOW
            ))
        }
        val denied = Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (starting || key != lastKey || (waitingForPermission && !denied)) {
            promotionAllowed = key != null && manager.permitsLiveUpdate()
        }
        waitingForPermission = denied
        if (!starting && denied) return
        try {
            // 即使关闭通知，也必须先履行前台服务契约。更新失败绝不释放运行中的唤醒锁。
            try {
                post(notice, key, starting)
            } catch (e: RuntimeException) {
                if (!promotionAllowed) throw e
                promotionAllowed = false
                post(notice, key, starting)
            }
            lastNotice = notice
            lastKey = key
        } catch (e: RuntimeException) {
            if (starting) throw e
            GuideDiagnostics.emit("guide_service") { "state=notification_failed\terror=${e.javaClass.simpleName}" }
        }
    }

    private fun post(notice: GuideNotice, key: String?, starting: Boolean) {
        var notification = guideNotification(this, CHANNEL, notice, key, promotionAllowed)
        if (promotionAllowed && Build.VERSION.SDK_INT >= 36 && !notification.hasPromotableCharacteristics()) {
            // Android 16 早期版本的提升条件不同，保留普通通知，避免强制改成彩色背景。
            promotionAllowed = false
            notification = guideNotification(this, CHANNEL, notice, key, false)
        }
        if (starting) {
            val type = if (Build.VERSION.SDK_INT >= 29)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            ServiceCompat.startForeground(this, NOTIFICATION, notification, type)
        } else if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION, notification)
        }
    }

    // stopWithTask 会连独立小窗的关闭也一起处理。仅移除小窗时保留主任务的 USB 会话。
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (rootIntent?.component == android.content.ComponentName(this, GuidePipActivity::class.java)) return
        reportLoss()
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(checkSession)
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
        reportLoss()
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        GuideDiagnostics.emit("guide_service") { "state=stopped" }
        super.onDestroy()
    }
}

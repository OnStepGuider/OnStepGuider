package com.beichen.guider.ui

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.beichen.guider.R
import com.beichen.guider.observing.GuideNotice

internal const val EXTRA_OBSERVATION = "com.beichen.guider.SHOW_OBSERVATION"
private const val SEQUENCE_TOGGLE = "com.beichen.guider.TOGGLE_SEQUENCE"
// Android 16 的 36.0 SDK 尚未公开 36.1 的同名常量。
private const val PROMOTED = "android.requestPromotedOngoing"

class SequenceActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SEQUENCE_TOGGLE || !com.beichen.guider.util.Prefs(context).guideLiveUpdates) return
        val uri = intent.data ?: return
        if (uri.scheme != "onstep" || uri.host != "sequence") return
        val keys = uri.pathSegments
        if (keys.size != 3) return
        GuideKeepAliveService.toggleCapture(keys[0], keys[1], keys[2].toLongOrNull() ?: return)
    }
}

/** 保留系统标准样式。低版本、厂商未提供或用户禁用实时通知时仍然是同一条普通通知。 */
@Suppress("DEPRECATION")
internal fun guideNotification(
    context: Context, channel: String, notice: GuideNotice, sessionKey: String?,
    requestPromotion: Boolean,
): Notification {
    val openTask = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_OBSERVATION, true)
    val open = PendingIntent.getActivity(context, 0, openTask,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel)
        else Notification.Builder(context).setPriority(Notification.PRIORITY_LOW)
    builder.setSmallIcon(R.drawable.ic_brand)
        .setContentTitle(notice.title)
        .setContentText(notice.summary)
        .setStyle(Notification.BigTextStyle().bigText(notice.body))
        .setContentIntent(open)
        .setCategory(Notification.CATEGORY_SERVICE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
    if (notice.alert) builder.setColor(0xffec586c.toInt())
    if (notice.total > 1) builder.setProgress(notice.total, notice.completed, false)
    if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    if (Build.VERSION.SDK_INT >= 36 && sessionKey != null && requestPromotion) {
        builder.addExtras(Bundle().apply { putBoolean(PROMOTED, true) })
        builder.setShortCriticalText(notice.chip.take(7))
    }
    builder.addAction(Notification.Action.Builder(null, "返回工作台", open).build())
    val action = notice.action
    if (action != null && sessionKey != null) {
        val toggle = Intent(context, SequenceActionReceiver::class.java)
            .setAction(SEQUENCE_TOGGLE)
            .setData(Uri.Builder().scheme("onstep").authority("sequence").appendPath(sessionKey)
                .appendPath(action.id).appendPath(action.revision.toString()).build())
        val pending = PendingIntent.getBroadcast(context, 1, toggle, PendingIntent.FLAG_IMMUTABLE)
        val button = Notification.Action.Builder(null, action.label, pending)
        if (Build.VERSION.SDK_INT >= 31) button.setAuthenticationRequired(true)
        builder.addAction(button.build())
    }
    return builder.build()
}

internal fun NotificationManager.permitsLiveUpdate() =
    Build.VERSION.SDK_INT >= 36 && runCatching { canPostPromotedNotifications() }.getOrDefault(false)

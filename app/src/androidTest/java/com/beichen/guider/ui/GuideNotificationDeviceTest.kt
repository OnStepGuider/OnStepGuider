package com.beichen.guider.ui

import android.app.Notification
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.guide.GuideState
import com.beichen.guider.observing.*
import org.junit.Assert.*
import org.junit.Test

/** 构建系统实际的通知对象，不申请用户授权、不发送测试通知。 */
class GuideNotificationDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun notification(promote: Boolean, revision: Long = 0, total: Int = 12): Notification {
        val readout = ObservationReading(
            GuideReadout(GuideState.GUIDING, 1500, rms = .75, snr = 22.4),
            CaptureProgress("demo", total, 0, 30_000, revision = revision),
            ThermalBudget(), hardwareExposure = true,
        )
        return guideNotification(context, "uvc_guiding", readout.notice("天文相机", 0), "session", promote)
    }

    @Test fun ongoingSilentUpdatesIncludeExpandedMetricsAndReturnToTask() {
        val n = notification(false)
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertFalse(n.extras.getBoolean("android.requestPromotedOngoing"))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("SNR 22.4"))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("预计剩余"))
        assertEquals(12, n.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals("返回工作台", n.actions.first().title.toString())
        assertEquals(n.contentIntent, n.actions.first().actionIntent)
        assertEquals("暂停连拍", n.actions.last().title.toString())
        assertEquals(1, notification(false, total = 1).actions.size)
    }

    @Test fun disabledLiveUpdatesKeepOnlyTheServiceNoticeAndReturnAction() {
        val n = guideNotification(context, "uvc_guiding", GuideKeepAliveService.basicNotice, null, true)
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertFalse(n.extras.getBoolean("android.requestPromotedOngoing"))
        assertEquals("点按返回工作台", n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals(0, n.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(n.contentIntent, n.actions.single().actionIntent)
    }

    @Suppress("DEPRECATION")
    @Test fun liveUpdateMatchesPlatformEligibilityAndAlwaysHasAStandardFallback() {
        val n = notification(true)
        assertNull(n.contentView)
        assertNull(n.bigContentView)
        assertFalse(n.flags and Notification.FLAG_GROUP_SUMMARY != 0)
        if (Build.VERSION.SDK_INT >= 36) {
            assertTrue(n.extras.getBoolean("android.requestPromotedOngoing"))
            // 初版 Android 16 使用旧的彩色通知规则。拿平台最小标准通知作对照，
            // 既不能在旧系统上假定支持，也不能在新系统上放过自定义样式等错误。
            val reference = Notification.Builder(context, "uvc_guiding")
                .setSmallIcon(com.beichen.guider.R.drawable.ic_brand)
                .setContentTitle("导星中").setOngoing(true)
                .addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
                .build()
            assertEquals(reference.hasPromotableCharacteristics(), n.hasPromotableCharacteristics())
            android.util.Log.i("OnStepGuiTest", "Live Update · eligible=${n.hasPromotableCharacteristics()}")
            assertFalse(n.extras.getBoolean(Notification.EXTRA_COLORIZED))
            @Suppress("DEPRECATION")
            val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            assertTrue("android.permission.POST_PROMOTED_NOTIFICATIONS" in permissions.requestedPermissions.orEmpty())
        } else {
            assertFalse(n.extras.getBoolean("android.requestPromotedOngoing"))
        }
    }

    @Test fun actionIsPrivateImmutableAndScopedToTheDisplayedRevision() {
        val action = notification(false).actions.last()
        @Suppress("DEPRECATION")
        val info = context.packageManager.getReceiverInfo(ComponentName(context, SequenceActionReceiver::class.java), 0)
        assertFalse(info.exported)
        if (Build.VERSION.SDK_INT >= 31) {
            assertTrue(action.isAuthenticationRequired)
            assertTrue(action.actionIntent.isImmutable)
        }
        assertNotEquals(action.actionIntent, notification(false, revision = 1).actions.last().actionIntent)
        assertFalse(GuideKeepAliveService.toggleCapture("stale", "demo", 0))
    }

    @Test fun serviceAndPipShareOnlyTheCurrentFeedAndOldOwnerCannotClearAnotherOne() {
        val run = CaptureRun(3, 1000)
        val reading = { ObservationReading(GuideReadout(GuideState.GUIDING, 500), run.current, ThermalBudget(), false) }
        val a = ObservationFeed(reading) { null }
        val b = ObservationFeed(reading) { run }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            check(ObservationFeed.active == null)
            try {
                a.attach()
                b.attach()
                a.detach()
                assertSame(b, ObservationFeed.active)
                val id = run.current.id
                assertTrue(b.toggle(id, 0))
                assertFalse(b.toggle(id, 0))
                assertEquals(CapturePause.REQUESTED, b.read().capture?.pause)
                assertTrue(b.toggle(id, 1))
            } finally {
                b.detach()
                a.detach()
            }
            assertNull(ObservationFeed.active)
        }
    }
}

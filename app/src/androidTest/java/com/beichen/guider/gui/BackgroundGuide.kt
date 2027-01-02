package com.beichen.guider.gui

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.KeyguardManager
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import com.beichen.guider.R
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcFragment
import com.beichen.guider.demo.DemoHarness
import com.beichen.guider.guide.GuideState
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.GuideKeepAliveService
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.util.DeviceStore
import com.beichen.guider.util.Prefs
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** 仅替代 USB 图像源。走与原生回调相同的取流开关、降噪和导星引擎。 */
internal fun GuiDriver.verifyBackgroundGuide(main: MainActivity, soak: Boolean, observing: Boolean = false) {
    val engine = checkNotNull(Core.engine)
    val prefs = Prefs(context)
    val activity = checkNotNull(context.getSystemService(ActivityManager::class.java))
    val power = checkNotNull(context.getSystemService(PowerManager::class.java))
    val keyguard = checkNotNull(context.getSystemService(KeyguardManager::class.java))
    val ui = inst.uiAutomation
    check(engine.calibrated && !prefs.guideOutput && !prefs.demoMode && !Core.client.isReady())
    check(power.isInteractive && !keyguard.isKeyguardLocked) { "请先解锁模拟器" }

    // Android 8 起仅查询本应用自己的服务，不用通知权限判断前台状态。
    @Suppress("DEPRECATION")
    fun service() = activity.getRunningServices(Int.MAX_VALUE)
        .firstOrNull { it.service.className == GuideKeepAliveService::class.java.name }

    fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
    }

    fun awaitState(expected: Lifecycle.State) {
        var dismissed = false
        waitFor("原工作台进入 $expected") {
            var ready = false
            inst.runOnMainSync {
                check(!main.isDestroyed && Core.engine === engine) { "原导星任务已销毁或被替换" }
                ready = main.lifecycle.currentState == expected
            }
            // Android 13+ 首次启动导星后可询问通知权限。拒绝通知也必须维持前台服务。
            // 每次回前台最多返回一次，不同意授权，也不对工作台或其他界面按返回。
            if (!ready && expected == Lifecycle.State.RESUMED && !dismissed &&
                ui.rootInActiveWindow?.packageName?.toString().orEmpty() in
                    setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")
            ) {
                step("返回关闭系统授权页，保留模拟器原权限")
                dismissed = ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            ready
        }
    }

    val w = prefs.camWidth
    val h = prefs.camHeight
    step("载入正交校准，关闭导星输出，接入 ${w}×${h} 合成 UVC 星场")
    lateinit var fragment: UvcFragment
    inst.runOnMainSync {
        main.useUvcPreview()
        fragment = main.supportFragmentManager.findFragmentById(R.id.uvcHost) as UvcFragment
        checkNotNull(UvcFragment.onStreamReady).invoke("synthetic", w, h)
    }
    if (!DeviceStore.wizardDone(context) && DeviceStore.all(context).isEmpty()) {
        expect("新建设备")
        back() // 不保存设备，也不写入“已完成向导”。
        expect("@btnPadStop")
    }

    val blank = ByteArray(w * h) { 15 }
    val hideStars = java.util.concurrent.atomic.AtomicBoolean(false)
    // 工作台测试模拟亚像素漂移和 ±1 ADU 读出噪声。循环重放完全相同的 24 帧会让
    // 副星质心多次精确回到参考点，触发热像素剔除。后台耐久测试仍使用静止星场。
    val noise = Random(426)
    val field = blank.copyOf()
    fun renderField(n: Int) {
        val t = n * PI / 48
        val ra = .22 * sin(t) + .08 * sin(3 * t)
        val dec = .18 * sin(2 * t) + .07 * (cos(t) - 1)
        for (x in listOf(-8, 100)) for (dy in -10..10) for (dx in -10..10) {
            val amplitude = if (x == -8) 170 else 125
            val dist2 = (dx - ra) * (dx - ra) + (dy - dec) * (dy - dec)
            val signal = amplitude * exp(-dist2 / 3.0)
            val readout = if (observing && signal >= 1.0) noise.nextInt(-1, 2) else 0
            field[(h / 2 + dy) * w + w / 2 + x + dx] = (15 + signal.roundToInt() + readout).toByte()
        }
    }
    val input = FrameHub.UvcInput(darkSource = "synthetic")
    val producer = Executors.newSingleThreadScheduledExecutor()
    try {
        var tick = 0
        producer.scheduleWithFixedDelay({
            if (observing || tick == 0) renderField(tick++)
            input.push(if (hideStars.get()) blank else field, w, h) { !producer.isShutdown && fragment.keepStream }
        }, 0, 50, TimeUnit.MILLISECONDS)
        waitFor("UVC 完成首帧处理") { FrameHub.latest?.darkSource == "synthetic" }
        inst.runOnMainSync { engine.startGuiding() }
        waitFor("锁定主星，前台服务持有 CPU 唤醒锁") {
            check(engine.state != GuideState.ERROR) { "合成星场起导失败" }
            engine.state == GuideState.GUIDING && GuideKeepAliveService.holdsWakeLock && service()?.foreground == true
        }
        val lock = checkNotNull(engine.lockPosition()).copyOf()

        fun verifyFrames(phase: String, expected: Lifecycle.State, durationMs: Long = 0L) {
            awaitState(expected)
            var previous = checkNotNull(engine.monitor).frameSeq
            var count = 0
            val start = SystemClock.elapsedRealtime()
            var last = start
            waitFor("$phase · 连续收到新采样", durationMs + 10_000L) {
                val now = SystemClock.elapsedRealtime()
                check(now - last < 5_000L) { "$phase · 超过 5 秒没有新采样" }
                if (durationMs > 0) check(!power.isInteractive)
                check(!DemoHarness.running && !Core.client.isReady() && !prefs.guideOutput)
                check(fragment.keepStream && GuideKeepAliveService.holdsWakeLock) { "$phase · 取流或唤醒锁已中断" }
                check(engine.state == GuideState.GUIDING && lock.contentEquals(engine.lockPosition())) {
                    "$phase · 导星状态或原锁点丢失"
                }
                val sample = checkNotNull(engine.monitor)
                check(!sample.lost && sample.starsTotal == 2 && sample.starsUsed > 0 && sample.primarySnr > 0) {
                    "$phase · 帧 ${sample.frameSeq} 使用 ${sample.starsUsed}/${sample.starsTotal} 星，SNR ${sample.primarySnr}，丢星 ${sample.lost}"
                }
                if (sample.frameSeq > previous) {
                    last = now
                    previous = sample.frameSeq
                    count++
                }
                count >= 4 && now - start >= durationMs
            }
            check(service()?.foreground == true && FrameHub.latest?.darkSource == "synthetic")
            awaitState(expected)
            step("$phase · 原锁点保持，登记 2 星，新采样 $count 帧，最新序号 $previous")
        }

        verifyFrames("前台", Lifecycle.State.RESUMED)
        if (observing) {
            verifyObservationBoard(main, hideStars)
            verifyFrames("从小窗返回", Lifecycle.State.RESUMED)
            click("@btnGuide")
            waitFor("工作台结束导星后释放服务") {
                engine.state == GuideState.IDLE && !GuideKeepAliveService.holdsWakeLock && service() == null
            }
            return
        }
        step("导星中下滑回到应用首页，打开问题反馈，检查导星连续性")
        check(dragWorkspace(main, .27f).last() > .25f)
        expect("观测准备")
        verifyFrames("应用首页", Lifecycle.State.RESUMED)
        click("问题反馈")
        expect("报告故障")
        verifyFrames("问题反馈页", Lifecycle.State.RESUMED)
        back()
        gone("报告故障")
        expect("观测准备")
        check(dragWorkspace(main, .46f, y = .72f, dy = -.35f).last() < .75f)
        gone("观测准备")
        verifyFrames("回到原导星页", Lifecycle.State.RESUMED)
        back()
        expect("观测准备")
        verifyFrames("系统返回到应用首页", Lifecycle.State.RESUMED)
        tapSelectedTab("导星")
        gone("观测准备")
        verifyFrames("从首页点击回到导星", Lifecycle.State.RESUMED)

        inst.runOnMainSync { check(main.moveTaskToBack(true)) }
        verifyFrames("切到后台", Lifecycle.State.CREATED)
        // 与通知的启动意图相同，不能像 GuiDriver.launch 那样清空任务重新打开。
        shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
            "-f 0x30000000 -n " + main.componentName.flattenToString())
        verifyFrames("返回工作台", Lifecycle.State.RESUMED)

        if (!keyguard.isDeviceSecure && !keyguard.isKeyguardSecure) {
            step("无密码模拟器熄屏，检查原导星任务")
            try {
                shell("input keyevent KEYCODE_SLEEP")
                waitFor("屏幕关闭") { !power.isInteractive }
                verifyFrames("熄屏中", Lifecycle.State.CREATED, if (soak) 60_000L else 0L)
                check(!power.isInteractive)
            } finally {
                shell("input keyevent KEYCODE_WAKEUP")
                waitFor("唤醒屏幕") { power.isInteractive }
                if (!keyguard.isDeviceSecure && !keyguard.isKeyguardSecure) shell("wm dismiss-keyguard")
            }
            verifyFrames("唤醒后", Lifecycle.State.RESUMED)
        } else {
            step("模拟器设有安全锁，未执行熄屏操作")
        }
        inst.runOnMainSync { checkNotNull(UvcFragment.onCameraStateChanged).invoke(false, "等待授权") }
        verifyFrames("相机状态提示后", Lifecycle.State.RESUMED)
        click("@btnGuide")
        waitFor("停止导星并释放前台服务和 CPU 唤醒锁") {
            engine.state == GuideState.IDLE && !GuideKeepAliveService.holdsWakeLock && service() == null
        }
        step("已停止导星，服务和唤醒锁已释放")
    } finally {
        producer.shutdownNow()
        input.detach()
        inst.runOnMainSync { engine.stop() }
    }
}

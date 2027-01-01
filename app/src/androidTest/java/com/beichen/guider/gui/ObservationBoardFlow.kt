package com.beichen.guider.gui

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.R
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcConfig
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcStream
import com.beichen.guider.guide.GuideState
import com.beichen.guider.observing.PhoneThermals
import com.beichen.guider.observing.ThermalMode
import com.beichen.guider.observing.WorkspaceMode
import com.beichen.guider.dslr.StretchMode
import com.beichen.guider.util.Prefs
import com.beichen.guider.observing.notice
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.EXTRA_OBSERVATION
import com.beichen.guider.ui.GuideKeepAliveService
import com.beichen.guider.ui.GuidePipActivity
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.ui.ObservationFeed
import com.beichen.guider.ui.canShowGuidePip
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.random.Random

/** 仅在已备份、无真实 USB 设备的测试 AVD 上运行。使用真实的第二路 UVC 预览和系统小窗。 */
internal fun GuiDriver.verifyObservationBoard(main: MainActivity, hideStars: AtomicBoolean) {
    val engine = checkNotNull(Core.engine)
    val auto = minOf(context.resources.configuration.screenWidthDp, context.resources.configuration.screenHeightDp) >= 600
    val screenshots = InstrumentationRegistry.getArguments().getString("ciObserveScreens") == "1"
    fun snap(name: String) {
        if (!screenshots) return
        SystemClock.sleep(850)
        val screen = inst.uiAutomation.takeScreenshot() ?: return
        try {
            File(context.cacheDir, "ci-obs-$name.png").outputStream().use {
                screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally {
            screen.recycle()
        }
    }
    fun isBoardVisible(): Boolean {
        var visible = false
        inst.runOnMainSync { visible = main.findViewById<View>(R.id.observationBoard).isShown }
        return visible
    }
    fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }
    fun ready(lost: Boolean): Boolean {
        var ok = false
        inst.runOnMainSync {
            val reading = checkNotNull(ObservationFeed.active).read()
            val g = reading.guide
            val notice = reading.notice("UVC", 0)
            ok = if (lost) {
                g.lost && g.rms == null && g.snr == null && g.lostFrames > 0 && notice.alert
            } else {
                g.phase == GuideState.GUIDING && !g.warning && g.rms != null && g.snr != null &&
                    g.points.isNotEmpty() && notice.summary.contains(g.snrText)
            }
        }
        return ok
    }
    check(isBoardVisible() == auto)
    if (!auto) {
        click(if (has("@btnTools")) "@btnTools" else "更多")
        click("观测工作台")
    }
    expect("完整导星")
    expect("导星曲线")
    expect("拍摄序列")
    expect("@btnPadStop")
    check(isBoardVisible())
    step("注入独立的主相机画面，核对导星读数和通知")
    val stream = UvcStream(640, 480, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO)
    val buffer = ByteArray(stream.bytes) { if (it < 640 * 480) 9 else 128.toByte() }
    val random = Random(314)
    repeat(430) {
        val x = random.nextInt(7, 633)
        val y = random.nextInt(7, 473)
        val sigma = random.nextDouble(.48, 1.25)
        val peak = random.nextInt(28, 244)
        for (j in -5..5) for (i in -5..5) {
            buffer[(y + j) * 640 + x + i] = (9 + peak * exp(-(i*i + j*j)/(2*sigma*sigma))).toInt().toByte()
        }
    }
    inst.runOnMainSync { main.openMainUvc(98, "UVC · 合成星场") }
    val camera = checkNotNull(main.mainUvc)
    camera.connected(stream, listOf(640 to 480))
    val producer = Executors.newSingleThreadScheduledExecutor()
    val data = ByteBuffer.wrap(buffer)
    try {
        producer.scheduleWithFixedDelay({ camera.frame(data, stream) }, 0, 60, TimeUnit.MILLISECONDS)
        waitFor("双路相机输出") { camera.preview.value != null && ready(false) }
        expect("UVC · 合成星场")
        waitFor("两轴误差曲线均有实际变化") {
            var changed = false
            inst.runOnMainSync {
                val points = checkNotNull(ObservationFeed.active).read().guide.points
                changed = points.size >= (if (screenshots) 20 else 5) &&
                    points.map { it.ra }.distinct().size > 2 && points.map { it.dec }.distinct().size > 2
            }
            changed
        }
        snapshot()
        snap("tracking")
        if (Build.VERSION.SDK_INT >= 29 && PhoneThermals.current.status == 0) {
            step("模拟手机发热，导星和主相机继续出帧")
            try {
                shell("cmd thermalservice override-status 3")
                waitFor("系统温控回调") { PhoneThermals.current.severe }
                expect("手机严重发热")
                snap("hot")
                val frame = engine.monitor?.frameSeq ?: -1
                val old = camera.preview.value
                waitFor("高温下保持导星和预览") {
                    (engine.monitor?.frameSeq ?: -1) > frame + 2 && ready(false) &&
                        camera.preview.value != null && camera.preview.value !== old
                }
                check(FrameHub.latest?.darkSource == "synthetic")
            } finally {
                shell("cmd thermalservice reset")
            }
            waitFor("恢复正常刷新") { !PhoneThermals.current.elevated }
        }
        step("清空星场，验证丢星提示，再送回原星场")
        hideStars.set(true)
        waitFor("丢星后不保留实时数值") { ready(true) }
        waitFor("工作台显示回捕") { hasTextStartingWith("丢星回捕中") }
        snap("lost")
        hideStars.set(false)
        waitFor("重新锁星并恢复实时数据") { ready(false) }
        if (Build.VERSION.SDK_INT >= 26 && main.canShowGuidePip()) {
            val monitor = inst.addMonitor(GuidePipActivity::class.java.name, null, false)
            try {
                tapLauncher("导星小窗")
                val pip = checkNotNull(inst.waitForMonitorWithTimeout(monitor, 8_000) as? GuidePipActivity) {
                    "点击导星小窗后系统没有启动画中画任务"
                }
                waitFor("进入画中画，原导星保持运行") {
                    pip.isInPictureInPictureMode && ready(false) && !main.isDestroyed
                }
                val seq = checkNotNull(engine.monitor).frameSeq
                waitFor("小窗期间保持导星") { (engine.monitor?.frameSeq ?: 0) >= seq + 3 && ready(false) }
                check(pip.isInPictureInPictureMode && !pip.isDestroyed)
                snap("pip")
                hideStars.set(true)
                waitFor("画中画丢星变红并隐藏旧读数") { ready(true) }
                snap("pip-lost")
                hideStars.set(false)
                waitFor("画中画回捕后恢复读数") { ready(false) }
                val afterRecovery = checkNotNull(engine.monitor).frameSeq
                check(GuideKeepAliveService.holdsWakeLock)
                inst.runOnMainSync { pip.finishAndRemoveTask() }
                waitFor("只移除小窗，原主页面保留") { pip.isDestroyed && !main.isDestroyed && isBoardVisible() }
                waitFor("关闭小窗后继续采样") { (engine.monitor?.frameSeq ?: 0) >= afterRecovery + 4 }
                check(Core.engine === engine && ready(false) && GuideKeepAliveService.holdsWakeLock)
                if (Build.VERSION.SDK_INT >= 30 && InstrumentationRegistry.getArguments().getString("ciPipExpand") == "1") {
                    // waitForMonitorWithTimeout 已移除上一次的监听。
                    inst.addMonitor(monitor)
                    tapLauncher("导星小窗")
                    val second = checkNotNull(inst.waitForMonitorWithTimeout(monitor, 8_000) as? GuidePipActivity) {
                        "关闭小窗后无法重新打开画中画任务"
                    }
                    waitFor("再次进入小窗") { second.isInPictureInPictureMode && ready(false) }
                    expandGuideWindow(second)
                    waitFor("放大后返回同一工作台") { second.isDestroyed && !main.isDestroyed && isBoardVisible() }
                    check(Core.engine === engine && ready(false) && GuideKeepAliveService.holdsWakeLock)
                }
            } finally {
                inst.removeMonitor(monitor)
            }
        }
    } finally {
        hideStars.set(false)
        producer.shutdownNow()
        inst.runOnMainSync { main.releaseMainUvc() }
    }
    click("完整导星")
    expect("@btnGuide")
    check(!isBoardVisible())
    step("退到后台，模拟系统从常驻通知打开同一工作台")
    inst.runOnMainSync { check(main.moveTaskToBack(true)) }
    waitFor("主界面不可见") { main.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED }
    shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
        "-f 0x30000000 -n " + main.componentName.flattenToString() + " --ez $EXTRA_OBSERVATION true")
    expect("完整导星")
    check(isBoardVisible() && Core.engine === engine && ready(false) && GuideKeepAliveService.holdsWakeLock)
    click("完整导星")
    expect("@btnGuide")
    tapSelectedTab("导星")
    click("观测工作台")
    expect("完整导星")
    click("完整导星")
    expect("@btnGuide")

    val prefs = Prefs(context)
    fun settings() {
        click(if (has("@btnTools")) "@btnTools" else "更多")
        click("应用设置")
        expect("实时通知")
    }
    fun closeSettings() {
        back()
        expect("工具中心")
        back()
        gone("工具中心")
    }
    step("实际导星中修改应用设置，检查布局、热策略与后台保护")
    settings()
    snap("settings")
    click("实时通知")
    waitFor("关闭实时通知，后台保护保留") { !prefs.guideLiveUpdates && GuideKeepAliveService.holdsWakeLock }
    scrollTo("节能优先")
    click("节能优先")
    waitFor("热策略立即生效") { PhoneThermals.current.mode == ThermalMode.SAVER }
    scrollTo("工作台")
    click("工作台")
    waitFor("布局已保存") { prefs.observing.workspace == WorkspaceMode.OVERVIEW }
    scrollTo("线性")
    click("线性")
    waitFor("预览已设置为线性") { prefs.rawStretch.mode == StretchMode.LINEAR }
    click("手动")
    scrollTo("重置参数")
    expect("黑点")
    expect("白点")
    expect("伽马")
    snap("manual")
    click("4095")
    click("清空")
    click("8")
    click("0")
    click("0")
    click("确定")
    waitFor("手动设置白点") { prefs.rawStretch.white == 800 }
    gone("清空")
    expect("重置参数")
    expect("800")
    closeSettings()
    expect("完整导星")
    check(isBoardVisible() && ready(false))
    settings()
    click("实时通知")
    if (main.canShowGuidePip()) click("切后台自动画中画")
    scrollTo("经典")
    click("经典")
    waitFor("经典导星布局已保存") { prefs.observing.workspace == WorkspaceMode.GUIDE }
    scrollTo("重置参数")
    expect("黑点")
    expect("800")
    click("重置参数")
    waitFor("重置白点，仍为手动拉伸") {
        prefs.rawStretch.let { it.white == 4095 && it.mode == StretchMode.MANUAL }
    }
    closeSettings()
    expect("@btnGuide")
    check(!isBoardVisible()) { "切回经典后仍在工作台" }
    check(prefs.guideLiveUpdates) { "连续打开两个开关时丢失通知设置" }
    check(GuideKeepAliveService.holdsWakeLock) { "通知切换导致唤醒锁丢失" }
    if (Build.VERSION.SDK_INT >= 26 && main.canShowGuidePip()) {
        step("按 Home 自动进入画中画，回到主任务时收起小窗")
        val monitor = inst.addMonitor(GuidePipActivity::class.java.name, null, false)
        try {
            waitFor("自动画中画已启用") { prefs.observing.autoPip }
            shell("input keyevent KEYCODE_HOME")
            val pip = checkNotNull(inst.waitForMonitorWithTimeout(monitor, 8_000) as? GuidePipActivity) {
                "按 Home 后未进入导星小窗"
            }
            waitFor("切后台保持小窗和导星") { pip.isInPictureInPictureMode && ready(false) }
            val seq = checkNotNull(engine.monitor).frameSeq
            waitFor("自动小窗持续收到导星帧") { (engine.monitor?.frameSeq ?: 0) >= seq + 4 && ready(false) }
            check(pip.isInPictureInPictureMode && !pip.isDestroyed && GuideKeepAliveService.holdsWakeLock)
            snap("auto-pip")
            shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                "-f 0x30000000 -n " + main.componentName.flattenToString())
            waitFor("自动收起小窗并保留导星") { pip.isDestroyed && !main.isDestroyed && ready(false) }
            expect("@btnGuide")
        } finally {
            inst.removeMonitor(monitor)
        }
    }
}

/** 可选的 AOSP 系统界面测试。只操作本应用的小窗和系统提供的放大按钮。 */
@androidx.annotation.RequiresApi(30)
private fun GuiDriver.expandGuideWindow(pip: GuidePipActivity) {
    step("点击系统小窗菜单的放大按钮")
    val ui = inst.uiAutomation
    val originalFlags = ui.serviceInfo.flags
    try {
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = originalFlags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val bounds = android.graphics.Rect()
        val display = pip.windowManager.maximumWindowMetrics.bounds
        // 系统报告进入画中画时，窗口的缩放动画可能尚未结束，不能点到下面的主相机。
        SystemClock.sleep(900)
        waitFor("小窗屏幕位置") {
            ui.windows.firstOrNull { it.isInPictureInPictureMode && it.root?.packageName == context.packageName }
                ?.getBoundsInScreen(bounds)
            !bounds.isEmpty && bounds.width() < display.width() && bounds.height() < display.height()
        }
        check(pip.isInPictureInPictureMode)
        tapBounds(bounds)
        waitFor("系统小窗放大按钮", 3_000L) {
            ui.windows.any { window ->
                val root = window.root?.takeIf { it.packageName == "com.android.systemui" } ?: return@any false
                root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/expand_button").any { node ->
                    node.isVisibleToUser && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                }
            }
        }
    } finally {
        ui.serviceInfo = ui.serviceInfo.apply { flags = originalFlags }
    }
}

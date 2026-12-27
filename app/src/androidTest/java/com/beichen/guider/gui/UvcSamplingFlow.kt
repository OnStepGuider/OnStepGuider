package com.beichen.guider.gui

import com.beichen.guider.R
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.UvcConfig
import com.beichen.guider.camera.UvcFormats
import com.beichen.guider.camera.UvcFragment
import com.beichen.guider.camera.UvcStream
import com.beichen.guider.guide.GuideState
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.util.DeviceStore
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

private fun starField(scale: Int): ByteArray {
    val w = 640 * scale
    val pixels = ByteArray(w * 480 * scale) { 15 }
    val stars = listOf(320 to 240, 234 to 288, 385 to 186, 410 to 285, 142 to 120, 486 to 354)
    val radius = 6 * scale
    for ((i, star) in stars.withIndex()) {
        val center = star.second * scale * w + star.first * scale
        for (y in -radius..radius) for (x in -radius..radius) {
            val signal = (168 - 12 * i) * exp(-(x * x + y * y) / (2.88 * scale * scale))
            pixels[center + y * w + x] = (15 + signal.roundToInt()).toByte()
        }
    }
    return pixels
}

/** 代替 USB 设备协商和原生回调，保留工作台的模式切换、真实帧发布与星场拟合。 */
internal fun GuiDriver.verifyUvcSampling(main: MainActivity) {
    val engine = checkNotNull(Core.engine)
    val prefs = Prefs(context)
    check(!prefs.guideOutput && !prefs.demoMode && !Core.client.isReady())
    check(DeviceStore.currentName(context).isEmpty()) { "请使用未选择用户设备档案的专用模拟器" }
    lateinit var fragment: UvcFragment
    inst.runOnMainSync {
        main.useUvcPreview()
        fragment = main.supportFragmentManager.findFragmentById(R.id.uvcHost) as UvcFragment
    }
    if (!DeviceStore.wizardDone(context) && DeviceStore.all(context).isEmpty()) {
        expect("新建设备")
        back()
        expect("@btnTools")
    }

    val attachment = "session-test"
    val source = "${attachment}_${UvcFormats.FRAME_MJPEG}"
    runBlocking {
        suspend fun sample(scale: Int, changeNext: Boolean, initial: Boolean = false, editScale: Boolean = false) {
            val w = 640 * scale
            val h = 480 * scale
            val mode = UvcStream(w, h, UvcFormats.FRAME_MJPEG, UvcConfig(w, h, UvcFormats.MJPEG))
            val pixels = starField(scale)
            val input = FrameHub.UvcInput(darkSource = source)
            step("模拟 UVC ${w}×${h}，同一六星星场")
            checkNotNull(UvcFragment.onSamplingModeReady).invoke(attachment, source, w, h)
            checkNotNull(UvcFragment.onStreamReady).invoke("synthetic", w, h)
            // 在偏好写入和尺寸 UI 更新前检查，避免仅靠新偏好碰巧作废旧校准。
            check(engine.calibrated == initial && prefs.calibrationRecord.isNotEmpty() == initial) {
                "首次接入应保留匹配的预置校准，切换实际画幅必须清除旧校准"
            }
            val feed = launch(Dispatchers.Default) {
                while (isActive) {
                    input.push(pixels, w, h) { isActive && fragment.keepStream }
                    delay(50)
                }
            }
            try {
                check(prefs.confirmUvc("synthetic", mode.config))
                checkNotNull(UvcFragment.onFrameSizeChanged).invoke(w, h)
                withTimeout(8_000L) {
                    while (input.snapshotForModeChange(w, h) == null) delay(50)
                    engine.uvcSampling.awaitMeasurement()
                }
                val measured = checkNotNull(engine.uvcSampling.scale())
                val limit = engine.verifiedSearchLimit()
                val ratio = engine.arcsecPerPixel() / prefs.pixelScale
                val expected = if (initial) 1.0 else 2.0 / scale
                check(measured.matched == !initial && limit == 15 * scale && abs(ratio / expected - 1) <= 0.02) {
                    "实测 $measured，搜索范围 $limit px，当前角尺度为标称值的 $ratio 倍"
                }
                check(engine.state == GuideState.IDLE && !Core.client.isReady() && !prefs.guideOutput)
                step("匹配=${measured.matched}，角尺度为标称值的 $ratio 倍，搜索范围 $limit px")
                if (editScale) verifySamplingDialog()
                if (changeNext) {
                    val old = checkNotNull(input.snapshotForModeChange(w, h))
                    checkNotNull(UvcFragment.onBeforeModeChange).invoke(old, attachment)
                }
            } finally {
                feed.cancelAndJoin()
                input.detach()
                checkNotNull(UvcFragment.onStreamInterrupted).invoke()
                FrameHub.reset()
            }
        }
        sample(1, changeNext = true, initial = true)
        sample(2, changeNext = true)
        sample(1, changeNext = false)
        step("同一相机同档位重开，保留已测比例")
        sample(1, changeNext = false, editScale = true)
    }
}

private fun GuiDriver.verifySamplingDialog() {
    val engine = checkNotNull(Core.engine)
    val estimated = engine.arcsecPerPixel()
    val title = "采样比例 · 640×480"
    fun openSampling() {
        waitFor("UVC 分辨率窗口") { hasTextStartingWith("UVC 相机分辨率") }
        click("采样比例")
        expect(title)
    }

    step("首帧自动打开分辨率窗口，填入实测值 4.25″/px")
    checkNotNull(UvcFragment.onCameraStateChanged).invoke(true, "UVC 首帧 640×480（MJPEG）")
    openSampling()
    enterDialogValue("4.25")
    click("应用")
    gone(title)
    waitFor("应用实测角尺度 4.25″/px") {
        engine.uvcSampling.scale()?.anchored == true && abs(engine.arcsecPerPixel() - 4.25) < 1e-6
    }

    // 再从取景画面上的分辨率按钮打开，确认用户随时可以撤销本次校正。
    click("640×480")
    openSampling()
    click("恢复估算")
    gone(title)
    waitFor("恢复切档测得的估算值") {
        val current = engine.uvcSampling.scale()
        current != null && !current.anchored && current.matched && abs(engine.arcsecPerPixel() - estimated) < 1e-6
    }
    check(engine.verifiedSearchLimit() == 15 && engine.state == GuideState.IDLE && !Core.client.isReady())
    step("实测 4.25″/px 校验通过，已恢复 ${"%.3f".format(estimated)}″/px")
}

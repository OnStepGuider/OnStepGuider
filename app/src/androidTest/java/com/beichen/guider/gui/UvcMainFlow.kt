package com.beichen.guider.gui

import android.os.Build
import android.os.SystemClock
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import com.beichen.guider.camera.*
import com.beichen.guider.camera.astro.AstroRole
import com.beichen.guider.ui.AstroRoleDialog
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.ui.theme.BeichenTheme
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.exp
import kotlin.random.Random

/** 仅代替 USB 设备和帧回调，使用正式的相机工作区、编码器和文件保存逻辑。 */
internal fun GuiDriver.verifyUvcMain(main: MainActivity) {
    val choosing = mutableStateOf(true)
    val id = 72
    val name = "UVC 测试相机"
    inst.runOnMainSync {
        main.addContentView(ComposeView(main).apply {
            setContent {
                BeichenTheme(manageWindow = false) {
                    if (choosing.value) AstroRoleDialog(name, id, null, null, uvc = true) { role ->
                        choosing.value = false
                        if (role == AstroRole.MAIN) {
                            main.openMainUvc(id, name)
                            main.selectTab(BeichenTab.DSLR, animate = false)
                        }
                    }
                }
            }
        }, ViewGroup.LayoutParams(1, 1))
    }
    expect("这台 UVC 相机用来做什么？")
    expect("作为导星相机")
    click("作为主相机")
    expect("拍照")
    val camera = checkNotNull(main.mainUvc)
    val w = 640
    val h = 480
    val stream = UvcStream(w, h, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO)
    val frame = ByteArray(stream.bytes) { if (it < w * h) 21 else 128.toByte() }
    val random = Random(72)
    repeat(230) {
        val x = random.nextInt(8, w - 8)
        val y = random.nextInt(8, h - 8)
        val sigma = random.nextDouble(0.6, 1.6)
        val peak = random.nextInt(35, 225)
        for (j in -6..6) for (i in -6..6) {
            val power = exp(-(i * i + j * j) / (2 * sigma * sigma))
            frame[(y + j) * w + x + i] = (21 + peak * power).toInt().toByte()
        }
    }
    val data = ByteBuffer.wrap(frame)
    camera.connected(stream, listOf(320 to 240, w to h))
    val running = AtomicBoolean(true)
    val source = thread(name = "test-uvc-source") {
        while (running.get()) {
            camera.frame(data, stream)
            SystemClock.sleep(60)
        }
    }
    val files = mutableSetOf<UvcSaved>()
    try {
        expect("实时预览")
        expect("粗调 −")
        expect("细调 +5 步")
        click("640 × 480  ▾")
        expect("320 × 240")
        back()
        click("拍照")
        expect("照片已保存")
        files.add(checkNotNull(camera.state.value.lastSaved))
        click("录像")
        expect("停止录像")
        waitFor("录像计时") { camera.state.value.elapsed > 0 }
        val beforeHome = camera.state.value.elapsed
        back()
        expect("观测准备")
        waitFor("停留在应用首页时继续录像") {
            camera.state.value.capture == UvcCapture.RECORDING && camera.state.value.elapsed > beforeHome
        }
        tapSelectedTab("主相机")
        gone("观测准备")
        expect("停止录像")
        check(main.mainUvc === camera)
        snapshot()
        step("录像进行中打开工作台，检查切页保护和录像进度")
        click(if (has("@btnTools")) "@btnTools" else "更多")
        click("观测工作台")
        expect("完整导星")
        waitFor("工作台显示 UVC 录像时长") { hasTextStartingWith("UVC 录像") }
        val elapsed = camera.state.value.elapsed
        inst.runOnMainSync { main.selectTab(BeichenTab.MOUNT, animate = false) }
        waitFor("切走未打断录像") {
            camera.state.value.capture == UvcCapture.RECORDING && camera.state.value.elapsed > elapsed && has("完整导星")
        }
        click("拍摄序列")
        expect("停止录像")
        click("停止录像")
        expect("视频已保存")
        files.add(checkNotNull(camera.state.value.lastSaved))
        check(files.size == 2 && !FrameHub.isCameraFresh()) { "主相机帧不能进入导星通道" }
        scrollTo("断开主相机")
        click("断开主相机")
        waitFor("断开 UVC 后恢复主相机选择") { main.mainUvc == null }
        step("UVC 主相机用途、分辨率、拍照、录像与断开通过")
    } finally {
        running.set(false)
        source.join(2_000)
        inst.runOnMainSync { main.releaseMainUvc() }
        camera.state.value.lastSaved?.let { files.add(it) }
        files.forEach {
            if (Build.VERSION.SDK_INT >= 29) context.contentResolver.delete(it.uri, null, null)
            else File(it.path).delete()
        }
    }
}

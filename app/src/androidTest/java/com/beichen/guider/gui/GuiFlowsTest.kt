package com.beichen.guider.gui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import java.io.File
import java.util.zip.ZipFile

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.camera.astro.*
import com.beichen.guider.ui.AstroMainPanel
import com.beichen.guider.ui.AstroRoleDialog
import com.beichen.guider.ui.MainAstroSession
import com.beichen.guider.ui.LimitLockoutActivity
import com.beichen.guider.ui.theme.BeichenTheme
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.HorizonThemeScheduleMode
import kotlinx.coroutines.awaitCancellation
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.intent.IntentStubberRegistry
import com.beichen.guider.R
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.demo.DemoHarness
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.BugReportLog
import com.beichen.guider.guide.DarkFrameManager
import com.beichen.guider.guide.DefectMapLibrary
import com.beichen.guider.guide.DitherOptions
import com.beichen.guider.guide.GuideState
import com.beichen.guider.guide.StarSaturation
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.link.PhotoDestination
import com.beichen.guider.link.PhotoStorage
import com.beichen.guider.onstep.FocusUnit
import com.beichen.guider.ui.PhotoStorageDialog
import com.beichen.guider.ui.PtpCameraRow
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.DarkExposurePicker
import com.beichen.guider.ui.DefectMapDialog
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.ui.TourPlan
import com.beichen.guider.ui.components.BeichenTab
import com.beichen.guider.util.Prefs
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Each method runs in its own instrumentation process, including the two settings phases. */
class GuiFlowsTest {
    private lateinit var driver: GuiDriver
    private val context get() = driver.context
    private val prefs get() = Prefs(context)
    private fun store(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Before fun emulatorOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ciGui") == "1")
        check(Build.HARDWARE in setOf("ranchu", "goldfish") && !Core.client.connected)
        driver = GuiDriver()
    }

    // Preserve the dedicated AVD's state across process death. Never send preference contents to CI.
    private fun copy(source: SharedPreferences, dest: SharedPreferences) {
        val edit = dest.edit().clear()
        source.all.forEach { (key, v) ->
            when (v) {
                is Boolean -> edit.putBoolean(key, v)
                is Int -> edit.putInt(key, v)
                is Long -> edit.putLong(key, v)
                is Float -> edit.putFloat(key, v)
                is String -> edit.putString(key, v)
                is Set<*> -> edit.putStringSet(key, v.filterIsInstance<String>().toSet())
                else -> error("未知设置类型")
            }
        }
        check(edit.commit())
    }

    private val files = listOf("guider_prefs", "sky_site", "app_updates", "main_photo_folders", "polar_solver", "home_appearance")
    private val session get() = store("ci_gui_session")

    @Test fun prepare() {
        if (!session.getBoolean("backedUp", false)) {
            for (name in files) copy(store(name), store("ci_backup_$name"))
            check(session.edit().putBoolean("backedUp", true).commit())
        }
        for (name in files) check(store(name).edit().clear().commit())
        // Start on a known channel even on v0.x builds that default to beta.
        check(store("app_updates").edit().putBoolean("auto", false).putString("channel", "stable").commit())
        prefs.apply {
            tourProgress = "done"
            orientationMode = 2
            serverMode = false
            exposureMs = 300
        }
        check(store("guider_prefs").edit().commit())
        driver.step("初始化专用模拟器 · 不连接外部设备")
    }

    @Test fun restore() {
        if (session.getBoolean("backedUp", false)) {
            for (name in files) copy(store("ci_backup_$name"), store(name))
            check(session.edit().clear().commit())
            for (name in files) check(store("ci_backup_$name").edit().clear().commit())
        }
        driver.step("恢复模拟器设置")
    }

    private fun flow(
        marker: String = "@btnTools",
        fromLauncher: Boolean = false,
        block: GuiDriver.(MainActivity) -> Unit,
    ) {
        check(session.getBoolean("backedUp", false))
        // 已同意统计的模拟器可能在启动后自动补发。保留原记录，启动前直接停止。
        check(listOf("device-usage.json", "device-usage.json.bak").none { File(context.noBackupFilesDir, it).exists() }) {
            "GUI 测试需要未启用设备统计的专用模拟器"
        }
        try {
            driver.block(driver.launch(marker, fromLauncher))
        } catch (e: Throwable) {
            runCatching { driver.evidence() }
            throw e
        }
    }

    private fun GuiDriver.page(main: MainActivity, id: Int) = waitFor("页面 $id 已展开") {
        var shown = false
        inst.runOnMainSync {
            val view = main.findViewById<View>(id)
            shown = view.isShown && view.width > 0 && view.alpha > 0.9f &&
                kotlin.math.abs(view.translationX) < 1f
        }
        shown
    }

    @Test fun tour() {
        check(session.getBoolean("backedUp", false))
        val tools = "@btnTools"
        val plan = TourPlan(false)
        val stops = plan.stops
        val previousMisses = prefs.tributeMisses
        prefs.tributeMisses = 20
        prefs.tourProgress = ""
        try {
            flow("欢迎使用地平线上") { main ->
                check(prefs.tributeMisses == 20) { "非桌面启动不应消耗开源致谢保底" }
                expect("高亮：" + stops.first().title, 2_000)
                click("下一步")
                expect(stops[1].title)
                click("上一步")
                expect(stops.first().title)
                click("目录")
                expect("使用引导")
                val firstChapter = plan.chapters.first().title
                scrollTo(firstChapter)
                click(firstChapter)
                expect(stops.first().title)
                click("下一步")
                expect(stops[1].title)
                click("跳过")
                expect("@btnGuide")
                check(prefs.tourProgress == stops[1].target)
                click(tools)
                expect("工具中心")
                scrollTo("使用引导")
                click("使用引导")
                expect("继续导览")
                click("继续导览")
                for (i in 1..stops.lastIndex) {
                    val stop = stops[i]
                    step("导览 ${i + 1}/${stops.size} · ${stop.target}")
                    expect(stop.title)
                    val highlight = "高亮：" + stop.title
                    waitFor("定位高亮 ${stop.target}", 2_000) { has(highlight) }
                    check(prefs.tourProgress == stop.target)
                    check(!Core.client.connected && !DemoHarness.running && Core.engine?.state == GuideState.IDLE)
                    when {
                        i == stops.lastIndex -> click("完成")
                        stop.target == "stop" || stop.target == "sky.stop" -> {
                            click(highlight)
                            inst.waitForIdleSync()
                            check(prefs.tourProgress == stop.target) { "STOP 不应推进导览" }
                            click("下一步")
                        }
                        stop.target in setOf("mount.goto", "sky.search", "start", "camera.capture") -> click(highlight)
                        else -> click("下一步")
                    }
                }
                expect("工具中心")
                expect("使用引导")
                check(prefs.tourProgress == "done" && !prefs.demoMode)
                check(!Core.client.connected && !DemoHarness.running && Core.engine?.state == GuideState.IDLE)
                click("使用引导")
                expect("从头开始")
                expect("无设备演示")
                back()
                expect("工具中心")
                back()
                page(main, R.id.mainBody)
                expect("@btnGuide")
                step("完成 ${plan.chapters.size} 章 ${stops.size} 步，未连接设备或启动导星")
            }
        } finally {
            // 如导览失败，仍保证其余流程可正常进入工作台。
            prefs.tributeMisses = previousMisses
            prefs.tourProgress = "done"
            check(store("guider_prefs").edit().commit())
        }
    }

    @Test fun mount() = flow { main ->
        page(main, R.id.mainBody)
        click("@tvLinkStatus")
        expect("连接赤道仪")
        click("连接帮助")
        expect("连接指引")
        back()
        gone("连接指引")
        check(!has("SPP") && !has("BLE") && !has("蓝牙 SPP"))
        click("蓝牙")
        expect("搜索附近设备")
        checkNearbyDevicesCancellation()
        click(if (has("USB 串口")) "USB 串口" else "USB")
        expect("扫描 USB 设备")
        click("WiFi")
        gone("扫描 USB 设备")
        back()
        expect("@btnGuide")
        click("赤道仪")
        page(main, R.id.pageMountHost)
        expect("连接配置")
        click("蓝牙")
        click("搜索附近的蓝牙赤道仪")
        expect("搜索附近设备")
        back()
        expect("连接配置")
        click("USB")
        click("扫描 OTG USB 串口赤道仪")
        expect("扫描 USB 设备")
        back()
        expect("连接配置")
        click("Wi-Fi")
        step("蓝牙入口已合并，赤道仪页带入蓝牙或 USB 选择")
        click("指令日志")
        expect("暂无指令记录")
        click("关闭")
        gone("暂无指令记录")
        click("赤道仪高级设置（站点/限位/停放与零位/调焦与旋转）")
        expect("赤道仪高级设置")
        expect("站点与时间")
        click("限位")
        expect("子午线中天翻转")
        uploadDemoLimits()
        click("停放/零位")
        expect("机械零位 (Home)")
        click("调焦/旋转")
        expect("电动调焦器")
        expect("粗调 −")
        expect("粗调 +")
        expect("细调 −5 步")
        expect("细调 +5 步")
        expect("细调设置")
        check(!has("位移单位"))
        focusDemoMount(main)
        click("关闭")
        gone("赤道仪高级设置")
        expect("连接配置")
        back()
        page(main, R.id.mainBody)
        step("连接帮助、赤道仪、指令日志及高级设置返回成功")
        check(!Core.client.isReady() && !Core.client.connected)
        val lockout = inst.startActivitySync(Intent(context, LimitLockoutActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LimitLockoutActivity
        try {
            expect("长按 5 秒确认")
            click("一键脱困（回零 Home）")
            expect("确认脱困")
            back()
            gone("确认脱困")
            back()
            inst.waitForIdleSync()
            inst.runOnMainSync { check(!lockout.isFinishing && !lockout.isDestroyed) }
            expect("长按 5 秒确认")
            step("系统返回只取消脱困确认，无法退出未确认的限位锁定页")
        } finally {
            inst.runOnMainSync { lockout.finish() }
        }
        expect("@btnGuide")
    }

    /** 专用模拟器上只取消授权，不扫描附近设备，不更改已授予的权限。 */
    private fun GuiDriver.checkNearbyDevicesCancellation() {
        if (Build.VERSION.SDK_INT < 31 || Build.HARDWARE !in setOf("ranchu", "goldfish") ||
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val ui = inst.uiAutomation
        val search = "搜索附近设备"
        repeat(2) {
            click(search)
            inst.waitForIdleSync()
            var dismissed = false
            waitFor("取消蓝牙授权后保持可重试") {
                if (!dismissed && ui.rootInActiveWindow?.packageName?.toString() in
                    setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")) {
                    dismissed = ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                }
                dismissed && hasTextStartingWith("扫描蓝牙需要") && has(search)
            }
        }
        step("同一蓝牙入口连续两次取消授权后均可重试")
    }

    private fun GuiDriver.focusDemoMount(main: MainActivity) {
        val client = Core.client
        check(!client.connected && !client.isReady() && client.linkName == "未连接" && !DemoHarness.running)
        DemoHarness.reset()
        client.demoMode = true
        try {
            val writes = CopyOnWriteArrayList<String>()
            val old = client.onIo
            client.onIo = { line ->
                if (line.startsWith("→ :F")) writes.add(line.substringAfter("→ ").substringBefore(" "))
                old?.invoke(line)
            }
            try {
                holdButton("粗调 +") {
                    waitFor("收到正向指令") { writes.firstOrNull() == ":F+" }
                    inst.runOnMainSync { main.motorFocus.selectUnit(FocusUnit.MICRONS) }
                    check(main.motorFocus.unit == FocusUnit.STEPS)
                    SystemClock.sleep(3300)
                    check(writes.toList() == listOf(":F+")) { "长按中途停止或重复移动 $writes" }
                }
                waitFor("松手立即停") { writes.lastOrNull() == ":FQ" && !main.motorFocus.busy }
                holdButton("粗调 −", cancel = true) {
                    waitFor("收到反向指令") { writes.lastOrNull() == ":F-" }
                }
                waitFor("手势取消立即停") { writes.lastOrNull() == ":FQ" && !main.motorFocus.busy }
                check(writes.toList() == listOf(":F+", ":FQ", ":F-", ":FQ"))
                for ((action, expected) in listOf("细调 +5 步" to 10005, "细调 −5 步" to 10000)) {
                    click(action)
                    waitFor("$action 模拟相对移动") { DemoHarness.simFocus == expected && !main.motorFocus.busy }
                }
                check(writes.takeLast(2) == listOf(":Fr5", ":Fr-5"))
                val beforeSwitch = writes.size
                click("细调设置")
                expect("位移单位")
                click("25")
                click("完成")
                expect("细调 +25 步")
                expect("细调 −25 步")
                click("细调设置")
                click("微米")
                click("完成")
                expect("细调 +5 μm")
                check(prefs.focusUnit == FocusUnit.MICRONS && writes.size == beforeSwitch)
                for ((action, expected) in listOf("细调 +5 μm" to 10010, "细调 −5 μm" to 10000)) {
                    click(action)
                    waitFor("$action 使用固件模拟比例") { DemoHarness.simFocus == expected && !main.motorFocus.busy }
                }
                check(writes.takeLast(2) == listOf(":FR5", ":FR-5"))
                click("细调设置")
                click("步数")
                back()
                expect("细调 +25 步")
                check(prefs.focusUnit == FocusUnit.STEPS && writes.size == beforeSwitch + 2)
                click("细调设置")
                click("5")
                click("完成")
                expect("细调 +5 步")
                check(writes.size == beforeSwitch + 2)
                scrollTo("自动调焦")
                expect("停止调焦")
                snapshot()
                click("自动调焦")
                expect("扫描设置")
                check(!has("每步等待"))
                click("扫描设置")
                expect("每步等待")
                click("100")
                click("2 s")
                back()
                expect("100 步 · 等待 2 s")
                click("扫描设置")
                click("50")
                click("1 s")
                click("完成")
                expect("50 步 · 等待 1 s")
                check(writes.size == beforeSwitch + 2)
                for ((mode, target, unit) in listOf(
                    Triple("星点", 10025, FocusUnit.STEPS),
                    Triple("普通物体", 9980, FocusUnit.MICRONS),
                    Triple("星点", 10025, FocusUnit.STEPS),
                )) {
                    click(mode)
                    if (main.motorFocus.unit != unit) {
                        scrollTo("扫描设置")
                        click("扫描设置")
                        click(unit.label)
                        click("完成")
                        expect("扫描设置")
                    }
                    waitFor("$mode 使用 ${unit.label}") { main.motorFocus.unit == unit && prefs.focusUnit == unit }
                    check(client.demoMode && !client.connected)
                    val start = DemoHarness.simFocus
                    val count = writes.size
                    click("试拍测焦")
                    waitFor("$mode 原位试拍成功") { hasTextStartingWith("试拍成功") }
                    check(writes.size == count && DemoHarness.simFocus == start)
                    click("开始扫描")
                    waitFor("$mode 自动调焦完成", 30_000) {
                        check(client.demoMode && !client.connected)
                        hasTextStartingWith("调焦完成")
                    }
                    val best = DemoHarness.simFocus
                    check(best != start && best in (target - 5)..(target + 5)) {
                        "$mode 模拟电机从 $start 移至 $best，预期约 $target"
                    }
                    val prefix = if (unit == FocusUnit.STEPS) ":Fr" else ":FR"
                    val scan = writes.drop(count)
                    check(scan.first() == "${prefix}-150" && scan.all { it == ":FQ" || it.startsWith(prefix) })
                    step("$mode · ${unit.label} · 相机验焦通过，模拟电机最终 $best，全程未查询位置")
                    expect("开始扫描")
                    expect("扫描设置")
                    inst.waitForIdleSync()
                    snapshot()
                }
                click("完成")
            } finally {
                client.onIo = old
            }
            expect("电动调焦器")
        } finally {
            client.demoMode = false
            DemoHarness.reset()
        }
    }

    private fun GuiDriver.uploadDemoLimits() {
        val client = Core.client
        check(!client.connected && !client.isReady() && client.linkName == "未连接" && !DemoHarness.running)
        // 先确保四项都与页面初值不同，避免只回显界面输入或返回固定值也能通过。
        for (cmd in listOf(":So78", ":Sh+05", ":SXE9,16", ":SXEA,23")) {
            check(DemoHarness.handle(cmd) == "1")
        }
        val commands = CopyOnWriteArrayList<String>()
        val mismatch = AtomicBoolean(true)
        val previous = client.onIo
        client.onIo = { line ->
            val command = line.substringBefore('\n').removePrefix("→ ")
            commands.add(command)
            // 仅在模拟器里让首轮天顶限位已应答、未生效。直接修改演示状态，不发送额外命令。
            if (command == ":So80" && client.demoMode && !client.connected && mismatch.getAndSet(false)) {
                check(DemoHarness.handle(":So78") == "1")
            }
            previous?.invoke(line)
        }
        client.demoMode = true
        try {
            check(client.demoMode && !client.connected)
            click("上传限位")
            expect("限位部分成功，已确认 3/4 项")
            expect("天顶限位回读 78°，预期 80°")
            check(!mismatch.get() && DemoHarness.handle(":Go") == "78*")
            step("模拟天顶限位已应答但未生效，界面指出具体偏差")
            commands.clear()
            check(client.demoMode && !client.connected)
            click("上传限位")
            expect("限位上传成功，4 项均已回读确认")
            gone("天顶限位回读 78°，预期 80°")
            for ((write, read, value) in listOf(
                Triple(":So80", ":Go", "80*"), Triple(":Sh-20", ":Gh", "-20*"),
                Triple(":SXE9,15", ":GXE9", "15"), Triple(":SXEA,15", ":GXEA", "15")
            )) {
                val index = commands.indexOf(write)
                check(index >= 0 && commands.lastIndexOf(read) > index) { "缺少限位写入 $write 或后续回读 $read" }
                check(DemoHarness.handle(read) == value) { "限位 $read 回读值不符" }
            }
            step("重试保留输入值，模拟赤道仪已写入并回读四项限位，界面显示上传成功")
        } finally {
            client.demoMode = false
            client.onIo = previous
            DemoHarness.reset()
        }
    }

    // Only the USB source is synthetic. Exercise the actual chooser, preview, stop and FITS storage.
    @Test fun astroMain() = flow { main ->
        page(main, R.id.mainBody)
        val choosing = mutableStateOf(true)
        val caps = AstroCameraCapabilities(AstroVendor.TOUPTEK, "Test CMOS", 64, 48, 3.75, false,
            1000, 30_000_000, 0, 300, sensorBitDepth = 14, supportsWide = true)
        val opens = AtomicInteger()
        val holdPair = AtomicBoolean()
        val releaseFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
        val camera = MainAstroSession(1, caps.modelName) { _, _, params, preview, started, received ->
            opens.incrementAndGet()
            check(preview || params.frames == 1 || (params.frames == 2 && holdPair.get())) {
                "未导星时不应启动抖动连拍"
            }
            started(caps, params)
            if (params.frames == 2) releaseFirst.await()
            val wide = params.depthMode.requestWide(true, caps.supportsWide, 64L * 48, params.exposureUs)
            val format = toupFormat(wide, true, intArrayOf(3, 14, 0), 1)
            val pixels = ByteArray(64 * 48 * (if (wide) 2 else 1))
            if (wide) {
                for (i in 42 until 64 * 48 step 239) {
                    pixels[i * 2] = -1
                    pixels[i * 2 + 1] = 63
                }
            } else {
                for (i in pixels.indices) {
                    val x = i % 64 - 32
                    val y = i / 64 - 24
                    pixels[i] = (160 * kotlin.math.exp(-(x * x + y * y) / 5.0)).toInt().toByte()
                }
            }
            received(1, AstroPhoto(pixels, 64, 48, wide, null, System.currentTimeMillis(), format), caps, params)
            if (preview) awaitCancellation()
        }
        inst.runOnMainSync {
            val testView = ComposeView(main).apply {
                setContent {
                    BeichenTheme(manageWindow = false) {
                        if (choosing.value) {
                            AstroRoleDialog(camera.name, 1, null, null) { choosing.value = it != AstroRole.MAIN }
                        } else {
                            androidx.compose.material3.Surface {
                                AstroMainPanel(camera, Modifier,
                                    { camera.start(context, main.lifecycleScope, it) },
                                    { choosing.value = true }, { camera.stop() })
                            }
                        }
                    }
                }
            }
            main.addContentView(testView, ViewGroup.LayoutParams(-1, -1))
        }
        expect("作为导星相机")
        click("作为主相机")
        expect("高位深")
        val original = prefs.ditherOptions
        val single = camera.settings
        try {
            // 模拟在单反页保存过抖动配置，天文主相机也必须按同一份配置预检。
            prefs.ditherOptions = original.copy(enabled = true, every = 2)
            inst.runOnMainSync { camera.settings = single.copy(frames = 5) }
            scrollTo("导星抖动 · 每 2 张")
            scrollTo("连拍 5 张")
            click("连拍 5 张")
            waitFor("缺少导星时拒绝连拍，主相机未打开") {
                camera.failed && !camera.busy && camera.status.contains("导星")
            }
            check(opens.get() == 0 && camera.lastSaved.isEmpty())
            step("无导星时未打开主相机，未写入 FITS")
        } finally {
            prefs.ditherOptions = original
            inst.runOnMainSync { camera.settings = single }
        }
        scrollTo("8 位")
        click("8 位")
        waitFor("切换到 8 位采集") { camera.settings.depthMode == DepthMode.LOW }
        check(camera.settings.frames == 1) { "切换位深不能恢复旧的连拍张数" }
        click("实时预览")
        expect("主相机预览")
        waitFor("8 位原始帧出现 HFR") { hasTextStartingWith("可用 1 星") }
        check(camera.quality?.fullScale == 255 && camera.quality?.clipped == 0)
        check(checkNotNull(camera.quality?.meanHfrPx) in 1.6..2.1)
        check(camera.lastSaved.isEmpty())
        click("停止")
        expect("预览已停止")
        click("自动")
        waitFor("恢复自动采集") { camera.settings.depthMode == DepthMode.AUTO }
        click("高位深")
        waitFor("切换到高位深") { camera.settings.depthMode == DepthMode.HIGH }
        click("拍摄")
        expect("已保存 1 张")
        snapshot()
        val resolver = context.contentResolver
        val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val name = camera.lastSaved.substringAfterLast('/')
        val uri = resolver.query(downloads, arrayOf("_id"),
            "_display_name = ? AND owner_package_name = ? AND is_pending = 0",
            arrayOf(name, context.packageName), null)!!.use {
            check(it.count == 1 && it.moveToFirst())
            ContentUris.withAppendedId(downloads, it.getLong(0))
        }
        try {
            expect("暂无可测星，请检查曝光和焦点")
            check(camera.quality?.fullScale == 16383 && camera.quality?.clipped == 13)
            check(camera.quality?.meanHfrPx == null)
            val fits = resolver.openInputStream(uri)!!.use { it.readBytes() }
            val index = 2880 + 2 * 42
            check(fits.size == 11520 && fits[index] == 0xbf.toByte() && fits[index + 1] == 0xff.toByte())
            val cards = String(fits, 0, 2880, Charsets.US_ASCII).chunked(80)
            check(cards.single { it.startsWith("SRCBITS ") }.substring(10).trim() == "14")
        } finally {
            resolver.delete(uri, null, null)
        }
        step("两张连拍，在第一张曝光中请求暂停，确认保存后再恢复")
        val beforePair = opens.get()
        val savedPair = linkedSetOf<String>()
        val previousPath = camera.lastSaved
        try {
            prefs.ditherOptions = original.copy(enabled = false)
            holdPair.set(true)
            inst.runOnMainSync { camera.settings = camera.settings.copy(frames = 2) }
            scrollTo("连拍 2 张")
            click("连拍 2 张")
            waitFor("第一张正在曝光") { opens.get() == beforePair + 1 && camera.captureRun?.current?.frameStartMs != null }
            scrollTo("暂停连拍")
            click("暂停连拍")
            expect("取消暂停")
            check(camera.lastSaved == previousPath)
            releaseFirst.complete(Unit)
            expect("继续连拍")
            check(camera.busy && camera.captureRun?.current?.completed == 1 && camera.lastSaved != previousPath)
            check(opens.get() == beforePair + 1)
            savedPair.add(camera.lastSaved)
            click("继续连拍")
            waitFor("第二张已保存并关闭采集") { !camera.busy && camera.status == "已保存 2 张" }
            check(!camera.failed && camera.captureRun == null && opens.get() == beforePair + 2)
            check(savedPair.add(camera.lastSaved)) { "恢复后必须得到第二张独立照片" }
        } finally {
            inst.runOnMainSync { camera.stop() }
            releaseFirst.complete(Unit)
            prefs.ditherOptions = original
            waitFor("释放天文相机") { !camera.busy }
            if (camera.lastSaved != previousPath) savedPair.add(camera.lastSaved)
            for (path in savedPair) {
                val photo = resolver.query(downloads, arrayOf("_id"),
                    "_display_name = ? AND owner_package_name = ? AND is_pending = 0",
                    arrayOf(path.substringAfterLast('/'), context.packageName), null)!!.use {
                    check(it.count == 1 && it.moveToFirst())
                    ContentUris.withAppendedId(downloads, it.getLong(0))
                }
                try {
                    check(resolver.openInputStream(photo)!!.use { it.readBytes().size } == 11520)
                } finally {
                    resolver.delete(photo, null, null)
                }
            }
        }
        scrollTo("重新选择用途")
        click("重新选择用途")
        expect("作为导星相机")
        expect("暂不连接")
    }

    @Test fun dslr() = flow { main ->
        // 使用实际 PTP 设备行验证授权前的入口；不向系统伪造 USB 权限。
        val requests = AtomicInteger()
        val authorized = mutableStateOf(false)
        lateinit var row: ComposeView
        inst.runOnMainSync {
            row = ComposeView(main).apply {
                setContent {
                    BeichenTheme(manageWindow = false) {
                        PtpCameraRow("尼康 Z30", 42, authorized.value) {
                            requests.incrementAndGet()
                            authorized.value = true
                        }
                    }
                }
            }
            main.addContentView(row, ViewGroup.LayoutParams(-1, -2))
        }
        try {
            expect("尼康 Z30")
            expect("USB PTP · 待授权 · #42")
            click("连接主相机")
            expect("USB PTP · 已授权 · #42")
            check(requests.get() == 1)
            step("模拟尼康 Z30 设备行，验证连接主相机入口和授权状态显示")
        } finally {
            inst.runOnMainSync { (row.parent as ViewGroup).removeView(row) }
        }
        click("主相机")
        page(main, R.id.pageDslrHost)
        click(if (has("对焦")) "对焦" else "镜头或望远镜对焦")
        expect("粗调 −")
        expect("粗调 +")
        expect("细调 −5 步")
        expect("细调 +5 步")
        expect("自动调焦")
        expect("细调设置")
        check(!has("位移单位") && !has("镜头 AF") && !has("开启取景"))
        snapshot()
        click("完成")
        gone("粗调 +")
        click("存储")
        expect("照片保存位置")
        click("保存目录 · 默认")
        expect("手机照片保存目录")
        expect("添加槽位")
        expect("默认目录 · 当前")
        expect("槽位 1")
        scrollTo("槽位 3")
        click("关闭")
        gone("手机照片保存目录")
        expect("连接相机后显示可选档位")
        expect("仅手机")
        expect("仅机身")
        scrollTo("手机和机身")
        click("关闭")
        gone("照片保存位置")
        step("未连接时显示三个保存位置，关闭后回到主相机")
        // 只注入可选档位，不接入 USB，不改设备偏好。用实际弹窗和触摸事件核对回调。
        val selected = CopyOnWriteArrayList<PhotoDestination>()
        val storage = mutableStateOf(PhotoStorage(PhotoStorage.Driver.NIKON, PhotoDestination.CARD,
            PhotoDestination.entries.toSet()))
        lateinit var dialog: ComposeView
        inst.runOnMainSync {
            dialog = ComposeView(main).apply {
                setContent {
                    BeichenTheme(manageWindow = false) {
                        PhotoStorageDialog(storage.value, { mode ->
                            selected += mode
                            storage.value = storage.value.copy(current = mode)
                        }) {}
                    }
                }
            }
            main.addContentView(dialog, ViewGroup.LayoutParams(-1, -1))
        }
        try {
            expect("照片保存位置")
            click("仅手机")
            scrollTo("手机和机身")
            click("手机和机身")
            scrollTo("仅机身")
            click("仅机身")
            waitFor("存储位置选择顺序") {
                selected.toList() == listOf(PhotoDestination.PHONE, PhotoDestination.BOTH, PhotoDestination.CARD)
            }
            step("模拟可写机身，依次选择仅手机、双存、仅机身")
        } finally {
            inst.runOnMainSync { (dialog.parent as ViewGroup).removeView(dialog) }
        }
        gone("照片保存位置")
        click("定时")
        expect("定时触发拍摄")
        val original = prefs.ditherOptions
        check(!original.enabled && original.every == 2)
        try {
            scrollTo("导星抖动 · 关闭")
            click("导星抖动 · 关闭")
            expect("连拍时抖动")
            check(!has("每组张数"))
            click("连拍时抖动")
            expect("每组张数")
            scrollTo("保存抖动设置")
            click("保存抖动设置")
            gone("连拍时抖动")
            expect("导星抖动 · 每 2 张")
            check(prefs.ditherOptions == original.copy(enabled = true))
            click("导星抖动 · 每 2 张")
            expect("每组张数")
            click("连拍时抖动")
            gone("每组张数")
            click("保存抖动设置")
            gone("连拍时抖动")
            expect("导星抖动 · 关闭")
            check(prefs.ditherOptions == original)
            step("连拍抖动默认关闭，开启后重新打开已保留，现已关闭")
        } finally {
            prefs.ditherOptions = original
        }
        click("设备")
        expect("相机设备信息")
        back()
        page(main, R.id.mainBody)
        step("主相机定时、设备面板及返回成功")
    }

    @Test fun sky() = flow { main ->
        click("星图")
        page(main, R.id.pageSkyHost)
        expect("星图时间 / 位置同步")
        scrollTo("暂不设置，保留现有坐标")
        click("暂不设置，保留现有坐标")
        click("搜索")
        expect("关闭搜索")
        click("关闭搜索")
        gone("关闭搜索")
        click("显示设置")
        expect("GOTO 后解析居中")
        expect("主镜参数与三点极轴共用")
        scrollTo("居中曝光（秒）")
        expect("居中曝光（秒）")
        scrollTo("星座连线")
        expect("星座连线")
        back()
        gone("星座连线")
        click("关闭星图")
        page(main, R.id.mainBody)
        expect("@btnGuide")
        step("星图搜索、显示设置及返回成功")
    }

    @Test fun observationHome() {
        check(session.getBoolean("backedUp", false))
        prefs.tributeMisses = 20
        // 此流程不替用户更改系统权限。模拟已经询问过，星图有手填站点的情况。
        prefs.homeLocationAsked = true
        prefs.usagePromptAnswered = null
        store("sky_site").edit().putFloat("lat", 23.4f).putFloat("lon", 116.56f)
            .putBoolean("setup_done", false).apply()
        val skip = "跳过开源致谢"
        flow(skip, fromLauncher = true) { main ->
            check(prefs.tributeMisses == 0) { "开源致谢触发后未清零连续未触发次数" }
            click(skip)
            gone(skip)
            val origin = context.getString(R.string.feedback_origin)
            if (origin.isNotBlank()) {
                expect("自动发送设备统计？")
                check(!EquipmentUsage.status.value.enabled)
                click("不开启")
                gone("自动发送设备统计？")
                check(prefs.usagePromptAnswered != null && !EquipmentUsage.status.value.enabled)
            }
            expect("观测准备")
            check(!has("自动发送设备统计？"))
            step("连续 20 次未触发后，桌面启动显示开源致谢，跳过后进入观测首页")
            verifyObservationHome(main)
        }
    }

    private fun GuiDriver.verifyObservationHome(main: MainActivity) {
        check(!prefs.demoMode && !Core.client.isReady() && !DemoHarness.running)
        check(context.getSystemService(UsbManager::class.java)?.deviceList.isNullOrEmpty())
        check(!has("观测仿真"))
        click("问题反馈")
        expect("报告故障")
        check(!has("关于") && !has("工具中心"))
        back()
        gone("报告故障")
        expect("观测准备")
        step("首页直达问题反馈，返回首页且不重复询问统计")
        scrollTo("选择主相机")
        click("选择主相机")
        expect("未检测到主相机")
        back()
        gone("未检测到主相机")
        expect("观测准备")

        click("工具中心")
        expect("相机来源")
        visitTool("壁纸", "选择壁纸") {
            expect("主页预览")
            expect("相册")
            expect("文件")
            expect("恢复默认")
            scrollTo("壁纸自动播放")
            click("壁纸自动播放")
            expect("开启自动播放")
            click("开启自动播放")
            scrollTo("10 秒")
            click("10 秒")
            expect("每 10 秒")
            scrollTo("相册多选")
            expect("文件多选")
            scrollTo("应用壁纸")
            click("应用壁纸")
            expect("请先选择至少 2 张轮播照片")
            back()
            gone("开启自动播放")
            expect("选择壁纸")
            step("轮播需至少两张照片，系统返回只退出轮播设置")
            scrollTo("同时用于工具中心")
            click("同时用于工具中心")
            scrollTo("应用壁纸")
            step("调整壁纸预览后返回，不保存更改")
        }
        click("相机来源")
        expect("相机来源与识别")
        click("关闭")
        gone("相机来源与识别")
        expect("相机来源")
        visitTool("链路总览", "链路与校准总览")
        back()
        expect("观测准备")

        // 等读屏恢复且整屏位移归零再继续，兼容系统调整动画速度或关闭动画。
        fun awaitSettled(marker: String) {
            expect(marker)
            waitFor("$marker 所在页面已归位") {
                var settled = false
                inst.runOnMainSync { settled = kotlin.math.abs(main.findViewById<View>(R.id.root).translationY) < 1f }
                settled
            }
        }
        fun assertFollowing(offsets: List<Float>) {
            check(offsets[0] in .035f..0.16f && offsets[1] in .15f..0.27f && offsets[2] in .27f..0.37f) {
                "页面未持续跟手移动 $offsets"
            }
        }
        fun checkHomeSelection(tab: BeichenTab) {
            awaitSettled("观测准备")
            expectSelectedTab(tab.label)
            gone("@btnTools")
        }
        fun horizontal(dx: Float, expected: BeichenTab, cancel: Boolean = false) {
            check(dragWorkspace(main, .48f, y = .53f, dx = dx, dy = .01f, cancel = cancel).all { it == 0f })
            checkHomeSelection(expected)
        }
        checkHomeSelection(BeichenTab.GUIDER)
        horizontal(.19f, BeichenTab.GUIDER)
        horizontal(-.19f, BeichenTab.MOUNT)
        horizontal(-.19f, BeichenTab.MOUNT, cancel = true)
        horizontal(-.19f, BeichenTab.DSLR)
        horizontal(-.19f, BeichenTab.DSLR)
        horizontal(.19f, BeichenTab.MOUNT)
        // 横滑只改选中项，未进入前不启动相机或架台页。
        page(main, R.id.mainBody)
        // 从底栏里未选中的按钮起手，短滑回弹后不能误打开该按钮。
        check(dragWorkspace(main, .18f, y = .91f, dy = -.07f).last() in .90f..0.999f)
        checkHomeSelection(BeichenTab.MOUNT)
        fun dragIntoModule(cancel: Boolean = false, secondFingerAt: Int? = null) =
            dragWorkspace(main, .46f, y = .72f, dy = -.35f, cancel = cancel,
                secondFingerAt = secondFingerAt).map { 1f - it }
        assertFollowing(dragIntoModule(cancel = true))
        checkHomeSelection(BeichenTab.MOUNT)
        dragIntoModule(secondFingerAt = 7)
        checkHomeSelection(BeichenTab.MOUNT)
        assertFollowing(dragIntoModule())
        gone("观测准备")
        page(main, R.id.pageMountHost)
        awaitSettled("连接配置")
        expectSelectedTab("赤道仪")
        click("主相机")
        page(main, R.id.pageDslrHost)
        expectSelectedTab("主相机")
        assertFollowing(dragWorkspace(main, .32f))
        checkHomeSelection(BeichenTab.DSLR)
        assertFollowing(dragIntoModule())
        gone("观测准备")
        page(main, R.id.pageDslrHost)
        awaitSettled("定时")
        back()
        checkHomeSelection(BeichenTab.DSLR)
        step("主页横滑只预选，上滑跟手进入，工作区切换、下滑和系统返回保留同一选中项")
        fun visitWorkspace(tab: BeichenTab, host: Int, marker: String) {
            click(tab.label)
            gone("观测准备")
            page(main, host)
            awaitSettled(marker)
            expectSelectedTab(tab.label)
            expect("@btnTools")
            check(!has("主页"))
            val x = when (tab) {
                BeichenTab.MOUNT -> {
                    click("指令日志")
                    expect("暂无指令记录")
                    check(dragWorkspace(main, .80f).all { it == 0f })
                    click("关闭")
                    gone("暂无指令记录")
                    // 左列先滚出顶部，这时下滑应优先滚动表单，不应切换页面。
                    check(dragWorkspace(main, .24f, y = .71f, dy = -.35f).all { it == 0f })
                    check(dragWorkspace(main, .24f).all { it == 0f })
                    expect("实时天球指向")
                    0.80f
                }
                BeichenTab.DSLR -> {
                    // 刻度尺和底部自定义按钮同列，列宽固定，不能按屏幕比例猜位置。
                    val bounds = android.graphics.Rect()
                    inst.runOnMainSync { check(main.findViewById<View>(R.id.root).getGlobalVisibleRect(bounds)) }
                    val dialX = (columnX(if (has("自定·B")) "自定·B" else "自定义") - bounds.left) / bounds.width().toFloat()
                    check(dragWorkspace(main, dialX).all { it == 0f })
                    expect("定时")
                    0.32f
                }
                else -> {
                    check(dragWorkspace(main, .27f, y = .71f, dy = -.35f).all { it == 0f })
                    check(dragWorkspace(main, .27f, dy = .06f).last() > 0f)
                    awaitSettled(marker)
                    check(dragWorkspace(main, .27f, dx = .20f, dy = .05f).all { it == 0f })
                    check(dragWorkspace(main, .27f, secondFingerAt = 1).all { it == 0f })
                    check(dragWorkspace(main, .27f, secondFingerAt = 7).first() > .035f)
                    awaitSettled(marker)
                    assertFollowing(dragWorkspace(main, .27f, cancel = true))
                    awaitSettled(marker)
                    0.27f
                }
            }
            assertFollowing(dragWorkspace(main, x))
            checkHomeSelection(tab)
        }
        visitWorkspace(BeichenTab.GUIDER, R.id.mainBody, "@btnGuide")
        visitWorkspace(BeichenTab.MOUNT, R.id.pageMountHost, "连接配置")
        visitWorkspace(BeichenTab.DSLR, R.id.pageDslrHost, "定时")
        step("三个工作区全屏跟手下滑，短滑和取消回弹，上滑、横滑、弹层、滚动列表和刻度尺不翻页")

        check(!has("设置观测地") && !has("查看天文黑夜"))
        val noLocation = listOf(android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_FINE_LOCATION).none {
            context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (noLocation) expectReadOnly("天文黑夜   --")
        fun hasWindow() = (hasTextStartingWith("天文黑夜   ") && !has("天文黑夜   --")) ||
            has("暂无天文黑夜") || has("持续天文黑夜")
        val hadWindow = !noLocation && hasWindow()
        click(BeichenTab.SKYCHART.label)
        page(main, R.id.pageSkyHost)
        expect("星图时间 / 位置同步")
        gone("主页")
        back()
        gone("星图时间 / 位置同步")
        expect("关闭星图")
        check(dragWorkspace(main, .34f).all { it == 0f })
        expect("关闭星图")
        back()
        awaitSettled("观测准备")
        if (hadWindow) waitFor("系统返回后保留天文黑夜", 2_000) { hasWindow() }
        click(BeichenTab.SKYCHART.label)
        page(main, R.id.pageSkyHost)
        expect("关闭星图")
        gone("主页")
        click("关闭星图")
        checkHomeSelection(BeichenTab.DSLR)
        page(main, R.id.mainBody)
        step("星图全屏显示，无主页手柄，系统返回与关闭星图均可回到观测首页")
        if (noLocation) expectReadOnly("天文黑夜   --")
        if (hadWindow) waitFor("关闭星图后保留天文黑夜", 2_000) { hasWindow() }
        step("天文黑夜为只读信息，未授权时不借用星图观测地")

        // 拖到阈值后、抬手前接入相机。此时必须保留原工作区，不能误退到导星或主页。
        click(BeichenTab.MOUNT.label)
        awaitSettled("连接配置")
        assertFollowing(dragWorkspace(main, .80f) {
            inst.runOnMainSync { main.openMainUvc(72, "测试主相机") }
        })
        awaitSettled("连接配置")
        expect("连接配置")
        check(!has("观测准备"))
        step("手势期间接入待机主相机，松手后仍在赤道仪工作区")
        inst.runOnMainSync { main.selectTab(BeichenTab.DSLR, animate = false) }
        expect("拍照")
        val camera = checkNotNull(main.mainUvc)
        assertFollowing(dragWorkspace(main, .32f))
        checkHomeSelection(BeichenTab.DSLR)
        click("问题反馈")
        expect("报告故障")
        back()
        checkHomeSelection(BeichenTab.DSLR)
        assertFollowing(dragIntoModule())
        awaitSettled("拍照")
        check(main.mainUvc === camera)
        back()
        checkHomeSelection(BeichenTab.DSLR)
        click(BeichenTab.GUIDER.label)
        awaitSettled("@btnGuide")
        inst.runOnMainSync { main.releaseMainUvc() }
        SystemClock.sleep(2200) // 跨过一次前台状态刷新，确保断开不会打断当前工作区。
        expect("@btnTools")
        check(!has("主页"))
        back()
        expect("观测准备")
        step("在线主相机可下滑或返回到首页，打开反馈并回到原会话，断开不强制切页")

        // 连接页在前台时模拟链路就绪。只验证返回页与安全提示，不确认提示或使用真实硬件。
        click("连接赤道仪")
        expect("连接帮助")
        waitFor("主页已进入后台") {
            var stopped = false
            inst.runOnMainSync { stopped = main.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED }
            stopped
        }
        val link = object : OnStepLink {
            override val displayName = "模拟链路"
            override var callback: OnStepLink.Callback? = null
            override fun open() { callback?.onState(true, null) }
            override fun close() = Unit
            override fun write(data: ByteArray) { callback?.onData("0#".toByteArray()) }
        }
        try {
            inst.runOnMainSync { Core.connect(link) }
            back()
            expect("我已知晓，将严格遵守")
            page(main, R.id.pageMountHost)
            step("接入模拟链路后进入赤道仪页并显示太阳观测安全提示")
        } finally {
            inst.runOnMainSync { Core.disconnect() }
        }
    }

    private fun GuiDriver.tool(label: String, marker: String, inspect: GuiDriver.() -> Unit = {}) {
        click("@btnTools")
        visitTool(label, marker, inspect)
        back()
        gone("工具中心")
        expect("@btnGuide")
    }

    private fun GuiDriver.visitTool(label: String, marker: String, inspect: GuiDriver.() -> Unit = {}) {
        expect("工具中心")
        scrollTo(label)
        click(label)
        // 相机诊断的对话框和入口同名，等原生对话框接管窗口再检查标题。
        if (marker == label) gone("工具中心")
        expect(marker, 20_000)
        step("已进入 $label")
        inspect()
        back()
        if (marker != label) gone(marker)
        expect("工具中心")
        expect(label)
        awaitMainFocus()
        step("从 $label 返回工具中心，原入口仍可见")
    }

    @Test fun preparationTools() = flow {
        click("@btnTools")
        val running = AtomicBoolean(true)
        val input = FrameHub.UvcInput(darkSource = "test-polar-uvc")
        val source = kotlin.concurrent.thread(name = "test-polar-uvc") {
            val pixels = ByteArray(320 * 240) { 18 }
            var k = 0
            while (running.get()) {
                pixels.fill((18 + (k++ / 6) % 32).toByte())
                input.push(pixels, 320, 240) { running.get() }
                SystemClock.sleep(33)
            }
        }
        try {
            waitFor("模拟 UVC 导星相机出图") { (FrameHub.latest?.uvcSamples ?: 0) > 0 }
            visitTool("三点极轴", "三点极轴对准") {
                val column = columnX("三点极轴参数")
                scrollTo("0.3", columnX = column)
                expect("采样间隔（秒）")
                click("0.3")
                click("清空")
                click("2")
                click("确定")
                gone("清空")
                expect("UVC · 间隔 2 秒")
                fun preview(): String? {
                    if (Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache()
                    return textStartingWith("帧序号 ")
                }
                waitFor("极轴预览首帧") { preview() != null }
                val first = preview()
                val seq = checkNotNull(FrameHub.latest).seq
                SystemClock.sleep(900)
                check(checkNotNull(FrameHub.latest).seq > seq) { "UVC 源停止了" }
                check(preview() == first) { "设为 2 秒后仅过 900 ms 就刷新，$first → ${preview()}" }
                waitFor("2 秒间隔切到新帧", 2_500) { preview()?.let { it != first } == true }
                val second = checkNotNull(preview())
                val started = SystemClock.elapsedRealtime()
                waitFor("下一次 2 秒刷新", 3_500) { preview()?.let { it != second } == true }
                val elapsed = SystemClock.elapsedRealtime() - started
                check(elapsed in 1_600L..3_000L) { "连续两次刷新间隔 $elapsed ms" }
                snapshot()
                step("UVC 连续送帧，极轴预览 $second → ${preview()}，间隔 $elapsed ms")
                click("2")
                click("清空")
                click("5")
                click("确定")
                gone("清空")
                expect("UVC · 间隔 5 秒")
                val before = checkNotNull(preview())
                val changed = SystemClock.elapsedRealtime()
                waitFor("改为 5 秒后刷新", 6_500) { preview()?.let { it != before } == true }
                val afterEdit = SystemClock.elapsedRealtime() - changed
                check(afterEdit in 4_300L..6_000L) { "5 秒设置实际等待 $afterEdit ms" }
                step("改为 5 秒，$before → ${preview()}，等待 $afterEdit ms")
            }
            check(prefs.exposureMs == 300)
            visitTool("三点极轴", "三点极轴对准") { expect("UVC · 间隔 5 秒") }
        } finally {
            running.set(false)
            source.join(2_000)
            input.detach()
            FrameHub.reset()
        }
        visitTool("相机来源", "相机来源与识别")
        visitTool("设备档案", "新建设备")
        click("关闭")
        expect("@btnGuide")
    }

    @Test fun guidingTools() = flow {
        tool("星点侦测", "重新选星") {
            expect("主星峰值 —")
            check(hasTextStartingWith("星点表空着"))
        }
        tool("校准数据", "知道了")
        tool("导星助手", "主动测量") {
            expect("暂时无法测量")
            click("极轴监测")
            expect("导星时估算极轴误差")
            click("测量报告")
            expect("还没有测量报告")
        }
    }

    @Test fun diagnostics() = flow {
        tool("链路总览", "链路与校准总览")
        tool("相机诊断", "相机诊断")
        tool("指令监视", "指令监视（原始收发）")
    }

    @Test fun shortcuts() = flow {
        click("@btnTools")
        expect("工具中心")
        scrollTo("外观配色", atEnd = true)
        checkNoProfiles()
        snapshot()
        checkAboutPage()
        back()
        gone("工具中心")
        tool("应用更新", "检查更新") {
            expect("正式版")
            expect("测试版")
            click("本版更新")
            expect("收起说明")
            click("收起说明")
            expect("本版更新")
            scrollTo("自动检查更新")
            click("自动检查更新")
            expect("每天在前台空闲时检查一次，不会自动下载或安装。")
            waitFor("开启自动检查") { store("app_updates").getBoolean("auto", false) }
            click("自动检查更新")
            expect("已关闭自动检查，仍可手动检查更新。")
            waitFor("关闭自动检查") { !store("app_updates").getBoolean("auto", true) }
        }
        tool("使用引导", "从头开始") { expect("无设备演示") }
        tool("问题反馈", "报告故障") { expect("故障描述") }
        tool("外观配色", "外观与主题色") {
            expect("跟随壁纸")
            check(BeichenThemeState.scheduleMode == HorizonThemeScheduleMode.WALLPAPER)
            click("锁定配色")
            expect("锁定主题色")
            check(BeichenThemeState.scheduleMode == HorizonThemeScheduleMode.LOCKED)
            click("跟随壁纸")
            gone("锁定主题色")
            check(prefs.themeScheduleMode == HorizonThemeScheduleMode.WALLPAPER.prefCode)
        }
    }

    @Test fun cameraPanels() = flow { main ->
        click("暗场")
        expect("暗场设置（PHD2 Dark Library）")
        expect("开始拍摄")
        check(!has("批量拍摄多档曝光"))
        click(context.getString(R.string.defect_menu))
        expect("冷热像素缺陷图")
        expect(context.getString(R.string.defect_wait))
        check(!has("分析暗场"))
        back()
        gone("冷热像素缺陷图")
        defectMapFlow(main)
        // 模拟支持 0.5–2 秒的 SDK 曝光范围，复用生产控件，不申请 USB 权限。
        lateinit var picker: DarkExposurePicker
        inst.runOnMainSync {
            picker = DarkExposurePicker(main, 1500, 500..2000)
            check(picker.plan() == listOf(1500))
            androidx.appcompat.app.AlertDialog.Builder(main)
                .setView(android.widget.ScrollView(main).apply { addView(picker.view) })
                .setNegativeButton("关闭", null).show()
        }
        click("批量拍摄多档曝光")
        expect("1.5 秒")
        expect("2 秒")
        check(!has("3 秒"))
        click("1 秒")
        inst.runOnMainSync { check(picker.plan() == listOf(500, 1500, 2000)) }
        click("批量拍摄多档曝光")
        inst.runOnMainSync { check(picker.plan() == listOf(1500)) }
        back()
        gone("批量拍摄多档曝光")
        step("模拟硬件范围内多选暗场，取消批量后恢复单档")
        click("降噪")
        expect("UVC 降噪与预览")
        expect("多帧平均")
        back()
        gone("UVC 降噪与预览")
        expect("@btnGuide")
        step("暗场与降噪设置可打开并退出")
    }

    private fun GuiDriver.defectMapFlow(main: MainActivity) {
        val dir = File(context.cacheDir, "gui-defect-${System.nanoTime()}")
        val previousDark = prefs.darkEnabled
        val previousMap = prefs.defectMapEnabled
        val darks = DarkFrameManager.Library(dir)
        val data = ByteArray(96 * 64) { 48 }
        data[123] = 255.toByte()
        data[3000] = 0
        val master = DarkFrameManager.MasterDark(96, 64, 2000, 10, 1, 20, data, 1L,
            darkSource = "gui-sensor", profile = "gui")
        fun open() = inst.runOnMainSync {
            DefectMapDialog(main, prefs, darks, DefectMapLibrary(dir),
                current = { master.key }, idle = { true }, refresh = {}).show()
        }
        try {
            check(darks.store(master))
            prefs.darkEnabled = true
            open()
            click("分析暗场")
            expect("保存并启用")
            waitFor("预览同时包含冷热像素") { hasTextStartingWith("预览 · 热像素 1（红） · 冷像素 1（蓝）") }
            check(DefectMapLibrary(dir).select(master.key) == null && prefs.darkEnabled)
            snapshot()
            click("保存并启用")
            gone("冷热像素缺陷图")
            check(prefs.defectMapEnabled && !prefs.darkEnabled)
            val stored = checkNotNull(DefectMapLibrary(dir).select(master.key.copy(exposureMs = 500)))
            check(stored.hot.single() == 123 && stored.cold.single() == 3000)
            open()
            waitFor("重新打开已保存的缺陷图") { hasTextStartingWith("已保存 · 热像素 1 · 冷像素 1") }
            click("删除缺陷图")
            expect(context.getString(R.string.defect_confirm_delete))
            click("删除缺陷图")
            gone("冷热像素缺陷图")
            waitFor("只删除当前缺陷图") { !prefs.defectMapEnabled && DefectMapLibrary(dir).select(master.key) == null }
            check(darks.prepare(master.key) != null)
            step("冷热像素预览、保存、跨曝光加载与独立删除均已验证")
        } finally {
            prefs.defectMapEnabled = previousMap
            prefs.darkEnabled = previousDark
            dir.deleteRecursively()
        }
    }

    private fun GuiDriver.changeInterval(from: Int, to: Int) {
        fun label(ms: Int) = "间隔 " + "%.1fs".format(ms / 1000.0)
        click(label(from))
        expect("取帧间隔（0.1–30 秒）")
        click("清空")
        click("0")
        click(".")
        click((to / 100).toString())
        click("确定")
        expect(label(to))
        check(prefs.exposureMs == to)
    }

    private fun GuiDriver.guideSettings() {
        click("导星")
        expect("星点侦测")
        expect("校准数据")
        expect("导星助手")
        click("导星设置")
        expect("导星参数设置")
    }

    private fun GuiDriver.displayOptions() {
        click("显示")
        expect("导星中锁定当前方向")
        scrollTo("误差散点图")
    }

    private fun GuiDriver.scatter(main: MainActivity, expected: Boolean) {
        waitFor("保存值及面板显示一致 · $expected") {
            var visible = false
            inst.runOnMainSync { visible = main.findViewById<View>(R.id.scatterPanel).visibility == View.VISIBLE }
            visible == expected && prefs.showScatter == expected
        }
    }

    // 拦截外部跳转，专用模拟器无需浏览器，也不会实际分享。
    private fun GuiDriver.checkLaunch(label: String, filter: IntentFilter) {
        scrollTo(label)
        val monitor = inst.addMonitor(filter, null, true)
        try {
            click(label)
            waitFor("$label 发起正确的跳转") { monitor.hits == 1 }
        } finally {
            inst.removeMonitor(monitor)
        }
    }

    private fun GuiDriver.checkLink(label: String, host: String, path: String) {
        checkLaunch(label, IntentFilter(Intent.ACTION_VIEW).apply {
            addDataScheme("https")
            addDataAuthority(host, null)
            addDataPath(path, android.os.PatternMatcher.PATTERN_LITERAL)
        })
    }

    private fun GuiDriver.checkNoProfiles() {
        check(!has("贡献者") && !has("核心开发者") && !has("tifisht") && !has("泡面不放辣就好了"))
    }

    private fun GuiDriver.checkFeedbackPage(version: String?) {
        // 先拦截所有跳转，再检查内容。入口误回退成直接打开 GitHub 时也不会打开浏览器。
        val launches = CopyOnWriteArrayList<Intent>()
        IntentStubberRegistry.load {
            launches.add(Intent(it))
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
        try {
            scrollTo("问题反馈")
            click("问题反馈")
            expect("报告故障")
            gone("关于")
            waitFor("设备统计初始化") { EquipmentUsage.status.value.ready }
            check(!EquipmentUsage.status.value.enabled && launches.isEmpty())
            val origin = context.getString(R.string.feedback_origin)
            val reportX = columnX("报告故障")
            fun report(key: String) = scrollTo(key, columnX = reportX)
            click("问题类型  ·  相机连接  ▾")
            click("拍摄")
            expect("问题类型  ·  拍摄  ▾")
            val description = "模拟器测试，点击拍摄后没有预览图。"
            ConnectionDiagnostics.ptp(ConnectionDiagnostics.CameraState.CAPTURE_FAILED,
                0x04b0, 0x0429, IllegalStateException("private-input"))
            report("故障描述")
            enterDialogValue(description)
            report("附上诊断日志")
            report("预览报告")
            click("预览报告")
            report("提交前预览")
            val manual = "OnStepGuider $version  ·  Android API ${Build.VERSION.SDK_INT}\n拍摄\n$description"
            report(manual)
            report("查看诊断日志")
            click("查看诊断日志")
            expect("收起日志")
            val log = checkNotNull(textStartingWith(BugReportLog.HEADER))
            check(log.contains("ptp_link state=CAPTURE_FAILED"))
            check(!log.contains("private-input") && !log.contains("vid=") && !log.contains("pid="))
            val preview = "$manual\n\n$log"
            click("收起日志")
            gone("收起日志")
            // 预览后的新事件不能悄悄加入已确认的快照。
            ConnectionDiagnostics.ptp(ConnectionDiagnostics.CameraState.SESSION_LOST)
            if (origin.isNotEmpty()) report("确认提交")
            report("分享报告")
            if (origin.isEmpty()) check(!has("确认提交"))
            check(launches.isEmpty())
            click("分享报告")
            waitFor("拦截报告分享") { launches.isNotEmpty() }
            val chooser = launches.single()
            check(chooser.action == Intent.ACTION_CHOOSER)
            @Suppress("DEPRECATION")
            val send = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            check(send.action == Intent.ACTION_SEND && send.type == "text/plain")
            check(send.getStringExtra(Intent.EXTRA_TEXT) == preview && !send.hasExtra(Intent.EXTRA_STREAM))
            report("继续编辑")
            click("继续编辑")
            report("问题类型  ·  拍摄  ▾")
            report(description)
            report("附上诊断日志")
            click("附上诊断日志")
            report("预览报告")
            click("预览报告")
            report("提交前预览")
            report(manual)
            check(!has("查看诊断日志"))
            report("继续编辑")
            click("继续编辑")
            report(description)
            step("统计关闭仍可预览诊断日志，分享冻结的预览，取消附带保留原文")

            scrollTo("设备使用统计")
            if (origin.isEmpty()) {
                scrollTo("此版本未配置接收服务，统计关闭。可以预览并自行分享报告。")
                check(!has("自动发送设备统计") && !has("同意并开启"))
            } else {
                scrollTo("接收方  $origin")
                val disabled = "默认关闭 · 查看收集说明"
                scrollTo(disabled)
                click("自动发送设备统计")
                scrollTo("同意并开启")
                check(!EquipmentUsage.status.value.enabled)
                click("取消")
                scrollTo(disabled)
                check(!has("同意并开启"))
            }
            scrollTo("GitHub 问题列表")
            click("GitHub 问题列表")
            waitFor("拦截 GitHub 问题列表") { launches.size == 2 }
            val issues = launches.last()
            check(issues.action == Intent.ACTION_VIEW &&
                issues.dataString == "https://github.com/OnStepGuider/OnStepGuider/issues")
            back()
            expect("关于")
            check(EquipmentUsage.status.value.let { !it.enabled && it.pending == 0 && it.devices.isEmpty() })
        } finally {
            IntentStubberRegistry.reset()
        }
    }

    private fun GuiDriver.checkAboutPage() {
        val beta = context.getString(R.string.update_channel) == "beta"
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val versionLabel = "OnStepGuider  ·  V$version  ·  " + if (beta) "测试版" else "正式版"
        // 两页复用同一个标题节点，Android 14+ 可能缓存切换前的文本。
        fun expectPage(about: Boolean) {
            waitFor(if (about) "进入关于页" else "返回工具中心") {
                if (Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache()
                if (about) has("关于") && has(versionLabel) && !has("工具中心")
                else has("工具中心") && has("关于") && !has(versionLabel)
            }
        }
        click("关于")
        expectPage(true)
        expect(context.getString(R.string.app_name))
        expect("■ STOP")
        expect("核心开发者")
        checkLink("泡面不放辣就好了", "space.bilibili.com", "/277748832")
        expect("哔哩哔哩")
        checkLink("tifisht", "github.com", "/tifisht")
        expect("GitHub")
        checkLink("项目主页", "github.com", "/OnStepGuider/OnStepGuider")
        checkFeedbackPage(version)
        expectPage(true)
        checkLaunch("分享应用", IntentFilter(Intent.ACTION_CHOOSER))
        scrollTo("DIY谐波赤道仪的交流群群友")
        expect("致谢")
        scrollTo("0426 · 实测图谱 1200KPF、尼康 D5100 和佳能 EOS R10")
        scrollTo("╄→遺莣Dê · 实测富士 X-T3 并反馈手动对焦问题")
        scrollTo("tifisht · 实测索尼 A7M4")
        scrollTo("泡面不放辣就好了 · 实测尼康 D610")
        click("返回")
        expectPage(false)
        checkNoProfiles()
        click("关于")
        expectPage(true)
        back()
        expectPage(false)
    }

    @Test fun saveSettings() = flow { main ->
        changeInterval(300, 400)
        scatter(main, true)
        guideSettings()
        expect("导星镜焦距")
        click("算法")
        expect("实时步进微调")
        click("丢星")
        expect("丢星保护与质量突变")
        click("选星")
        expect("饱和阈值")
        click("自动")
        expect("饱和阈值（2–100%，0 自动）")
        click("8")
        click("8")
        click("确定")
        expect("选星 · 亮度上限应为 1–99%，且低于饱和阈值")
        click("恢复默认")
        expect("自动")
        scrollTo("星点顶部削平检测")
        click("星点顶部削平检测")
        displayOptions()
        click("误差散点图")
        scrollTo("PHD2 兼容服务器", atEnd = true)
        checkNoProfiles()
        click("取消")
        gone("导星参数设置")
        scatter(main, true)
        check(prefs.starSaturation == StarSaturation())
        guideSettings()
        click("选星")
        click("自动")
        click("9")
        click("5")
        click("确定")
        click("90")
        click("清空")
        click("8")
        click("5")
        click("确定")
        scrollTo("星点顶部削平检测")
        click("星点顶部削平检测")
        displayOptions()
        click("误差散点图")
        click("保存并应用")
        gone("导星参数设置")
        scatter(main, false)
        check(prefs.starSaturation == StarSaturation(95, 85, false))
        check(store("guider_prefs").edit().commit())
        step("取帧间隔 400 ms，取消保留旧值，保存隐藏散点图")
    }

    @Test fun reopenSettings() = flow { main ->
        scatter(main, false)
        check(prefs.starSaturation == StarSaturation(95, 85, false))
        check(prefs.exposureMs == 400)
        changeInterval(400, 300)
        guideSettings()
        click("选星")
        expect("95")
        expect("85")
        click("恢复默认")
        expect("自动")
        expect("90")
        snapshot()
        displayOptions()
        click("误差散点图")
        click("保存并应用")
        gone("导星参数设置")
        scatter(main, true)
        check(prefs.starSaturation == StarSaturation())
        step("冷启动读回设置，重新显示散点图")
    }

    private fun GuiDriver.trace(main: MainActivity): Bitmap {
        lateinit var bitmap: Bitmap
        inst.runOnMainSync {
            val view = main.findViewById<View>(R.id.traceView)
            check(view.isShown && view.width > 0 && view.height > 0)
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
        }
        return bitmap
    }

    @Test fun developer() = flow {
        check(!prefs.developerMode && FrameHub.recorder == null)
        click("@tvBrandName")
        expect("检查更新")
        back()
        gone("检查更新")
        repeat(10) { click("@tvBrandName") }
        waitFor("十连点启用开发者模式") { prefs.developerMode }
        // 用缓存文件代替系统文件选择器，仍由应用执行结果回调、压缩与写入。
        val archive = File(context.cacheDir, "ci-diagnostics.zip")
        archive.delete()
        val filter = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addDataType("application/zip")
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        val monitor = inst.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK,
            Intent().setData(Uri.fromFile(archive))), true)
        try {
            tool("开发者工具", "现场记录") {
                check(FrameHub.recorder == null)
                click("开始记录")
                expect("标记问题")
                click("标记问题")
                click("设备状态")
                expect("相机与帧率")
            }
            check(FrameHub.recorder != null)
            click("@btnGuide")
            click("无设备演示")
            waitFor("演示出帧") { DemoHarness.running && FrameHub.isCameraFresh() }
            check(FrameHub.recorder?.snapshot()?.isEmpty() == true)
            tool("开发者工具", "现场记录") {
                scrollTo("连抓 5 帧")
                click("连抓 5 帧")
                waitFor("抓取 5 帧模拟星场") { FrameHub.recorder?.snapshot()?.size == 5 }
            }
            click("自动选星")
            waitFor("选中主星") { Core.engine?.lockPosition() != null }
            tool("开发者工具", "现场记录") {
                click("选星分析")
                expect("导星测量")
                waitFor("选中星与本次决策对应") { hasTextStartingWith("已选中  ·") }
                SystemClock.sleep(2100) // 自动选星 Toast 消失后保存报告截图
                snapshot()
                click("现场记录")
                click("停止记录")
                expect("导出 ZIP")
                check(FrameHub.recorder == null)
                click("导出 ZIP")
                waitFor("导出事件和图像") {
                    runCatching { ZipFile(archive).use { it.size() == 7 } }.getOrDefault(false)
                }
                ZipFile(archive).use { zip ->
                    val rows = zip.getInputStream(zip.getEntry("timeline.tsv")).bufferedReader().readLines()
                    for (event in listOf("start", "settings", "health", "marker", "selection", "candidate", "stop")) {
                        check(rows.any { it.split('\t').getOrNull(3) == event }) { "缺少 $event" }
                    }
                    check(rows.any { "reason=selected" in it })
                    check(zip.entries().asSequence().count { it.name.endsWith(".ogf") } == 5)
                }
                step("诊断包包含星点决策与 5 帧图像")
            }
            repeat(10) { click("@tvBrandName") }
            waitFor("关闭并释放记录") { !prefs.developerMode }
            click("@btnTools")
            expect("工具中心")
            check(!has("开发者工具"))
        } finally {
            inst.removeMonitor(monitor)
            prefs.demoMode = false
            prefs.developerMode = false
            check(store("guider_prefs").edit().commit())
        }
    }

    @Test fun backgroundGuide() {
        val soak = InstrumentationRegistry.getArguments().getString("uvcSoak") == "1"
        syntheticUvc(soak) { main -> verifyBackgroundGuide(main, soak) }
    }

    @Test fun observationBoard() = syntheticUvc(soak = false) { main ->
        verifyBackgroundGuide(main, soak = false, observing = true)
    }

    @Test fun uvcSampling() = syntheticUvc(soak = false) { main -> verifyUvcSampling(main) }

    @Test fun uvcMain() = syntheticUvc(soak = false) { main -> verifyUvcMain(main) }

    private fun syntheticUvc(soak: Boolean, verify: GuiDriver.(MainActivity) -> Unit) {
        check(session.getBoolean("backedUp", false))
        check(context.getSystemService(UsbManager::class.java)?.deviceList.isNullOrEmpty()) {
            "UVC 回归只允许无 USB 直通设备的专用模拟器"
        }
        // 独立进程之间仍共享偏好。尤其不能让合成校准和关闭输出的设置流入下一条演示测试。
        val active = store("guider_prefs")
        val saved = store("ci_before_background_guide")
        copy(active, saved)
        try {
            prefs.apply {
                demoMode = false
                guideOutput = false
                exposureMs = 300
                cameraSourceMode = CameraSourceMode.UVC.id
                camWidth = if (soak) 1920 else 640
                camHeight = if (soak) 1080 else 480
                autoLoadCalibration = true
                calibrationRecord = calibrationFingerprint() + ",0.002,0,0,0.002,750,25,25,25,0,10,10,0,0,1"
            }
            // 急停键在平板竖屏和普通横屏共有，工具中心在竖屏移到了底栏。
            flow(marker = "@btnPadStop", block = verify)
        } finally {
            copy(saved, active)
            check(saved.edit().clear().commit())
        }
    }

    @Test fun guide() = flow { main ->
        val engine = checkNotNull(Core.engine)
        check(!engine.calibrated && !Core.client.connected && !prefs.demoMode)
        click("@btnGuide")
        click("无设备演示")
        expect("演示模式")
        waitFor("模拟星场送入导星引擎") {
            DemoHarness.running && Core.client.demoMode && FrameHub.isCameraFresh()
        }
        check(!Core.client.connected && Core.client.demoMode)
        click("自动选星")
        waitFor("选中有效主星") {
            engine.lockPosition()?.let { it[0] in 0.0..639.0 && it[1] in 0.0..479.0 } == true
        }
        val pulses = AtomicInteger()
        val previous = Core.client.onIo
        Core.client.onIo = { line ->
            if (line.contains(":MG")) pulses.incrementAndGet()
            previous?.invoke(line)
        }
        try {
            expect("开始导星")
            check(Core.client.demoMode && DemoHarness.running && !Core.client.connected)
            val empty = trace(main)
            click("@btnGuide")
            waitFor("开始校准") { engine.state == GuideState.CALIBRATING }
            expect("校准中")
            step("等待模拟赤道仪完成两轴校准")
            waitFor("进入导星状态", 180_000) {
                check(engine.state != GuideState.ERROR && engine.state != GuideState.IDLE) { engine.calibStatus }
                engine.state == GuideState.GUIDING
            }
            val cal = checkNotNull(engine.calibInfo)
            check(engine.calibrated && cal.lenWpx > 0 && cal.lenNpx > 0 && pulses.get() > 0)
            step("校准完成 · 西向 ${cal.wSteps} 步，北向 ${cal.nSteps} 步，脉冲 ${pulses.get()} 次")
            expect("停止导星")
            val start = pulses.get()
            val samples = mutableSetOf<Long>()
            waitFor("至少 3 个有效导星采样和实际修正脉冲", 45_000) {
                check(Core.client.demoMode && !Core.client.connected)
                engine.monitor?.takeIf { !it.lost && it.starsUsed > 0 && it.primarySnr > 0 }?.let { samples.add(it.frameSeq) }
                engine.state == GuideState.GUIDING && samples.size >= 3 && pulses.get() > start &&
                    engine.lastRmsArcsec.isFinite()
            }
            waitFor("曲线区域已更新 RMS") {
                var ready = false
                inst.runOnMainSync {
                    val text = main.findViewById<TextView>(R.id.tvRms).text
                    ready = text.startsWith("RMS ") && text.any { it.isDigit() }
                }
                ready
            }
            val live = trace(main)
            waitFor("主星峰值与满量程百分比") {
                var shown = false
                inst.runOnMainSync {
                    val line = main.findViewById<TextView>(R.id.tvStarLine).text.toString()
                    shown = "峰值" in line && "%" in line
                }
                shown && engine.monitor?.primaryPeak?.percent?.let { it in 0.0..100.0 } == true
            }
            check(!empty.sameAs(live)) { "有导星采样但曲线没有改变" }
            empty.recycle()
            live.recycle()
            snapshot()
            step("收到 ${samples.size} 个采样，修正脉冲 ${pulses.get() - start} 次，RMS ${engine.lastRmsArcsec}")
            tool("应用更新", "检查更新") {
                click("检查更新")
                expect("观测任务进行中，请在导星、拍摄或转动结束后重试。")
                click("测试版")
                waitFor("记住测试版渠道") { store("app_updates").getString("channel", "") == "beta" }
                click("正式版")
                waitFor("切回正式版渠道") { store("app_updates").getString("channel", "") == "stable" }
                check(engine.state == GuideState.GUIDING)
                step("导星时阻止更新，切换渠道不影响导星")
            }
            check(Core.client.demoMode && DemoHarness.running && !Core.client.connected)
            val beforeDither = checkNotNull(engine.lockPosition()).clone()
            val plan = engine.capturePlan(DitherOptions(enabled = true, every = 1, amount = 1.5,
                pixels = 2.5, seconds = 1, timeout = 30), total = 2)
            kotlinx.coroutines.runBlocking { plan.beforeNext(1) }
            check(engine.state == GuideState.GUIDING && !engine.settling.active)
            check(!beforeDither.contentEquals(engine.lockPosition()))
            step("模拟导星锁点已移动，连续稳定后放行下一张")
            click("@btnGuide")
            waitFor("停止导星") { engine.state == GuideState.IDLE }
            expect("开始导星")
            val stopped = pulses.get()
            val seq = FrameHub.latest?.seq
            SystemClock.sleep(2_000)
            check(stopped == pulses.get() && engine.state == GuideState.IDLE && FrameHub.latest?.seq != seq)
            step("停止后星场继续出帧，2 秒内无新导星脉冲")
        } finally {
            Core.client.onIo = previous
        }
    }
}

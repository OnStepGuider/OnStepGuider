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
import com.beichen.guider.ui.theme.BeichenTheme
import kotlinx.coroutines.awaitCancellation
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.R
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.demo.DemoHarness
import com.beichen.guider.guide.GuideState
import com.beichen.guider.guide.StarSaturation
import com.beichen.guider.ui.Core
import com.beichen.guider.ui.MainActivity
import com.beichen.guider.util.Prefs
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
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

    private val files = listOf("guider_prefs", "sky_site", "app_updates")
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
            tributeSplashShown = true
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

    private fun flow(block: GuiDriver.(MainActivity) -> Unit) {
        check(session.getBoolean("backedUp", false))
        try {
            driver.block(driver.launch())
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

    @Test fun mount() = flow { main ->
        page(main, R.id.mainBody)
        click("@tvLinkStatus")
        expect("连接赤道仪")
        click("连接帮助")
        expect("连接指引")
        back()
        gone("连接指引")
        back()
        expect("@btnGuide")
        click("赤道仪")
        page(main, R.id.pageMountHost)
        expect("连接配置")
        click("指令日志")
        expect("暂无指令记录")
        click("关闭")
        gone("暂无指令记录")
        click("赤道仪高级设置（站点/限位/停放与零位/调焦与旋转）")
        expect("赤道仪高级设置")
        expect("站点与时间")
        click("限位")
        expect("子午线中天翻转")
        click("停放/零位")
        expect("机械零位 (Home)")
        click("调焦/旋转")
        expect("电动调焦器")
        click("关闭")
        gone("赤道仪高级设置")
        expect("连接配置")
        back()
        page(main, R.id.mainBody)
        step("连接帮助、赤道仪、指令日志及高级设置返回成功")
    }

    // Only the USB source is synthetic. Exercise the actual chooser, preview, stop and FITS storage.
    @Test fun astroMain() = flow { main ->
        page(main, R.id.mainBody)
        val choosing = mutableStateOf(true)
        val caps = AstroCameraCapabilities(AstroVendor.TOUPTEK, "Test CMOS", 64, 48, 3.75, false,
            1000, 30_000_000, 0, 300, sensorBitDepth = 14, supportsWide = true)
        val camera = MainAstroSession(1, caps.modelName) { _, _, params, preview, started, received ->
            started(caps, params)
            val wide = params.depthMode.requestWide(true, caps.supportsWide, 64L * 48, params.exposureUs)
            val format = toupFormat(wide, true, intArrayOf(3, 14, 0), 1)
            val pixels = ByteArray(64 * 48 * (if (wide) 2 else 1))
            for (i in 42 until 64 * 48 step 239) {
                if (wide) {
                    pixels[i * 2] = -1
                    pixels[i * 2 + 1] = 63
                } else pixels[i] = 127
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
        click("8 位")
        waitFor("切换到 8 位采集") { camera.settings.depthMode == DepthMode.LOW }
        click("实时预览")
        expect("主相机预览")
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
            val fits = resolver.openInputStream(uri)!!.use { it.readBytes() }
            val index = 2880 + 2 * 42
            check(fits.size == 11520 && fits[index] == 0xbf.toByte() && fits[index + 1] == 0xff.toByte())
            val cards = String(fits, 0, 2880, Charsets.US_ASCII).chunked(80)
            check(cards.single { it.startsWith("SRCBITS ") }.substring(10).trim() == "14")
        } finally {
            resolver.delete(uri, null, null)
        }
        scrollTo("重新选择用途")
        click("重新选择用途")
        expect("作为导星相机")
        expect("暂不连接")
    }

    @Test fun dslr() = flow { main ->
        click("主相机")
        page(main, R.id.pageDslrHost)
        click("定时")
        expect("定时触发拍摄")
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
        expect("星座连线")
        back()
        gone("星座连线")
        click("关闭星图")
        page(main, R.id.mainBody)
        expect("@btnGuide")
        step("星图搜索、显示设置及返回成功")
    }

    private fun GuiDriver.tool(label: String, marker: String, inspect: GuiDriver.() -> Unit = {}) {
        click("@btnTools")
        expect("工具中心")
        scrollTo(label)
        click(label)
        gone("工具中心")
        expect(marker, 20_000)
        step("已进入 $label")
        inspect()
        back()
        gone(marker)
        expect("@btnGuide")
    }

    @Test fun preparationTools() = flow {
        tool("三点极轴", "三点极轴对准")
        tool("相机来源", "相机来源与识别")
        tool("设备档案", "新建设备")
    }

    @Test fun guidingTools() = flow {
        tool("星点侦测", "星点侦测")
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
        tool("使用引导", "使用引导 · 首次导星")
        tool("观测仿真", "单帧") {
            val settings = if (has("设置")) "设置" else "环境与设备"
            click(settings)
            expect("应用并重置")
            back()
            gone("应用并重置")
        }
        tool("外观配色", "外观与主题色")
    }

    @Test fun cameraPanels() = flow {
        click("暗场")
        expect("暗场设置（PHD2 Dark Library）")
        expect("开始拍摄")
        back()
        gone("暗场设置（PHD2 Dark Library）")
        click("降噪")
        expect("UVC 降噪与预览")
        expect("多帧平均")
        back()
        gone("UVC 降噪与预览")
        expect("@btnGuide")
        step("暗场与降噪设置可打开并退出")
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

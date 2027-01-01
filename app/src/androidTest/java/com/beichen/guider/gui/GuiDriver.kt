package com.beichen.guider.gui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.ui.MainActivity
import java.io.File

/** Operates the same accessibility tree for Compose, Views and dialogs, without fixed coordinates. */
internal class GuiDriver {
    val inst: Instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = inst.targetContext
    private val ui = inst.uiAutomation
    private lateinit var main: MainActivity
    private var lastStep = "启动"
    private val screenshot = File(context.cacheDir, "ci-gui-screen.png")

    init {
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        screenshot.delete()
    }

    fun step(message: String) {
        lastStep = message
        Log.i("OnStepGuiTest", message)
        inst.sendStatus(2, Bundle().apply { putString("gui", message) })
    }

    fun launch(marker: String = "@btnTools", fromLauncher: Boolean = false): MainActivity {
        step(if (fromLauncher) "从桌面启动观测首页" else "启动导星主页")
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (fromLauncher) {
            intent.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            // 首页覆盖原生工作区，按读屏实际可访问的层级找控件，排除首页下方同名的标签。
            ui.serviceInfo = ui.serviceInfo.apply {
                flags = flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()
            }
        }
        // startActivitySync 会等主线程空闲，持续重绘的 5 秒开屏可能已结束。
        // 桌面入口在 Activity 启动后立即查找控件，不等待动画结束。
        val activity = if (fromLauncher) {
            val monitor = inst.addMonitor(MainActivity::class.java.name, null, false)
            try {
                context.startActivity(intent)
                monitor.waitForActivityWithTimeout(20_000) as? MainActivity
                    ?: error("桌面启动未进入 MainActivity")
            } finally {
                inst.removeMonitor(monitor)
            }
        } else inst.startActivitySync(intent) as MainActivity
        main = activity
        expect(marker, 20_000)
        return activity
    }

    // 原生对话框退出时，读屏可能比输入焦点先回到主窗口。此时再发返回键会落到旧窗口。
    fun awaitMainFocus() = waitFor("主窗口重新接收按键") {
        var focused = false
        inst.runOnMainSync { focused = main.hasWindowFocus() }
        focused
    }

    fun waitFor(what: String, timeout: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (condition()) return
            SystemClock.sleep(150)
            // Compose 原地复用节点时（如「本版更新」切换到「收起说明」），重试要读取新文本。
            if (Build.VERSION.SDK_INT >= 34) ui.clearCache()
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("$lastStep · 等待超时 $what")
    }

    private fun root() = ui.rootInActiveWindow?.takeIf { it.packageName == context.packageName }

    private fun AccessibilityNodeInfo.search(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (isVisibleToUser && test(this)) return this
        for (i in 0 until childCount) {
            getChild(i)?.search(test)?.let { return it }
        }
        return null
    }

    // @id is for native views. Text and content descriptions also work for Compose.
    private fun find(key: String): AccessibilityNodeInfo? = root()?.search { node ->
        if (key.startsWith("@")) node.viewIdResourceName == context.packageName + ":id/" + key.drop(1)
        else node.text?.toString() == key || node.contentDescription?.toString() == key
    }

    fun has(key: String) = find(key) != null

    /** Compose 将 selected 映射为 Tab 的选中或可展开菜单按钮的勾选状态。两者都要读到真实标志。 */
    @Suppress("DEPRECATION")
    fun expectSelectedTab(label: String) = waitFor("导航栏选中 $label") {
        var node = find(label)
        while (node != null) {
            if (node.isSelected) return@waitFor true
            if (label == "导星" && node.isCheckable && node.isChecked &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label == "展开导星菜单" }) {
                return@waitFor true
            }
            node = node.parent
        }
        false
    }

    fun expectReadOnly(key: String) {
        expect(key)
        var node: AccessibilityNodeInfo? = checkNotNull(find(key))
        while (node != null) {
            check(!node.isClickable) { "$key 不应有点击操作" }
            node = node.parent
        }
    }

    fun textStartingWith(prefix: String) = root()?.search {
        it.text?.startsWith(prefix) == true
    }?.text?.toString()

    fun hasTextStartingWith(prefix: String) = textStartingWith(prefix) != null

    fun expect(key: String, timeout: Long = 10_000) = waitFor("出现 $key", timeout) { has(key) }
    fun gone(key: String) = waitFor("关闭 $key") { root() != null && !has(key) }

    fun click(key: String) {
        step("点击 $key")
        waitFor("可点击 $key") {
            var node = find(key)
            while (node != null && !node.isClickable) node = node.parent
            node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    /** 直接点中当前选中的标签，覆盖图标的触摸命中和下拉菜单手势。 */
    fun tapSelectedTab(key: String) {
        step("触摸选中的 $key 标签")
        expectSelectedTab(key)
        tapBounds(Rect().also(checkNotNull(find(key))::getBoundsInScreen))
    }

    /** 启动独立任务时使用真实触摸。无障碍 ACTION_CLICK 的异步聚焦可能把旧任务重新推到前台。 */
    fun tapLauncher(key: String) {
        step("触摸 $key")
        awaitMainFocus()
        expect(key)
        tapBounds(Rect().also(checkNotNull(find(key))::getBoundsInScreen))
    }

    /** 长按与取消要走真实触摸，不能用无障碍的单击替代。 */
    fun holdButton(key: String, cancel: Boolean = false, whileDown: () -> Unit) {
        step("按住 $key")
        expect(key)
        val bounds = Rect().also(checkNotNull(find(key))::getBoundsInScreen)
        check(!bounds.isEmpty)
        val start = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(ui.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN)
        try { whileDown() } finally { send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP) }
    }

    fun tapBounds(bounds: Rect) {
        check(!bounds.isEmpty)
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(ui.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

    /** 按工作区宽高比例注入触摸。采样移动期间的实际位移，避免只验证松手后的跳页。 */
    fun dragWorkspace(
        main: MainActivity, x: Float, y: Float = .29f, dx: Float = 0f, dy: Float = .35f,
        cancel: Boolean = false, secondFingerAt: Int? = null, beforeRelease: (() -> Unit)? = null,
    ): List<Float> {
        step("工作区拖动 ($x, $y) → ($dx, $dy)，取消=$cancel")
        val workspace = main.findViewById<View>(com.beichen.guider.R.id.root)
        val bounds = Rect()
        inst.runOnMainSync { check(workspace.getGlobalVisibleRect(bounds)) }
        val offsets = mutableListOf<Float>()
        val start = SystemClock.uptimeMillis()
        var count = 1
        fun send(action: Int, fraction: Float) {
            val pointers = Array(count) { i ->
                MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = Array(count) { i ->
                MotionEvent.PointerCoords().also {
                    it.x = bounds.left + (x + dx * fraction + i * .12f) * bounds.width()
                    it.y = bounds.top + (y + dy * fraction) * bounds.height()
                    it.pressure = 1f
                }
            }
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count, pointers, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { inst.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        for (i in 1..12) {
            SystemClock.sleep(16)
            if (i == secondFingerAt) {
                count = 2
                send(MotionEvent.ACTION_POINTER_DOWN or second, (i - 1) / 12f)
            }
            send(MotionEvent.ACTION_MOVE, i / 12f)
            if (i % 4 == 0) inst.runOnMainSync { offsets += workspace.translationY / workspace.height }
        }
        if (count == 2) {
            send(MotionEvent.ACTION_POINTER_UP or second, 1f)
            count = 1
        }
        beforeRelease?.invoke()
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 1f)
        return offsets
    }

    /** 用于只有一个输入框的弹窗或页面，不调起系统键盘或读取剪贴板。 */
    fun enterDialogValue(value: String) {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        waitFor("填写输入框") {
            val input = root()?.search { it.isEditable && it.isEnabled }
            input?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
        }
        expect(value)
    }

    /** 双栏页面分别滚动，按栏内可见标题定位，标题滚出视野后仍可复用。 */
    fun columnX(title: String): Int {
        expect(title)
        return Rect().also(checkNotNull(find(title))::getBoundsInScreen).centerX()
    }

    fun scrollTo(key: String, atEnd: Boolean = false, columnX: Int? = null) {
        // Compose's page scroll can skip a whole row behind the bottom fade on short displays.
        // Drag part of the visible panel, ending slowly to avoid a fling.
        var forward = true
        repeat(12) {
            if (Build.VERSION.SDK_INT >= 34) ui.clearCache()
            if (!atEnd && has(key)) return
            val panel = root()?.search { node ->
                node.isScrollable && (columnX == null ||
                    Rect().also(node::getBoundsInScreen).let { columnX in it.left until it.right })
            }
            if (panel == null) {
                if (atEnd && has(key)) return
                SystemClock.sleep(160)
                return@repeat
            }
            val actions = panel.actionList
            if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD !in actions) {
                if (atEnd && has(key)) return
                forward = false
            }
            if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD !in actions) forward = true
            step("滚动查找 $key · " + if (forward) "向下" else "向上")
            val bounds = Rect().also(panel::getBoundsInScreen)
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int, fraction: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    bounds.exactCenterX(), bounds.top + bounds.height() * fraction, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { inst.sendPointerSync(event) } finally { event.recycle() }
            }
            val from = if (forward) .72f else .28f
            val delta = if (forward) -.4f else .4f
            touch(MotionEvent.ACTION_DOWN, from)
            for (i in 1..16) {
                SystemClock.sleep(16)
                val remaining = 1 - i / 16f
                touch(MotionEvent.ACTION_MOVE, from + delta * (1 - remaining * remaining))
            }
            touch(MotionEvent.ACTION_UP, from + delta)
            SystemClock.sleep(300)
        }
        expect(key)
    }

    fun back() {
        step("返回")
        check(root() != null && ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    fun snapshot() {
        if (root() == null) return
        runCatching {
            val bitmap = ui.takeScreenshot() ?: return@runCatching
            try {
                screenshot.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun evidence() {
        val screen = root() ?: return
        snapshot()
        val visible = mutableListOf<String>()
        screen.search {
            val value = it.text ?: it.contentDescription ?: it.viewIdResourceName
            if (value != null && visible.size < 60) visible.add(value.toString().take(38))
            false
        }
        step("失败时可见控件 " + visible.joinToString(" | "))
    }
}

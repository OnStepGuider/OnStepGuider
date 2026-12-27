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
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.ui.MainActivity
import java.io.File

/** Operates the same accessibility tree for Compose, Views and dialogs, without fixed coordinates. */
internal class GuiDriver {
    val inst: Instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = inst.targetContext
    private val ui = inst.uiAutomation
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

    fun launch(marker: String = "@btnTools"): MainActivity {
        step("启动导星主页")
        val activity = inst.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ) as MainActivity
        expect(marker, 20_000)
        return activity
    }

    fun waitFor(what: String, timeout: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (condition()) return
            SystemClock.sleep(150)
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

    fun hasTextStartingWith(prefix: String) = root()?.search {
        it.text?.startsWith(prefix) == true
    } != null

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

    /** 用于只有一个输入框的弹窗，不调起系统键盘或读取剪贴板。 */
    fun enterDialogValue(value: String) {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        waitFor("填写弹窗输入框") {
            val input = root()?.search { it.isEditable && it.isEnabled }
            input?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
        }
        expect(value)
    }

    fun scrollTo(key: String, atEnd: Boolean = false) {
        // Compose's page scroll can skip a whole row behind the bottom fade on short displays.
        // Drag part of the visible panel, ending slowly to avoid a fling.
        var forward = true
        repeat(12) {
            if (Build.VERSION.SDK_INT >= 34) ui.clearCache()
            if (!atEnd && has(key)) return
            val panel = root()?.search { it.isScrollable }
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

package com.beichen.guider.ui

import android.content.ContextWrapper
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.EditText
import android.text.InputType
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import com.beichen.guider.R
import kotlin.math.roundToInt

internal fun AlertDialog.Builder.showWithMountStop() = create().showWithMountStop()

/** 传统参数窗与 Compose 对话框一样，不能让弹窗遮住唯一的停止入口。 */
internal fun AlertDialog.showWithMountStop(): AlertDialog {
    show()
    var host = context
    while (host is ContextWrapper && host !is MainActivity) host = host.baseContext
    val console = host as? MainActivity ?: return this
    val frame = findViewById<android.view.View>(android.R.id.content) as? FrameLayout ?: return this
    val body = frame.getChildAt(0) ?: return this
    // 横屏系统数字键盘可能占满整个窗口。数字输入统一交给带 STOP 的应用内键盘。
    for (field in frame.descendants.filterIsInstance<EditText>()) {
        if (field.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_NUMBER) continue
        val parent = field.parent as? ViewGroup ?: continue
        val label = (parent.getChildAt(parent.indexOfChild(field) - 1) as? TextView)?.text?.toString()
        field.showSoftInputOnFocus = false
        field.setOnClickListener {
            console.showNumberPad(ConsoleNumber(
                label ?: "输入数值", field.text.toString(),
                field.inputType and InputType.TYPE_NUMBER_FLAG_SIGNED != 0,
                field.inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0,
            ) { value -> if (field.isAttachedToWindow) field.setText(value) })
        }
    }
    val params = body.layoutParams as? ViewGroup.MarginLayoutParams ?: return this
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).roundToInt()
    params.topMargin += dp(44)
    body.layoutParams = params
    frame.addView(TextView(context).apply {
        text = "■ STOP"
        setTextColor(context.getColor(R.color.danger))
        setBackgroundResource(R.drawable.bg_stop_pill)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        textSize = 12f
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { console.stopMount() }
    }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40), Gravity.TOP or Gravity.END))
    return this
}

internal data class ConsoleNumber(
    val title: String,
    val initial: String,
    val signed: Boolean,
    val decimal: Boolean,
    val save: (String) -> Unit,
)

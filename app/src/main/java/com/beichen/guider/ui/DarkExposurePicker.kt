package com.beichen.guider.ui

import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import com.beichen.guider.R
import com.beichen.guider.guide.DarkExposurePlan
import com.beichen.guider.guide.GuideExposureOptions

/** 只在能设置真实曝光的导星相机上显示。默认仍按当前曝光采一档。 */
internal class DarkExposurePicker(
    private val host: MainActivity,
    private val currentMs: Int,
    private val limits: IntRange,
) {
    val view = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private val choices = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private val batch = CheckBox(host)
    private val selected = linkedSetOf<Int>()
    private val options = sortedSetOf<Int>()
    private val note = TextView(host).apply {
        textSize = 12f
        setTextColor(host.getColor(R.color.text_secondary))
    }

    init {
        for (ms in listOf(currentMs, 500, 1000, 2000, 3000, 5000)) {
            if (ms in limits && options.none { kotlin.math.abs(it - ms) <= 1 }) options.add(ms)
        }
        selected.addAll(options)
        batch.setText(R.string.dark_batch)
        batch.setTextColor(host.getColor(R.color.text_primary))
        batch.setOnCheckedChangeListener { _, checked ->
            choices.visibility = if (checked) View.VISIBLE else View.GONE
        }
        view.addView(batch)
        view.addView(choices)
        choices.visibility = View.GONE
        redraw()
    }

    fun plan(): List<Int> = DarkExposurePlan.validate(if (batch.isChecked) selected.toList() else listOf(currentMs), limits)

    private fun redraw() {
        choices.removeAllViews()
        for (row in options.chunked(3)) {
            val line = LinearLayout(host)
            for (ms in row) {
                line.addView(CheckBox(host).apply {
                    text = host.getString(R.string.dark_exposure_seconds, GuideExposureOptions.secondsText(ms))
                    setTextColor(host.getColor(R.color.text_primary))
                    textSize = 13f
                    isChecked = ms in selected
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(ms) else selected.remove(ms)
                    }
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            choices.addView(line)
        }
        choices.addView(TextView(host).apply {
            setText(R.string.dark_add)
            textSize = 14f
            setTextColor(host.getColor(R.color.accent))
            minimumHeight = (44 * resources.displayMetrics.density).toInt()
            gravity = android.view.Gravity.CENTER_VERTICAL
            setOnClickListener {
                host.showNumberPad(ConsoleNumber("曝光（秒，最多三位小数）", "", false, true) { raw ->
                    if (!view.isAttachedToWindow) return@ConsoleNumber
                    try {
                        val ms = DarkExposurePlan.parseSeconds(raw, limits).single()
                        DarkExposurePlan.validate((selected + ms).toList(), limits)
                        options.add(ms)
                        selected.add(ms)
                        redraw()
                    } catch (e: IllegalArgumentException) {
                        note.text = e.message
                    }
                })
            }
        })
        note.setText(R.string.dark_batch_hint)
        choices.addView(note)
    }
}

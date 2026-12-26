package com.beichen.guider.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.R
import com.beichen.guider.camera.DarkSource
import com.beichen.guider.guide.DarkFrameManager
import com.beichen.guider.guide.DarkFrameManager.Key
import com.beichen.guider.guide.DefectMap
import com.beichen.guider.guide.DefectMapBuilder
import com.beichen.guider.guide.DefectMapLibrary
import com.beichen.guider.guide.GuideExposureOptions
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 从已合成的暗场建图。分析期间只显示候选图，用户确认后才替换原图。 */
internal class DefectMapDialog(
    private val host: MainActivity,
    private val prefs: Prefs,
    private val darks: DarkFrameManager.Library,
    private val maps: DefectMapLibrary,
    private val current: () -> Key?,
    private val idle: () -> Boolean,
    private val refresh: () -> Unit,
) {
    private val key = current()?.takeIf { it.darkSource.isNotBlank() }
    private var saved: DefectMap? = null
    private var preview: DefectMap? = null
    private var job: Job? = null
    private lateinit var dialog: AlertDialog
    private val action get() = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    private val remove get() = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
    private val close get() = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
    private fun dp(n: Int) = (n * host.resources.displayMetrics.density).toInt()
    private val body = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(8))
    }
    private val scroll = ScrollView(host).apply { addView(body) }
    private fun line(text: Int, color: Int = R.color.text_secondary) = TextView(host).apply {
        setText(text)
        textSize = 13f
        setTextColor(host.getColor(color))
        setPadding(0, dp(4), 0, dp(4))
        body.addView(this)
    }
    private val status = line(R.string.defect_read, R.color.text_primary)
    private val plot = object : View(host) {
        val paint = Paint().apply { strokeWidth = dp(3).toFloat() }
        override fun onDraw(canvas: Canvas) {
            val map = preview ?: saved ?: return
            val w = map.key.width
            val h = map.key.height
            val scale = minOf((width - 4f) / w, (height - 4f) / h)
            val left = (width - w * scale) / 2f
            val top = (height - h * scale) / 2f
            canvas.translate(left, top)
            paint.color = Color.BLACK
            canvas.drawRect(0f, 0f, w * scale, h * scale, paint)
            fun points(indices: IntArray, color: Int) {
                paint.color = color
                for (i in indices) canvas.drawPoint((i % w + 0.5f) * scale, (i / w + 0.5f) * scale, paint)
            }
            points(map.hot, host.getColor(R.color.danger))
            points(map.cold, Color.rgb(92, 184, 255))
        }
    }.apply {
        visibility = View.GONE
        body.addView(this, LayoutParams.MATCH_PARENT, dp(126))
    }
    private val enabled = CheckBox(host).apply {
        setText(R.string.defect_enable)
        setTextColor(host.getColor(R.color.text_primary))
        isChecked = prefs.defectMapEnabled
        isEnabled = false
        body.addView(this)
    }

    fun show() {
        line(R.string.defect_hint)
        dialog = AlertDialog.Builder(host).setTitle(R.string.defect_title).setView(scroll)
            .setPositiveButton(R.string.defect_analyze, null)
            .setNeutralButton(R.string.defect_delete, null)
            .setNegativeButton(R.string.defect_close, null)
            .showWithMountStop()
        action.visibility = View.GONE
        remove.visibility = View.GONE
        dialog.setOnDismissListener { job?.cancel() }
        enabled.setOnClickListener {
            if (canChange() && (!enabled.isChecked || saved != null)) {
                prefs.defectMapEnabled = enabled.isChecked
                if (enabled.isChecked) DarkFrameManager.enabled = false
                refresh()
            }
            enabled.isChecked = prefs.defectMapEnabled
        }
        if (key == null) {
            status.setText(R.string.defect_wait)
            enabled.isEnabled = enabled.isChecked
            return
        }
        if (DarkSource.temporary(key.darkSource)) line(R.string.defect_session, R.color.accent)
        job = host.lifecycleScope.launch {
            val (map, levels) = withContext(Dispatchers.IO) {
                maps.select(key) to darks.exposures(key, refresh = true)
            }
            if (!dialog.isShowing) return@launch
            saved = map
            showSaved()
            enabled.isEnabled = map != null || enabled.isChecked
            if (map != null) {
                remove.visibility = View.VISIBLE
                remove.setOnClickListener {
                    if (canChange()) AlertDialog.Builder(host).setMessage(R.string.defect_confirm_delete)
                        .setPositiveButton(R.string.defect_delete) { _, _ -> commit(map, delete = true) }
                        .setNegativeButton(R.string.cancel, null).showWithMountStop()
                }
            }
            if (levels.isEmpty()) line(R.string.defect_no_dark)
            else setupAnalysis(key, levels)
        }
    }

    private fun canChange(): Boolean {
        val problem = when {
            !idle() -> R.string.defect_busy
            key != null && current() != key -> R.string.defect_changed
            else -> return true
        }
        Toast.makeText(host, problem, Toast.LENGTH_LONG).show()
        return false
    }

    private fun showSaved() {
        preview = null
        val map = saved
        enabled.isEnabled = map != null || enabled.isChecked
        if (map == null) status.setText(R.string.defect_empty)
        else with(map.key) {
            status.text = host.getString(R.string.defect_current, map.hot.size, map.cold.size,
                width, height, if (wideBits == 0) 8 else wideBits, bin, GuideExposureOptions.secondsText(exposureMs), gain)
        }
        plot.visibility = if (map == null) View.GONE else View.VISIBLE
        plot.invalidate()
        action.setText(R.string.defect_analyze)
    }

    private fun sensitivity(label: Int, initial: Int): SeekBar {
        val caption = line(label, R.color.text_primary)
        caption.text = host.getString(label, initial)
        return SeekBar(host).apply {
            max = 100
            progress = initial
            contentDescription = caption.text
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    caption.text = host.getString(label, value)
                    bar.contentDescription = caption.text
                    if (preview != null) showSaved()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            body.addView(this, LayoutParams.MATCH_PARENT, dp(42))
        }
    }

    private fun setupAnalysis(key: Key, levels: List<Int>) {
        var selected = levels.indexOf(key.exposureMs).takeIf { it >= 0 } ?: levels.lastIndex
        val options = levels.map { host.getString(R.string.dark_exposure_seconds, GuideExposureOptions.secondsText(it)) }
        fun label() = host.getString(R.string.defect_source, GuideExposureOptions.secondsText(levels[selected]))
        val source = line(R.string.defect_exposure, R.color.accent).apply {
            text = label()
            minimumHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                AlertDialog.Builder(host).setTitle(R.string.defect_exposure)
                    .setSingleChoiceItems(options.toTypedArray(), selected) { picker, which ->
                        selected = which
                        text = label()
                        showSaved()
                        picker.dismiss()
                    }.showWithMountStop()
            }
        }
        val hot = sensitivity(R.string.defect_hot, saved?.hotAggression ?: 10)
        val cold = sensitivity(R.string.defect_cold, saved?.coldAggression ?: 10)
        line(R.string.defect_settings)
        action.visibility = View.VISIBLE
        action.setOnClickListener {
            if (!canChange()) return@setOnClickListener
            preview?.let { commit(it, delete = false); return@setOnClickListener }
            val target = key.copy(exposureMs = levels[selected])
            val h = hot.progress
            val c = cold.progress
            val controls = listOf(action, remove, source, hot, cold, enabled)
            controls.forEach { it.isEnabled = false }
            status.setText(R.string.defect_analyzing)
            scroll.scrollTo(0, 0)
            job = host.lifecycleScope.launch {
                try {
                    val candidate = withContext(Dispatchers.Default) {
                        val master = withContext(Dispatchers.IO) { darks.prepare(target) }
                        require(master != null && master.frameCount >= 3) { host.getString(R.string.defect_no_dark) }
                        DefectMapBuilder.build(master, h, c) { ensureActive() }
                    }
                    if (candidate.size == 0) status.setText(R.string.defect_none_detected)
                    else {
                        preview = candidate
                        status.text = host.getString(R.string.defect_preview, candidate.hot.size, candidate.cold.size)
                        plot.visibility = View.VISIBLE
                        plot.invalidate()
                        action.setText(if (saved == null) R.string.defect_store else R.string.defect_replace)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalArgumentException) {
                    status.text = e.message
                } finally {
                    controls.forEach { it.isEnabled = true }
                    enabled.isEnabled = preview == null && (saved != null || enabled.isChecked)
                }
            }
        }
    }

    private fun commit(map: DefectMap, delete: Boolean) {
        if (!dialog.isShowing || !canChange()) return
        dialog.setCancelable(false)
        body.isEnabled = false
        listOf(action, remove, close, enabled).forEach { it.isEnabled = false }
        job = host.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { if (delete) maps.remove(map) else maps.store(map) }
            if (ok && canChange()) {
                prefs.defectMapEnabled = !delete
                if (!delete) DarkFrameManager.enabled = false
                refresh()
                Toast.makeText(host, if (delete) R.string.defect_removed else R.string.defect_enabled, Toast.LENGTH_SHORT).show()
            } else if (!ok) Toast.makeText(host, R.string.defect_failed, Toast.LENGTH_LONG).show()
            dialog.dismiss()
        }
    }
}

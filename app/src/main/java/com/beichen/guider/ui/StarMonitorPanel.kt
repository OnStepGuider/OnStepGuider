package com.beichen.guider.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.beichen.guider.guide.GuideEngine
import com.beichen.guider.guide.GuideState
import com.beichen.guider.guide.StarMonitor
import com.beichen.guider.guide.StarProfileView
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.toAndroidInt
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 星点侦测面板（PHD2「星点侦测 / Star profile + Target star list」的手机版）。
 *
 * 里面有三样东西：
 *  1. 主星读数：SNR、HFD、星点质量（Mass）、用星数（3/9 这种 PHD2 GetStarCount 的格式）
 *  2. 星点曲线：SNR 与 HFD 随帧走的走向（判断对焦漂了还是云来了）
 *  3. 星点表：主星 + 副星逐颗的坐标 / SNR / HFD / 质量 / 状态（在用 / 丢失）
 * 外加上面可点的几项检测参数：搜索区域、最多用星、星点门槛、多星开关、丢星提示音、丢星停止帧数。
 * 参数对应 PHD2 参数页「星点跟踪」那组（guider_multistar.h 的 SearchRegion / MaxStars / MinHFD / MaxHFD / MinSNR）。
 */
class StarMonitorPanel(
    private val act: AppCompatActivity,
    private val prefs: Prefs,
    private val engine: GuideEngine,
    private val onParamsChanged: () -> Unit = {},
    private val onClearStars: () -> Unit = {},
) {

    private var job: Job? = null

    private lateinit var tvHead: TextView
    private lateinit var tvSub: TextView
    private lateinit var profile: StarProfileView
    private lateinit var rowBox: LinearLayout
    private lateinit var btnSearch: TextView
    private lateinit var btnStars: TextView
    private lateinit var btnThreshold: TextView
    private lateinit var btnMulti: TextView
    private lateinit var btnBeep: TextView
    private lateinit var btnLostStop: TextView
    private lateinit var btnBin: TextView

    fun show() {
        val ctx = act
        val dp = ctx.resources.displayMetrics.density

        fun dp2(v: Int) = (v * dp).toInt()

        val inner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2(14), dp2(10), dp2(14), dp2(6))
        }

        val pal = BeichenThemeState.currentPalette()
        tvHead = TextView(ctx).apply {
            textSize = 13f
            setTextColor(pal.accent.toAndroidInt())
            setTypeface(typeface, Typeface.BOLD)
            text = "星点侦测"
        }
        tvSub = TextView(ctx).apply {
            textSize = 10f
            setTextColor(pal.textSecondary.toAndroidInt())
            text = "等待第一帧…"
            setPadding(0, dp2(2), 0, dp2(4))
        }
        profile = StarProfileView(ctx).apply {
            setBackgroundColor(pal.surfaceInput.toAndroidInt())
        }
        val profileWrap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp2(58))
        profileWrap.topMargin = dp2(4)
        inner.addView(tvHead)
        inner.addView(tvSub)
        inner.addView(profile, profileWrap)

        rowBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx).apply {
            addView(rowBox)
        }
        val scrollLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp2(62))
        scrollLp.topMargin = dp2(4)
        inner.addView(scroll, scrollLp)

        // ---- 参数行（点一下就能改），两列排，做成「可点卡片」样式 ----
        val chipsBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun cardBg(fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * dp
            setColor(fill)
            setStroke(dp2(1), stroke)
        }
        fun chip(id: String): TextView = TextView(ctx).apply {
            tag = id
            textSize = 11f
            setTextColor(pal.textPrimary.toAndroidInt())
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp2(9), dp2(6), dp2(9), dp2(6))
            // 细边框 + 按压高亮：明确的「可点击编辑」视觉暗示
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    cardBg(pal.accentSoft.toAndroidInt(), pal.accent.toAndroidInt()),
                )
                addState(
                    intArrayOf(),
                    cardBg(pal.surfaceInput.toAndroidInt(), pal.borderSubtle.toAndroidInt()),
                )
            }
            setOnClickListener { editParam(id) }
        }
        fun chipRow(vararg v: TextView) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, t) in v.withIndex()) {
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                // 卡片之间留出间隔，避免挨在一起看不出是独立的按钮
                lp.setMargins(if (i == 0) 0 else dp2(5), 0, 0, 0)
                row.addView(t, lp)
            }
            val rowLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            rowLp.topMargin = dp2(4)
            chipsBox.addView(row, rowLp)
        }
        btnSearch = chip("search")
        btnStars = chip("stars")
        btnThreshold = chip("threshold")
        btnMulti = chip("multi")
        btnBeep = chip("beep")
        btnLostStop = chip("loststop")
        btnBin = chip("bin")
        chipRow(btnSearch, btnStars)
        chipRow(btnThreshold, btnMulti)
        chipRow(btnBin, btnBeep)
        chipRow(btnLostStop)
        val chipsLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        chipsLp.topMargin = dp2(6)
        inner.addView(chipsBox, chipsLp)

        refreshChips()

        val root = ScrollView(ctx).apply {
            isFillViewport = true
            addView(inner)
        }

        val dialog = AlertDialog.Builder(act)
            .setView(root)
            .setPositiveButton("关闭", null)
            .setNeutralButton("重新选星") { _, _ ->
                onClearStars()
                engine.detectOnce { m -> act.runOnUiThread { bind(m) } }
            }
            .create()

        dialog.setOnShowListener {
            // 横屏屏幕上把对话框撑到能用的大小，不然内容超出会被截掉
            val dm = act.resources.displayMetrics
            dialog.window?.setLayout(
                (dm.widthPixels * 0.74).toInt(),
                (dm.heightPixels * 0.96).toInt(),
            )
            job = act.lifecycleScope.launch {
                while (isActive && dialog.isShowing) {
                    if (engine.state == GuideState.IDLE || engine.state == GuideState.ERROR) {
                        // 没在导星时自己做一次侦测，这样调焦/换星时也能看星点表
                        engine.detectOnce { m -> act.runOnUiThread { bind(m) } }
                    } else {
                        bind(engine.monitor)
                    }
                    delay(1000)
                }
            }
        }
        dialog.setOnDismissListener {
            job?.cancel()
            job = null
        }
        dialog.showWithMountStop()
    }

    /** 把一帧监测数据铺到面板上 */
    private fun bind(m: StarMonitor?) {
        if (m == null) {
            tvHead.text = "主星峰值 —"
            tvSub.text = "没有画面：先让相机出图（工具 → 相机来源）"
            rowBox.removeAllViews()
            rowBox.addView(TextView(act).apply {
                textSize = 10f
                setTextColor(Color.parseColor("#FF8FA1B3"))
                text = "星点表空着。相机出图后这里逐颗列出主星与副星的坐标、SNR、HFD、质量。"
                setPadding(0, 6, 0, 0)
            })
            return
        }
        val head = SpannableStringBuilder()
        if (m.lost) {
            head.append("被导星丢失　检出 ${m.detected} 颗")
            tvHead.setTextColor(Color.parseColor("#FFF16D6D"))
        } else {
            if (m.primarySaturated) {
                head.append("饱和　")
                head.setSpan(
                    ForegroundColorSpan(Color.parseColor("#FFF16D6D")),
                    0, 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            head.append(m.primaryPeak?.detail ?: "主星峰值 —")
            head.append("\nSNR ")
            val s0 = head.length
            head.append("%.1f".format(m.primarySnr))
            // PHD2 口径：SNR<10 黄、<6 红（手册 p6 / p30）
            val c = when {
                m.primarySnr < 6.0 -> "#FFF16D6D"
                m.primarySnr < 10.0 -> "#FFF6AD55"
                else -> null
            }
            if (c != null) {
                head.setSpan(ForegroundColorSpan(Color.parseColor(c)), s0, head.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            head.append("　HFD %.1f　Mass %.0f".format(m.primaryHfd, m.primaryMass))
            tvHead.setTextColor(BeichenThemeState.currentPalette().accent.toAndroidInt())
        }
        tvHead.text = head
        tvSub.text = "用星 %s　本帧检出 %d 颗　副星丢失 %d　%s".format(
            m.countText, m.detected, m.secondariesLost,
            if (m.refined) "多星融合" else "单星"
        )

        profile.update(engine.historySnapshot())

        rowBox.removeAllViews()
        if (m.rows.isEmpty()) {
            rowBox.addView(TextView(act).apply {
                textSize = 10f
                setTextColor(Color.parseColor("#FF8FA1B3"))
                text = "这一帧没检出星点：看云量、对焦、曝光，或把星点门槛调低"
                setPadding(0, 6, 0, 0)
            })
            return
        }
        for (r in m.rows) {
            val tv = TextView(act).apply {
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(
                    Color.parseColor(
                        when {
                            r.status == "丢失" -> "#FFF16D6D"
                            r.status == "在用" -> "#FFE8EEF5"
                            else -> "#FF8FA1B3"
                        }
                    )
                )
                gravity = Gravity.START
                val star = if (r.primary) "主星" else "副星"
                text = "%s #%d  (%.0f, %.0f)  SNR %.1f  HFD %.1f  Mass %.0f  %s".format(
                    star, r.index + 1, r.x, r.y, r.snr, r.hfd, r.mass, r.status
                )
            }
            rowBox.addView(tv)
        }
    }

    /** 参数卡文案：标签淡色 + 数值强调色加粗 + 末尾箭头，强化「可点进去编辑」的观感 */
    private fun chipText(label: String, value: String): CharSequence {
        val pal = BeichenThemeState.currentPalette()
        val b = SpannableStringBuilder()
        b.append(label)
        b.setSpan(
            ForegroundColorSpan(pal.textSecondary.toAndroidInt()),
            0, label.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        b.append("  ")
        val vs = b.length
        b.append(value)
        b.setSpan(ForegroundColorSpan(pal.accent.toAndroidInt()), vs, b.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.setSpan(StyleSpan(Typeface.BOLD), vs, b.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.append("  ›")
        val arrow = b.length - 1
        b.setSpan(ForegroundColorSpan(pal.textMuted.toAndroidInt()), arrow, b.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        return b
    }

    private fun refreshChips() {
        val group = engine.verifiedSearchLimit()
        btnSearch.text = chipText("搜索区域", if (group > prefs.searchRegionPx)
            "±${prefs.searchRegionPx} / 多星 $group px" else "±${prefs.searchRegionPx} px")
        btnStars.text = chipText("最多用星", "${prefs.maxStars} 颗")
        btnThreshold.text = chipText(
            "星点门槛",
            "SNR ≥${prefs.minStarSnr.toInt()} / HFD %.1f–%.1f".format(prefs.minStarHfd, prefs.maxStarHfd),
        )
        btnMulti.text = chipText("多星导星", if (prefs.useMultiStar) "开" else "关")
        btnBeep.text = chipText("丢星提示音", if (prefs.beepLostStar) "开" else "关")
        btnLostStop.text = chipText("丢星停止", "连续 ${prefs.lostStopFrames} 帧")
        btnBin.text = chipText("检星合并", "%d×%d".format(prefs.detectBin, prefs.detectBin))
    }

    private fun editParam(id: String) {
        when (id) {
            "search" -> askNumber(
                "搜索区域（像素）", prefs.searchRegionPx.toDouble(), 7.0, 50.0,
                "PHD2 默认 15，范围 7–50。星点漂得快就加大，大了容易误锁到旁边的星。"
            ) { v ->
                prefs.searchRegionPx = v.toInt()
            }
            "stars" -> askNumber(
                "最多用星（颗）", prefs.maxStars.toDouble(), 1.0, 12.0,
                "PHD2 默认 9。设 1 就是纯单星导星。"
            ) { v ->
                prefs.maxStars = v.toInt()
            }
            "threshold" -> editThreshold()
            "multi" -> {
                prefs.useMultiStar = !prefs.useMultiStar
            }
            "beep" -> {
                prefs.beepLostStar = !prefs.beepLostStar
            }
            "bin" -> askNumber(
                "检星合并（像素）", prefs.detectBin.toDouble(), 1.0, 4.0,
                "大分辨率下星点会摊在更多像素上，峰值被噪声压住，暗星就检不出来、质心也跳。\n" +
                    "这里把画面按 n×n 求平均后再检星：峰值不减、噪声降到 1/n，等于白拿 n 倍的「峰/噪」。\n" +
                    "1 = 原分辨率；建议 1920×1080 设 2 或 3（视场不变，只把坐标精度降到 1/n 像素）。\n" +
                    "注意：它不改相机分辨率，也不改像元比例，只影响检星。"
            ) { v ->
                prefs.detectBin = v.toInt()
            }
            "loststop" -> askNumber(
                "连续多少帧丢星后停止", prefs.lostStopFrames.toDouble(), 3.0, 60.0,
                "按当前曝光折算时间。默认 12 帧，2s 曝光就是 24 秒。"
            ) { v ->
                prefs.lostStopFrames = v.toInt()
            }
        }
        refreshChips()
        onParamsChanged()
    }

    private fun editThreshold() {
        val ctx = act
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 10, 40, 0)
        }
        fun field(label: String, value: String): EditText {
            box.addView(TextView(ctx).apply {
                text = label
                textSize = 12f
            })
            return EditText(ctx).apply {
                setText(value)
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                textSize = 13f
            }.also { box.addView(it) }
        }
        val snr = field("最小 SNR", prefs.minStarSnr.toString())
        val minH = field("HFD 下限（太小是热像素）", prefs.minStarHfd.toString())
        val maxH = field("HFD 上限（太大是星云/拖线）", prefs.maxStarHfd.toString())
        box.addView(TextView(ctx).apply {
            text = "SNR 的算法和 PHD2 一致（星点总量 ÷ √(散粒噪声 + 背景噪声×光圈内像素数)），它是物理量，" +
                "天生跟着分辨率走：同一颗星的光量是固定的，分辨率一高，星点摊在更多像素上，" +
                "光圈内参与累加的像素 n 变大，背景噪声、暗电流、读出噪声都跟着累加，SNR 就往下掉；" +
                "分辨率调低（或相机内部 2×2 合并）则反过来升高。" +
                "所以换分辨率一定要重设门槛——粗采样 6–10（PHD2 默认也是 6），细采样放到 3–5，" +
                "不然大分辨率下暗星会先被 SNR 门槛挡掉，看起来就是「小分辨率能选星、大分辨率选不到」。\n\n" +
                "这里的 HFD 上下限以 640×480 为基准，App 会按当前分辨率的面积比例自动折算" +
                "（1920×1080 约 2.6 倍），检星用的光圈半径和背景环也一样折算 —— " +
                "所以大分辨率下不用手动把 HFD 上限改成 30。\n" +
                "主要作用是把「细采样时被截断/被门槛砍掉」的那部分补回来。"
            textSize = 11f
            setTextColor(Color.parseColor("#FF8FA1B3"))
            setPadding(0, 12, 0, 0)
        })

        AlertDialog.Builder(ctx)
            .setTitle("星点门槛")
            .setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton("保存") { _, _ ->
                snr.text.toString().toDoubleOrNull()?.let { prefs.minStarSnr = it.coerceIn(1.0, 200.0) }
                minH.text.toString().toDoubleOrNull()?.let { prefs.minStarHfd = it.coerceIn(0.2, 5.0) }
                maxH.text.toString().toDoubleOrNull()?.let { prefs.maxStarHfd = it.coerceIn(2.0, 30.0) }
                refreshChips()
                onParamsChanged()
            }
            .setNegativeButton("取消", null)
            .showWithMountStop()
    }

    private fun askNumber(
        title: String,
        cur: Double,
        min: Double,
        max: Double,
        hint: String,
        apply: (Double) -> Unit,
    ) {
        val ctx = act
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 10, 40, 0)
        }
        val et = EditText(ctx).apply {
            setText(if (cur == cur.toInt().toDouble()) cur.toInt().toString() else cur.toString())
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
        }
        box.addView(et)
        box.addView(TextView(ctx).apply {
            text = hint
            textSize = 11f
            setTextColor(Color.parseColor("#FF8FA1B3"))
            setPadding(0, 8, 0, 0)
        })
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                et.text.toString().toDoubleOrNull()?.let { apply(it.coerceIn(min, max)) }
                refreshChips()
                onParamsChanged()
            }
            .setNegativeButton("取消", null)
            .showWithMountStop()
    }
}

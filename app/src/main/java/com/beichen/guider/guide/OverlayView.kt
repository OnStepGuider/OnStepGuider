package com.beichen.guider.guide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import com.beichen.guider.ui.theme.BeichenColors
import com.beichen.guider.ui.theme.toAndroidInt
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 相机画面上的叠加层：中心十字、检出的星点、当前锁定的导星目标。
 * 相机画面是等比缩放完整显示（FIT_CENTER）的，所以这里按同样的规则做坐标映射，
 * 保证圈住的星点和画面上看到的一致；画面被双指缩放/拖动后，映射跟着 [ViewTransform] 一起变。
 *
 * 触摸分工（和 PHD2 一样：单指点是点星，双指是让画面看得更清）：
 *  - 单指轻点 → 换算成相机像素回调 [onStarTap]，上层把锁定点放到「你点的那个位置」；
 *  - 双指 → 捏合缩放 / 拖动平移，靠 [ScaleGestureDetector] + 双指焦点位移；
 *  - 单指拖动不做任何事（避免和点星打架）；平移也不自动回原位。
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    /** 画面变换（缩放/平移），MainActivity 用它同步画面视图 */
    val transform = ViewTransform()

    /** 单指轻点：回调相机坐标系下的 (x, y) */
    var onStarTap: ((Double, Double) -> Unit)? = null

    /** 缩放/平移发生变化（含被重置），上层据此同步画面视图 + 显示/隐藏「原始画面」按钮 */
    var onTransformChanged: (() -> Unit)? = null

    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6645D6C0")
        strokeWidth = 1.6f
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#9968D391")
        strokeWidth = 1.6f
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFF6AD55")
        strokeWidth = 2.4f
    }
    private val manualPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFF6AD55")
        strokeWidth = 2.4f
        // 手动点的位置不一定是真星点，用虚线画，提醒「这是你自己点的」
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f, 5f), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF8FA1B3")
        textSize = 22f
    }

    private val bullPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#99FF5555")
        strokeWidth = 1.2f
    }

    fun applyTheme(p: BeichenColors) {
        crossPaint.color = p.accent.copy(alpha = 0.45f).toAndroidInt()
        starPaint.color = p.ok.copy(alpha = 0.65f).toAndroidInt()
        targetPaint.color = p.accent.toAndroidInt()
        manualPaint.color = p.accent.toAndroidInt()
        labelPaint.color = p.textSecondary.toAndroidInt()
        bullPaint.color = p.danger.copy(alpha = 0.55f).toAndroidInt()
        postInvalidateOnAnimation()
    }

    private var stars: List<Star> = emptyList()
    private var target: Star? = null
    private var manualTarget = false
    private var frameW = 0
    private var frameH = 0

    // ---------------- 触摸状态
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false
    private var multiTouch = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            multiTouch = true
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            transform.applyZoom(detector.scaleFactor, detector.focusX, detector.focusY)
            notifyTransform()
            postInvalidateOnAnimation()
            return true
        }
    })

    init {
        isClickable = true
        scaleDetector.isQuickScaleEnabled = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        transform.setViewport(w, h)
        notifyTransform()
    }

    // ---------------- 手势

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                moved = false
                multiTouch = false
                lastFocusX = event.x
                lastFocusY = event.y
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                moved = true
                lastFocusX = scaleDetector.focusX
                lastFocusY = scaleDetector.focusY
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    // 双指拖动：焦点（两指中点）的位移就是画面该平移的量
                    val fx = scaleDetector.focusX
                    val fy = scaleDetector.focusY
                    if (!fx.isNaN() && !fy.isNaN()) {
                        val dx = fx - lastFocusX
                        val dy = fy - lastFocusY
                        if (dx != 0f || dy != 0f) {
                            transform.pan(dx, dy)
                            notifyTransform()
                            postInvalidateOnAnimation()
                        }
                        lastFocusX = fx
                        lastFocusY = fy
                    }
                } else if (!multiTouch && (
                        abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop
                        )
                ) {
                    // 单指划动不算点星（也不平移），只当作「这次不是点击」
                    moved = true
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                lastFocusX = scaleDetector.focusX
                lastFocusY = scaleDetector.focusY
            }

            MotionEvent.ACTION_UP -> {
                if (!multiTouch && !moved && frameW > 0 && frameH > 0) {
                    val fx = transform.toFrameX(downX)
                    val fy = transform.toFrameY(downY)
                    // 只接受落在画面里的点：点到黑边上不当作选星
                    if (fx >= 0.0 && fy >= 0.0 && fx <= frameW.toDouble() && fy <= frameH.toDouble()) {
                        onStarTap?.invoke(fx, fy)
                    }
                }
                multiTouch = false
            }

            MotionEvent.ACTION_CANCEL -> {
                multiTouch = false
            }
        }
        return true
    }

    private fun notifyTransform() {
        onTransformChanged?.invoke()
    }

    /** 外部（「原始画面」按钮）恢复 1:1 */
    fun resetView() {
        transform.reset()
        notifyTransform()
        postInvalidateOnAnimation()
    }

    /** 丢星提示：画面外圈画红框 + 顶部红字（PHD2 丢星时整块背景变暗红） */
    var lost: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                postInvalidateOnAnimation()
            }
        }

    private val readout = RectF()

    /** 由宿主提供星点信息条下方的可用区域，不改变相机和触摸的坐标变换。 */
    fun setReadoutArea(left: Int, top: Int, availableWidth: Int) {
        readout.set(left.toFloat(), top.toFloat(), (left + availableWidth).toFloat(),
            top + 18f * resources.displayMetrics.density)
        labelPaint.textSize = 10f * resources.displayMetrics.density
        lostPaint.textSize = 12f * resources.displayMetrics.density
    }

    private val lostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFF5555")
        textSize = 30f
        isFakeBoldText = true
    }
    private val lostFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFFF5555")
        strokeWidth = 5f
    }

    /** PHD2「查看→靶心线」：贯穿画面的红色十字 + 锁定点周围的同心圈 */
    var showBullseye: Boolean = true
        set(v) {
            field = v
            postInvalidateOnAnimation()
        }

    /**
     * @param manualTarget 锁定点是不是「用户手动点的位置」而不是检出的星点。
     *        手动点用虚线画（它未必是真星点，只是用户指的位置）。
     */
    fun updateStars(list: List<Star>, targetStar: Star?, width: Int, height: Int, manualTarget: Boolean = false) {
        if (width != frameW || height != frameH) {
            frameW = width
            frameH = height
            transform.setFrame(width, height)
            // 换了画面尺寸（换相机/换分辨率）：缩放状态作废，回原始画面
            if (!transform.isIdentity) {
                transform.reset()
                notifyTransform()
            }
        }
        val hasFrame = width > 0 && height > 0
        // 没有画面时，上一帧的星点和锁定点全是过期的，留着会把靶心画到画面外，直接清掉
        stars = if (hasFrame) list else emptyList()
        // 检出的主星（SNR>0）才让靶心跟着走；手动点允许没有 SNR（用户就是点了一片暗星）
        target = targetStar?.takeIf { hasFrame }
        this.manualTarget = manualTarget
        postInvalidateOnAnimation()
    }

    /** 相机断开/重开时清空叠加层，靶心立刻回到画面中心 */
    fun clearLock() {
        stars = emptyList()
        target = null
        manualTarget = false
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val content = contentRect()

        if (showBullseye) drawBullseye(canvas, content)

        // 中心十字（短臂，画在视口中心，缩放时不动）
        val cx = width / 2f
        val cy = height / 2f
        val arm = min(content.width(), content.height()) * 0.06f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, crossPaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, crossPaint)

        if (frameW <= 0 || frameH <= 0) return

        for (s in stars) {
            val px = transform.toViewX(s.x)
            val py = transform.toViewY(s.y)
            canvas.drawCircle(px, py, 6f, starPaint)
        }

        target?.let { t ->
            val px = transform.toViewX(t.x)
            val py = transform.toViewY(t.y)
            val r = 16f
            val paint = if (manualTarget) manualPaint else targetPaint
            canvas.drawCircle(px, py, r, paint)
            canvas.drawLine(px - r - 6f, py, px - r + 2f, py, paint)
            canvas.drawLine(px + r - 2f, py, px + r + 6f, py, paint)
            canvas.drawLine(px, py - r - 6f, px, py - r + 2f, paint)
            canvas.drawLine(px, py + r - 2f, px, py + r + 6f, paint)
        }

        val scaleTxt = if (transform.scale > 1.001f) "　×%.1f".format(transform.scale) else ""
        val info = "检出 ${stars.size} 颗$scaleTxt"
        val baseline = readout.bottom - labelPaint.descent()
        canvas.drawText(info, readout.left, baseline, labelPaint)

        if (lost) {
            canvas.drawRect(content, lostFramePaint)
            val lostX = readout.right - lostPaint.measureText("被导星丢失")
            if (lostX > readout.left + labelPaint.measureText(info) + 8f) {
                canvas.drawText("被导星丢失", lostX, baseline, lostPaint)
            }
        }
    }

    /** 贯穿画面的十字 + 三圈靶心，圆心跟着锁定星点走（PHD2 的靶心线） */
    private fun drawBullseye(canvas: Canvas, content: RectF) {
        val cx = target?.let { transform.toViewX(it.x) } ?: width / 2f
        val cy = target?.let { transform.toViewY(it.y) } ?: height / 2f

        canvas.drawLine(0f, cy, width.toFloat(), cy, bullPaint)
        canvas.drawLine(cx, 0f, cx, height.toFloat(), bullPaint)

        val base = min(width.toFloat(), height.toFloat())
        for (k in floatArrayOf(0.05f, 0.10f, 0.16f)) {
            canvas.drawCircle(cx, cy, base * k, bullPaint)
        }
    }

    /** 等比缩放完整显示后的有效画面区域（和 FIT_CENTER 一致；left/top ≥ 0，四周留黑边） */
    private fun contentRect(): RectF {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (frameW <= 0 || frameH <= 0) return RectF(0f, 0f, vw, vh)
        val scale = min(vw / frameW, vh / frameH)
        val w = frameW * scale
        val h = frameH * scale
        val left = (vw - w) / 2f
        val top = (vh - h) / 2f
        return RectF(left, top, left + w, top + h)
    }
}

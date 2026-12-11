package com.beichen.guider.camera

/**
 * 相机分辨率的取舍规则（导星用 UVC 摄像头）。
 *
 * 依据：
 *  - AUSBC 3.2.3 的 CameraUvcStrategy.realStartPreview() 里写死了
 *    mUVCCamera.setPreviewSize(w, h, 10, 60, 1, 1.0f)：mode=1 即 MJPEG
 *    （UVCCamera.FRAME_FORMAT_MJPEG = 1），带宽按 1.0 申请。
 *  - 这套 libuvc 只开放 gain / gamma / brightness / 白平衡，**没有曝光接口**，
 *    曝光完全由相机自己的 AE 决定；我们唯一能控制的是「分辨率 + 取帧节奏」。
 *  - 分辨率越大：USB2 带宽、MJPEG 解码、AE 每帧可用曝光时长三项同时恶化，
 *    亚像素质心抖动随之变大——这就是小分辨率导星曲线更稳的原因。
 */
object CameraModes {

    /** 导星够用的面积上限：640×480（一个星点也就十几像素，再多全是白扔） */
    const val MAX_PIXELS = 640 * 480

    /** 再小就没多少星可挑了，只作下限参考 */
    const val MIN_PIXELS = 320 * 240

    /**
     * 自动挑一档：优先 640×480 以内最大的一档（正好 640×480 时就是它）；
     * 没有合适的再退到最小的一档。
     */
    fun pickAuto(sizes: List<Pair<Int, Int>>): Pair<Int, Int>? {
        if (sizes.isEmpty()) return null
        val good = sizes.filter { it.first * it.second in MIN_PIXELS..MAX_PIXELS }
        if (good.isNotEmpty()) return good.maxByOrNull { it.first.toLong() * it.second }
        val tiny = sizes.filter { it.first * it.second < MIN_PIXELS }
        if (tiny.isNotEmpty()) return tiny.maxByOrNull { it.first.toLong() * it.second }
        return sizes.minByOrNull { it.first.toLong() * it.second }
    }

    fun pixels(s: Pair<Int, Int>): Int = s.first * s.second

    fun isOversize(s: Pair<Int, Int>): Boolean = pixels(s) > MAX_PIXELS

    /** 设置页里的标签 */
    fun label(s: Pair<Int, Int>): String {
        val base = "${s.first}×${s.second}"
        return when {
            isOversize(s) -> "$base（偏大，导星不建议）"
            pixels(s) < MIN_PIXELS -> "$base（视场很小）"
            else -> "$base（合适）"
        }
    }
}

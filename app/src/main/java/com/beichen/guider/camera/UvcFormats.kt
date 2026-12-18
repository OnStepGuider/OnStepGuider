package com.beichen.guider.camera

/**
 * UVC 传输格式与分辨率候选策略（纯逻辑，不碰 native，便于单测）。
 *
 * 为什么要有「传输格式」这一道工序：
 *  - 旧实现（AUSBC 3.2.3 的 CameraUvcStrategy）把格式写死成 MJPEG 优先、失败才回退 YUYV，
 *    用户既看不到、也改不了。
 *  - MJPEG 每帧是压缩流：USB2 带宽小、帧率高，但块效应/振铃会破坏星点质心，
 *    相机端编码/主机端解码还会带来帧间抖动；1920×1080 这类大分辨率尤其明显。
 *  - YUYV 是未压缩原始流：质心最稳，但带宽占用大，高分辨率下可能掉帧或开不起来。
 *  - 所以把选择权交给用户：导星优先 YUYV（小分辨率），高分辨率预览或带宽紧张用 MJPEG。
 *
 * 模式编号与 [com.beichen.guider.util.Prefs.uvcFormat] 一致：
 *  0 = 自动（MJPEG 优先，失败回退 YUYV —— 保持旧行为）
 *  1 = 仅 MJPEG（失败才回退 YUYV 并提示）
 *  2 = 仅 YUYV（失败才回退 MJPEG 并提示）
 */
object UvcFormats {

    const val AUTO = 0
    const val MJPEG = 1
    const val YUYV = 2

    /** 与 com.serenegiant.usb.UVCCamera.FRAME_FORMAT_* 常量值一致 */
    const val FRAME_YUYV = 0
    const val FRAME_MJPEG = 1

    /** 未启动 / 未知的帧格式 */
    const val FRAME_UNKNOWN = -1

    fun modeLabel(mode: Int): String = when (mode) {
        MJPEG -> "MJPEG（压缩，带宽小）"
        YUYV -> "YUYV（未压缩，质心稳）"
        else -> "自动（MJPEG 优先）"
    }

    fun modeShort(mode: Int): String = when (mode) {
        MJPEG -> "MJPEG"
        YUYV -> "YUYV"
        else -> "自动"
    }

    fun formatLabel(frameFormat: Int): String = when (frameFormat) {
        FRAME_MJPEG -> "MJPEG"
        FRAME_YUYV -> "YUYV"
        else -> "未启动"
    }

    /**
     * 尝试顺序（frame format 常量）。
     * 自动与 MJPEG 都是 MJPEG 先行；YUYV 模式 YUYV 先行，失败再回退 MJPEG。
     */
    fun frameTryOrder(mode: Int): List<Int> = when (mode) {
        YUYV -> listOf(FRAME_YUYV, FRAME_MJPEG)
        else -> listOf(FRAME_MJPEG, FRAME_YUYV)
    }

    /** 实际帧格式是否已满足模式要求；自动模式只要有画面（MJPEG 或 YUYV）就算满足 */
    fun formatSatisfied(mode: Int, currentFrameFormat: Int): Boolean = when (mode) {
        MJPEG -> currentFrameFormat == FRAME_MJPEG
        YUYV -> currentFrameFormat == FRAME_YUYV
        else -> currentFrameFormat == FRAME_MJPEG || currentFrameFormat == FRAME_YUYV
    }

    /**
     * 给界面列可选尺寸：按模式取对应格式的支持列表；
     * 自动模式取两种格式并集；显式格式列表为空（描述符没写该格式）时退回并集。
     */
    fun sizesForMode(
        mode: Int,
        mjpeg: List<Pair<Int, Int>>,
        yuyv: List<Pair<Int, Int>>,
    ): List<Pair<Int, Int>> {
        val all = (mjpeg + yuyv).distinct().sortedBy { it.first.toLong() * it.second }
        return when (mode) {
            MJPEG -> mjpeg.ifEmpty { all }
            YUYV -> yuyv.ifEmpty { all }
            else -> all
        }
    }

    /**
     * 把「目标尺寸」翻译成该格式下实际要尝试的候选尺寸：
     *  - 请求了具体尺寸且该格式支持 → 原样尝试；
     *  - 请求尺寸该格式不支持 → 取面积最接近的一档（避免直接开失败）；
     *  - 0×0 自动 → CameraModes.pickAuto（≤640×480 里最大的一档），再不行兜底 640×480。
     */
    fun sizeCandidates(
        w: Int,
        h: Int,
        supportedForFormat: List<Pair<Int, Int>>,
    ): List<Pair<Int, Int>> {
        if (w > 0 && h > 0) {
            if (supportedForFormat.isNotEmpty()) {
                if (supportedForFormat.contains(w to h)) return listOf(w to h)
                val wantPixels = w.toLong() * h
                val nearest = supportedForFormat.minByOrNull { kotlin.math.abs(it.first.toLong() * it.second - wantPixels) }
                return listOfNotNull(nearest)
            }
            // 相机没报出该格式的尺寸表：先试请求值，再退回最常用的两档保底，避免直接启动失败
            return listOf(w to h, 640 to 480, 320 to 240).distinct()
        }
        val auto = CameraModes.pickAuto(supportedForFormat)
        return if (auto != null) listOf(auto) else listOf(640 to 480, 320 to 240)
    }

    /**
     * 该模式在某个格式启动失败后，是否允许回退到另一个格式：
     * 自动模式本来就允许；显式 MJPEG/YUYV 也允许回退，但调用方要给出提示，别让用户以为设置没生效。
     */
    fun allowsFallback(mode: Int): Boolean = mode in AUTO..YUYV

    /** 回退到的格式（给定失败格式） */
    fun fallbackFormat(failedFrameFormat: Int): Int =
        if (failedFrameFormat == FRAME_MJPEG) FRAME_YUYV else FRAME_MJPEG
}

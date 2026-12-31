package com.beichen.guider.focus

/** 普通物体的相对清晰度，无量纲 (0, 100]。只比较相同取景、相同分辨率的帧。 */
internal object ObjectSharpness {
    fun measure(luma: ByteArray, width: Int, height: Int): Double {
        require(width >= 16 && height >= 16 && width.toLong() * height <= luma.size) {
            "调焦图像过小或不完整，请检查相机画面"
        }
        val w = minOf(width, 384)
        val h = minOf(height, 384)
        val offset = (height - h) / 2 * width + (width - w) / 2
        val histogram = IntArray(256)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val row = offset + y * width
            for (x in 0 until w) {
                val value = luma[row + x].toInt() and 255
                histogram[value]++
                pixels[y * w + x] = value
            }
        }
        // 忽略两端各 1% 的极值，避免热像素或局部反光掩盖曝光问题。
        var low = 0
        var high = 255
        var dark = histogram[low]
        var bright = histogram[high]
        while (dark <= pixels.size / 100) dark += histogram[++low]
        while (bright <= pixels.size / 100) bright += histogram[--high]
        require(high > 12) { "画面过暗，请增加曝光或补光" }
        require(low < 243) { "画面过曝，请缩短曝光或降低增益、ISO" }
        require(high - low >= 12) { "中心反差不足，请对准有纹理的物体" }

        // 同时比较两个间距，减小重复条纹恰好与某一间距对齐造成的偏差。
        val fine = gradient(pixels, w, h, 2) + gradient(pixels, w, h, 3)
        val coarse = gradient(pixels, w, h, 5) + gradient(pixels, w, h, 9)
        require(coarse.signal > 0.30 * coarse.energy && fine.signal > 3.0 &&
            fine.signal > coarse.signal * 1.01) {
            "中心边缘不明显，请先粗调并对准有纹理的物体"
        }
        // 模糊会优先削弱短距离梯度。归一化降低增益影响，分母常量抑制低反差信号。
        return 100.0 * (fine.signal - 0.92 * coarse.signal) / (fine.signal + coarse.signal + 16.0)
    }

    private data class Gradient(val signal: Double, val energy: Double) {
        operator fun plus(other: Gradient) = Gradient(signal + other.signal, energy + other.energy)
    }

    /** 相邻两行的水平梯度相乘，垂直方向同理。独立噪声的乘积均值趋近零，真实边缘则同向叠加。 */
    private fun gradient(pixels: IntArray, w: Int, h: Int, distance: Int): Gradient {
        fun direction(length: Int, lines: Int, stride: Int, nextLine: Int): Gradient {
            var products = 0L
            var squares = 0L
            val delta = distance * stride
            for (line in 0 until lines - 1) {
                var i = line * nextLine
                repeat(length - distance) {
                    val a = pixels[i + delta] - pixels[i]
                    val b = pixels[i + nextLine + delta] - pixels[i + nextLine]
                    products += a * b
                    squares += a * a + b * b
                    i += stride
                }
            }
            val scale = (lines - 1).toDouble() * (length - distance) * distance * distance
            return Gradient(products / scale, squares / (2 * scale))
        }
        return direction(w, h, 1, w) + direction(h, w, w, 1)
    }
}

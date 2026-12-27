package com.beichen.guider.camera

import java.nio.ByteBuffer

/** libuvc 3.2.3 的 YUV420SP 回调是 NV21。编码器可能提供 I420 或交错的色度平面。 */
internal object UvcPixels {
    /** 编码器的 U、V 视图可以共用一块内存，每行也可能有填充字节。 */
    fun writePlane(
        nv21: ByteArray, w: Int, h: Int, plane: Int, dst: ByteBuffer,
        rowStride: Int, pixelStride: Int, scratch: ByteArray,
    ) {
        val y = plane == 0
        val cols = if (y) w else w / 2
        val rows = if (y) h else h / 2
        val span = (cols - 1) * pixelStride + 1
        val base = dst.position()
        val start = if (y) 0 else w * h + (if (plane == 1) 1 else 0)
        require(rowStride >= span && base + (rows - 1) * rowStride + span <= dst.limit())
        if (y && rowStride == w && pixelStride == 1) {
            dst.put(nv21, 0, w * h)
            return
        }
        for (r in 0 until rows) {
            val src = start + r * w
            val offset = base + r * rowStride
            dst.position(offset)
            if (y && pixelStride == 1) {
                dst.put(nv21, src, w)
            } else {
                // 交错的另一个分量可能已经写入，保留它。只按行访问直接缓冲区。
                if (pixelStride > 1) {
                    dst.get(scratch, 0, span)
                    dst.position(offset)
                }
                for (x in 0 until cols) scratch[x * pixelStride] = nv21[src + x * (if (y) 1 else 2)]
                dst.put(scratch, 0, span)
            }
        }
    }

    /** 仅缩小屏幕预览。照片和视频使用相机协商的完整帧。 */
    fun preview(nv21: ByteArray, w: Int, h: Int, step: Int): IntArray {
        val pixels = IntArray((w / step) * (h / step))
        var i = 0
        for (row in 0 until h / step) {
            val y = row * step
            val uv = w * h + (y / 2) * w
            for (col in 0 until w / step) {
                val x = col * step
                val chroma = uv + (x and -2)
                val luma = ((nv21[y * w + x].toInt() and 255) - 16).coerceAtLeast(0) * 298
                val v = (nv21[chroma].toInt() and 255) - 128
                val u = (nv21[chroma + 1].toInt() and 255) - 128
                val r = ((luma + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((luma - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((luma + 516 * u + 128) shr 8).coerceIn(0, 255)
                pixels[i++] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return pixels
    }
}

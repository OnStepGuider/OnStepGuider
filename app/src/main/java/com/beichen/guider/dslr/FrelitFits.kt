package com.beichen.guider.dslr

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/** 应用默认目录中先写临时文件，完成后再发布。同名照片不能被新曝光覆盖。 */
internal fun writeFrelitFile(file: File, write: (OutputStream) -> Unit) {
    val tmp = File.createTempFile(file.name, ".part", file.absoluteFile.parentFile)
    try {
        FileOutputStream(tmp).use { stream ->
            val output = stream.buffered(65536)
            write(output)
            output.flush()
            stream.fd.sync()
        }
        if (tmp.length() == 0L || file.exists() || !tmp.renameTo(file)) {
            throw IOException("无法保存 ${file.name}，请确认文件名和可用空间")
        }
    } finally {
        tmp.delete()
    }
}

/**
 * FReLIT D5100 14-bit RAW 的 FITS 输出（16 位容器 + BZERO=32768，BAYERPAT=RGGB）。
 * 数据按 FITS 惯例自下而上写入（第 0 行在最后），兼容 Siril / PixInsight / ASTAP 等。
 */
object FrelitFits {
    const val BLOCK = 2880

    private fun card(key: String, value: String): String {
        val s = String.format(Locale.US, "%-8s= %s", key, value)
        return if (s.length >= 80) s.substring(0, 80) else s.padEnd(80)
    }

    private fun num(key: String, value: Long): String =
        card(key, String.format(Locale.US, "%20d", value))

    private fun numD(key: String, value: Double, fmt: String): String =
        card(key, String.format(Locale.US, "%20$fmt", value))

    private fun str(key: String, value: String): String {
        val safe = value.replace("'", " ").take(60)
        return card(key, "'" + safe.padEnd(8) + "'")
    }

    private fun comment(text: String): String =
        if (text.length >= 80) text.substring(0, 80) else ("COMMENT " + text).padEnd(80)

    /** 生成按 2880 字节对齐的 FITS 头。 */
    fun buildHeader(
        width: Int = FrelitRaw.WIDTH,
        height: Int = FrelitRaw.HEIGHT,
        exposureSec: Double,
        gain: Int,
        dateObs: String,
    ): ByteArray {
        val sb = StringBuilder()
        sb.append(card("SIMPLE", String.format(Locale.US, "%20s", "T")))
        sb.append(num("BITPIX", 16))
        sb.append(num("NAXIS", 2))
        sb.append(num("NAXIS1", width.toLong()))
        sb.append(num("NAXIS2", height.toLong()))
        sb.append(num("BZERO", 32768))
        sb.append(num("BSCALE", 1))
        sb.append(str("BAYERPAT", "RGGB"))
        sb.append(numD("EXPTIME", exposureSec, ".6f"))
        sb.append(num("GAIN", gain.toLong()))
        sb.append(str("INSTRUME", "Nikon D5100 FReLIT"))
        sb.append(str("DETECTOR", "Sony IMX071"))
        sb.append(str("ROWORDER", "BOTTOM-UP"))
        sb.append(str("DATE-OBS", dateObs))
        sb.append(str("SWCREATE", "OnStep Guider FReLIT 1.5.29"))
        sb.append(comment("Nikon D5100 FReLIT 1.3.0 RAW14 full-frame 4928x3264 RGGB"))
        sb.append(comment("Native 14-bit samples right-aligned in 16-bit FITS with BZERO=32768"))
        sb.append("END".padEnd(80))
        val text = sb.toString().toByteArray(Charsets.US_ASCII)
        val padded = ((text.size + BLOCK - 1) / BLOCK) * BLOCK
        return text.copyOf(padded).also { out ->
            for (i in text.size until padded) out[i] = ' '.code.toByte()
        }
    }

    /**
     * 写出完整 FITS 文件。raw 为小端 16 位 RGGB14 原始帧，行顺序自顶向下，这里翻转成 FITS 底向上。
     */
    fun write(
        raw: ByteArray,
        width: Int,
        height: Int,
        file: File,
        exposureSec: Double,
        gain: Int,
        dateObs: String,
    ) = writeFrelitFile(file) { write(raw, width, height, it, exposureSec, gain, dateObs) }

    /** 按行直接输出到目标目录，关闭和校验交给调用方。 */
    internal fun write(
        raw: ByteArray, width: Int, height: Int, out: OutputStream,
        exposureSec: Double, gain: Int, dateObs: String,
    ) {
        require(width > 0 && height > 0 && width.toLong() * height * 2 == raw.size.toLong()) { "RAW14 帧长度异常" }
        out.write(buildHeader(width, height, exposureSec, gain, dateObs))
        val row = ByteArray(width * 2)
        for (y in height - 1 downTo 0) {
            var o = y * width * 2
            var d = 0
            for (x in 0 until width) {
                val v = ((raw[o].toInt() and 0xFF) or ((raw[o + 1].toInt() and 0xFF) shl 8)) and 0x3FFF
                // FITS 16 位：有符号存储 + BZERO 32768 -> 字节值 (v + 32768) 大端
                row[d++] = ((v ushr 8) or 0x80).toByte()
                row[d++] = (v and 0xFF).toByte()
                o += 2
            }
            out.write(row)
        }
        val pad = (BLOCK - raw.size % BLOCK) % BLOCK
        if (pad > 0) out.write(ByteArray(pad))
    }
}

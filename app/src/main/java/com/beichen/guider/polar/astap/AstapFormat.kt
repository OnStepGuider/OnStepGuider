package com.beichen.guider.polar.astap

import com.beichen.guider.polar.PlateSolveMath
import com.beichen.guider.polar.PlateSolveMath.Xy
import java.io.OutputStream
import java.util.Locale
import kotlin.math.abs

internal object AstapFormat {
    /** 第一行原样写入 FITS 的第 1 行，读 WCS 时仅减一，不再垂直翻转。 */
    fun writeFits(out: OutputStream, pixels: ByteArray, width: Int, height: Int) {
        require(width > 0 && height > 0 && width.toLong() * height <= pixels.size)
        val header = buildString {
            fun card(key: String, value: String) {
                append((key.padEnd(8) + "= " + value.padStart(20)).padEnd(80))
            }
            card("SIMPLE", "T")
            card("BITPIX", "8")
            card("NAXIS", "2")
            card("NAXIS1", width.toString())
            card("NAXIS2", height.toString())
            append("END")
        }
        out.write(header.padEnd(2880).toByteArray(Charsets.US_ASCII))
        out.write(pixels, 0, width * height)
        out.write(ByteArray((2880 - width * height % 2880) % 2880))
    }

    fun arguments(db: AstapDatabase, dir: String, input: String, output: String,
                  heightDeg: Double, ra: Double, dec: Double, blind: Boolean): List<String> {
        fun number(value: Double) = "%.7f".format(Locale.US, value)
        return buildList {
            addAll(listOf("-f", input, "-o", output, "-d", dir, "-D", db.prefix,
                "-fov", number(heightDeg), "-r", if (blind) "180" else "8", "-z", "1"))
            if (!blind) addAll(listOf("-ra", number(ra / 15.0), "-spd", number(dec + 90.0)))
        }
    }

    /** CD 矩阵是像素到切平面角度的变换，可包含镜像和非等比例缩放。 */
    fun parse(ini: String, width: Int, height: Int): PlateSolveMath.Wcs? {
        val fields = ini.lineSequence().filter { '=' in it }.associate {
            it.substringBefore('=').trim() to it.substringAfter('=').substringBefore('/').trim()
        }
        if (fields["PLTSOLVD"] != "T") return null
        fun num(key: String) = fields[key]?.replace('D', 'E')?.toDoubleOrNull()?.takeIf { it.isFinite() }
        val ra = num("CRVAL1") ?: return null
        val dec = num("CRVAL2") ?: return null
        val cx = (num("CRPIX1") ?: return null) - 1
        val cy = (num("CRPIX2") ?: return null) - 1
        if (ra !in 0.0..360.0 || dec !in -90.0..90.0 || cx !in 0.0..width.toDouble() ||
            cy !in 0.0..height.toDouble()) return null
        val a = Math.toRadians(num("CD1_1") ?: return null)
        val b = Math.toRadians(num("CD1_2") ?: return null)
        val c = Math.toRadians(num("CD2_1") ?: return null)
        val d = Math.toRadians(num("CD2_2") ?: return null)
        val determinant = a * d - b * c
        if (!determinant.isFinite() || abs(determinant) < 1e-18) return null
        val transform = object : PlateSolveMath.Transform {
            override fun map(p: Xy) = Xy(cx + (d * p.x - b * p.y) / determinant,
                cy + (a * p.y - c * p.x) / determinant)
            override fun inv(p: Xy) = Xy(a * (p.x - cx) + b * (p.y - cy), c * (p.x - cx) + d * (p.y - cy))
        }
        return PlateSolveMath.Wcs(PlateSolveMath.RaDec(ra, dec), transform, width, height)
    }
}

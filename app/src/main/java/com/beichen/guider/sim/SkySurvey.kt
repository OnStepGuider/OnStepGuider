package com.beichen.guider.sim

import com.beichen.guider.polar.StarCatalog
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream

/** Read the same offline EPHE tiles as the sky map. No WebView, network or device I/O. */
class SkySurvey private constructor(
    val stars: StarCatalog, val extended: List<Extended>, val mapStarCount: Int,
) {
    data class Extended(
        val type: String, val ra: Double, val dec: Double, val mag: Double,
        val majorDeg: Double, val minorDeg: Double, val pa: Double,
    )

    companion object {
        fun load(open: (String) -> InputStream): SkySurvey {
            val ra = ArrayList<Float>()
            val dec = ArrayList<Float>()
            val mag = ArrayList<Float>()
            val extended = mutableListOf<Extended>()
            fun tile(folder: String, level: Int, id: Int) {
                val path = "stellarium/skydata/$folder/Norder$level/Dir0/Npix$id.eph"
                val stream = try { open(path) } catch (e: FileNotFoundException) {
                    if (level == 1) return // Level 1 has sparse HEALPix coverage.
                    throw e
                }
                val isStar = folder == "stars"
                val rows = Tile(stream.use { it.readBytes() }, if (isStar) "STAR" else "DSO ")
                for (i in 0 until rows.count) {
                    val a = rows.deg(i, 12)
                    val d = rows.deg(i, 16)
                    if (!a.isFinite() || !d.isFinite()) continue
                    if (isStar) {
                        val v = rows.float(i, 8)
                        if (v.isFinite()) {
                            ra.add(a.toFloat()); dec.add(d.toFloat()); mag.add(v)
                        }
                    } else {
                        val type = rows.type(i)
                        val v = rows.float(i, 4).takeIf { it.isFinite() } ?: rows.float(i, 8)
                        val major = rows.deg(i, 20)
                        if (type == "OpC" || !v.isFinite() || major !in 0.001..10.0) continue
                        val minor = rows.deg(i, 24).takeIf { it in 0.0001..major } ?: major
                        val pa = rows.float(i, 28).toDouble().takeIf { it in -6.29..6.29 } ?: 0.0
                        extended.add(Extended(type, a, d, v.toDouble(), major, minor, pa))
                    }
                }
            }
            repeat(12) { tile("stars", 0, it); tile("dso", 0, it) }
            repeat(48) { tile("stars", 1, it) }
            val bright = ra.size
            open("catalog/stars_compact.csv").bufferedReader().useLines { lines ->
                lines.drop(1).forEach { line ->
                    val x = line.indexOf(',')
                    val y = line.indexOf(',', x + 1)
                    val v = line.substring(y + 1).toFloat()
                    if (v > 7f) {
                        ra.add(line.substring(0, x).toFloat())
                        dec.add(line.substring(x + 1, y).toFloat())
                        mag.add(v)
                    }
                }
            }
            return SkySurvey(StarCatalog.fromArrays(ra.toFloatArray(), dec.toFloatArray(), mag.toFloatArray()),
                extended, bright)
        }
    }

    /** Stellarium EPHE v2, table v3. Compression transposes each byte column separately. */
    private class Tile(bytes: ByteArray, tag: String) {
        val count: Int
        private val planes: ByteArray
        init {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun tag4() = String(ByteArray(4).also { b.get(it) }, Charsets.US_ASCII)
            require(tag4() == "EPHE" && b.int == 2)
            while (true) {
                val type = tag4()
                val size = b.int
                if (type == tag) break
                b.position(b.position() + size + 4)
            }
            require(b.int == 3)
            b.long // tile id
            require(b.int == 1)
            val stride = b.int
            val columns = b.int
            count = b.int
            require(stride == (if (tag == "STAR") 292 else 384) && count in 0..100000)
            b.position(b.position() + columns * 20)
            val size = b.int
            val packed = b.int
            require(size == count * stride)
            planes = ByteArray(size)
            DataInputStream(InflaterInputStream(ByteArrayInputStream(bytes, b.position(), packed))).use {
                it.readFully(planes)
            }
        }
        private fun byte(row: Int, col: Int) = planes[col * count + row].toInt() and 255
        fun float(i: Int, c: Int) = Float.fromBits(byte(i, c) or (byte(i, c+1) shl 8) or
            (byte(i, c+2) shl 16) or (byte(i, c+3) shl 24))
        fun deg(i: Int, c: Int) = Math.toDegrees(float(i, c).toDouble())
        fun type(i: Int) = buildString {
            for (col in 0..3) {
                val v = byte(i, col)
                if (v == 0) break
                append(v.toChar())
            }
        }
    }
}

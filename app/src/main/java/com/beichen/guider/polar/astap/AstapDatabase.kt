package com.beichen.guider.polar.astap

import java.io.File
import java.util.Locale
import kotlin.math.atan

/** ASTAP 使用整幅图像的垂直视场，Bin 为拍摄时的硬件合并倍率。 */
fun verticalFov(rows: Int, focalMm: Double, pixelUm: Double, bin: Int): Double {
    if (rows <= 0 || focalMm <= 0 || pixelUm <= 0 || bin <= 0) return 0.0
    return Math.toDegrees(2 * atan(rows * pixelUm * bin / (2000 * focalMm)))
}

enum class AstapDatabase(val bytes: Long, val sha256: String, val count: Int, val range: String) {
    D05(102151943, "39d59b73cb960fa0956c35162e70b09a8af10ef20a1e8f5cae7b77d48be5ce31", 1476, "0.6–6°"),
    D20(399561156, "c1cb092cb47563ebf095988358746e0c905a16f6a9b860152bc1caf10b788252", 1476, "0.3–6°"),
    D50(901308858, "ca89a958ca0808185f0e546541b4ac73addc40fee4ad8bdd8bb79981c1dd8b43", 1476, "0.2–6°"),
    G05(101635930, "2e00b5b327b967570415fd3a0b99067e1d687c819fb049e42c374e56b6fa3f0a", 290, "3–20°"),
    W08(327319, "4bdc6a563909a4dfaaa2aa25d9b87b6e364f97418973c536df68ce79526e66a5", 1, "20° 以上");

    val prefix get() = name.lowercase(Locale.ROOT)
    val zipName get() = if (this == W08) "w08_star_database_mag08_astap.zip" else "${prefix}_star_database.zip"
    val tile = Regex("${prefix}_[0-9]{4}[.]${count.toString().padStart(3, '0')}")
    val sizeLabel get() = if (bytes < 1000000) "${bytes / 1000} KB" else "%.1f MB".format(Locale.US, bytes / 1e6)
    val urls get() = buildList {
        if (this@AstapDatabase == D20 || this@AstapDatabase == D50)
            add("https://cnb.cool/Ind1g0/astap-databases/-/releases/download/v1.0.0/$zipName")
        add("https://downloads.sourceforge.net/project/astap-program/star_databases/$zipName")
        add("https://master.dl.sourceforge.net/project/astap-program/star_databases/$zipName")
    }

    fun directory(root: File) = File(root, name)
    fun installed(root: File) = File(directory(root), sha256).isFile

    companion object {
        fun recommend(fov: Double): AstapDatabase? = when {
            !fov.isFinite() || fov !in 0.2..90.0 -> null
            fov < 0.3 -> D50
            fov < 0.6 -> D20
            fov < 3 -> D05
            fov < 20 -> G05
            else -> W08
        }
    }
}

package com.beichen.guider.polar.astap

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.guide.StarDetector
import com.beichen.guider.polar.PlateSolveMath
import com.beichen.guider.polar.PolarAlignSolver
import com.beichen.guider.polar.SolveResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/** 每次用独立工作目录，避免上次成功的 INI 被误读为本次结果。 */
class AstapSolver(
    private val binary: File,
    private val root: File,
    private val cache: File,
    val database: AstapDatabase,
    val blindFirst: Boolean,
) {
    val label = "ASTAP ${database.name}"
    var lastNote = ""
        private set
    internal var canRetryBlind = false
        private set

    suspend fun solve(frame: FrameHub.Frame, focalMm: Double, pixelUm: Double, bin: Int,
                      ra: Double, dec: Double, firstPoint: Boolean, forceBlind: Boolean = false): SolveResult? = withContext(Dispatchers.IO) {
        canRetryBlind = false
        val blind = (firstPoint && blindFirst) || forceBlind
        val fov = verticalFov(frame.height, focalMm, pixelUm * frame.pixelScaleFactor, bin)
        check(fov in 0.2..90.0) { "ASTAP 垂直视场应在 0.2° 至 90° 之间，请检查焦距、像元和合并倍率" }
        check(binary.canExecute() && database.installed(root)) { "ASTAP 程序或 ${database.name} 星库不可用" }
        val work = File(cache, "astap-${UUID.randomUUID()}")
        check(work.mkdir()) { "无法创建解析临时目录" }
        val started = System.nanoTime()
        try {
            val fits = File(work, "frame.fits")
            fits.outputStream().buffered().use { AstapFormat.writeFits(it, frame.data, frame.width, frame.height) }
            val args = AstapFormat.arguments(database, database.directory(root).absolutePath, fits.absolutePath,
                File(work, "solution").absolutePath, fov, ra, dec, blind)
            currentCoroutineContext().ensureActive()
            val process = ProcessBuilder(listOf(binary.absolutePath) + args)
                .directory(work).redirectErrorStream(true).redirectOutput(File(work, "log")).start()
            val exit = try {
                withTimeoutOrNull(if (blind) 180000L else 30000L) {
                    while (process.isAlive) delay(75)
                    process.exitValue()
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            val ini = File(work, "solution.ini")
            val wcs = if (exit == 0 && ini.isFile)
                AstapFormat.parse(ini.readText(), frame.width, frame.height) else null
            val center = wcs?.direction(PlateSolveMath.Xy((frame.width - 1) / 2.0, (frame.height - 1) / 2.0))
            if (wcs == null || center == null) {
                canRetryBlind = !blind && exit != null && ini.isFile
                lastNote = when {
                    exit == null -> "$label 解析超时，请检查视场或改用附近解析"
                    exit != 0 && !ini.exists() -> "$label 无法运行（返回码 $exit），请检查设备和星库"
                    else -> "$label 未解出星场（视场 %.2f°），请检查焦距、曝光或起点指向".format(fov)
                }
                return@withContext null
            }
            currentCoroutineContext().ensureActive()
            // ASTAP 的 INI 不含匹配率和星点列表。用当前图像星点及 WCS 确定校正十字位置。
            val stars = StarDetector().detect(frame, maxStars = 16, bin = 1)
                .filterNot { it.saturated }.mapNotNull { wcs.direction(PlateSolveMath.Xy(it.x, it.y)) }
            val elapsed = (System.nanoTime() - started) / 1_000_000L
            lastNote = "$label · ${if (blind) "全天盲解" else "附近解析"} · %.2f° · %d ms".format(fov, elapsed)
            SolveResult(PolarAlignSolver.SkyPoint(center.raDeg, center.decDeg), 0.0, elapsed, lastNote,
                frame.width, frame.height, wcs, stars)
        } catch (e: IOException) {
            lastNote = "$label 读写失败（${e.message}）"
            null
        } finally {
            work.deleteRecursively()
        }
    }
}

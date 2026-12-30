package com.beichen.guider.polar

import android.content.Context
import android.os.Build
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.polar.astap.AstapDatabase
import com.beichen.guider.polar.astap.AstapInstaller
import com.beichen.guider.polar.astap.AstapSolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 一次居中使用同一个星库。盲解与附近解复用传入的原帧，不触发快门。 */
internal class GotoPlateSolver private constructor(
    private val astap: AstapSolver?,
    private val catalog: CatalogPlateSolver.CatalogStatus?,
) {
    val label = astap?.label ?: checkNotNull(catalog).name
    val usesAstap get() = astap != null

    companion object {
        internal suspend fun selectedDatabase(name: String?, root: File, executable: Boolean): AstapDatabase? {
            if (!executable) return null
            val db = AstapDatabase.values().firstOrNull { it.name == name } ?: return null
            // 用户可能先打开星图。与三点极轴共用校验和恢复流程，完成后才允许转动。
            return db.takeIf { AstapInstaller(root).inspect(it).usable }
        }

        suspend fun prepare(context: Context): GotoPlateSolver = withContext(Dispatchers.IO) {
            val settings = context.getSharedPreferences("polar_solver", Context.MODE_PRIVATE)
            val root = File(context.noBackupFilesDir, "astap")
            val binary = File(context.applicationInfo.nativeLibraryDir, "libastap_cli.so")
            val database = selectedDatabase(settings.getString("database", null), root,
                Build.VERSION.SDK_INT >= 26 && binary.canExecute())
            if (database != null) {
                val native = AstapSolver(binary, root, context.cacheDir, database, settings.getBoolean("blind", false))
                GotoPlateSolver(native, null)
            } else {
                val status = CatalogPlateSolver.prepare(context, useCustom = !settings.getBoolean("builtin_only", false))
                check(status.ready) { status.note }
                GotoPlateSolver(null, status)
            }
        }
    }

    suspend fun solve(
        frame: FrameHub.Frame, raw: Boolean, focalMm: Double, pixelUm: Double, bin: Int,
        approxRaDeg: Double, approxDecDeg: Double, attempt: Int, toleranceArcsec: Double,
        onProgress: (String) -> Unit,
    ): GotoFieldCheck.Verdict {
        val native = astap
        val solver = if (native == null) CatalogPlateSolver() else null
        ConnectionDiagnostics.centerFrame(attempt, raw, frame.width, frame.height, frame.pixelScaleFactor,
            bin, catalog?.custom == true, catalog?.count ?: 0, native?.database)
        var verifying = false
        val verdict = GotoFieldCheck.solve(
            astap = native != null, blindFirst = attempt == 1 && native?.blindFirst == true,
            toleranceArcsec = toleranceArcsec,
        ) { blind ->
            onProgress(when {
                verifying -> "同帧盲解复核…"
                blind -> "全天盲解…"
                else -> "附近解算…"
            })
            if (native != null) {
                // ASTAP 自行计算垂直视场和缩放，不能再次乘 pixelScaleFactor。
                val result = native.solve(frame, focalMm, pixelUm, bin, approxRaDeg, approxDecDeg,
                    firstPoint = attempt == 1, forceBlind = blind)
                ConnectionDiagnostics.centerAstap(attempt, blind, result != null, result?.matchedStars?.size)
                GotoFieldCheck.Pass(result, native.canRetryBlind, blind, native.lastNote)
            } else {
                val matcher = checkNotNull(solver)
                val result = withContext(Dispatchers.Default) {
                    matcher.solve(frame.data, frame.width, frame.height, focalMm, pixelUm * frame.pixelScaleFactor,
                        bin, approxRaDeg, approxDecDeg, blind)
                }
                ConnectionDiagnostics.centerSolve(attempt, matcher.usedBlind, matcher.detectedCount,
                    result?.matchedStars?.size, result?.confidence)
                verifying = result != null
                GotoFieldCheck.Pass(result, matcher.canRetryBlind, matcher.usedBlind, matcher.lastNote)
            }
        }
        ConnectionDiagnostics.centerCheck(attempt, verdict.outcome, verdict.differenceArcsec)
        return verdict
    }
}

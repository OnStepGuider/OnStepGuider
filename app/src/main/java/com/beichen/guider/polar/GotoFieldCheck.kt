package com.beichen.guider.polar

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 仅用于自动居中。每次调用只处理一帧，只有非空的 solution 才能参与下一步 GOTO。 */
internal object GotoFieldCheck {
    data class Pass(
        val result: SolveResult?,
        val canRetryBlind: Boolean = false,
        val usedBlind: Boolean = false,
        val note: String = "",
    )

    enum class Outcome { LOCAL, BLIND, VERIFIED, CONFLICT, UNVERIFIED, WEAK, FAILED }
    data class Verdict(
        val solution: SolveResult?,
        val outcome: Outcome,
        val differenceArcsec: Double? = null,
        val note: String = "",
    )

    private fun SolveResult.valid() = center.raDeg.isFinite() && center.decDeg in -90.0..90.0

    // 亮星表只拿最亮的 10 颗参与匹配。4/4 或 5/5 也有可能只是局部三角形巧合。
    // ASTAP 的 WCS 没有匹配率，matchedStars 是投影后的参考星，不能当作星表匹配数。
    private fun SolveResult.strongLocal() = matchedStars.size >= 8 && confidence in 0.8..1.0
    private fun SolveResult.reliableBlind() = matchedStars.size >= 6 && confidence in 0.6..1.0

    suspend fun solve(
        astap: Boolean,
        blindFirst: Boolean,
        toleranceArcsec: Double,
        solveFrame: suspend (Boolean) -> Pass,
    ): Verdict {
        suspend fun runPass(blind: Boolean): Pass {
            currentCoroutineContext().ensureActive()
            val pass = solveFrame(blind)
            currentCoroutineContext().ensureActive()
            return pass
        }
        val first = runPass(blindFirst)
        val local = first.result
        val alreadyBlind = blindFirst || first.usedBlind
        if (local != null && !local.valid()) return Verdict(null, Outcome.FAILED, note = "解析中心无效")
        if (local == null && (alreadyBlind || !first.canRetryBlind)) {
            return Verdict(null, Outcome.FAILED, note = first.note)
        }
        if (local != null && !alreadyBlind && (astap || local.strongLocal())) {
            return Verdict(local, Outcome.LOCAL)
        }
        val second = if (alreadyBlind) first else runPass(true)
        val blind = second.result
        val verify = !alreadyBlind && local != null
        if (blind == null || !blind.valid()) {
            return Verdict(null, if (verify) Outcome.UNVERIFIED else Outcome.FAILED, note = second.note)
        }
        val delta = if (verify) PlateSolveMath.separationDeg(
            local.center.raDeg, local.center.decDeg, blind.center.raDeg, blind.center.decDeg,
        ) * 3600.0 else null
        if (delta != null && (!delta.isFinite() || delta > toleranceArcsec)) {
            return Verdict(null, Outcome.CONFLICT, delta)
        }
        if (!astap && !blind.reliableBlind()) return Verdict(null, Outcome.WEAK, delta)
        return Verdict(blind, if (verify) Outcome.VERIFIED else Outcome.BLIND, delta)
    }
}

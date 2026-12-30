package com.beichen.guider.polar

import com.beichen.guider.onstep.GotoCenter
import com.beichen.guider.polar.GotoFieldCheck.Outcome
import com.beichen.guider.polar.GotoFieldCheck.Pass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GotoFieldCheckTest {
    private fun field(ra: Double, n: Int = 9, confidence: Double = n / 10.0, dec: Double = 0.0) =
        SolveResult(PolarAlignSolver.SkyPoint(ra, dec), confidence, 0, "",
            matchedStars = List(n) { PlateSolveMath.RaDec(it.toDouble(), dec) })

    private fun check(vararg passes: Pass, astap: Boolean = false, blindFirst: Boolean = false,
                      expected: List<Boolean> = listOf(false, true)): GotoFieldCheck.Verdict {
        val calls = mutableListOf<Boolean>()
        val result = runBlocking {
            GotoFieldCheck.solve(astap, blindFirst, 40.0) { blind ->
                calls.add(blind)
                passes[calls.lastIndex]
            }
        }
        assertEquals(expected, calls)
        return result
    }

    @Test fun strongNearbyResultSkipsBlindAndWeakAgreementWrapsAcrossZero() {
        assertEquals(Outcome.LOCAL, check(Pass(field(11.0)), expected = listOf(false)).outcome)
        val verified = check(Pass(field(359.999, 5)), Pass(field(0.001)))
        assertEquals(Outcome.VERIFIED, verified.outcome)
        assertEquals(0.001, verified.solution!!.center.raDeg, 1e-8)
        assertEquals(Outcome.VERIFIED, check(Pass(field(30.0, 4, 1.0, 89.99)),
            Pass(field(40.0, dec = 89.99))).outcome)
    }

    @Test fun conflictingSolutionsOrMissingVerificationNeverDriveTheMount() {
        for (verdict in listOf(
            check(Pass(field(10.0, 5)), Pass(field(10.02))),
            check(Pass(field(10.0, 7)), Pass(null)),
            check(Pass(field(10.0, 4, 1.0)), Pass(field(10.0, 4, 1.0))),
            check(Pass(null, true), Pass(field(10.0, 4, 1.0))),
            check(Pass(field(Double.NaN)), expected = listOf(false)),
            check(Pass(field(12.0, dec = 91.0)), expected = listOf(false)),
        )) {
            assertNull(verdict.solution)
            var commands = 0
            val result = runBlocking {
                GotoCenter(settleMs = 0, startGraceMs = 0, pollMs = 1).run(10.0, 0.0,
                    goto = { _, _ -> commands++; GotoCenter.StartResult.Started },
                    moving = { false },
                    capture = { _, _ -> verdict.solution?.let { GotoCenter.Solved.Ok(it.center.raDeg, it.center.decDeg) }
                        ?: GotoCenter.Solved.Fail("未确认") })
            }
            assertTrue(result is GotoCenter.Result.SolveFailed)
            assertEquals(1, commands)
        }
    }

    @Test fun retriesOnlyIfSupportedAndNeverRunsBlindTwice() {
        assertEquals(Outcome.BLIND, check(Pass(null, true), Pass(field(25.0))).outcome)
        assertEquals(Outcome.FAILED, check(Pass(null), expected = listOf(false)).outcome)
        assertEquals(Outcome.WEAK, check(Pass(field(5.0, 4, 1.0), usedBlind = true),
            expected = listOf(false)).outcome)
        assertNull(check(Pass(null, true, true), expected = listOf(false)).solution)
    }

    @Test fun astapHasNoMatchCountOrConfidenceAndCanStartBlind() {
        val astap = Pass(field(30.0, 0, 0.0))
        assertEquals(Outcome.LOCAL, check(astap, astap = true, expected = listOf(false)).outcome)
        assertEquals(Outcome.BLIND, check(astap, astap = true, blindFirst = true, expected = listOf(true)).outcome)
        assertEquals(Outcome.BLIND, check(Pass(null, true), astap, astap = true).outcome)
        assertNull(check(Pass(null), astap = true, expected = listOf(false)).solution)
    }

    @Test fun stopDuringVerificationIsNotConvertedToSolveFailure() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                GotoFieldCheck.solve(false, false, 40.0) { blind ->
                    if (blind) throw CancellationException("STOP")
                    Pass(field(3.0, 5))
                }
            }
        }
    }
}

package com.beichen.guider.polar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** IndigoObservatory三点极轴移植模块：角度格式化 / 曝光校验 / 采样会话 / 失败诊断 / 校正几何。 */
class PolarPortTest {

    @Test
    fun angleFormatRoundsOnceInArcseconds() {
        assertEquals("0° 01′ 00″", PolarAngleFormat.format(59.9999 / 3600.0))
        assertEquals("−1° 02′ 03″", PolarAngleFormat.format(-(1.0 + 2.0 / 60.0 + 3.0 / 3600.0)))
        assertEquals("—", PolarAngleFormat.format(Double.NaN))
        assertEquals("12′30″", PolarAngleFormat.format((12.5 / 60.0), compact = true))
    }

    @Test
    fun exposureParsingAndReadbackTolerance() {
        assertEquals(1_500_000f, PolarExposure.parseUs("1.5", 100f, 10_000_000f))
        assertNull(PolarExposure.parseUs("abc", 100f, 10_000_000f))
        assertNull(PolarExposure.parseUs("0", 100f, 10_000_000f))
        assertEquals("1.5", PolarExposure.secondsText(1_500_000f))
        assertTrue(PolarExposure.matchesReadback(1_000_000f, 1_000_000f))
        assertTrue(!PolarExposure.matchesReadback(1_000_000f, 2_000_000f))
    }

    @Test
    fun sampleSessionTracksPhasesAndAdvice() {
        val session = PolarSampleSession()
        val result = SolveResult(
            center = PolarAlignSolver.SkyPoint(123.4, 55.6), confidence = 0.9, elapsedMs = 50, note = "ok",
        )
        session.complete(0, result, 1000L)
        session.fail(1, PolarSamplePhase.SOLVING, "仅检出 2 颗星（需≥4）")
        val samples = session.samples.value
        assertEquals(PolarSamplePhase.COMPLETE, samples[0].phase)
        assertEquals(123.4, samples[0].result!!.center.raDeg, 1e-9)
        assertEquals(PolarSamplePhase.FAILED, samples[1].phase)
        assertNull(session.adviceFor(0))
        assertNotNull(session.adviceFor(1))
        assertTrue(session.adviceFor(1)!!.contains("星点"))
        // 断点续测：已完成 1 点，若当前定位在第 0 点则从第 1 点续测
        val plan = polarResumePlan(samples, positionedPoint = 0, canResume = true)
        assertTrue(!plan.reset)
        assertEquals(1, plan.startIndex)
        session.clear()
        assertEquals(PolarSamplePhase.EMPTY, session.samples.value[0].phase)
    }

    @Test
    fun failureDiagnosisClassifiesChineseNotes() {
        val stars = diagnosePolarFailure("第 2 点解析失败：仅检出 3 颗星（需≥4）")
        assertEquals(PolarFailureReason.STARS, stars.reason)
        val database = diagnosePolarFailure("星表未加载：未加载")
        assertEquals(PolarFailureReason.DATABASE, database.reason)
        val capture = diagnosePolarFailure("无新帧", failedPhase = PolarSamplePhase.CAPTURING)
        assertEquals(PolarFailureReason.CAPTURE, capture.reason)
    }

    @Test
    fun correctionGeometryProjectsTargetAndMatchesReferenceWhenAligned() {
        val site = NinaAstro.Site(30.0, 118.7, 0.0)
        val refraction = NinaAstro.RefractionParams.GEOMETRIC
        val epoch = 1_700_000_000_000L
        // 注入误差：高度 +12′，方位 +8′（北半球）
        val axisTopo = NinaAstro.Topo(30.0 + 12.0 / 60.0, 8.0 / 60.0)
        val firstField = NinaAstro.Topo(60.0, 120.0)
        val points = NinaPolarMath.simulate(axisTopo, firstField, listOf(0.0, 15.0, 30.0), epoch, site, refraction)
        val det = NinaPolarMath.determine(
            points, site, refraction, correctForRefraction = true, referenceFrame = points.last(),
        )
        assertNotNull(det)
        det!!

        // 简化 WCS：以参考帧为中心，20″/px
        val radPerPx = 20.0 / 206264.806247
        val sim = PlateSolveMath.Sim(a = 1.0 / radPerPx, b = 0.0, tx = 320.0, ty = 240.0)
        val wcs = PlateSolveMath.Wcs(
            center = PlateSolveMath.RaDec(points.last().raDeg, points.last().decDeg),
            sim = sim, width = 640, height = 480,
        )

        // 未修正（残余 = 初始误差）：应给出非空的校正几何
        val geom = correctionGeometry(det, det.initial, wcs, epoch, site)
        assertNotNull(geom)
        geom!!
        assertTrue(geom.reference.x.isFinite() && geom.reference.y.isFinite())
        assertTrue(geom.target.x.isFinite() && geom.target.y.isFinite())
        val separation = kotlin.math.hypot(geom.target.x - geom.reference.x, geom.target.y - geom.reference.y)
        assertTrue("目标应与参考星有可见偏移", separation > 1.0)

        // 已对齐（残余 = 0）：目标位置应回到参考星位置
        val aligned = det.resultForResidual(0.0, 0.0)
        val geomAligned = correctionGeometry(det, aligned, wcs, epoch, site)
        assertNotNull(geomAligned)
        assertTrue(abs(geomAligned!!.target.x - geomAligned.reference.x) < 1.0)
        assertTrue(abs(geomAligned.target.y - geomAligned.reference.y) < 1.0)
    }
}

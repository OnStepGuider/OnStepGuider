package com.beichen.guider.polar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 三点极轴连续修正。参考 IndigoObservatory 和 N.I.N.A. TPPA 56d2778a 的
 * ContinuousPolarErrorEstimator，先补偿架台恒星时跟踪，再用阻尼 Gauss-Newton
 * 从当前解析视场反推旋钮调整后的方位、高度残差。
 */
object NinaContinuousEstimator {
    private const val DERIVATIVE_STEP_DEG = 1.0 / 720.0  // 5 角秒
    private const val MAX_ITERATIONS = 20
    private const val MIN_EIGENVALUE = 1e-12
    private const val MAX_CONDITION = 1e6
    private const val MAX_RESIDUAL_ARCSEC = 10.0
    private const val CONVERGE_DEG = 1.0 / 360_000.0

    data class Estimate(
        val success: Boolean,
        val azimuthErrorDeg: Double,
        val altitudeErrorDeg: Double,
        val conditionNumber: Double,
        val residualArcSeconds: Double,
    )

    fun estimate(
        determination: NinaPolarMath.Determination,
        currentFrame: NinaPolarMath.SolvePoint,
        seedAzDeg: Double,
        seedAltDeg: Double,
        site: NinaAstro.Site,
    ): Estimate {
        // 预测和观测都在当前帧时刻。天球归算和跟踪量对本次迭代中的所有候选都相同。
        val model = FrameModel(
            determination.initial,
            NinaPolarMath.trackedField(determination.referenceFrame, currentFrame.epochMillis,
                site, determination.refraction, determination.axis),
            NinaAstro.j2000ToTopocentric(currentFrame.raDeg, currentFrame.decDeg,
                currentFrame.epochMillis, site, determination.refraction),
        )

        var azErr = seedAzDeg
        var altErr = seedAltDeg
        var lambda = 1e-3
        var cost = cost(model, azErr, altErr)

        for (iteration in 0 until MAX_ITERATIONS) {
            val system = normalEquations(model, azErr, altErr)
                ?: return Estimate(false, azErr, altErr, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
            val step = solve2x2(
                system.a00 + lambda, system.a01, system.a11 + lambda,
                -system.g0, -system.g1,
            ) ?: return Estimate(false, azErr, altErr, system.cond, system.residualArcSec)
            if (max(abs(step.first), abs(step.second)) < CONVERGE_DEG) break

            var accepted = false
            var scale = 1.0
            while (scale >= 0.0625) {
                val candAz = azErr + step.first * scale
                val candAlt = altErr + step.second * scale
                val candCost = cost(model, candAz, candAlt)
                if (candCost < cost) {
                    azErr = candAz; altErr = candAlt; cost = candCost
                    lambda = max(lambda * 0.5, 1e-6)
                    accepted = true
                    break
                }
                scale *= 0.5
            }
            if (!accepted) {
                lambda *= 8.0
                if (lambda > 1e6) break
            }
        }

        // 条件数只反映局部可解性。最终解还须能在容差内解释实际观测。
        val final = normalEquations(model, azErr, altErr)
            ?: return Estimate(false, azErr, altErr, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        val success = final.cond <= MAX_CONDITION && final.residualArcSec.isFinite() &&
            final.residualArcSec <= MAX_RESIDUAL_ARCSEC
        return Estimate(success, azErr, altErr, final.cond, final.residualArcSec)
    }

    private class FrameModel(
        val initial: NinaPolarMath.AlignmentResult,
        val tracked: NinaPolarMath.VecNWZ,
        val observed: NinaAstro.Topo,
    )

    private data class Normal(val a00: Double, val a01: Double, val a11: Double, val g0: Double, val g1: Double, val cond: Double, val residualArcSec: Double)

    private fun cost(model: FrameModel, azErr: Double, altErr: Double): Double {
        val r = residual(model, azErr, altErr) ?: return Double.POSITIVE_INFINITY
        return 0.5 * (r.first * r.first + r.second * r.second)
    }

    private fun normalEquations(model: FrameModel, azErr: Double, altErr: Double): Normal? {
        val r = residual(model, azErr, altErr) ?: return null
        val dAz = differentiate(model, azErr, altErr, true) ?: return null
        val dAlt = differentiate(model, azErr, altErr, false) ?: return null
        val a00 = dAz.first * dAz.first + dAz.second * dAz.second
        val a01 = dAz.first * dAlt.first + dAz.second * dAlt.second
        val a11 = dAlt.first * dAlt.first + dAlt.second * dAlt.second
        val g0 = dAz.first * r.first + dAz.second * r.second
        val g1 = dAlt.first * r.first + dAlt.second * r.second
        val residualArcSec = sqrt(r.first * r.first + r.second * r.second) * 3600.0
        val trace = a00 + a11
        val disc = sqrt(max(0.0, (a00 - a11) * (a00 - a11) + 4.0 * a01 * a01))
        val eMax = 0.5 * (trace + disc)
        val eMin = 0.5 * (trace - disc)
        if (eMin <= MIN_EIGENVALUE || !eMin.isFinite() || !eMax.isFinite()) return null
        val cond = eMax / eMin
        if (!cond.isFinite()) return null
        return Normal(a00, a01, a11, g0, g1, cond, residualArcSec)
    }

    private fun differentiate(model: FrameModel, azErr: Double, altErr: Double, azDeriv: Boolean): Pair<Double, Double>? {
        val h = DERIVATIVE_STEP_DEG
        val pos = (if (azDeriv) residual(model, azErr + h, altErr)
                   else residual(model, azErr, altErr + h)) ?: return null
        val neg = (if (azDeriv) residual(model, azErr - h, altErr)
                   else residual(model, azErr, altErr - h)) ?: return null
        val s = 1.0 / (2.0 * h)
        return (pos.first - neg.first) * s to (pos.second - neg.second) * s
    }

    /** 预测与观测在小角尺度下的差：方位乘平均高度 cos 使两分量同量纲（真实角位移）。 */
    private fun residual(model: FrameModel, azErr: Double, altErr: Double): Pair<Double, Double>? {
        val observed = model.observed
        val predicted = NinaPolarMath.rotateForResidual(model.tracked, model.initial.azimuthErrorDeg,
            model.initial.altitudeErrorDeg, azErr, altErr).toTopo()
        val meanAlt = 0.5 * (predicted.altitudeDeg + observed.altitudeDeg) * PI / 180.0
        val rAz = NinaAstro.normSignedDeg(predicted.azimuthDeg - observed.azimuthDeg) * cos(meanAlt)
        val rAlt = predicted.altitudeDeg - observed.altitudeDeg
        if (!rAz.isFinite() || !rAlt.isFinite()) return null
        return rAz to rAlt
    }

    /** 演示用前向模型，初始误差以几何天极为基准。实测反解直接使用三点定出的轴。 */
    fun topoForResidual(
        ref: NinaPolarMath.SolvePoint,
        initAzErr: Double, initAltErr: Double,
        resAzErr: Double, resAltErr: Double,
        epoch: Long, site: NinaAstro.Site, refraction: NinaAstro.RefractionParams?,
    ): NinaAstro.Topo {
        val axis = NinaPolarMath.axisDirection(site.latitudeDeg >= 0.0, abs(site.latitudeDeg), initAzErr, initAltErr)
        val refVec = NinaPolarMath.trackedField(ref, epoch, site, refraction, NinaPolarMath.VecNWZ.fromTopo(axis))
        return NinaPolarMath.rotateForResidual(refVec, initAzErr, initAltErr, resAzErr, resAltErr).toTopo()
    }

    private fun solve2x2(a00: Double, a01: Double, a11: Double, b0: Double, b1: Double): Pair<Double, Double>? {
        val det = a00 * a11 - a01 * a01
        if (abs(det) <= MIN_EIGENVALUE || !det.isFinite()) return null
        val x0 = (a11 * b0 - a01 * b1) / det
        val x1 = (a00 * b1 - a01 * b0) / det
        if (!x0.isFinite() || !x1.isFinite()) return null
        return x0 to x1
    }
}

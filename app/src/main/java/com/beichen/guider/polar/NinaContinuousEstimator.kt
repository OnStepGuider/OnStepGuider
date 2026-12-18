package com.beichen.guider.polar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 连续极轴误差估计器 —— 忠实移植自IndigoObservatory ContinuousPolarErrorEstimator.kt（源自 NINA TPPA）。
 *
 * 三点法只测初始误差。之后用户拧螺丝，每来一帧新解析就回答反问题：
 * 「当前还剩多少方位/高度误差？」——用阻尼 Gauss-Newton 迭代，前向模型是
 * 「绕天顶转方位 + 绕西轴转高度」的旋钮运动学，种子沿用上一帧结果。
 *
 * 这是你原实现最缺的一块：原来只是把三个名义点重拍再拟合，不是逐帧反解残差。
 */
object NinaContinuousEstimator {
    private const val DERIVATIVE_STEP_DEG = 1.0 / 720.0  // 5 角秒
    private const val MAX_ITERATIONS = 20
    private const val MIN_EIGENVALUE = 1e-12
    private const val MAX_CONDITION = 1e6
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
        val observed = NinaAstro.j2000ToTopocentric(
            currentFrame.raDeg, currentFrame.decDeg, currentFrame.epochMillis,
            site, determination.refraction,
        )

        var azErr = seedAzDeg
        var altErr = seedAltDeg
        var lambda = 1e-3
        var cost = cost(determination, observed, currentFrame.epochMillis, site, azErr, altErr)
        var lastSystem: Normal? = null

        for (iteration in 0 until MAX_ITERATIONS) {
            val system = normalEquations(determination, observed, currentFrame.epochMillis, site, azErr, altErr)
                ?: return Estimate(false, azErr, altErr, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
            lastSystem = system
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
                val candCost = cost(determination, observed, currentFrame.epochMillis, site, candAz, candAlt)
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

        val final = normalEquations(determination, observed, currentFrame.epochMillis, site, azErr, altErr)
            ?: lastSystem
            ?: return Estimate(false, azErr, altErr, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        return Estimate(final.cond <= MAX_CONDITION, azErr, altErr, final.cond, final.residualArcSec)
    }

    private data class Normal(val a00: Double, val a01: Double, val a11: Double, val g0: Double, val g1: Double, val cond: Double, val residualArcSec: Double)

    private fun cost(d: NinaPolarMath.Determination, observed: NinaAstro.Topo, epoch: Long, site: NinaAstro.Site, azErr: Double, altErr: Double): Double {
        val r = residual(d, observed, epoch, site, azErr, altErr) ?: return Double.POSITIVE_INFINITY
        return 0.5 * (r.first * r.first + r.second * r.second)
    }

    private fun normalEquations(d: NinaPolarMath.Determination, observed: NinaAstro.Topo, epoch: Long, site: NinaAstro.Site, azErr: Double, altErr: Double): Normal? {
        val r = residual(d, observed, epoch, site, azErr, altErr) ?: return null
        val dAz = differentiate(d, observed, epoch, site, azErr, altErr, true) ?: return null
        val dAlt = differentiate(d, observed, epoch, site, azErr, altErr, false) ?: return null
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

    private fun differentiate(d: NinaPolarMath.Determination, observed: NinaAstro.Topo, epoch: Long, site: NinaAstro.Site, azErr: Double, altErr: Double, azDeriv: Boolean): Pair<Double, Double>? {
        val h = DERIVATIVE_STEP_DEG
        val pos = (if (azDeriv) residual(d, observed, epoch, site, azErr + h, altErr)
                   else residual(d, observed, epoch, site, azErr, altErr + h)) ?: return null
        val neg = (if (azDeriv) residual(d, observed, epoch, site, azErr - h, altErr)
                   else residual(d, observed, epoch, site, azErr, altErr - h)) ?: return null
        val s = 1.0 / (2.0 * h)
        return (pos.first - neg.first) * s to (pos.second - neg.second) * s
    }

    /** 预测与观测在小角尺度下的差：方位乘平均高度 cos 使两分量同量纲（真实角位移）。 */
    private fun residual(d: NinaPolarMath.Determination, observed: NinaAstro.Topo, epoch: Long, site: NinaAstro.Site, azErr: Double, altErr: Double): Pair<Double, Double>? {
        val ref = d.referenceFrame
        val predicted = topoForResidual(ref, d.initial.azimuthErrorDeg, d.initial.altitudeErrorDeg, azErr, altErr, epoch, site, d.refraction)
        val meanAlt = 0.5 * (predicted.altitudeDeg + observed.altitudeDeg) * PI / 180.0
        val rAz = NinaAstro.normSignedDeg(predicted.azimuthDeg - observed.azimuthDeg) * cos(meanAlt)
        val rAlt = predicted.altitudeDeg - observed.altitudeDeg
        if (!rAz.isFinite() || !rAlt.isFinite()) return null
        return rAz to rAlt
    }

    /** 给定残余误差，前向模型：把参考视场从初始误差姿态变换到残余误差姿态，得到其观测地平位置。 */
    fun topoForResidual(
        ref: NinaPolarMath.SolvePoint,
        initAzErr: Double, initAltErr: Double,
        resAzErr: Double, resAltErr: Double,
        epoch: Long, site: NinaAstro.Site, refraction: NinaAstro.RefractionParams?,
    ): NinaAstro.Topo {
        // 关键：参考视场必须在【当前帧历元 epoch】归算，与 residual() 里 observed 的历元一致。
        // 若误用 ref.epochMillis（测量时刻），真实模式下预测/观测相差地球自转量，
        // 20 分钟即可把方位误差污染 ~3.8°，用户越拧越乱；演示模式历元固定故此前未暴露。
        val reference = NinaAstro.j2000ToTopocentric(ref.raDeg, ref.decDeg, epoch, site, refraction)
        val refVec = NinaPolarMath.VecNWZ.fromTopo(reference)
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

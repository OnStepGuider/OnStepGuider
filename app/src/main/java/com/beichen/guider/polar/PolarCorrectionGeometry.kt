package com.beichen.guider.polar

/**
 * 校正几何 —— 移植自IndigoObservatory PolarCorrectionGeometry.kt（适配地平线上的 NinaPolarMath / SolveWcs）。
 *
 * 跟踪视场里的一颗参考星，把「拧完方位/高度螺丝后它会移动到哪里」投影回图像：
 *   - reference：参考星当前像素位置（十字）
 *   - azimuth：只把方位误差拧到 0 后的位置（A）
 *   - target：方位与高度误差都拧到 0 后的目标位置（圆环）
 *   - altitude：只把高度误差拧到 0 后的位置
 * 画面上把参考星移向 target 即完成极轴校准。
 */
data class PolarCorrectionGeometry(
    val width: Int,
    val height: Int,
    val reference: PlateSolveMath.Xy,
    val azimuth: PlateSolveMath.Xy,
    val target: PlateSolveMath.Xy,
    val altitude: PlateSolveMath.Xy,
) {
    val vertices: List<PlateSolveMath.Xy> get() = listOf(reference, azimuth, target, altitude)
    val targetOutsideImage: Boolean
        get() = target.x < -0.5 || target.y < -0.5 || target.x > width - 0.5 || target.y > height - 0.5
}

/**
 * 计算校正几何。没有 WCS（无法投影）时返回 null。
 *
 * @param determination 三点测定的误差模型
 * @param current 当前实时残余误差估计
 * @param wcs 当前帧的简化 WCS（来自 PlateSolve）
 * @param capturedAt 当前帧拍摄时刻（epochMillis）
 * @param site 观测站点
 * @param referenceDirection 可选：上一帧保留的参考方向（参考星离开画面时自动换锚）
 */
fun correctionGeometry(
    determination: NinaPolarMath.Determination,
    current: NinaPolarMath.AlignmentResult,
    wcs: PlateSolveMath.Wcs,
    capturedAt: Long,
    site: NinaAstro.Site,
    referenceDirection: NinaAstro.Equatorial? = null,
): PolarCorrectionGeometry? {
    val initial = determination.initial
    val referenceSky = correctionReference(determination, wcs, referenceDirection)
    val referencePx = wcs.pixel(referenceSky.raDeg, referenceSky.decDeg) ?: return null
    val starTopo = NinaAstro.j2000ToTopocentric(
        referenceSky.raDeg, referenceSky.decDeg, capturedAt, site, determination.refraction,
    )
    val star = NinaPolarMath.VecNWZ.fromTopo(starTopo)

    fun destination(residualAzimuth: Double, residualAltitude: Double): PlateSolveMath.Xy? {
        // 星点相对视准轴的移动方向与视准轴相反：先逆旋到「拧螺丝前」，再正旋到当前残余姿态
        val destinationRay = NinaPolarMath.rotateForResidual(
            star,
            initial.azimuthErrorDeg, initial.altitudeErrorDeg,
            residualAzimuth, residualAltitude, inverse = true,
        )
        val virtual = NinaPolarMath.rotateForResidual(
            destinationRay,
            initial.azimuthErrorDeg, initial.altitudeErrorDeg,
            current.azimuthErrorDeg, current.altitudeErrorDeg, inverse = false,
        )
        val topo = virtual.toTopo()
        val eq = NinaAstro.topocentricToJ2000(
            topo.altitudeDeg, topo.azimuthDeg, capturedAt, site, determination.refraction,
        )
        return wcs.pixel(eq.raDeg, eq.decDeg)
    }

    val azimuth = destination(0.0, current.altitudeErrorDeg) ?: return null
    val target = destination(0.0, 0.0) ?: return null
    val altitude = destination(current.azimuthErrorDeg, 0.0) ?: return null
    return PolarCorrectionGeometry(wcs.width, wcs.height, referencePx, azimuth, target, altitude)
}

/** 参考星离开当前画面时，改用画面中心方向作为新锚点。 */
private fun correctionReference(
    determination: NinaPolarMath.Determination,
    wcs: PlateSolveMath.Wcs,
    preferred: NinaAstro.Equatorial?,
): NinaAstro.Equatorial {
    val fallback = NinaAstro.Equatorial(
        determination.referenceFrame.raDeg, determination.referenceFrame.decDeg,
    )
    val reference = preferred ?: fallback
    val pixel = wcs.pixel(reference.raDeg, reference.decDeg)
    return if (pixel != null && pixel.x in -0.5..(wcs.width - 0.5) && pixel.y in -0.5..(wcs.height - 0.5)) {
        reference
    } else {
        val center = wcs.direction(PlateSolveMath.Xy((wcs.width - 1) / 2.0, (wcs.height - 1) / 2.0))
        if (center != null) NinaAstro.Equatorial(center.raDeg, center.decDeg) else fallback
    }
}

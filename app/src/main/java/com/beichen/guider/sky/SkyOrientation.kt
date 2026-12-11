package com.beichen.guider.sky

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 手机姿态 → 天球坐标（高度/方位），用来「举起手机对着天」找星。
 *
 * 数学口径（Android 官方 getRotationMatrix 定义）：
 *   R 把「设备坐标」旋转到「世界坐标」，世界坐标轴为 x=东、y=北、z=天顶（ENU）。
 *   把设备 +Z 轴（屏幕法线朝外，也就是用户这一侧）转过去，得到世界向量 (R[2], R[5], R[8])；
 *   后置摄像头朝向是 −Z，所以相机指向 = (−R[2], −R[5], −R[8])。
 *     高度 alt = asin(−R[8])
 *     方位 az  = atan2(−R[2], −R[5])，即从正北顺时针量（0=北、90=东），与本 App 的方位口径一致
 *
 * 磁北偏差：旋转矢量本身以磁北为基准，按站点经纬度用 GeomagneticField 取磁偏角，加回真北。
 * 输出做指数平滑（方位按最短弧），否则手的抖动会让画面像地震。
 */
class SkyOrientation(context: Context, private val onDir: (alt: Double, az: Double) -> Unit) :
    SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val R = FloatArray(9)
    private val I = FloatArray(9)
    private val accV = FloatArray(3)
    private val magV = FloatArray(3)
    private var hasAcc = false
    private var hasMag = false

    private var decl = 0.0
    private var altS = Double.NaN
    private var azS = Double.NaN
    private var lastEmit = 0L

    /** 有没有可用的传感器（旋转矢量优先，其次加速度+磁力计） */
    val available: Boolean get() = rotSensor != null || (accSensor != null && magSensor != null)
    /** 是否在用退路方案（加速度+磁力计），界面上提示用户精度会差一些 */
    val fallback: Boolean get() = rotSensor == null && accSensor != null && magSensor != null

    fun setSite(latDeg: Double, lonDeg: Double) {
        runCatching {
            decl = GeomagneticField(
                latDeg.toFloat(), lonDeg.toFloat(), 0f, System.currentTimeMillis()
            ).declination.toDouble()
        }
    }

    fun start() {
        altS = Double.NaN
        azS = Double.NaN
        hasAcc = false
        hasMag = false
        if (rotSensor != null) {
            sm.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            accSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                if (e.values.size < 3) return
                SensorManager.getRotationMatrixFromVector(R, e.values)
                emit()
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(e.values, 0, accV, 0, 3)
                hasAcc = true
                if (hasMag) emitFromAccMag()
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(e.values, 0, magV, 0, 3)
                hasMag = true
                if (hasAcc) emitFromAccMag()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun emitFromAccMag() {
        // 加速度模长太小时姿态解算会病态（手机在桌面上抖），直接跳过
        val a = sqrt(accV[0] * accV[0] + accV[1] * accV[1] + accV[2] * accV[2])
        if (a < 1f) return
        if (!SensorManager.getRotationMatrix(R, I, accV, magV)) return
        emit()
    }

    private fun emit() {
        // 相机指向的地平坐标：见 SkyMath.cameraAltAz 的推导
        val (rawAlt, rawAz) = SkyMath.cameraAltAz(R, decl)
        var alt = rawAlt
        var az = rawAz

        if (altS.isNaN() || azS.isNaN()) {
            altS = alt
            azS = az
        } else {
            altS += (alt - altS) * 0.18
            val dAz = SkyMath.norm180(az - azS)
            azS = SkyMath.norm360(azS + dAz * 0.18)
            alt = altS
            az = azS
        }

        val now = System.currentTimeMillis()
        if (now - lastEmit < 40) return        // 最高 25 帧/秒，够顺滑又不烧电
        lastEmit = now
        if (abs(alt) > 91.0) return
        onDir(altS.coerceIn(-89.9, 89.9), azS)
    }
}

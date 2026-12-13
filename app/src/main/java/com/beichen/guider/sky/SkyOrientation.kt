package com.beichen.guider.sky

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import java.lang.ref.WeakReference
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 手机 3D 姿态 → 屏幕对齐的天球相机正交基（参考 Stellarium Web Engine / 四元数 SLERP 架构）。
 *
 * 彻底解决旧版欧拉角 (alt, az) 方案的三大顽疾：
 * 1. **横竖屏切换上下/左右反转**：实时读取当前 Display.rotation（0°/90°/180°/270°），
 *    直接把传感器坐标系重映射到屏幕坐标系 (uR=右, uU=上, uZ=前)，切屏瞬间零延迟对齐；
 * 2. **天顶万向锁与侧倾错位**：全程在三维单位四元数空间做球面线性插值（SLERP），
 *    举过头顶（alt→90°）或歪斜手持手机都能 1:1 丝滑贴合真实星空；
 * 3. **抖动与拖影矛盾**：按真实时间步长 dt 与角速度自适应调节时间常数 τ
 *    （静止时抑抖稳如脚架，快速扫天时低延迟跟手），最高 60 FPS 输出。
 */
class SkyOrientation(
    context: Context,
    private val onPose: (pose: SkyPose) -> Unit,
) : SensorEventListener {

    data class SkyPose(
        val basis: SkyMath.CameraBasis,
        val altDeg: Double,
        val azDeg: Double,
        val rollDeg: Double,
        val displayRotation: Int,
    )

    private val uiCtxRef = WeakReference(context)
    private val appCtx = context.applicationContext
    private val dm = appCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val sm = appCtx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val rotMatrix = FloatArray(9)
    private val inclMatrix = FloatArray(9)
    private val accV = FloatArray(3)
    private val magV = FloatArray(3)
    private var hasAcc = false
    private var hasMag = false

    @Volatile
    private var decl = 0.0

    @Volatile
    private var cachedDisplayRotation: Int = readDisplayRotation()

    private var smoothQuat: SkyMath.Quat? = null
    private var lastDisplayRotation = -1
    private var lastSensorNs = 0L
    private var lastEmitNs = 0L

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

    /** 屏幕旋转（onConfigurationChanged）时主动刷新当前屏幕方向，避免旧方向残留 */
    fun refreshDisplayRotation() {
        cachedDisplayRotation = readDisplayRotation()
    }

    @Suppress("DEPRECATION")
    private fun readDisplayRotation(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            uiCtxRef.get()?.let { uiCtx ->
                runCatching { uiCtx.display?.rotation }.getOrNull()?.let { return it }
            }
        }
        runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation }.getOrNull()?.let { return it }
        return runCatching { wm.defaultDisplay?.rotation }.getOrNull() ?: Surface.ROTATION_0
    }

    fun start() {
        smoothQuat = null
        lastDisplayRotation = -1
        lastSensorNs = 0L
        lastEmitNs = 0L
        hasAcc = false
        hasMag = false
        refreshDisplayRotation()
        if (rotSensor != null) {
            sm.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            accSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                if (e.values.size < 3) return
                SensorManager.getRotationMatrixFromVector(rotMatrix, e.values)
                emit(e.timestamp)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(e.values, 0, accV, 0, 3)
                hasAcc = true
                if (hasMag) emitFromAccMag(e.timestamp)
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(e.values, 0, magV, 0, 3)
                hasMag = true
                if (hasAcc) emitFromAccMag(e.timestamp)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun emitFromAccMag(timestampNs: Long) {
        val a = sqrt(accV[0] * accV[0] + accV[1] * accV[1] + accV[2] * accV[2])
        if (a < 1f) return
        if (!SensorManager.getRotationMatrix(rotMatrix, inclMatrix, accV, magV)) return
        emit(timestampNs)
    }

    private fun emit(timestampNs: Long) {
        val rotation = readDisplayRotation()
        cachedDisplayRotation = rotation
        val rawBasis = SkyMath.cameraBasisFromRotationMatrix(rotMatrix, rotation, decl)
        val rawQuat = SkyMath.Quat.fromCameraBasis(rawBasis)

        val nowNs = if (timestampNs > 0L) timestampNs else System.nanoTime()
        val prev = smoothQuat
        val q = if (prev == null || rotation != lastDisplayRotation) {
            // 首次读数或刚发生横竖屏旋转：直接对齐新屏幕坐标系，不做 90° 慢速甩尾
            rawQuat
        } else {
            val dtSec = ((nowNs - lastSensorNs) / 1_000_000_000.0).coerceIn(0.002, 0.20)
            val diffDeg = prev.angleDegTo(rawQuat)
            // 自适应时间常数：微小手抖时强平滑，主动转机寻星时极速响应
            val tau = when {
                diffDeg < 0.8 -> 0.14
                diffDeg > 6.0 -> 0.025
                else -> 0.14 - (diffDeg - 0.8) / 5.2 * (0.14 - 0.025)
            }
            val alpha = 1.0 - exp(-dtSec / tau)
            prev.slerp(rawQuat, alpha)
        }
        smoothQuat = q
        lastDisplayRotation = rotation
        lastSensorNs = nowNs

        // 最高 60 FPS（~16ms），顺滑贴手又避免在 400Hz 传感器上空耗
        if (lastEmitNs != 0L && nowNs - lastEmitNs < 16_000_000L) return
        lastEmitNs = nowNs

        val basis = q.toCameraBasis()
        val (alt, az, roll) = basis.toAltAzRoll()
        if (!alt.isFinite() || !az.isFinite()) return
        onPose(SkyPose(basis, alt.coerceIn(-89.9, 89.9), az, roll, rotation))
    }
}

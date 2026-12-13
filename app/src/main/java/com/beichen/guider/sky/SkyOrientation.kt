package com.beichen.guider.sky

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import java.lang.ref.WeakReference
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 手机 3D 姿态 → 屏幕对齐的天球相机正交基（参考 Stellarium Web Engine / 四元数 SLERP 架构）。
 *
 * 关键加固：
 * 1. **实时 DisplayListener + View.display 优先级**：监听 DisplayManager 旋转回调，连
 *    `ROTATION_90 ↔ ROTATION_270`（180° 左右横屏翻转，系统不触发 onConfigurationChanged）也能瞬间同步；
 * 2. **三维四元数 SLERP**：无天顶万向锁，静止抑抖、扫天 60 FPS 跟手；
 * 3. **磁力计精度监测**：若磁力计未校准或受强磁干扰，通过 [SkyPose.lowAccuracy] 及时提示画 8 字校准。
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
        val lowAccuracy: Boolean = false,
    )

    private val uiCtxRef = WeakReference(context)
    private val appCtx = context.applicationContext
    private val dm = appCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val sm = appCtx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 优先从实际承载星图的 View.display 读窗口旋转角，避免多窗口/兼容缩放下与默认屏幕错位 */
    @Volatile
    var viewDisplayRotationProvider: (() -> Int?)? = null

    private val rotMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val inclMatrix = FloatArray(9)
    private val accV = FloatArray(3)
    private val magV = FloatArray(3)
    private var hasAcc = false
    private var hasMag = false

    @Volatile
    private var decl = 0.0

    @Volatile
    private var cachedDisplayRotation: Int = readDisplayRotation()

    @Volatile
    private var lowAccuracy = false

    private var smoothQuat: SkyMath.Quat? = null
    private var lastDisplayRotation = -1
    private var lastSensorNs = 0L
    private var lastEmitNs = 0L

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                refreshDisplayRotation()
            }
        }
    }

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

    /** 屏幕旋转（含 90°↔270° 翻转）时主动刷新当前屏幕方向 */
    fun refreshDisplayRotation() {
        cachedDisplayRotation = readDisplayRotation()
    }

    @Suppress("DEPRECATION")
    private fun readDisplayRotation(): Int {
        runCatching { viewDisplayRotationProvider?.invoke() }.getOrNull()?.let { return it }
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
        lowAccuracy = false
        refreshDisplayRotation()
        // 运行时一次性自检 Android SensorManager.remapCoordinateSystem 矩阵映射，便于真机排错
        runCatching {
            val id = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
            val r90 = FloatArray(9)
            val r270 = FloatArray(9)
            SensorManager.remapCoordinateSystem(id, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, r90)
            SensorManager.remapCoordinateSystem(id, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, r270)
            android.util.Log.i(
                "SkyOrientation",
                "remap90=${r90.joinToString(",")} remap270=${r270.joinToString(",")} rot=$cachedDisplayRotation"
            )
        }
        runCatching { dm?.registerDisplayListener(displayListener, mainHandler) }
        if (rotSensor != null) {
            sm.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            accSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    fun stop() {
        sm.unregisterListener(this)
        runCatching { dm?.unregisterDisplayListener(displayListener) }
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

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD || sensor?.type == Sensor.TYPE_ROTATION_VECTOR) {
            lowAccuracy = accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
        }
    }

    private fun emitFromAccMag(timestampNs: Long) {
        val a = sqrt(accV[0] * accV[0] + accV[1] * accV[1] + accV[2] * accV[2])
        if (a < 1f) return
        if (!SensorManager.getRotationMatrix(rotMatrix, inclMatrix, accV, magV)) return
        emit(timestampNs)
    }

    private fun emit(timestampNs: Long) {
        val rotation = readDisplayRotation()
        cachedDisplayRotation = rotation

        // 直接使用 Android 官方 SensorManager.remapCoordinateSystem 按当前屏幕旋转角重映射设备坐标系，
        // 彻底避免不同 ROM / 旋转定义下的手工轴号误判：
        //   ROTATION_0   -> (AXIS_X,       AXIS_Y)
        //   ROTATION_90  -> (AXIS_Y,       AXIS_MINUS_X)
        //   ROTATION_180 -> (AXIS_MINUS_X, AXIS_MINUS_Y)
        //   ROTATION_270 -> (AXIS_MINUS_Y, AXIS_X)
        val okRemap = when (rotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remappedMatrix
            )
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remappedMatrix
            )
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remappedMatrix
            )
            else -> {
                System.arraycopy(rotMatrix, 0, remappedMatrix, 0, 9)
                true
            }
        }
        val rawBasis = if (okRemap) {
            SkyMath.cameraBasisFromScreenMatrix(remappedMatrix, decl)
        } else {
            SkyMath.cameraBasisFromRotationMatrix(rotMatrix, rotation, decl)
        }
        val rawQuat = SkyMath.Quat.fromCameraBasis(rawBasis)

        val nowNs = if (timestampNs > 0L) timestampNs else System.nanoTime()
        val prev = smoothQuat
        val q = if (prev == null || rotation != lastDisplayRotation) {
            // 首次读数或刚发生横竖屏旋转：直接对齐新屏幕坐标系，不做 90°/180° 甩尾
            rawQuat
        } else {
            val dtSec = ((nowNs - lastSensorNs) / 1_000_000_000.0).coerceIn(0.002, 0.20)
            val diffDeg = prev.angleDegTo(rawQuat)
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

        if (lastEmitNs != 0L && nowNs - lastEmitNs < 16_000_000L) return
        lastEmitNs = nowNs

        val basis = q.toCameraBasis()
        val (alt, az, roll) = basis.toAltAzRoll()
        if (!alt.isFinite() || !az.isFinite()) return
        onPose(SkyPose(basis, alt.coerceIn(-89.9, 89.9), az, roll, rotation, lowAccuracy))
    }
}

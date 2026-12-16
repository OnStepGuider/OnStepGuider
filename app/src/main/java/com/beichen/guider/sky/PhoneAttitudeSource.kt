package com.beichen.guider.sky

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 手机姿态跟随（AR 观星）的传感器源。
 *
 * 优先用 TYPE_ROTATION_VECTOR；部分机型只提供 TYPE_GEOMAGNETIC_ROTATION_VECTOR，
 * 或只有加速度计+磁力计，这里都做兜底，避免“按钮亮了但完全没数据”。
 *
 * Android 旋转矩阵按行主序存放：
 *   R = [m0 m1 m2
 *        m3 m4 m5
 *        m6 m7 m8]
 * 世界系为 ENU（东/北/天）。举手机观星时视线取设备 -Z（背面摄像头/屏幕背面法线），
 * 其世界方向 = 矩阵第三列取负 = [-m2, -m5, -m8]。
 *
 * 注意：不再用 event.timestamp 推算 UTC——不同厂商的 timestamp 时间基准并不统一，
 * 老代码在部分机型上会把所有样本判为过期而全丢弃，表现为“功能完全没反应”。
 * 这里统一在收到事件时用 System.currentTimeMillis() 打时间，并以 40ms 节流。
 */
class PhoneAttitudeSource(context: Context) : SensorEventListener {

    private val sensorManager = context.applicationContext
        .getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val geomagneticRotationSensor: Sensor? = runCatching {
        sensorManager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    }.getOrNull()
    private val accelerometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magnetometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private var listener: ((azimuthDeg: Double, altitudeDeg: Double, utcMs: Long) -> Unit)? = null
    private var running = false
    private var lastPushMs = 0L
    private var declinationDeg = 0.0

    private var mode = MODE_NONE
    private var accelValues: FloatArray? = null
    private var magValues: FloatArray? = null
    private var eventCount = 0

    // 传感器回调放到独立线程，避免 20Hz 事件直接压主线程/Choreographer。
    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null

    private fun ensureSensorHandler(): Handler {
        sensorHandler?.let { return it }
        val thread = HandlerThread("PhoneAttitudeSensor").apply { start() }
        sensorThread = thread
        return Handler(thread.looper).also { sensorHandler = it }
    }

    /** 是否有任意可用姿态来源（真机基本都有；极老机型可用加速度计+磁力计兜底）。 */
    val available: Boolean
        get() = rotationSensor != null || geomagneticRotationSensor != null ||
            (accelerometer != null && magnetometer != null)

    /** 供诊断显示当前实际使用的传感器。 */
    val sensorLabel: String
        get() = when (mode) {
            MODE_ROTATION -> "旋转矢量"
            MODE_GEOMAGNETIC -> "地磁旋转矢量"
            MODE_ACCEL_MAG -> "加速度计+磁力计"
            else -> "无可用姿态传感器"
        }

    /**
     * @param latitudeDeg 观测地纬度，用于磁偏角修正
     * @param longitudeDeg 观测地经度（东经为正）
     */
    fun start(
        latitudeDeg: Double,
        longitudeDeg: Double,
        onAttitude: (azimuthDeg: Double, altitudeDeg: Double, utcMs: Long) -> Unit,
    ): Boolean {
        if (!available) return false
        val now = System.currentTimeMillis()
        declinationDeg = runCatching {
            GeomagneticField(
                latitudeDeg.toFloat(), longitudeDeg.toFloat(), 0f, now
            ).declination.toDouble()
        }.getOrDefault(0.0)

        listener = onAttitude
        lastPushMs = 0L
        accelValues = null
        magValues = null
        eventCount = 0

        val handler = ensureSensorHandler()
        val ok: Boolean
        when {
            rotationSensor != null -> {
                mode = MODE_ROTATION
                ok = sensorManager.registerListener(this, rotationSensor, SAMPLE_PERIOD_US, handler)
            }
            geomagneticRotationSensor != null -> {
                mode = MODE_GEOMAGNETIC
                ok = sensorManager.registerListener(this, geomagneticRotationSensor, SAMPLE_PERIOD_US, handler)
            }
            else -> {
                mode = MODE_ACCEL_MAG
                val acc = accelerometer!!
                val mag = magnetometer!!
                val a = sensorManager.registerListener(this, acc, SAMPLE_PERIOD_US, handler)
                val m = sensorManager.registerListener(this, mag, SAMPLE_PERIOD_US, handler)
                ok = a && m
                if (!ok) {
                    accelerometer?.let { sensorManager.unregisterListener(this, it) }
                    magnetometer?.let { sensorManager.unregisterListener(this, it) }
                }
            }
        }
        running = ok
        Log.i(TAG, "start mode=$sensorLabel ok=$ok declination=${"%.2f".format(declinationDeg)}")
        return ok
    }

    fun stop() {
        running = false
        sensorManager.unregisterListener(this)
        rotationSensor?.let { sensorManager.unregisterListener(this, it) }
        geomagneticRotationSensor?.let { sensorManager.unregisterListener(this, it) }
        accelerometer?.let { sensorManager.unregisterListener(this, it) }
        magnetometer?.let { sensorManager.unregisterListener(this, it) }
        listener = null
        mode = MODE_NONE
        sensorHandler = null
        sensorThread?.quitSafely()
        sensorThread = null
        Log.i(TAG, "stop")
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (!running || listener == null) return
        val matrix = FloatArray(9)
        when (mode) {
            MODE_ROTATION, MODE_GEOMAGNETIC -> {
                if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
                    event.sensor.type != Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR
                ) return
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
            }
            MODE_ACCEL_MAG -> {
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> accelValues = event.values.copyOf()
                    Sensor.TYPE_MAGNETIC_FIELD -> magValues = event.values.copyOf()
                    else -> return
                }
                val a = accelValues ?: return
                val m = magValues ?: return
                if (!SensorManager.getRotationMatrix(matrix, null, a, m)) return
            }
            else -> return
        }

        if (matrix.any { !it.isFinite() }) return

        // 跟手优先：dpr=1 已根治渲染开销，这里放宽到 ~60Hz，减少姿态到屏幕的延迟。
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastPushMs < MIN_INTERVAL_MS) return
        lastPushMs = nowMs

        // 设备 -Z 在 ENU 世界系的方向（行主序矩阵第三列取负）。
        val east = -matrix[2].toDouble()
        val north = -matrix[5].toDouble()
        val up = -matrix[8].toDouble()
        val len = sqrt(east * east + north * north + up * up)
        if (len < 0.5) return

        val altitude = Math.toDegrees(asin((up / len).coerceIn(-1.0, 1.0)))
        var azimuth = Math.toDegrees(atan2(east, north)) + declinationDeg
        azimuth = ((azimuth % 360.0) + 360.0) % 360.0

        eventCount++
        if (eventCount <= 3 || eventCount % 100 == 0) {
            Log.d(
                TAG,
                "attitude#$eventCount sensor=${event.sensor.name} " +
                    "az=${"%.1f".format(azimuth)} alt=${"%.1f".format(altitude)}"
            )
        }
        listener?.invoke(azimuth, altitude, nowMs)
    }

    companion object {
        private const val TAG = "PhoneAttitude"
        private const val SAMPLE_PERIOD_US = 16_000   // ~60Hz 采样，跟手优先
        private const val MIN_INTERVAL_MS = 16L       // ~60Hz 推送上限，把姿态延迟降到最低
        private const val MODE_NONE = 0
        private const val MODE_ROTATION = 1
        private const val MODE_GEOMAGNETIC = 2
        private const val MODE_ACCEL_MAG = 3
    }
}

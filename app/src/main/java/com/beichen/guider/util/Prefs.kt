package com.beichen.guider.util

import com.beichen.guider.camera.astro.DepthMode
import com.beichen.guider.guide.StarSaturation
import com.beichen.guider.guide.GuideExposureOptions
import com.beichen.guider.guide.DitherOptions
import com.beichen.guider.link.BluetoothProtocol
import com.beichen.guider.dslr.RawStretch
import com.beichen.guider.observing.ObservingOptions
import com.beichen.guider.observing.ThermalMode
import com.beichen.guider.observing.WorkspaceMode
import com.beichen.guider.onstep.FocusUnit

import android.content.Context
import androidx.core.content.edit
import com.beichen.guider.camera.UvcConfig
import com.beichen.guider.camera.UvcDenoise
import java.util.Locale

// 旧版用系统区域格式化前六项，后续矩阵字段则始终以逗号分隔、点号作小数点。
// 只规范格式完全吻合的指纹，保留原始参数、校准矩阵和 UVC 设备标识。
private val legacyFingerprint = Regex(
    """^\p{Nd}+([.,\u066B])\p{Nd}\|\p{Nd}+\1\p{Nd}{2}\|\p{Nd}+\|\p{Nd}+\1\p{Nd}{3}\|\p{Nd}+\|\p{Nd}+(?=,|$)"""
)

internal fun normalizeCalibrationPrefix(raw: String): String {
    if (raw.isEmpty() || (raw.first() in '0'..'9' && '.' in raw.substringBefore('|'))) return raw
    val prefix = legacyFingerprint.find(raw)?.value ?: return raw
    return buildString(raw.length) {
        for (ch in prefix) append(when (ch) {
            ',', '\u066B' -> '.'
            else -> ch.digitToIntOrNull()?.digitToChar() ?: ch
        })
        append(raw, prefix.length, raw.length)
    }
}

/**
 * 轻量参数存储。全部是非敏感参量，用 SharedPreferences 就够，不引 DataStore。
 * 用法：Prefs(context).let { it.host = "192.168.0.1" }
 */
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("guider_prefs", Context.MODE_PRIVATE)

    internal var guideNotificationAsked: Boolean
        get() = sp.getBoolean("guide_notification_asked", false)
        set(value) = sp.edit { putBoolean("guide_notification_asked", value) }

    private inline fun <reified T : Enum<T>> choice(key: String, default: T): T {
        val name = sp.getString(key, null) ?: return default
        return enumValues<T>().firstOrNull { it.name == name } ?: default
    }

    internal var focusUnit: FocusUnit
        get() = choice("motor_focus_unit", FocusUnit.STEPS)
        set(value) = sp.edit { putString("motor_focus_unit", value.name) }

    internal val guideLiveUpdates get() = sp.getBoolean("guide_live_updates", true)
    internal val rawStretch: RawStretch
        get() {
            val default = RawStretch()
            return RawStretch(
                choice("raw14_stretch", default.mode),
                sp.getInt("raw14_black", default.black),
                sp.getInt("raw14_white", default.white),
                sp.getFloat("raw14_gamma", default.gamma),
            ).validated()
        }

    internal var observing: ObservingOptions
        get() = ObservingOptions(
            guideLiveUpdates, sp.getBoolean("guide_auto_pip", false),
            choice("phone_thermal", ThermalMode.AUTO), choice("guide_layout", WorkspaceMode.AUTO),
            rawStretch,
        )
        set(value) = sp.edit {
            putBoolean("guide_live_updates", value.liveUpdates)
            putBoolean("guide_auto_pip", value.autoPip)
            putString("phone_thermal", value.thermal.name)
            putString("guide_layout", value.workspace.name)
            val stretch = value.stretch.validated()
            putString("raw14_stretch", stretch.mode.name)
            putInt("raw14_black", stretch.black)
            putInt("raw14_white", stretch.white)
            putFloat("raw14_gamma", stretch.gamma)
        }

    internal var developerMode: Boolean
        get() = sp.getBoolean("developer_mode", false)
        set(value) = sp.edit { putBoolean("developer_mode", value) }

    internal var uvcDenoise: UvcDenoise
        get() = UvcDenoise(
            frames = when (sp.getInt("uvc_average", 4)) { 1 -> 1; 8 -> 8; else -> 4 },
            hotPixels = sp.getBoolean("uvc_hot_pixels", true),
            median = sp.getBoolean("uvc_median", false),
        )
        set(v) = sp.edit().putInt("uvc_average", v.frames)
            .putBoolean("uvc_hot_pixels", v.hotPixels).putBoolean("uvc_median", v.median).apply()

    /** 0 跟随直方图，128 约两倍亮度，255 原始亮度。仅供显示使用。 */
    var uvcWhitePoint: Int
        get() = sp.getInt("uvc_white_point", 0)
        set(v) = sp.edit().putInt("uvc_white_point", v).apply()

    // ---- 连接参数 ----
    var host: String
        get() = sp.getString("host", "192.168.0.1") ?: "192.168.0.1"
        set(v) = sp.edit().putString("host", v).apply()

    /** 端口：OnStep 命令通道默认 9999 */
    var port: Int
        get() = sp.getInt("port", 9999)
        set(v) = sp.edit().putInt("port", v).apply()

    /** USB 串口波特率（固件 SERIAL_A_BAUD_DEFAULT 默认 9600） */
    var baud: Int
        get() = sp.getInt("baud", 9600)
        set(v) = sp.edit().putInt("baud", v).apply()

    // 旧版 ble_addr 在握手前就写入，不作为成功记录。地址只用于本机匹配。
    internal fun bluetoothProtocol(address: String): BluetoothProtocol? {
        val value = sp.getString("mount_bt_${address.uppercase()}", null)
        return BluetoothProtocol.entries.firstOrNull { it.name == value }
    }

    internal fun rememberBluetoothProtocol(address: String, protocol: BluetoothProtocol) {
        sp.edit { putString("mount_bt_${address.uppercase()}", protocol.name) }
    }

    // ---- 导星参数 ----
    /** 导星镜焦距（毫米） */
    var focalMm: Double
        get() = sp.getFloat("focal_mm", 200f).toDouble()
        set(v) = sp.edit().putFloat("focal_mm", v.toFloat()).apply()

    /** 导星相机 CMOS 像元尺寸（微米，例如 ASI120MM = 3.75、ASI290MM = 2.9） */
    var pixelUm: Double
        get() = sp.getFloat("pixel_um", 3.75f).toDouble()
        set(v) = sp.edit().putFloat("pixel_um", v.toFloat()).apply()

    /** 相机 binning（1=不合并，2=2×2 合并，等效像元翻倍） */
    var binning: Int
        get() = sp.getInt("binning", 1)
        set(v) = sp.edit().putInt("binning", v).apply()

    /**
     * 像元比例，角秒 / 像素 = 206.265 × 像元(μm) × binning / 焦距(mm)。
     * 导星的全部物理换算全靠它：像素误差 × 这个值 = 星点偏了多少角秒。
     */
    val pixelScale: Double
        get() {
            val f = focalMm
            val p = pixelUm * binning.coerceIn(1, 4)
            if (f <= 1.0 || p <= 0.1) return 2.0
            return 206.2648 * p / f
        }

    /**
     * 赤道仪脉冲导星速率，单位「倍恒星时」。
     *
     * 这个值不猜、也不让用户填：连上赤道仪后读 :GX90# 读回来（Guide.command.cpp:16-19
     * 返回 rateSelectToRate(pulseRateSelect)，Guide.cpp:246-266 里 1X 就是 1.0），
     * 读不到时沿用上次读到的值，默认 1X。
     */
    var pulseRateX: Double
        get() = sp.getFloat("pulse_rate_x", 1.0f).toDouble()
        set(v) = sp.edit().putFloat("pulse_rate_x", v.toFloat()).apply()

    /** 赤道仪导星速率，角秒/秒（1 倍恒星时 = 15.041″/s） */
    val guideArcsecPerSec: Double
        get() = 15.041 * pulseRateX

    /** 赤道仪每毫秒移动多少角秒 */
    val guideArcsecPerMs: Double
        get() = guideArcsecPerSec / 1000.0

    /** 画界面用的短文本，例如「1.00×（15.04″/s）」 */
    fun pulseRateText(): String = "%.2f×（%.2f″/s）".format(pulseRateX, guideArcsecPerSec)

    // ---- 校准存盘 / 导星行为（对应 PHD2「高级设置 → 导星」页）----

    /**
     * 校准记录（序列化）。
     * PHD2 把校准结果写进 profile，设备没变就自动加载（guider.cpp:1194-1208、myframe.cpp:864-865）。
     * 我们这边只存一份，配一个「指纹」，设备/光学一变就作废。
     */
    var calibrationRecord: String
        get() = normalizeCalibrationPrefix(sp.getString("calib_record", "").orEmpty())
        set(v) = sp.edit().putString("calib_record", normalizeCalibrationPrefix(v)).apply()

    var polarMonitorEnabled: Boolean
        get() = sp.getBoolean("polar_drift_monitor", true)
        set(v) = sp.edit().putBoolean("polar_drift_monitor", v).apply()

    fun assistantHistoryFor(profile: String): String =
        sp.getString("guide_assistant_history_$profile", "") ?: ""

    fun saveAssistantHistory(profile: String, json: String) =
        sp.edit().putString("guide_assistant_history_$profile", json).apply()

    // This is an explicit, per-profile capability for recommendations only.
    fun assistantEncodersFor(profile: String) = sp.getBoolean("assistant_encoders_$profile", false)

    fun setAssistantEncoders(profile: String, enabled: Boolean) =
        sp.edit().putBoolean("assistant_encoders_$profile", enabled).apply()

    /** 上一次导星助手报告（JSON）。新生成的演示报告单独保存，避免覆盖实机记录。 */
    var lastAssistantReport: String
        get() = sp.getString("last_assistant_report", "") ?: ""
        set(v) = sp.edit().putString("last_assistant_report", v).apply()

    var lastDemoAssistantReport: String
        get() = sp.getString("last_demo_assistant_report", "") ?: ""
        set(v) = sp.edit().putString("last_demo_assistant_report", v).apply()

    /** 校准指纹：焦距、像元、binning、导星速率、相机分辨率任何一项变了，旧校准就不再生效 */
    fun calibrationFingerprint(): String = calibrationFingerprint(focalMm, pixelUm, binning, camWidth, camHeight)

    // 编辑设备时也按 SharedPreferences 中的 Float 精度比较，避免保存前后舍入不同。
    internal fun calibrationFingerprint(focal: Double, pixel: Double, bin: Int, width: Int, height: Int): String =
        "%.1f|%.2f|%d|%.3f|%d|%d".format(
            Locale.ROOT, focal.toFloat().toDouble(), pixel.toFloat().toDouble(), bin, pulseRateX, width, height
        )

    /** 「自动使用上一次校准数据」：关掉就每次都重新校准 */
    var autoLoadCalibration: Boolean
        get() = sp.getBoolean("auto_load_calib", true)
        set(v) = sp.edit().putBoolean("auto_load_calib", v).apply()

    /** 赤纬补偿：RA 脉冲按 1/cos(赤纬) 拉长（scope.cpp:109 的 UseDecComp 默认 true） */
    var decCompensation: Boolean
        get() = sp.getBoolean("dec_comp", true)
        set(v) = sp.edit().putBoolean("dec_comp", v).apply()

    /** 星点质心变化检测开关（PHD2 MassChecker，guider_multistar.cpp:72-182） */
    var massChangeDetect: Boolean
        get() = sp.getBoolean("mass_change_detect", true)
        set(v) = sp.edit().putBoolean("mass_change_detect", v).apply()

    /** 质心变化容差（%），PHD2 默认 50 = 0.5 */
    var massChangePct: Double
        get() = sp.getFloat("mass_change_pct", 50f).toDouble()
        set(v) = sp.edit().putFloat("mass_change_pct", v.toFloat()).apply()

    /** 校准步长毫秒（scope.cpp:44 DefaultCalibrationDuration = 750）；填 0 = 按导星速率自动反算 */
    var calDurationMs: Int
        get() = sp.getInt("cal_duration_ms", 750)
        set(v) = sp.edit().putInt("cal_duration_ms", v.coerceIn(0, 4000)).apply()

    /** 「启用导星输出」：关掉就只算误差、不出脉冲（台架调试/纯监控用） */
    var guideOutput: Boolean
        get() = sp.getBoolean("guide_output", true)
        set(v) = sp.edit().putBoolean("guide_output", v).apply()

    /** 赤道仪 Goto/回转时自动停下导星（PHD2 同名选项） */
    var stopOnGoto: Boolean
        get() = sp.getBoolean("stop_on_goto", true)
        set(v) = sp.edit().putBoolean("stop_on_goto", v).apply()

    /** 中天翻转（子午线侧变化）后反过来输出赤纬方向（PHD2 同名选项） */
    var reverseDecAfterFlip: Boolean
        get() = sp.getBoolean("reverse_dec_flip", true)
        set(v) = sp.edit().putBoolean("reverse_dec_flip", v).apply()

    /**
     * 读数是否落在脉冲导星的常规范围（0.25×–1.00×）。
     *
     * 依据两端源码：OnStep 只在 1 倍及以下才把这个速率用于毫秒脉冲
     * （Guide.command.cpp:183 `(GuideRateSelect)r <= GR_1X` 才写 pulseRateSelect），
     * PHD2 只在 0.1×–1.20× 之间认这个值合法（scope.cpp:1926-1931 ValidGuideRates）。
     */
    val pulseRateInRange: Boolean
        get() = pulseRateX >= 0.249 && pulseRateX <= 1.001

    /** 判定词，直接显示在读数旁边：正常 / 偏慢 / 过慢 / 超出脉冲上限 */
    fun pulseRateVerdict(): String = when {
        pulseRateX > 1.001 -> "超出脉冲上限"
        pulseRateX < 0.249 -> "过慢"
        pulseRateX < 0.499 -> "偏慢"
        else -> "正常"
    }

    /** 单帧间隔 / 天文相机硬件曝光（毫秒） */
    var exposureMs: Int
        get() = sp.getInt("expo_ms", 2000)
        set(v) = sp.edit().putInt("expo_ms", v).apply()

    var guideAutoExposure: Boolean
        get() = sp.getBoolean("guide_auto_exposure", false)
        set(value) = sp.edit { putBoolean("guide_auto_exposure", value) }

    internal var ditherOptions: DitherOptions
        get() = runCatching {
            DitherOptions(sp.getBoolean("burst_dither", false), sp.getInt("burst_dither_every", 2),
                sp.getString("burst_dither_amount", "3")!!.toDouble(), sp.getBoolean("burst_dither_ra", false),
                sp.getString("burst_dither_pixels", "1")!!.toDouble(), sp.getInt("burst_dither_seconds", 5),
                sp.getInt("burst_dither_timeout", 90))
        }.getOrElse { DitherOptions() }
        set(value) = sp.edit {
            putBoolean("burst_dither", value.enabled)
            putInt("burst_dither_every", value.every)
            putString("burst_dither_amount", value.amount.toString())
            putBoolean("burst_dither_ra", value.raOnly)
            putString("burst_dither_pixels", value.pixels.toString())
            putInt("burst_dither_seconds", value.seconds)
            putInt("burst_dither_timeout", value.timeout)
        }

    internal var guideExposureOptions: GuideExposureOptions
        get() {
            val min = sp.getInt("guide_auto_min_ms", 1000).coerceIn(10, 30000)
            val max = sp.getInt("guide_auto_max_ms", 5000).coerceIn(min, 30000)
            val snr = sp.getFloat("guide_auto_snr", 10f).toDouble().takeIf { it in 1.0..500.0 } ?: 10.0
            return GuideExposureOptions(min, max, snr)
        }
        set(value) = sp.edit {
            putInt("guide_auto_min_ms", value.minMs)
            putInt("guide_auto_max_ms", value.maxMs)
            putFloat("guide_auto_snr", value.target.toFloat())
        }

    /** 天文导星相机（ZWO / Player One / ToupTek）硬件增益，打开时自动限幅到相机合法区间 */
    var astroGain: Int
        get() = sp.getInt("astro_gain", 150).coerceIn(0, 1000)
        set(v) = sp.edit().putInt("astro_gain", v.coerceIn(0, 1000)).apply()

    /** Legacy 12 meant "request wide". Never treat it as a measurement. */
    var guideDepthMode: DepthMode
        get() = when (sp.getInt("guide_bit_depth", 0)) {
            8 -> DepthMode.LOW
            12, 16 -> DepthMode.HIGH
            else -> DepthMode.AUTO
        }
        set(v) = sp.edit().putInt("guide_bit_depth", when (v) {
            DepthMode.LOW -> 8
            DepthMode.HIGH -> 16
            DepthMode.AUTO -> 0
        }).apply()


    /** 导星相机识别/连接策略：0=自动识别 / 1=天文 SDK / 2=UVC 免驱 / 3=系统相机 */
    var cameraSourceMode: Int
        get() = sp.getInt("camera_source_mode", 0).coerceIn(0, 3)
        set(v) = sp.edit().putInt("camera_source_mode", v.coerceIn(0, 3)).apply()

    var kp: Double
        get() = sp.getFloat("kp", 0.45f).toDouble()
        set(v) = sp.edit().putFloat("kp", v.toFloat()).apply()

    var ki: Double
        get() = sp.getFloat("ki", 0.02f).toDouble()
        set(v) = sp.edit().putFloat("ki", v.toFloat()).apply()

    var kd: Double
        get() = sp.getFloat("kd", 0.08f).toDouble()
        set(v) = sp.edit().putFloat("kd", v.toFloat()).apply()

    /** 死区，像素（小于该偏差不发脉冲） */
    var deadbandPx: Double
        get() = sp.getFloat("deadband", 0.35f).toDouble()
        set(v) = sp.edit().putFloat("deadband", v.toFloat()).apply()

    /**
     * 单次脉冲上限（毫秒）= PHD2 的「RA 限长 / DEC 限长」。
     * 源码 src/scope.cpp:45-51：默认都是 2500，可设范围 50–8000；
     * 夹紧逻辑在 scope.cpp:748-796，只作用于算法输出的导星脉冲。
     */
    var maxRaPulseMs: Int
        get() = sp.getInt("max_ra_pulse", 2500).coerceIn(50, 8000)
        set(v) = sp.edit().putInt("max_ra_pulse", v.coerceIn(50, 8000)).apply()

    var maxDecPulseMs: Int
        get() = sp.getInt("max_dec_pulse", 2500).coerceIn(50, 8000)
        set(v) = sp.edit().putInt("max_dec_pulse", v.coerceIn(50, 8000)).apply()

    /**
     * 相机预览分辨率；0×0 = 自动（在 640×480 以内挑最合适的那一档）。
     *
     * V1.5.15 起默认 1920×1080（用户明确要求默认大分辨率），不再默认自动；
     * 如果相机在当前传输格式下不支持 1920×1080，UVC 引擎会自动回退到自动档。
     */
    var camWidth: Int
        get() = sp.getInt("cam_w", DEFAULT_UVC_WIDTH).coerceIn(0, 4096)
        set(v) = sp.edit().putInt("cam_w", v.coerceIn(0, 4096)).apply()

    var camHeight: Int
        get() = sp.getInt("cam_h", DEFAULT_UVC_HEIGHT).coerceIn(0, 4096)
        set(v) = sp.edit().putInt("cam_h", v.coerceIn(0, 4096)).apply()

    /**
     * 老版本存下来的「自动（0×0）」一次性迁移到默认 1920×1080。
     * 只跑一次（uvc_default_1080_v1 标记），之后用户再手动选「自动」不会被覆盖。
     */
    fun ensureUvcDefault1080() {
        if (sp.getBoolean(KEY_UVC_DEFAULT_1080, false)) return
        val w = sp.getInt("cam_w", DEFAULT_UVC_WIDTH)
        val h = sp.getInt("cam_h", DEFAULT_UVC_HEIGHT)
        val ed = sp.edit().putBoolean(KEY_UVC_DEFAULT_1080, true)
        if (w <= 0 || h <= 0) {
            val oldFp = calibrationFingerprint()
            ed.putInt("cam_w", DEFAULT_UVC_WIDTH).putInt("cam_h", DEFAULT_UVC_HEIGHT)
            ed.apply()
            // 分辨率写入指纹：把旧校准记录里的指纹前缀同步成新值，避免升级时白丢一次校准
            val rec = calibrationRecord
            if (rec.isNotEmpty() && rec.startsWith("$oldFp,")) {
                val newFp = calibrationFingerprint()
                if (newFp != oldFp) calibrationRecord = newFp + rec.substring(oldFp.length)
            }
            return
        }
        ed.apply()
    }

    internal fun uvcStartupConfig(interrupted: Boolean): UvcConfig {
        val saved = UvcConfig(camWidth, camHeight, uvcFormat)
        // 旧版点选即写盘，无法判断自选档是否曾出帧。首次接入时从自动档恢复。
        val legacy = !sp.getBoolean("uvc_verified", false) &&
            saved != UvcConfig(DEFAULT_UVC_WIDTH, DEFAULT_UVC_HEIGHT, 0)
        return saved.startup(interrupted, legacy)
    }

    // 仅在 uvc-engine 线程上同步落盘。按 VID/PID 隔离异常记录，避免影响其他型号。
    internal fun interruptedUvc(device: String): Set<String> =
        sp.getStringSet("uvc_pending_$device", null).orEmpty().toSet()

    internal fun markUvcPending(device: String, streams: Set<String>): Boolean =
        sp.edit().putStringSet("uvc_pending_$device", streams).commit()

    internal fun confirmUvc(device: String, config: UvcConfig): Boolean = sp.edit()
        .putInt("cam_w", config.width).putInt("cam_h", config.height)
        .putInt("uvc_format", config.mode)
        .putBoolean("uvc_verified", true).remove("uvc_pending_$device").commit()

    internal fun mainUvcConfig(device: String, interrupted: Boolean) = UvcConfig(
        sp.getInt("uvc_w_$device", 0), sp.getInt("uvc_h_$device", 0), 0
    ).startup(interrupted, legacySelection = false)

    internal fun confirmMainUvc(device: String, config: UvcConfig): Boolean = sp.edit()
        .putInt("uvc_w_$device", config.width).putInt("uvc_h_$device", config.height)
        .remove("uvc_pending_$device").commit()

    internal fun cancelUvcPending(device: String, interrupted: Set<String>) {
        sp.edit().putStringSet("uvc_pending_$device", interrupted.ifEmpty { null }).apply()
    }

    /** 相机分辨率标签（设置页显示用） */
    fun camModeText(): String =
        if (camWidth <= 0 || camHeight <= 0) "自动（≤640×480）" else "${camWidth}×${camHeight}"

    companion object {
        const val DEFAULT_UVC_WIDTH = 1920
        const val DEFAULT_UVC_HEIGHT = 1080
        private const val KEY_UVC_DEFAULT_1080 = "uvc_default_1080_v1"
    }

    /**
     * UVC 传输格式（仅 UVC 免驱模式）：0 = 自动（MJPEG 优先，失败回退 YUYV，保持旧行为）、
     * 1 = 仅 MJPEG（压缩流，省带宽）、2 = 仅 YUYV（未压缩原始流，星点质心更稳）。
     * 说明见 camera/UvcFormats.kt。
     */
    var uvcFormat: Int
        get() = sp.getInt("uvc_format", 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt("uvc_format", v.coerceIn(0, 2)).apply()

    /** 传输格式标签（设置页显示用） */
    fun uvcFormatText(): String = when (uvcFormat) {
        1 -> "MJPEG（压缩，带宽小）"
        2 -> "YUYV（未压缩，质心稳）"
        else -> "自动（MJPEG 优先）"
    }

    /** 发完脉冲后的静置时间，毫秒 */
    var settleMs: Int
        get() = sp.getInt("settle_ms", 700)
        set(v) = sp.edit().putInt("settle_ms", v).apply()

    /** Dec 空程补偿，毫秒（换向时先补这么多再走） */
    var decBacklashMs: Int
        get() = sp.getInt("dec_backlash", 0)
        set(v) = sp.edit().putInt("dec_backlash", v).apply()

    // ---- PHD2 导星算法（见 guide/PHD2Algorithms.kt + PHD2MoreAlgorithms.kt）----
    // PHD2 一共 6 档（src/mount.cpp:163-204），两轴共用同一套编号：
    //   0 不修正(None) 1 滞后(Hysteresis) 2 低通(Lowpass) 3 低通2(Lowpass2)
    //   4 抵抗切换(ResistSwitch) 5 预测PEC(Predictive PEC) 6 ZFilter
    /** RA 算法（默认 1 = 滞后） */
    var raAlgo: Int
        get() = sp.getInt("ra_algo2", 1).coerceIn(0, 6)
        set(v) = sp.edit().putInt("ra_algo2", v.coerceIn(0, 6)).apply()

    /** Dec 算法（默认 4 = 抵抗切换；5 预测PEC 仅 RA 可用，读写入都回退到 4） */
    var decAlgo: Int
        get() {
            val v = sp.getInt("dec_algo2", 4).coerceIn(0, 6)
            return if (v == 5) 4 else v
        }
        set(v) {
            val clamped = v.coerceIn(0, 6)
            sp.edit().putInt("dec_algo2", if (clamped == 5) 4 else clamped).apply()
        }

    /** Dec 导星方向：0=双向 1=仅北 2=仅南 3=关闭 */
    var decGuideMode: Int
        get() = sp.getInt("dec_mode", 0)
        set(v) = sp.edit().putInt("dec_mode", v).apply()

    /** RA 最小移动（像素，PHD2 默认 0.2） */
    var raMinMove: Double
        get() = sp.getFloat("ra_minmove", 0.2f).toDouble()
        set(v) = sp.edit().putFloat("ra_minmove", v.toFloat()).apply()

    /** RA 修正强度（0..1，PHD2 里是 Aggressiveness，默认 0.7） */
    var raAggression: Double
        get() = sp.getFloat("ra_aggr", 0.7f).toDouble()
        set(v) = sp.edit().putFloat("ra_aggr", v.toFloat()).apply()

    /** RA 迟滞（0..0.99，PHD2 默认 0.1） */
    var raHysteresis: Double
        get() = sp.getFloat("ra_hys", 0.1f).toDouble()
        set(v) = sp.edit().putFloat("ra_hys", v.toFloat()).apply()

    /** Dec 最小移动（像素，PHD2 默认 0.2） */
    var decMinMove: Double
        get() = sp.getFloat("dec_minmove", 0.2f).toDouble()
        set(v) = sp.edit().putFloat("dec_minmove", v.toFloat()).apply()

    /** Dec 修正强度（0..1，ResistSwitch/Hysteresis 默认 1.0/0.7） */
    var decAggression: Double
        get() = sp.getFloat("dec_aggr", 1.0f).toDouble()
        set(v) = sp.edit().putFloat("dec_aggr", v.toFloat()).apply()

    /** Dec 迟滞（仅 Hysteresis 用） */
    var decHysteresis: Double
        get() = sp.getFloat("dec_hys", 0.1f).toDouble()
        set(v) = sp.edit().putFloat("dec_hys", v.toFloat()).apply()

    /** ResistSwitch 的快速换向开关 */
    var decFastSwitch: Boolean
        get() = sp.getBoolean("dec_fastswitch", true)
        set(v) = sp.edit().putBoolean("dec_fastswitch", v).apply()

    /** Lowpass2 的修正强度（百分比，PHD2 默认 80） */
    var lowpassAggr: Double
        get() = sp.getFloat("lowpass_aggr", 80f).toDouble()
        set(v) = sp.edit().putFloat("lowpass_aggr", v.toFloat()).apply()

    /** 低通（Lowpass1）的斜率权重，PHD2 默认 5.0（guide_algorithm_lowpass.cpp:43） */
    var lowpassSlopeWeight: Double
        get() = sp.getFloat("lowpass_slope_w", 5.0f).toDouble()
        set(v) = sp.edit().putFloat("lowpass_slope_w", v.toFloat()).apply()

    /** ZFilter 的等效曝光倍数，PHD2 默认 2.0（guide_algorithm_zfilter.cpp:37） */
    var zfilterExpFactor: Double
        get() = sp.getFloat("zfilter_exp", 2.0f).toDouble()
        set(v) = sp.edit().putFloat("zfilter_exp", v.toFloat()).apply()

    /** 预测PEC 的蜗轮周期（秒），PHD2 默认 200 */
    var pecPeriodSec: Double
        get() = sp.getFloat("pec_period", 200f).toDouble()
        set(v) = sp.edit().putFloat("pec_period", v.toFloat()).apply()

    /** 预测PEC 的预测权重（0..1，PHD2 默认 0.5） */
    var pecPredictionGain: Double
        get() = sp.getFloat("pec_pred_gain", 0.5f).toDouble()
        set(v) = sp.edit().putFloat("pec_pred_gain", v.toFloat()).apply()

    /** 预测PEC 自动估计周期（PHD2 DefaultComputePeriod=true） */
    var pecComputePeriod: Boolean
        get() = sp.getBoolean("pec_compute_period", true)
        set(v) = sp.edit().putBoolean("pec_compute_period", v).apply()

    /**
     * 每轴、每算法自己一套参数（PHD2 给每个算法单独存 profile 路径，切算法就换一套值）。
     * 格式 "v0|v1|v2"，单位是界面上的显示单位（百分比就存 0..100）。
     * 空串表示还没改过，取 AlgoSpecs 里的 PHD2 默认值。
     */
    fun algoParams(axis: String, algo: Int): String =
        sp.getString("algo_p_${axis.lowercase()}_$algo", "") ?: ""

    fun setAlgoParams(axis: String, algo: Int, v: String) {
        sp.edit().putString("algo_p_${axis.lowercase()}_$algo", v).apply()
    }

    // ---- 星点侦测（PHD2 guider_multistar.h 的配置项）----

    /**
     * 搜索区域，像素（上下左右各查这么多）。
     * 源码：guider_multistar.cpp:186-188 `MIN_SEARCH_REGION=7 / DEFAULT_SEARCH_REGION=15 / MAX_SEARCH_REGION=50`
     */
    var searchRegionPx: Int
        get() = sp.getInt("search_region", 15).coerceIn(7, 50)
        set(v) = sp.edit().putInt("search_region", v.coerceIn(7, 50)).apply()

    /** 最多用几颗星。源码：guider_multistar.cpp:189 `DEFAULT_MAX_STAR_COUNT = 9` */
    var maxStars: Int
        get() = sp.getInt("max_stars", 9).coerceIn(1, 12)
        set(v) = sp.edit().putInt("max_stars", v.coerceIn(1, 12)).apply()

    /** 多星导星开关（PHD2 SetMultiStarMode） */
    var useMultiStar: Boolean
        get() = sp.getBoolean("multi_star", true)
        set(v) = sp.edit().putBoolean("multi_star", v).apply()

    /** 星点最低 SNR（低于它的候选不算星） */
    /**
     * 检星时的像素合并倍数（1 = 原分辨率）。>1 时 App 先把画面按 bin×bin 求平均再检星：
     * 星点峰值不变、噪声降到 1/bin，于是大分辨率下也能检出暗星、质心更稳，而且**视场不变**。
     * 注意它只影响检星，不改相机分辨率、也不改像元比例（pixelScale 还是按单像素算）。
     */
    var detectBin: Int
        get() = sp.getInt("detect_bin", 1).coerceIn(1, 4)
        set(v) = sp.edit().putInt("detect_bin", v.coerceIn(1, 4)).apply()

    var minStarSnr: Double
        get() = sp.getFloat("min_snr", 6f).toDouble()
        set(v) = sp.edit().putFloat("min_snr", v.toFloat()).apply()

    internal var starSaturation: StarSaturation
        get() = StarSaturation.validated(
            sp.getInt("star_saturation_pct", 0),
            sp.getInt("star_preferred_pct", 90),
            sp.getBoolean("star_flat_top", true),
        ) ?: StarSaturation()
        set(v) = sp.edit {
            putInt("star_saturation_pct", v.limitPercent)
            putInt("star_preferred_pct", v.preferredPercent)
            putBoolean("star_flat_top", v.detectFlatTop)
        }

    /** 星点 HFD 下限（太小是热像素，PHD2 MinHFD） */
    var minStarHfd: Double
        get() = sp.getFloat("min_hfd", 1.5f).toDouble()
        set(v) = sp.edit().putFloat("min_hfd", v.toFloat()).apply()

    /** 星点 HFD 上限（太大是星云/拖线，PHD2 MaxHFD） */
    var maxStarHfd: Double
        get() = sp.getFloat("max_hfd", 10f).toDouble()
        set(v) = sp.edit().putFloat("max_hfd", v.toFloat()).apply()

    /** 丢星提示音（对应 PHD2 的 Beep for lost star） */
    var beepLostStar: Boolean
        get() = sp.getBoolean("beep_lost", true)
        set(v) = sp.edit().putBoolean("beep_lost", v).apply()

    /**
     * 连续多少帧找不到主星就停止导星；**0 = 一直等（PHD2 的行为：只提示不停）**。
     * 缺省 0（即默认「丢星后持续等待」开启，与 PHD2 行为一致）。
     */
    var lostStopFrames: Int
        get() = sp.getInt("lost_stop_frames", 0).coerceIn(0, 60)
        set(v) = sp.edit().putInt("lost_stop_frames", v.coerceIn(0, 60)).apply()

    /**
     * 演示模式：用合成的星场 + 模拟赤道仪跑整套流程，不接相机也不接赤道仪。
     * 给没设备的时候熟悉界面、核对参数用；正式观测关掉。
     */
    var demoMode: Boolean
        get() = sp.getBoolean("demo_mode", false)
        set(v) = sp.edit().putBoolean("demo_mode", v).apply()

    /** 暗场减法是否启用（PHD2 Dark Library）：导星帧减去中值合成的 master dark */
    var darkEnabled: Boolean
        get() = sp.getBoolean("dark_enabled", false)
        set(v) = sp.edit {
            putBoolean("dark_enabled", v)
            if (v) putBoolean("defect_map_enabled", false)
        }

    /** 与 PHD2 相同，每帧只使用一种传感器校正。切换时保留另一库的数据。 */
    var defectMapEnabled: Boolean
        get() = sp.getBoolean("defect_map_enabled", false)
        set(v) = sp.edit {
            putBoolean("defect_map_enabled", v)
            if (v) putBoolean("dark_enabled", false)
        }

    // ---- 显示开关（对应 PHD2「查看」「导星」菜单里的勾选项）----

    /** 显示工具栏（连接 / 校准 / 导星 / 停止 那一行） */
    var showToolbar: Boolean
        get() = sp.getBoolean("show_toolbar", true)
        set(v) = sp.edit().putBoolean("show_toolbar", v).apply()

    /** 显示图形（误差曲线） */
    var showGraph: Boolean
        get() = sp.getBoolean("show_graph", true)
        set(v) = sp.edit().putBoolean("show_graph", v).apply()

    /** 显示散点图 */
    var showScatter: Boolean
        get() = sp.getBoolean("show_scatter", true)
        set(v) = sp.edit().putBoolean("show_scatter", v).apply()

    /** 显示星点图（100×100 星点放大窗） */
    var showStarImage: Boolean
        get() = sp.getBoolean("show_starimage", true)
        set(v) = sp.edit().putBoolean("show_starimage", v).apply()

    /** 靶心线（贯穿画面的十字 + 同心圆） */
    var showBullseye: Boolean
        get() = sp.getBoolean("show_bullseye", true)
        set(v) = sp.edit().putBoolean("show_bullseye", v).apply()

    /** 启用服务器模式（PHD2 兼容 JSON-RPC，端口 4400） */
    var serverMode: Boolean
        get() = sp.getBoolean("server_mode", true)
        set(v) = sp.edit().putBoolean("server_mode", v).apply()

    // ---- 对时 ----
    /** 写入赤道仪的时间在「手机时间」基础上再加多少分钟（可负），用于修正电脑/手表走时偏差 */
    var timeOffsetMin: Int
        get() = sp.getInt("time_offset_min", 0)
        set(v) = sp.edit().putInt("time_offset_min", v).apply()

    /** 时区偏移，分钟；默认取系统时区（中国 = 480） */
    var tzOffsetMin: Int
        get() = sp.getInt("tz_offset_min", systemTzOffsetMin())
        set(v) = sp.edit().putInt("tz_offset_min", v).apply()

    private fun systemTzOffsetMin(): Int =
        java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000

    // ---- 控制中心本地显示 ----
    /** 控制页保持屏幕常亮 */
    var keepScreenOn: Boolean
        get() = sp.getBoolean("keep_screen_on", true)
        set(v) = sp.edit().putBoolean("keep_screen_on", v).apply()

    /**
     * 手动移动档位：OnStep 的 :Rn# 选档，n=0..9（Guide.command.cpp:165）。
     * 对应倍率来自 Guide.cpp:246-266：0=0.25×、1=0.5×、2=1×、3=2×、4=4×、5=8×、6=20×、7=48×。
     * 默认 4（4×），适合找星时微调构图。
     */
    var moveGearSelect: Int
        get() = sp.getInt("move_gear", 4).coerceIn(0, 9)
        set(v) = sp.edit().putInt("move_gear", v.coerceIn(0, 9)).apply()

    /** 手动移动档位的倍率文本，例如「4×」 */
    fun moveGearText(): String = moveGearLabel(moveGearSelect)

    /**
     * 方向键锁：锁定后北/南/东/西四个键按下不再发 :Mn/e/s/w#，
     * 只留「停」可用。黑摸摸操作、或者导星中怕手指蹭到，用这个当保险。
     * 和 PHD2 一样，手动移动一旦误触就是真打脉冲，所以给一把明锁。
     */
    var padLocked: Boolean
        get() = sp.getBoolean("pad_locked", false)
        set(v) = sp.edit().putBoolean("pad_locked", v).apply()

    /** 这个档位会不会同时改写脉冲导星速率（:R 里 r ≤ GR_1X 才写 pulseRateSelect，Guide.command.cpp:183-186） */
    fun moveGearTouchesPulseRate(): Boolean = moveGearSelect <= 2

    /** 锁定竖屏 */
    var lockRotation: Boolean
        get() = sp.getBoolean("lock_rotation", true)
        set(v) = sp.edit().putBoolean("lock_rotation", v).apply()

    /** 天文夜间红光护眼模式（保护暗适应视力） */
    var nightRedMode: Boolean
        get() = sp.getBoolean("night_red_mode", false)
        set(v) = sp.edit().putBoolean("night_red_mode", v).apply()

    /**
     * 外观主题切换模式：
     * 0 = 锁定一种配色（LOCKED）
     * 1 = 随日出日落两时段切换（DAY_NIGHT）
     * 2 = 白天 / 日落 / 夜晚三时段切换（THREE_PERIOD）
     * 3 = 跟随壁纸（WALLPAPER，默认）
     */
    var themeScheduleMode: Int
        get() {
            // 旧版可直接在默认的日出日落模式中改色，没有单独写入模式编号。
            val fallback = if (sp.contains("theme_two_day_color") || sp.contains("theme_two_night_color")) 1 else 3
            return sp.getInt("theme_schedule_mode", fallback).takeIf { it in 0..3 } ?: fallback
        }
        set(v) = sp.edit().putInt("theme_schedule_mode", v.takeIf { it in 0..3 } ?: 3).apply()

    /** 锁定模式主题强调色（默认日落橙 #FFFF814B） */
    var themeLockedColor: Int
        get() = sp.getInt("theme_locked_color", sp.getInt("custom_theme_color", 0xFFFF814B.toInt()))
        set(v) = sp.edit().putInt("theme_locked_color", v or (0xFF shl 24)).apply()

    /** 日出日落模式 - 白天主题色（默认日落橙 #FFFF814B） */
    var themeTwoDayColor: Int
        get() = sp.getInt("theme_two_day_color", 0xFFFF814B.toInt())
        set(v) = sp.edit().putInt("theme_two_day_color", v or (0xFF shl 24)).apply()

    /** 日出日落模式 - 夜晚主题色（默认月背紫 #FFB9ACFF） */
    var themeTwoNightColor: Int
        get() = sp.getInt("theme_two_night_color", 0xFFB9ACFF.toInt())
        set(v) = sp.edit().putInt("theme_two_night_color", v or (0xFF shl 24)).apply()

    /** 三时段模式 - 白天主题色（默认过境青柠 #FFDCF56A） */
    var themeThreeDayColor: Int
        get() = sp.getInt("theme_three_day_color", 0xFFDCF56A.toInt())
        set(v) = sp.edit().putInt("theme_three_day_color", v or (0xFF shl 24)).apply()

    /** 三时段模式 - 日落主题色（默认日落橙 #FFFF814B） */
    var themeThreeSunsetColor: Int
        get() = sp.getInt("theme_three_sunset_color", 0xFFFF814B.toInt())
        set(v) = sp.edit().putInt("theme_three_sunset_color", v or (0xFF shl 24)).apply()

    /** 三时段模式 - 夜晚主题色（默认月背紫 #FFB9ACFF） */
    var themeThreeNightColor: Int
        get() = sp.getInt("theme_three_night_color", 0xFFB9ACFF.toInt())
        set(v) = sp.edit().putInt("theme_three_night_color", v or (0xFF shl 24)).apply()

    /** 屏幕方向模式：0=跟随系统 / 1=锁定竖屏 / 2=锁定横屏 */
    var orientationMode: Int
        get() = sp.getInt("orientation_mode", 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt("orientation_mode", v.coerceIn(0, 2)).apply()

    /** 导星/校准期间自动锁定当前方向，防止手机平放托盘时误翻转 */
    var lockOrientationWhileGuiding: Boolean
        get() = sp.getBoolean("lock_orient_guiding", true)
        set(v) = sp.edit().putBoolean("lock_orient_guiding", v).apply()

    /** 空值仅在首次正常启动时自动展示，之后由用户手动继续或重看。 */
    var tourProgress: String
        get() = sp.getString("tour_progress", "").orEmpty()
        set(value) = sp.edit().putString("tour_progress", value).apply()

    /** 首页只自动询问一次，不记录坐标。星图与赤道仪同步仍可由用户手动发起。 */
    var homeLocationAsked: Boolean
        get() = sp.getBoolean("home_location_asked", false)
        set(value) = sp.edit().putBoolean("home_location_asked", value).apply()

    /** 只用于避免重复询问。此记录不能授予上传权限。 */
    internal var usagePromptAnswered: String?
        get() = sp.getString("usage_prompt_answered", null)
        set(value) = sp.edit { putString("usage_prompt_answered", value) }

    /** 符合条件的冷启动中，连续未展示开源致谢的次数。 */
    var tributeMisses: Int
        get() = sp.getInt("tribute_misses", 0)
        set(v) = sp.edit().putInt("tribute_misses", v).apply()

}

/**
 * :R 档号 → 倍率文本。
 * 档号语义出固件 Guide.command.cpp:165（`:Rn# Set guide rate to n, n=0..9`），
 * 与 Guide.cpp:246-266 的 rateSelectToRate()：0=0.25× 1=0.5× 2=1× 3=2× 4=4× 5=8× 6=20× 7=48×。
 * 8=1/2MAX（半速）、9=MAX（全速）：这两个档位由固件按最大回转速率换算，不受 rateSelectToRate 的倍率表约束
 * （Guide.command.cpp 中 n=8/9 走 MaxRate/2 与 MaxRate）。
 */
fun moveGearLabel(select: Int): String = when (select) {
    0 -> "0.25×"
    1 -> "0.5×"
    2 -> "1×"
    3 -> "2×"
    4 -> "4×"
    5 -> "8×"
    6 -> "20×"
    7 -> "48×"
    8 -> "1/2MAX"
    9 -> "MAX"
    else -> "4×"
}

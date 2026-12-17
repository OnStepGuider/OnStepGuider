package com.beichen.guider.camera.astro

/**
 * 当前实际激活的导星画面驱动通道。
 */
enum class CameraDriverType(val badgeLabel: String) {
    NONE("未连接"),
    ASTRO_SDK("天文相机驱动"),
    UVC("USB 免驱 UVC"),
    CAMERA2("系统相机"),
    DEMO("演示星场"),
}

/**
 * 用户可选的导星相机识别/连接策略（支持自动识别或手动指定）。
 */
enum class CameraSourceMode(val id: Int, val shortLabel: String, val desc: String) {
    AUTO(0, "自动识别", "优先 ZWO / 玩家一号 / 图谱 / QHY5-II 系列，其次 UVC / 外部相机"),
    ASTRO_SDK(1, "天文相机", "仅使用 ZWO / Player One / ToupTek / QHY5-II、5L-II 驱动"),
    UVC(2, "UVC 免驱", "使用 USB 免驱 UVC（AUSBC），适合 SV105 / SV205 / 工业摄像头"),
    CAMERA2(3, "系统相机", "使用手机内置或 Android 系统外部相机通道（Camera2）");

    companion object {
        fun fromId(id: Int): CameraSourceMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * 设备自适应 UI 能力画像：
 * 让主画面 HUD 胶囊、参数设置页、曝光/增益弹窗根据当前真实连接的相机类型自动切换，
 * 避免接 ZWO / Player One / ToupTek 时还显示 UVC 专属文案或无关分辨率列表。
 */
data class ActiveCameraProfile(
    val driverType: CameraDriverType,
    val vendorTag: String,
    val modelName: String,
    val sensorSummary: String,
    val supportsRealExposure: Boolean,
    val supportsHardwareGain: Boolean,
    val supportsUvcResolution: Boolean,
    val minExpSec: Double = 0.1,
    val maxExpSec: Double = 30.0,
    val minGain: Int = 0,
    val maxGain: Int = 500,
    val supportedBins: List<Int> = listOf(1, 2, 4),
    val sdkPixelSizeUm: Double? = null,
) {
    val isConnected: Boolean get() = driverType != CameraDriverType.NONE

    fun viewfinderBadgeText(actualW: Int = 0, actualH: Int = 0): String = when (driverType) {
        CameraDriverType.NONE -> "选择 / 识别相机 ▾"
        CameraDriverType.ASTRO_SDK -> "$vendorTag · $modelName"
        CameraDriverType.UVC -> if (actualW > 0 && actualH > 0) "UVC ${actualW}×${actualH}" else "UVC 免驱相机"
        CameraDriverType.CAMERA2 -> if (modelName.isNotBlank()) "系统相机 $modelName" else "系统相机"
        CameraDriverType.DEMO -> "离线演示星场"
    }

    companion object {
        fun none(): ActiveCameraProfile = ActiveCameraProfile(
            driverType = CameraDriverType.NONE,
            vendorTag = "未连接",
            modelName = "点击选择或自动识别相机",
            sensorSummary = "支持 ZWO / Player One / ToupTek / QHY5-II、5L-II / UVC / 系统相机",
            supportsRealExposure = false,
            supportsHardwareGain = false,
            supportsUvcResolution = false,
            supportedBins = listOf(1, 2, 4),
        )

        fun fromAstro(caps: AstroCameraCapabilities): ActiveCameraProfile = ActiveCameraProfile(
            driverType = CameraDriverType.ASTRO_SDK,
            vendorTag = caps.vendor.shortTag,
            modelName = caps.modelName,
            sensorSummary = "${caps.sensorWidth}×${caps.sensorHeight} · %.2fµm · %s"
                .format(caps.pixelSizeUm, if (caps.isColor) "彩色(自动消拜耳)" else "黑白单色"),
            supportsRealExposure = true,
            supportsHardwareGain = true,
            supportsUvcResolution = false,
            minExpSec = (caps.minExposureUs / 1_000_000.0).coerceAtLeast(0.01),
            maxExpSec = (caps.maxExposureUs / 1_000_000.0).coerceAtMost(30.0),
            minGain = caps.minGain,
            maxGain = caps.maxGain,
            supportedBins = caps.supportedBins.ifEmpty { listOf(1, 2) },
            sdkPixelSizeUm = caps.pixelSizeUm,
        )

        fun fromUvc(width: Int = 0, height: Int = 0): ActiveCameraProfile = ActiveCameraProfile(
            driverType = CameraDriverType.UVC,
            vendorTag = "UVC",
            modelName = if (width > 0 && height > 0) "USB 免驱相机 (${width}×${height})" else "USB 免驱 UVC 相机",
            sensorSummary = "由相机自动曝光 · 软件按帧间隔取帧",
            supportsRealExposure = false,
            supportsHardwareGain = false,
            supportsUvcResolution = true,
            supportedBins = listOf(1, 2, 4),
        )

        /**
         * UVC 已选中但还没真正出帧（USBMonitor 授权/startPreview 尚未完成）。
         * driverType 用 NONE，让 UI 不再显示「已连接/断开」这种假状态。
         */
        fun uvcConnecting(): ActiveCameraProfile = ActiveCameraProfile(
            driverType = CameraDriverType.NONE,
            vendorTag = "UVC",
            modelName = "UVC 相机连接中…",
            sensorSummary = "已找到相机，正在等待画面。若一直无画面，请点「一键连接」重试或到高级里复制诊断。",
            supportsRealExposure = false,
            supportsHardwareGain = false,
            supportsUvcResolution = true,
            supportedBins = listOf(1, 2, 4),
        )

        fun fromCamera2(cameraId: String): ActiveCameraProfile = ActiveCameraProfile(
            driverType = CameraDriverType.CAMERA2,
            vendorTag = "Camera2",
            modelName = "ID $cameraId",
            sensorSummary = "Android 系统相机通道",
            supportsRealExposure = false,
            supportsHardwareGain = false,
            supportsUvcResolution = false,
            supportedBins = listOf(1, 2, 4),
        )

        fun demo(): ActiveCameraProfile = ActiveCameraProfile(
            driverType = CameraDriverType.DEMO,
            vendorTag = "演示",
            modelName = "合成星场（640×480）",
            sensorSummary = "离线模拟导星与校准流程",
            supportsRealExposure = false,
            supportsHardwareGain = false,
            supportsUvcResolution = false,
            supportedBins = listOf(1, 2, 4),
        )

        /**
         * 首启不强弹设备向导；仅当用户实际启用 UVC 相机且尚未保存过设备档案时才温和引导填写焦距/像元。
         * （主流天文相机 SDK 会自动读取真实像元尺寸，无需首启打断。）
         */
        fun shouldPromptUvcDeviceWizard(
            driverType: CameraDriverType,
            wizardDone: Boolean,
            hasSavedProfiles: Boolean,
        ): Boolean = driverType == CameraDriverType.UVC && !wizardDone && !hasSavedProfiles
    }
}

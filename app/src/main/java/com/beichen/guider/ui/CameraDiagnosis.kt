package com.beichen.guider.ui

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.ActiveCameraProfile
import com.beichen.guider.camera.astro.CameraDriverType

internal fun toupCameraHint(streamFresh: Boolean, recovering: Boolean): String? = when {
    recovering -> "正在恢复采集"
    streamFresh -> null
    else -> "等待图谱出帧"
}

/** 到帧统计来自应用收到的画面。只有 UVC 通道能在此切换传输分辨率。 */
internal fun cameraDiagnosis(
    profile: ActiveCameraProfile,
    stats: FrameHub.Stats,
    fresh: Boolean,
    exposureMs: Int,
): String {
    if (profile.driverType == CameraDriverType.DEMO) {
        return "当前画面由演示模式生成，模拟帧率无法反映 USB 传输性能。请退出演示并连接导星相机后再诊断。"
    }
    if (!profile.isConnected && !profile.supportsUvcResolution) {
        return "尚未连接导星相机。请先在「相机来源」中选择设备并等待画面。"
    }
    if (!fresh || stats.frames == 0L) {
        return "暂未收到新画面。请检查相机供电、连接和访问权限，再到「相机来源」重新连接。"
    }
    if (stats.fps <= 0.0) return "已收到画面，暂时没有足够的连续帧计算帧率。"
    if (profile.driverType == CameraDriverType.ASTRO_SDK) {
        return "已收到天文相机画面。出帧间隔包含硬件曝光和读出时间。"
    }
    val slow = stats.avgMs > exposureMs
    val stalled = stats.maxMs > maxOf(800, exposureMs + 600)
    return when {
        slow && profile.supportsUvcResolution -> "平均出帧间隔超过导星间隔。可降低 UVC 分辨率或延长导星间隔。"
        slow -> "平均出帧间隔超过导星间隔。请检查系统相机设置，或延长导星间隔。"
        stalled -> "出帧有间断，最长间隔 ${stats.maxMs} ms。请检查相机连接。"
        else -> "当前帧率满足导星间隔要求。"
    }
}

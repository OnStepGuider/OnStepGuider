package com.beichen.guider.ui

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.astro.ActiveCameraProfile
import com.beichen.guider.camera.astro.AstroCameraCapabilities
import com.beichen.guider.camera.astro.AstroVendor
import org.junit.Assert.*
import org.junit.Test

class CameraDiagnosisTest {
    @Test fun guideLevelsReportOriginalRangeEvenWhenEightBitPreviewWasFlat() {
        assertEquals("", toupGuideLevels(shortArrayOf()))
        assertTrue(toupGuideLevels(shortArrayOf(1536, 1760)).contains("1536–1760"))
        assertTrue(toupGuideLevels(shortArrayOf(0, 0)).contains("整帧亮度相同"))
        assertTrue(toupGuideLevels(shortArrayOf(65520.toShort(), 65520.toShort())).contains("整帧接近饱和"))
    }

    @Test fun toupStreamDistinguishesWaitingAndRecoveringFromDisconnection() {
        assertNull(toupCameraHint(streamFresh = true, recovering = false))
        assertEquals("等待图谱出帧", toupCameraHint(streamFresh = false, recovering = false))
        assertEquals("正在恢复采集", toupCameraHint(streamFresh = false, recovering = true))
        assertEquals("正在恢复采集", toupCameraHint(streamFresh = true, recovering = true))
    }

    private val slow = FrameHub.Stats(0.4, 2500.0, 2570L, 640, 480, 50L)

    @Test fun demoAndOfflineDoNotAssessStaleFramesAsHardware() {
        assertTrue(cameraDiagnosis(ActiveCameraProfile.demo(), slow, true, 2000).contains("模拟帧率"))
        assertTrue(cameraDiagnosis(ActiveCameraProfile.none(), slow, true, 2000).contains("尚未连接"))
        assertTrue(cameraDiagnosis(ActiveCameraProfile.uvcConnecting(), slow, false, 2000).contains("暂未收到"))
        val uvc = ActiveCameraProfile.fromUvc()
        assertTrue(cameraDiagnosis(uvc, slow, false, 2000).contains("暂未收到"))
        assertTrue(cameraDiagnosis(uvc, slow.copy(fps = 0.0, frames = 1), true, 2000).contains("连续帧"))
    }

    @Test fun loweringUvcResolutionIsOnlySuggestedForUvc() {
        val astro = ActiveCameraProfile.fromAstro(AstroCameraCapabilities(
            AstroVendor.ZWO, "ASI120MM Mini", 1280, 960, 3.75, false, 64L, 30_000_000L, 0, 500,
        ))
        val system = ActiveCameraProfile.fromCamera2("0")
        val uvc = ActiveCameraProfile.fromUvc()
        assertTrue(cameraDiagnosis(astro, slow, true, 2000).contains("硬件曝光"))
        assertFalse(cameraDiagnosis(system, slow, true, 2000).contains("分辨率"))
        assertTrue(cameraDiagnosis(uvc, slow, true, 2000).contains("UVC 分辨率"))
        assertTrue(cameraDiagnosis(uvc, slow, true, 3000).contains("满足"))
        assertTrue(cameraDiagnosis(uvc, slow.copy(maxMs = 4200), true, 3000).contains("间断"))
    }
}

package com.beichen.guider.camera.astro

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AstroCameraTest {

    @Test
    fun classifiesZwoPlayerOneAndToupTekCamerasAndExcludesNonCameraDevices() {
        // ZWO ASI120MM Mini / ASI220MM Mini
        assertEquals(
            AstroVendor.ZWO,
            AstroVendorRegistry.classifyVendor(0x03C3, 0x120A, deviceClass = 0, interfaceClasses = listOf(255)),
        )
        // ZWO AM5 mount USB serial (PID 0x4001) must be excluded!
        assertNull(
            AstroVendorRegistry.classifyVendor(0x03C3, 0x4001, deviceClass = 2, interfaceClasses = listOf(2, 10)),
        )
        // ZWO EAF focuser must be excluded!
        assertNull(
            AstroVendorRegistry.classifyVendor(0x03C3, 0x1F10, deviceClass = 0, interfaceClasses = listOf(3), productName = "ZWO EAF"),
        )

        // Player One Ceres-M / Mars-M
        assertEquals(
            AstroVendor.PLAYER_ONE,
            AstroVendorRegistry.classifyVendor(0xA0A0, 0x1234, deviceClass = 0, interfaceClasses = listOf(255)),
        )

        // ToupTek GPM462M / GPM585M
        assertEquals(
            AstroVendor.TOUPTEK,
            AstroVendorRegistry.classifyVendor(0x0547, 0x1500, deviceClass = 0, interfaceClasses = listOf(255)),
        )
        assertEquals(
            AstroVendor.TOUPTEK,
            AstroVendorRegistry.classifyVendor(0x2BA2, 0x4D55, deviceClass = 0, interfaceClasses = listOf(255)),
        )
        // ToupTek GS-AAF focuser must be excluded!
        assertNull(
            AstroVendorRegistry.classifyVendor(0x0547, 0x16C4, deviceClass = 0, interfaceClasses = listOf(3)),
        )

        // Nikon DSLR PTP (Class 6) must NOT be misclassified
        assertNull(
            AstroVendorRegistry.classifyVendor(0x04B0, 0x0429, deviceClass = 0, interfaceClasses = listOf(6)),
        )
        // CH340 USB-Serial must NOT be misclassified
        assertNull(
            AstroVendorRegistry.classifyVendor(0x1A86, 0x7523, deviceClass = 255, interfaceClasses = listOf(255)),
        )
    }

    @Test
    fun guessesCommonGuideCameraPixelSizes() {
        assertEquals(3.75, AstroVendorRegistry.guessPixelSizeUm("ZWO ASI120MM Mini")!!, 1e-6)
        assertEquals(4.0, AstroVendorRegistry.guessPixelSizeUm("ASI220MM Mini")!!, 1e-6)
        assertEquals(2.9, AstroVendorRegistry.guessPixelSizeUm("GPM462M")!!, 1e-6)
        assertEquals(3.75, AstroVendorRegistry.guessPixelSizeUm("Player One Ceres-M")!!, 1e-6)
        assertEquals(5.86, AstroVendorRegistry.guessPixelSizeUm("ASI174MM")!!, 1e-6)
    }

    @Test
    fun colorRaw8Uses2x2SuperpixelMergeToRemoveBayerGrid() {
        // 4x4 Bayer block where each 2x2 quad averages to [10, 20 / 30, 40]
        val raw = byteArrayOf(
            8, 12, 18, 22,
            10, 10, 20, 20,
            28, 32, 38, 42,
            30, 30, 40, 40,
        )
        val res = AstroFrameConverter.raw8ToLuma(raw, 4, 4, isColor = true)
        assertEquals(2, res.width)
        assertEquals(2, res.height)
        assertArrayEquals(byteArrayOf(10, 20, 30, 40), res.luma)
    }

    @Test
    fun raw16ExtractsHighByteAndRgb24ComputesRec601Luma() {
        // Little-endian u16 values: 0x1000 (hi=16), 0x2080 (hi=32), 0x8000 (hi=128), 0xFF00 (hi=255)
        val raw16 = byteArrayOf(
            0x00, 0x10, 0x80.toByte(), 0x20,
            0x00, 0x80.toByte(), 0x00, 0xFF.toByte(),
        )
        val r16 = AstroFrameConverter.raw16ToLuma(raw16, 2, 2, isColor = false)
        assertEquals(2, r16.width)
        assertEquals(2, r16.height)
        assertArrayEquals(byteArrayOf(16, 32, 128.toByte(), 255.toByte()), r16.luma)

        // Pure red (255,0,0) -> (77*255)>>8 = 76; pure green (0,255,0) -> (150*255)>>8 = 149
        val rgb = byteArrayOf(
            255.toByte(), 0, 0,
            0, 255.toByte(), 0,
        )
        val rRgb = AstroFrameConverter.rgb24ToLuma(rgb, 2, 1, isBgr = false)
        assertEquals(76, rRgb.luma[0].toInt() and 0xFF)
        assertEquals(149, rRgb.luma[1].toInt() and 0xFF)
    }

    @Test
    fun roiAlignmentAndCapabilityClampingWorkSafely() {
        assertEquals(640 to 480, AstroFrameConverter.alignRoiDimensions(1280, 960, 2))
        assertEquals(1280 to 960, AstroFrameConverter.alignRoiDimensions(1285, 961, 1))
        assertEquals(2, AstroFrameConverter.chooseGuideBin(3840, 2160, 1, listOf(1, 2)))
        assertEquals(1, AstroFrameConverter.chooseGuideBin(1280, 960, 1, listOf(1, 2)))

        val caps = AstroCameraCapabilities(
            vendor = AstroVendor.ZWO,
            modelName = "ASI120MM Mini",
            sensorWidth = 1280,
            sensorHeight = 960,
            pixelSizeUm = 3.75,
            isColor = false,
            minExposureUs = 64L,
            maxExposureUs = 10_000_000L,
            minGain = 0,
            maxGain = 100,
        )
        assertEquals(64L, caps.clampExposureUs(10L))
        assertEquals(10_000_000L, caps.clampExposureUs(99_000_000L))
        assertEquals(100, caps.clampGain(300))
        assertEquals(0, caps.clampGain(-5))
    }

    @Test
    fun uvcDeviceWizardPromptsOnlyWhenActivelyUsingUvcWithoutSavedProfile() {
        // First launch (NONE) or Astro SDK / Camera2 / Demo must NEVER pop up device wizard
        assertFalse(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.NONE, wizardDone = false, hasSavedProfiles = false))
        assertFalse(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.ASTRO_SDK, wizardDone = false, hasSavedProfiles = false))
        assertFalse(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.CAMERA2, wizardDone = false, hasSavedProfiles = false))
        assertFalse(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.DEMO, wizardDone = false, hasSavedProfiles = false))

        // Only when UVC is activated AND user has never completed wizard or saved a profile
        assertTrue(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.UVC, wizardDone = false, hasSavedProfiles = false))
        assertFalse(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.UVC, wizardDone = true, hasSavedProfiles = false))
        assertFalse(ActiveCameraProfile.shouldPromptUvcDeviceWizard(CameraDriverType.UVC, wizardDone = false, hasSavedProfiles = true))
    }

    @Test
    fun activeCameraProfileAdaptsCapabilitiesAndViewfinderBadgePerDriver() {
        val caps = AstroCameraCapabilities(
            vendor = AstroVendor.TOUPTEK,
            modelName = "GPM462M",
            sensorWidth = 1920,
            sensorHeight = 1080,
            pixelSizeUm = 2.9,
            isColor = false,
            minExposureUs = 100L,
            maxExposureUs = 15_000_000L,
            minGain = 100,
            maxGain = 1000,
            supportedBins = listOf(1, 2),
        )
        val astro = ActiveCameraProfile.fromAstro(caps)
        assertTrue(astro.supportsRealExposure)
        assertTrue(astro.supportsHardwareGain)
        assertFalse(astro.supportsUvcResolution)
        assertEquals(2.9, astro.sdkPixelSizeUm!!, 1e-6)
        assertTrue(astro.viewfinderBadgeText().contains("ToupTek"))
        assertTrue(astro.viewfinderBadgeText().contains("GPM462M"))

        val uvc = ActiveCameraProfile.fromUvc(640, 480)
        assertFalse(uvc.supportsRealExposure)
        assertFalse(uvc.supportsHardwareGain)
        assertTrue(uvc.supportsUvcResolution)
        assertEquals("UVC 640×480", uvc.viewfinderBadgeText(640, 480))

        val none = ActiveCameraProfile.none()
        assertEquals("选择 / 识别相机 ▾", none.viewfinderBadgeText())
        assertEquals(CameraSourceMode.AUTO, CameraSourceMode.fromId(99))
    }
}

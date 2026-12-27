package com.beichen.guider.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UvcConfigTest {
    @Test fun silentDriverGapIsIndependentOfTheGuidePublicationInterval() {
        val trial = UvcTrial(UvcStream(640, 480, UvcFormats.FRAME_MJPEG, UvcConfig.AUTO))
        assertFalse(trial.stalled(90_000))
        repeat(90) { assertFalse(trial.recordRaw(90_000L + 100 * it)) }
        assertTrue(trial.stalled(153_900))
        assertTrue(trial.recordRaw(153_900))
        assertFalse(trial.recordRaw(154_000))
        assertFalse(trial.stalled(154_150))
    }

    @Test fun seriallessReopenKeepsItsSourceOnlyUntilTheMatchingUsbDetach() {
        val camera = UvcAttachment()
        camera.connect(7, 123, 456, null)
        val original = camera.darkSource
        assertTrue(DarkSource.temporary(original))
        camera.forget(8) // HUB 上的另一台设备拔出
        camera.connect(7, 123, 456, "0000")
        assertEquals(original, camera.darkSource)
        assertEquals("7:123:456", camera.key)
        camera.forget(7)
        camera.connect(7, 123, 456, null) // 另一台同型号设备复用相同 USB 地址
        assertNotEquals(original, camera.darkSource)
        val other = camera.darkSource
        camera.connect(9, 123, 456, null)
        assertNotEquals(other, camera.darkSource)
    }

    @Test fun serialNumbersRemainDistinctEvenWhenUsbAddressesAreReused() {
        val camera = UvcAttachment()
        camera.connect(7, 123, 456, "camera-A")
        val original = camera.darkSource
        camera.connect(7, 123, 456, "camera-B")
        assertNotEquals(original, camera.darkSource)
        camera.forget()
        camera.connect(8, 123, 456, "camera-A")
        assertEquals(original, camera.darkSource)
    }

    @Test fun lockingTheScreenKeepsGuidingButCannotOpenAnotherCamera() {
        val foreground = UvcLifecycle(selected = true, started = true, backgroundGuiding = true)
        assertTrue(foreground.canOpen)
        val locked = foreground.copy(started = false)
        assertTrue(locked.keepStream)
        assertFalse(locked.canOpen)
        assertTrue(locked.copy(started = true).keepStream)
        assertFalse(locked.copy(backgroundGuiding = false).keepStream)
        assertFalse(locked.copy(selected = false).keepStream)
    }

    @Test fun idleCameraReleasesOnStopAndSelectingOtherSourcesDisablesAutomaticOpening() {
        val idle = UvcLifecycle(selected = true, started = true)
        assertTrue(idle.keepStream)
        assertFalse(idle.copy(started = false).keepStream)
        val other = idle.copy(selected = false, backgroundGuiding = true)
        assertFalse(other.canOpen)
        assertFalse(other.keepStream)
    }

    private val hd = UvcConfig(1920, 1080, UvcFormats.AUTO)
    private val reduced = UvcConfig(1280, 720, UvcFormats.MJPEG)
    private val mj = listOf(1920 to 1080, 1280 to 720, 640 to 480)
    private val yy = listOf(640 to 480, 320 to 240)

    @Test fun interruptedStartAndUnverifiedLegacySelectionsRecoverWithoutClearingAppData() {
        assertEquals(UvcConfig.AUTO, hd.startup(interrupted = true, legacySelection = false))
        assertEquals(UvcConfig.AUTO, reduced.startup(interrupted = false, legacySelection = true))
        assertEquals(reduced, reduced.startup(interrupted = false, legacySelection = false))
        assertEquals(hd, hd.startup(interrupted = false, legacySelection = false))
        assertEquals(UvcConfig.AUTO, hd.copy(height = 0).startup(false, false))
    }

    @Test fun invalidDimensionsNeverReachLibuvcEvenIfAdvertised() {
        val invalid = listOf(960 to 540, 641 to 480, 642 to 480, 0 to 0, 5120 to 2880)
        assertTrue(hd.candidates(invalid, emptyList()).isEmpty())
        val request = UvcConfig(960, 540, UvcFormats.MJPEG)
        val result = request.candidates(invalid + (640 to 480), emptyList()).single()
        assertEquals(640, result.width)
        assertEquals(0, result.config.width)
        assertEquals(UvcConfig.AUTO, request.startup(false, false))
    }

    @Test fun photoDefaultsToFullHdButGuideAndRecoveryPreferSmallFrames() {
        val sizes = listOf(640 to 480, 1280 to 720, 1920 to 1080, 3840 to 2160)
        val main = UvcAttempt(UvcConfig.AUTO, mainCamera = true)
        assertEquals(1920, main.candidates(sizes, emptyList()).first().width)
        assertEquals(1280, main.candidates(sizes.take(2), emptyList()).first().width)
        assertEquals(640, UvcAttempt(UvcConfig.AUTO).candidates(sizes, emptyList()).first().width)
        val fallback = checkNotNull(main.fallback())
        assertEquals(640, fallback.candidates(sizes, emptyList()).first().width)
        assertNull(fallback.fallback())
        val explicit = UvcAttempt(UvcConfig(3840, 2160, UvcFormats.AUTO), mainCamera = true)
        assertEquals(3840, explicit.candidates(sizes, emptyList()).first().width)
    }

    @Test fun absentFormatIsNotProbedAndUnsupportedResolutionUsesAuto() {
        val result = hd.candidates(emptyList(), yy).single()
        assertEquals(UvcStream(640, 480, UvcFormats.FRAME_YUYV, UvcConfig.AUTO), result)
        assertEquals(UvcFormats.FRAME_YUYV, hd.candidates(mj.drop(1), listOf(1920 to 1080)).first().format)
        assertEquals(1920, hd.candidates(emptyList(), emptyList()).first().width)
        assertEquals(640, UvcConfig.AUTO.candidates(emptyList(), emptyList()).first().width)
    }

    @Test fun interruptedAutoStreamIsExcludedAndRecoveredSelectionSurvivesNextLaunch() {
        val failed = UvcConfig.AUTO.candidates(mj, yy).first()
        val attempt = UvcAttempt(UvcConfig.AUTO, interrupted = setOf(failed.key))
        val result = attempt.candidates(mj, yy).first()
        assertFalse(result.sameStream(failed))
        assertTrue(result.sameStream(result.config.candidates(mj, yy).first()))
        assertTrue(attempt.candidates(listOf(640 to 480), emptyList()).isEmpty())
        assertFalse(attempt.candidates(emptyList(), emptyList()).any { it.sameStream(failed) })
        val both = UvcAttempt(UvcConfig.AUTO, interrupted = setOf(failed.key, result.key))
        assertFalse(both.candidates(mj, yy).any { it.sameStream(failed) || it.sameStream(result) })
    }

    @Test fun timeoutRestoresExactPreviousStreamOnceEvenWhenAutoPrefersAnotherFormat() {
        val old = UvcStream(640, 480, UvcFormats.FRAME_YUYV, UvcConfig.AUTO)
        val switch = UvcAttempt(reduced, old)
        assertEquals(1280, switch.candidates(mj, yy).first().width)
        val restore = requireNotNull(switch.fallback())
        assertEquals(listOf(old), restore.candidates(mj, yy))
        assertNull(restore.fallback())
        val initial = requireNotNull(UvcAttempt(hd).fallback())
        assertEquals(UvcConfig.AUTO, initial.request)
        assertNull(initial.fallback())
        assertNull(UvcAttempt(UvcConfig.AUTO).fallback())
    }

    @Test fun confirmationRequiresThreeConsecutiveCompleteFramesFromOneStream() {
        val first = UvcTrial(hd.candidates(mj, yy).first())
        val next = UvcTrial(reduced.candidates(mj, yy).first())
        repeat(2) { assertFalse(first.acceptFrame(first.stream.bytes)) }
        val bytes = 1280 * 720 * 3 / 2
        assertFalse(next.acceptFrame(bytes))
        assertFalse(next.acceptFrame(first.stream.bytes))
        assertFalse(next.acceptFrame(bytes))
        assertFalse(next.acceptFrame(bytes - 1))
        repeat(2) { assertFalse(next.acceptFrame(bytes)) }
        assertTrue(next.acceptFrame(bytes))
        assertFalse(next.acceptFrame(bytes - 1))
        repeat(4) { assertFalse(next.acceptFrame(bytes)) }
    }

    @Test fun rapidChoicesBelongOnlyToPendingTrialAndLatestWins() {
        val trial = UvcTrial(hd.candidates(mj, yy).first())
        trial.pendingRequest = reduced
        trial.pendingRequest = UvcConfig.AUTO
        assertEquals(UvcConfig.AUTO, trial.pendingRequest)
        val next = UvcTrial(requireNotNull(trial.pendingRequest).candidates(mj, yy).first())
        assertNull(next.pendingRequest)
        assertEquals(640, next.stream.width)
        assertTrue(next.stream.sameStream(UvcConfig(640, 480, UvcFormats.MJPEG).candidates(mj, yy).first()))
        assertFalse(next.stream.sameStream(UvcConfig(640, 480, UvcFormats.YUYV).candidates(mj, yy).first()))
    }
}

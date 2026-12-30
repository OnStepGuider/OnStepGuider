package com.beichen.guider.guide

import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.DeviceProfile
import com.beichen.guider.util.DeviceStore
import com.beichen.guider.util.Prefs
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CalibrationRetentionTest {
    private val settings = GuideTestSettings()
    private val prefs = Prefs(settings).apply {
        focalMm = 219.0
        pixelUm = 3.75
        binning = 1
        pulseRateX = 0.5
        camWidth = 640
        camHeight = 480
    }
    private val canonical = "219.0|3.75|1|0.500|640|480"
    private val legacy = "219,0|3,75|1|0,500|640|480"
    private val matrix = ",0.002,0,0,-0.003,750,21,21,21,1700000000000,15,15,0.007,25.0,1,3.53"

    private fun CoroutineScope.engine() = GuideEngine(
        OnStepClient(), this, prefs, onSample = {}, onStars = { _, _ -> }, onMessage = {}, onState = {}
    )

    @Test fun fingerprintSurvivesLocaleChangeAndDeviceEditing() = runBlocking {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals(canonical, prefs.calibrationFingerprint())
            assertEquals(canonical, prefs.calibrationFingerprint(219.0, 3.75, 1, 640, 480))
            prefs.calibrationRecord = prefs.calibrationFingerprint() + matrix
            assertTrue(engine().restoreCalibration())
            Locale.setDefault(Locale.CHINA)
            assertTrue(engine().restoreCalibration())
            assertEquals(canonical + matrix, settings.values["calib_record"])
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun existingLocalizedPreferencesKeepMatrixAndOptionalFields() = runBlocking {
        for (fp in listOf(legacy, canonical, "٢١٩٫٠|٣٫٧٥|١|٠٫٥٠٠|٦٤٠|٤٨٠")) {
            settings.values["calib_record"] = fp + matrix
            val engine = engine()
            assertTrue(engine.restoreCalibration())
            assertEquals(canonical + matrix, prefs.calibrationRecord)
            val calibration = checkNotNull(engine.calibInfo)
            assertEquals(-0.003, calibration.nDy, 0.0)
            assertEquals(25.0, calibration.calDecDeg, 0.0)
            assertEquals(3.53, calibration.imageScaleAtCal, 0.0)
        }
    }

    @Test fun switchingToAnOlderDeviceProfileKeepsItsCalibration() = runBlocking {
        val json = DeviceStore.capture(prefs, "Rig").toJson().put("calib", legacy + matrix)
        val profile = DeviceProfile.fromJson(json)
        DeviceStore.applyToPrefs(profile, prefs)
        assertEquals(canonical + matrix, profile.calibRecord)
        assertEquals(canonical + matrix, settings.values["calib_record"])
        assertTrue(engine().restoreCalibration())
    }

    @Test fun localizedRecordStillRequiresExactOpticsRateAndResolution() = runBlocking {
        for (fp in listOf(
            legacy.replace("219,0", "218,0"), legacy.replace("3,75", "3,76"),
            legacy.replace("|1|", "|2|"), legacy.replace("0,500", "1,000"),
            legacy.replace("640|480", "320|240"), legacy.replace("3,75", "3.75")
        )) {
            settings.values["calib_record"] = fp + matrix
            assertFalse(fp, engine().restoreCalibration())
            assertTrue(prefs.calibrationRecord.isEmpty())
        }
    }

    @Test fun localizedUvcRecordWaitsForMatchingStream() = runBlocking {
        val mode = UvcMode("usb-A", 640, 480)
        for (actual in listOf(mode.copy(source = "usb-B"), mode.copy(width = 320, height = 240), mode)) {
            settings.values["calib_record"] = legacy + matrix + "," + mode.calibrationKey
            val engine = engine()
            assertFalse(engine.restoreCalibration())
            assertEquals(canonical + matrix + "," + mode.calibrationKey, prefs.calibrationRecord)
            engine.onUvcModeReady("port-1", actual.source, actual.width, actual.height)
            assertEquals(mode == actual, engine.calibrated)
            assertEquals(mode == actual, prefs.calibrationRecord.isNotEmpty())
            engine.detachUvc()
        }
    }
}

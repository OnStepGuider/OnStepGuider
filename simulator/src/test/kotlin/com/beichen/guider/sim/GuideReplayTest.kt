package com.beichen.guider.sim

import com.beichen.guider.camera.CapturedGuideFrame
import com.beichen.guider.camera.FrameGate
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.GuideDetectionSettings
import com.beichen.guider.camera.GuideFrameRecorder
import com.beichen.guider.camera.UvcDenoise
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.concurrent.Executor
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.exp
import kotlin.math.roundToInt

class GuideReplayTest {
    @get:Rule val temp = TemporaryFolder()
    private val recorder = GuideFrameRecorder()
    private val w = 160
    private val h = 120
    private val center = (h / 2) * w + w / 2

    @Before fun prepare() {
        FrameHub.resetGateStateForTest()
        FrameHub.recorder = recorder
        FrameHub.push(ByteArray(w * h), w, h)
        FrameHub.resetPushThrottleForTest()
    }

    @After fun release() {
        FrameHub.recorder = null
        FrameHub.framePreprocess = null
        FrameHub.configureUvc(UvcDenoise())
        FrameHub.resetGateStateForTest()
    }

    private fun archive(frames: List<CapturedGuideFrame> = recorder.snapshot()): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            frames.forEach { it.writeTo(zip) }
            zip.putNextEntry(ZipEntry("status.txt"))
            zip.write(1)
            zip.closeEntry()
        }
        return file
    }

    private fun replay(file: File, vararg options: String): String {
        val result = ByteArrayOutputStream()
        PrintStream(result).use { replayGuideFrames(listOf(file.absolutePath) + options, it) }
        return result.toString()
    }

    private fun star(i: Int, peak: Int): Int {
        val x = i % w - w / 2
        val y = i / w - h / 2
        return (8 + (peak - 8) * exp(-(x * x + y * y) / 6.48)).roundToInt()
    }

    @Test fun captureOnlyOnRequestLimitsAndResetCancelPending() {
        fun push() {
            FrameHub.resetPushThrottleForTest()
            FrameHub.push(ByteArray(w * h * 3 / 2), w, h)
        }
        push()
        assertTrue(recorder.snapshot().isEmpty())
        recorder.request(8)
        FrameHub.pausePublishing()
        push()
        assertEquals(5, recorder.pending)
        FrameHub.resumePublishing()
        repeat(7) { push() }
        assertEquals(5, recorder.snapshot().size)
        assertEquals(5L * w * h, recorder.bytes)
        assertEquals(0, recorder.pending)
        recorder.request(1)
        assertNotNull(recorder.issue)
        recorder.clear()
        assertNull(recorder.issue)
        assertEquals(0L, recorder.bytes)
        recorder.request(2)
        push()
        val old = recorder.activeRequest!!
        FrameHub.reset()
        assertEquals(0, recorder.pending)
        push()
        recorder.request(1)
        val ignored = FrameHub.Frame(ByteArray(1), 1, 1, 0, 99)
        old.capture(ignored, ignored, 99)
        assertEquals(1, recorder.pending)
        recorder.cancel()
        push()
        assertEquals(1, recorder.snapshot().size)
    }

    @Test fun aRequestCannotCrossADeviceSwitchButSurvivesGuidePulses() {
        fun push(source: String) {
            FrameHub.resetPushThrottleForTest()
            FrameHub.push(ByteArray(w * h), w, h, darkSource = source)
        }
        val gate = object : FrameGate {
            override val label = "test"
            override fun stopCapture() = true
            override fun startCapture() = true
        }
        FrameHub.reset()
        recorder.request(1)
        assertNotNull(recorder.issue)
        assertEquals(0, recorder.pending)
        FrameHub.setFrameGate(gate)
        push("first")
        assertTrue(recorder.snapshot().isEmpty())
        recorder.request(3)
        assertTrue(FrameHub.stopCaptureForPulse())
        push("first")
        assertEquals(3, recorder.pending)
        assertTrue(FrameHub.restartCaptureAfterPulse())
        push("first")
        assertEquals(2, recorder.pending)
        push("second")
        assertEquals(0, recorder.pending)
        recorder.request(1)
        assertEquals(1, recorder.pending)
        FrameHub.clearFrameGate(gate)
        assertEquals(0, recorder.pending)
        recorder.request(1)
        assertEquals(0, recorder.pending)
        assertEquals(1, recorder.snapshot().size)
    }

    @Test fun aNewUvcStreamMustBeRearmedEvenWithSameCameraKey() {
        fun stream() = FrameHub.UvcInput(Executor { it.run() }, darkSource = "same")
        fun push(channel: FrameHub.UvcInput) {
            FrameHub.configureUvc(UvcDenoise(frames = 1))
            channel.push(ByteArray(w * h), w, h) { true }
        }
        val first = stream()
        val second = stream()
        push(first)
        recorder.request(2)
        push(first)
        assertEquals(1, recorder.pending)
        push(second)
        assertEquals(0, recorder.pending)
        assertEquals(1, recorder.snapshot().size)
        recorder.request(2)
        first.detach()
        assertEquals(2, recorder.pending)
        second.detach()
        assertEquals(0, recorder.pending)
        recorder.request(1)
        assertEquals(0, recorder.pending)
    }

    @Test fun oversizedAndIncompletePlanesDoNotBreakTheCamera() {
        for (size in listOf(8192, Int.MAX_VALUE, 20)) {
            recorder.request(1)
            FrameHub.resetPushThrottleForTest()
            FrameHub.push(ByteArray(1), size, size)
            assertNotNull(FrameHub.latest)
            assertEquals(0, recorder.pending)
            assertTrue(recorder.snapshot().isEmpty())
            assertNotNull(recorder.issue)
        }
    }

    @Test fun wideRoundTripKeepsOriginalCorrectedAndPreBinValuesAfterSourceReuse() {
        val raw = ShortArray(w * h) { (star(it, 3013) shl 4).toShort() }
        val input = ShortArray(w * h) { (star(it, 2129) shl 4).toShort() }
        val peaks = raw.copyOf().also { it[center] = (3979 shl 4).toShort() }
        FrameHub.framePreprocess = { it.copy(wide = input) }
        recorder.request(1, GuideDetectionSettings(saturation = 96))
        FrameHub.push(ByteArray(w * h), w, h, wide = raw, wideBits = 12, sourceWide = peaks)
        val snapshot = recorder.snapshot()
        assertEquals(FrameHub.latest!!.seq, snapshot.single().seq)
        assertEquals(6L * w * h, recorder.bytes)
        recorder.clear()
        raw.fill(0)
        input.fill(0)
        peaks.fill(0)
        val file = archive(snapshot)
        val report = replay(file)
        assertTrue(report, report.contains("bits=12") && report.contains("SATURATED,80.00000,60.00000,"))
        assertTrue(report, report.contains(",34064,3979,4095,true"))
        val uncorrected = replay(file, "--raw", "--saturation", "100")
        assertTrue(uncorrected, uncorrected.contains("CANDIDATE,") && uncorrected.contains(",48208,3979,4095,false"))
        assertTrue(replay(file, "--snr", "99999").contains("LOW_SNR,"))
    }

    @Test fun normalizedEightThroughSixteenBitsPreserveEverySourceBitAndReusePlanes() {
        for (bits in listOf(8, 10, 12, 14, 16)) {
            val max = (1 shl bits) - 1
            val adu = (3 shl (bits - 2)) + 1
            val words = ShortArray(w * h) { (star(it, adu) shl (16 - bits)).toShort() }
            recorder.clear()
            recorder.request(1)
            FrameHub.resetPushThrottleForTest()
            FrameHub.push(ByteArray(w * h), w, h, wide = words, wideBits = bits, sourceWide = words)
            assertEquals(2L * w * h, recorder.bytes)
            words.fill(0)
            val report = replay(archive())
            assertTrue(report, report.contains("CANDIDATE,") &&
                report.contains(",${adu shl (16 - bits)},$adu,$max,false"))
        }
    }

    @Test fun multipleUvcSamplesPreserveRawDarkReferenceButDoNotCopyItTwice() {
        val luma = ByteArray(w * h) { star(it, 251).toByte() }
        val raw = FrameHub.Frame(luma, w, h, 123456, 17, uvcSamples = 4)
        val input = raw.copy(data = ByteArray(w * h) { star(it, 165).toByte() }, sourceLuma = luma)
        val settings = GuideDetectionSettings()
        val budget = 2L * w * h
        assertThrows(IllegalArgumentException::class.java) {
            CapturedGuideFrame.copy(raw, input, 17, budget - 1, settings)
        }
        val frame = CapturedGuideFrame.copy(raw, input, 17, budget, settings)
        val report = replay(archive(listOf(frame)))
        assertTrue(report, report.contains("seq=17 timestampMs=123456") &&
            report.contains("uvcSamples=4") && report.contains(",165,251,255,true"))
    }

    @Test fun uvcMedianUsesPreFilterPeakAndProcessedLuma() {
        val channel = FrameHub.UvcInput(Executor { it.run() })
        channel.push(ByteArray(w * h), w, h) { true }
        FrameHub.configureUvc(UvcDenoise(frames = 1, median = true))
        recorder.request(1)
        val source = ByteArray(w * h) { star(it, 250).toByte() }
        channel.push(source, w, h) { true }
        source.fill(0)
        assertEquals(2L * w * h, recorder.bytes)
        val file = archive()
        val report = replay(file)
        assertTrue(report, report.contains("uvcSamples=1") && report.contains(",250,255,true"))
        assertFalse(report.contains(",250,250,255,true"))
        assertTrue(replay(file, "--raw").contains(",250,250,255,true"))
    }

    @Test fun offlineReplayLeavesLiveFrameHubUntouchedAndRejectsInvalidArchives() {
        recorder.request(1)
        FrameHub.push(ByteArray(w * h) { star(it, 180).toByte() }, w, h)
        val file = archive()
        val original = FrameHub.latest
        recorder.request(1)
        assertTrue(replay(file).contains("CANDIDATE,"))
        assertSame(original, FrameHub.latest)
        assertEquals(1, recorder.pending)
        assertThrows(IllegalArgumentException::class.java) { replay(file, "--bin", "0") }
        assertThrows(IllegalArgumentException::class.java) { replay(archive(emptyList())) }
        val name = "frames/${original!!.seq}.ogf"
        val payload = ZipFile(file).use { it.getInputStream(it.getEntry(name)).readBytes() }
        for (bad in listOf(payload.copyOf(payload.size - 1), payload + 0, payload.copyOf().also { it[0] = 0 })) {
            val broken = temp.newFile()
            ZipOutputStream(broken.outputStream()).use {
                it.putNextEntry(ZipEntry(name))
                it.write(bad)
            }
            assertThrows(IllegalArgumentException::class.java) { replay(broken) }
        }
    }
}

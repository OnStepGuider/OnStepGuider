package com.beichen.guider.polar

import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

class CatalogDeviceTest {
    private fun starField(vararg points: Pair<Int, Int>): ByteArray {
        val image = ByteArray(960 * 540)
        points.forEachIndexed { i, (x, y) ->
            for (dy in -3..3) for (dx in -3..3) {
                image[(y + dy) * 960 + x + dx] =
                    ((230 - i * 8) * exp(-(dx * dx + dy * dy) / 2.0)).toInt().toByte()
            }
        }

        return image
    }

    @Test fun packagedStarsSolveManualCaptureWithoutMount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = CatalogPlateSolver.prepare(context, useCustom = false)
        assertTrue(status.note, status.ready && status.count > 110_000)
        assertEquals("内置亮星表", status.name)
        assertEquals(status, CatalogPlateSolver.prepare(context, useCustom = false))

        // 独立投影的参考星场，赤经 80°、65°、50°，赤纬 45°，200 mm，3.75 µm，回传缩小一半。
        val images = listOf(
            starField(659 to 231, 412 to 264, 265 to 85, 393 to 154, 555 to 145,
                914 to 160, 415 to 431, 507 to 70, 90 to 406, 320 to 354),
            starField(86 to 375, 552 to 53, 129 to 414, 340 to 416, 133 to 85, 649 to 17, 567 to 319),
            starField(159 to 107, 359 to 400, 602 to 89, 938 to 26, 722 to 284,
                776 to 14, 393 to 128, 801 to 23, 329 to 157, 75 to 497),
        )
        val state = MutableStateFlow(PolarAlignController.State())
        lateinit var controller: PolarAlignController
        controller = PolarAlignController(OnStepClient(), CatalogPlateSolver(), this, {
            state.value = it
            if (it.action == PolarAlignController.Action.NEXT_POINT) controller.advance()
        }, {})
        controller.direction = SweepDirection.WEST
        controller.manual = true
        controller.manualSite = true
        controller.latitudeDeg = 32.0
        controller.longitudeDeg = 118.0
        controller.focalMm = 200.0
        controller.pixelUm = 3.75
        controller.exposureMs = 100
        var seq = 0L
        controller.frameProvider = {
            delay(120)
            val image = images[controller.sampleSession.samples.value.take(3).count {
                it.phase == PolarSamplePhase.COMPLETE
            }.coerceAtMost(2)]
            FrameHub.Frame(image, 960, 540, System.currentTimeMillis(), ++seq, pixelScaleFactor = 2.0)
        }
        try {
            controller.start(80.35, 44.88)
            val finished = withTimeout(30_000) {
                state.first { it.result != null || it.action == PolarAlignController.Action.RETRY ||
                    it.phase == PolarAlignController.Phase.ERROR }
            }
            assertEquals(finished.message, status.name, finished.result?.solverLabel)
            controller.sampleSession.samples.value.take(3).forEachIndexed { i, sample ->
                val result = checkNotNull(sample.result)
                assertTrue(result.note, result.note.contains(status.name))
                assertEquals(80.0 - 15 * i, result.center.raDeg, 0.004)
                assertEquals(45.0, result.center.decDeg, 0.004)
            }
        } finally {
            controller.stop()
        }
    }
}

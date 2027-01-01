package com.beichen.guider.onstep

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.focus.FocusProgress
import com.beichen.guider.focus.FocusReading
import com.beichen.guider.focus.FocusRun
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.ui.FocusMeter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random

/** 不提供任何调焦应答的串口。出现一次查询即失败，不给驱动模拟位置或停稳状态。 */
@RunWith(AndroidJUnit4::class)
class FocusProtocolDeviceTest {
    private class FocusLink : OnStepLink {
        override val displayName = "单向调焦串口"
        override var callback: OnStepLink.Callback? = null
        override fun open() { callback?.onState(true, null) }
        override fun close() = Unit
        val sent = mutableListOf<String>()
        var afterWrite: (String) -> Unit = {}
        var actual = 10000
        override fun write(data: ByteArray) {
            val command = String(data, Charsets.US_ASCII)
            sent += command
            when {
                command == ":FQ#" -> Unit
                command.startsWith(":Fr") && command.endsWith("#") ->
                    actual += command.substring(3, command.lastIndex).toInt()
                // 对照固件每微米 0.5 步的配置，故意使 1 微米不足一步。
                command.startsWith(":FR") && command.endsWith("#") ->
                    actual += command.substring(3, command.lastIndex).toInt() / 2
                else -> throw AssertionError("意外调焦指令 $command")
            }
            afterWrite(command)
        }
    }

    private suspend fun OnStepClient.operate(
        unit: FocusUnit = FocusUnit.STEPS, block: suspend FocusRun.() -> Unit,
    ): FocusProgress {
        val session = CommandSession()
        var result = FocusProgress()
        FocusRun(session::write, session::ready, { result = it }, 0, 0, unit).block()
        return result
    }

    @Test fun aSingleStepSurvivesFractionalMicronCalibration() = runBlocking {
        val port = FocusLink()
        val client = OnStepClient()
        client.attach(port)
        try {
            port.open()
            client.operate(FocusUnit.MICRONS) { adjust(1) }
            assertEquals(10000, port.actual)
            client.operate { adjust(1) }
            assertEquals(10001, port.actual)
            client.operate { adjust(-1) }
            assertEquals(10000, port.actual)
            assertEquals(listOf(":FR1#", ":Fr1#", ":Fr-1#"), port.sent)
            assertEquals(0L, client.rxCount)
            assertEquals(0L, client.timeoutCount)
        } finally {
            client.detach()
        }
    }

    @Test fun silentPortHandlesRelativeBothWaysAndImageVerifiedScan() = runBlocking {
        val port = FocusLink()
        val client = OnStepClient()
        client.attach(port)
        try {
            port.open()
            assertFalse(client.operate { adjust(5) }.failure)
            assertFalse(client.operate { adjust(-5) }.failure)
            assertEquals(listOf(":Fr5#", ":Fr-5#"), port.sent)
            var photos = 0
            val result = client.operate {
                scan(50, false) {
                    photos++
                    FocusReading(hypot(1.5, (port.actual - 10025) / 55.0), 12)
                }
            }
            assertFalse(result.message, result.failure)
            assertEquals(10025, port.actual)
            assertEquals(9, photos)
            assertEquals(0L, client.timeoutCount)
            assertEquals(0L, client.rxCount)
            assertEquals(":FQ#", port.sent.last())
        } finally {
            client.detach()
        }
    }

    @Test fun noisyStarImagesDriveTheFullScanThroughTheProductionDetector() = runBlocking {
        val port = FocusLink()
        val client = OnStepClient()
        client.attach(port)
        val meter = FocusMeter()
        val best = 10035
        var frames = 0L
        // 相机固定曝光和星场，失焦使星点变宽、峰值降低。测焦器只看像素，不接收模拟的 HFR。
        fun expose(): FrameHub.Frame {
            val w = 384
            val h = 288
            val noise = Random(++frames)
            val pixels = ByteArray(w * h) { (22 + noise.nextInt(-1, 2)).toByte() }
            val sigma = hypot(1.32, (port.actual - best) / 80.0)
            val variance = sigma * sigma
            val positions = Random(1042)
            for (y in 36 until h step 72) for (x in 32 until w step 64) {
                val x0 = positions.nextDouble(-.5, .5)
                val y0 = positions.nextDouble(-.5, .5)
                val peak = positions.nextDouble(260.0, 335.0) / variance
                for (j in -10..10) for (i in -10..10) {
                    val k = (y + j) * w + x + i
                    val r2 = (i - x0) * (i - x0) + (j - y0) * (j - y0)
                    pixels[k] = (pixels[k] + peak * exp(-r2 / (2 * variance))).roundToInt().toByte()
                }
            }
            return FrameHub.Frame(pixels, w, h, frames * 1000, frames)
        }
        try {
            port.open()
            val result = client.operate {
                scan(50, false) {
                    if (frames != 0L) assertEquals(":FQ#", port.sent.last())
                    meter.measure(expose(), uvc = true)
                }
            }
            assertFalse("${result.message} · ${result.samples}", result.failure)
            assertEquals(9L, frames)
            assertTrue(result.samples.all { it.stars >= 3 })
            assertTrue("最佳点 $best，实际 ${port.actual}", abs(port.actual - best) <= 10)
            assertEquals(0L, client.rxCount)
        } finally {
            client.detach()
        }
    }

    @Test fun failureAfterWritingStopsWithoutAnyRead() = runBlocking {
        val port = FocusLink()
        val client = OnStepClient()
        client.attach(port)
        try {
            port.open()
            port.afterWrite = { if (it.startsWith(":Fr")) throw IOException("模拟写入异常") }
            assertTrue(client.operate { adjust(5) }.failure)
            assertEquals(listOf(":Fr5#", ":FQ#"), port.sent)
        } finally {
            client.detach()
        }
    }

    @Test fun reconnectingTheSameSerialPortAlsoInvalidatesTheScan() = runBlocking {
        val port = FocusLink()
        val client = OnStepClient()
        client.attach(port)
        try {
            port.open()
            val session = client.CommandSession()
            port.callback?.onState(false, null)
            port.open()
            assertTrue(client.isReady())
            assertFalse(session.ready())
            assertFalse(session.write(":FQ"))
            assertFalse(session.write(":Fr20"))
            assertTrue(port.sent.isEmpty())
        } finally {
            client.detach()
        }
    }

    @Test fun reconnectDuringMotionNeverSendsOldCommandsToNewLink() = runBlocking {
        for (cut in listOf(":Fr-150#", ":FQ#")) {
            val client = OnStepClient()
            val first = FocusLink()
            val replacement = FocusLink()
            client.attach(first)
            try {
                first.open()
                first.afterWrite = { command ->
                    if (command == cut) {
                        first.callback?.onState(false, null)
                        client.attach(replacement)
                        replacement.open()
                    }
                }
                var photos = 0
                val result = client.operate { scan(50, false) { photos++; FocusReading(1.5, 18) } }
                assertTrue(result.failure)
                assertEquals(1, photos)
                assertEquals(cut, first.sent.last())
                assertNull(first.callback)
                assertTrue(client.isReady())
                assertTrue("旧会话向新串口发送了 ${replacement.sent}", replacement.sent.isEmpty())
            } finally {
                client.detach()
            }
        }
    }
}

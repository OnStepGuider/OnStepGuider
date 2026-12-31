package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** 只模拟 USB 事务，不替换 EOS 事件解析、快门控制或照片匹配。时钟只在 pause 时推进。 */
class CanonRemoteTest {
    private val common = setOf(0x9114, 0x9115, 0x9116, 0x9110, Ptp.OC_GET_OBJECT, Ptp.OC_GET_OBJECT_INFO,
        Ptp.OC_GET_OBJECT_HANDLES)
    private val modern = common + setOf(0x9128, 0x9129, 0x910f)
    private val legacy = common + 0x910f
    private val jpg = byteArrayOf(-1, -40, 12, 34, -1, -39)
    private fun ints(vararg values: Int) =
        ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putInt(it) }
        }.array()
    private fun record(type: Int, body: ByteArray) = ints(body.size + 8, type) + body
    private fun prop(code: Int, value: Int) = record(0xc189, ints(code, value))
    private fun added(handle: Int, raw: Boolean = false) =
        record(0xc181, ints(handle, 1, if (raw) 0xb108 else 0x3801, 0, 0, jpg.size, 7, 0) +
            (if (raw) "RAW.CR3" else "NEW.JPG").toByteArray())
    private fun ok(bytes: ByteArray? = null) = Response(Ptp.RC_OK, intArrayOf(), bytes)
    private fun failure(code: Int) = Response(code, intArrayOf(), null)

    private inner class Body(
        val ops: Set<Int> = modern, dest: Int = 1, mode: Int = 3, tv: Int? = 0x38,
        extra: ByteArray = byteArrayOf(),
    ) {
        var nowMs = 0L
        var handles: List<Int>? = listOf(7)
        val calls = mutableListOf<List<Int>>()
        val writes = mutableListOf<Pair<Int, Int>>()
        val shutter get() = calls.filter { it[0] in setOf(0x910f, 0x9128, 0x9129, 0x9125, 0x9126) }
        val events = ArrayDeque<Response>()
        var onPress: () -> Unit = { queue(added(9)) }
        var intercept: (Int, IntArray) -> Response? = { _, _ -> null }
        var echoWrites = true
        val eos = CanonRemote(ops, ::exchange, { handles }, now = { nowMs }, pause = { nowMs += it })
        init {
            queue(prop(0xd11c, dest) + (tv?.let { prop(0xd102, it) } ?: byteArrayOf()) +
                prop(0xd105, mode) + prop(0xd103, 0x48) + extra)
        }

        fun queue(data: ByteArray) { events.addLast(ok(data + ints(8, 0))) }

        private fun exchange(op: Int, args: IntArray, data: ByteArray?): Response {
            assertTrue("Undeclared command 0x" + op.toString(16), op in ops)
            calls.add(listOf(op) + args.toList())
            intercept(op, args)?.let { return it }
            return when (op) {
                0x9116 -> events.removeFirstOrNull() ?: ok(ints(8, 0))
                0x9110 -> {
                    val b = ByteBuffer.wrap(requireNotNull(data)).order(ByteOrder.LITTLE_ENDIAN)
                    assertEquals(12, b.int)
                    val code = b.int
                    val value = b.int
                    writes += code to value
                    if (echoWrites) queue(prop(code, value))
                    ok()
                }
                0x9128, 0x910f, 0x9125 -> {
                    if (op != 0x9128 || args[0] != 1) onPress()
                    ok()
                }
                Ptp.OC_GET_OBJECT -> ok(jpg)
                Ptp.OC_GET_OBJECT_INFO -> ok(ints(1, 0x3801, jpg.size) + ByteArray(41))
                else -> ok()
            }
        }

        fun open() { assertNull(eos.open()) }
        fun capture(
            sec: Double = 1.0, bulb: Boolean = false, jpeg: Boolean = true,
            cancelled: () -> Boolean = { false },
        ) = eos.capture(sec, bulb, jpeg, { _, _ -> }, {}, cancelled)
    }

    @Test fun eosCapabilitiesAreIsolatedFromNikonAndSonyOpcodes() {
        val info = Ptp.DeviceInfo(manufacturer = "Canon Inc.", model = "Canon EOS R",
            operations = modern + 0x9153 + Ptp.OC_NIKON_START_LIVE_VIEW + Ptp.OC_NIKON_CAPTURE)
        assertTrue(info.isCanon && info.supportLiveView)
        assertFalse(info.isNikon || info.isSony || info.supportNikonCapture)
        assertFalse(info.copy(operations = modern + Ptp.OC_NIKON_START_LIVE_VIEW).supportLiveView)
        assertTrue(Ptp.DeviceInfo(vendorExtensionId = 11L).isCanon)
        assertFalse(Ptp.DeviceInfo(manufacturer = "Nikon", operations = modern).isCanon)
        assertTrue(CanonRemote.isOtherFamily("Canon EOS M6 Mark II"))
        assertFalse(CanonRemote.isOtherFamily("Canon EOS R5 Mark II"))
        assertEquals("0.4s", Ptp.formatShutterSeconds(0.4))
        assertEquals("0.3s", Ptp.formatShutterSeconds(0.3))
    }

    @Test fun lateDialChangeBehindUnknownNotificationsPreventsPress() {
        val b = Body()
        b.open()
        b.queue(prop(0xd103, 0x50))
        b.queue(record(0xc1ee, ints(1, 2)))
        b.queue(prop(0xd105, 4))
        assertFalse(b.capture().ok)
        assertTrue(b.shutter.isEmpty())
        assertTrue(b.eos.inBulb)
    }

    @Test fun missingShutterOnlyAcceptedInManualModeAndUnknownEncodingIsBlocked() {
        val manual = Body(legacy, tv = null)
        manual.open()
        assertTrue(manual.capture().ok)
        for (b in listOf(Body(legacy, mode = 1, tv = null), Body(tv = 0xfffe))) {
            b.open()
            assertFalse(b.capture().ok)
            assertTrue(b.shutter.isEmpty())
        }
    }

    @Test fun doNotSendShutterWhenBodyIsInContinuousVideoOrTimerMode() {
        for (mode in listOf(1, 2, 4, 0x10, 0x11)) {
            val b = Body(extra = prop(0xd106, mode))
            b.open()
            assertFalse(b.capture().ok)
            assertTrue(b.shutter.isEmpty())
        }
        val silent = Body(extra = prop(0xd106, 6))
        silent.open()
        assertTrue(silent.capture().ok)
    }

    @Test fun interruptDuringBulbExposureReleasesAndPreventsAutomaticRetry() {
        val b = Body(tv = 0x0c)
        b.open()
        assertThrows(InterruptedException::class.java) {
            b.eos.capture(60.0, true, true, { _, _ -> throw InterruptedException() }, {}, { false })
        }
        assertEquals(listOf(listOf(0x9128, 3, 1), listOf(0x9129, 3)), b.shutter)
        assertEquals(Ptp.RC_DEVICE_BUSY, b.capture(60.0, true).code)
    }

    @Test fun missingReleaseOrEventChannelCannotTrigger() {
        for (ops in listOf(common + 0x9128, common + 0x9129, modern - 0x9115, legacy - 0x9116)) {
            val b = Body(ops)
            assertNotNull(b.eos.open())
            assertTrue(b.calls.isEmpty())
        }
        val rejected = Body()
        rejected.intercept = { op, _ -> if (op == 0x9115) failure(Ptp.RC_ACCESS_DENIED) else null }
        assertNotNull(rejected.eos.open())
        rejected.eos.close()
        assertEquals(listOf(listOf(0x9114, 1), listOf(0x9115, 1), listOf(0x9114, 0)), rejected.calls)
    }

    @Test fun pairedShutterWaitsForNewJpegDespiteBusyRawAndDelayedOldEvents() {
        val b = Body()
        b.open()
        b.queue(added(6))
        b.onPress = {
            b.events.addLast(failure(Ptp.RC_DEVICE_BUSY))
            b.queue(added(7))
            b.queue(added(8, raw = true))
            b.queue(added(9))
        }
        assertTrue(b.capture().ok)
        assertTrue(b.nowMs > 0)
        assertEquals(listOf(listOf(0x9128, 1, 1), listOf(0x9128, 2, 1),
            listOf(0x9129, 2), listOf(0x9129, 1)), b.shutter)
        assertArrayEquals(jpg, b.eos.jpeg { true })
        assertEquals(listOf(Ptp.OC_GET_OBJECT, 9), b.calls.last())
        assertEquals(1L, b.eos.sequence)
        b.eos.close()
        assertEquals(listOf(listOf(0x9115, 0), listOf(0x9114, 0)), b.calls.takeLast(2))
    }

    @Test fun objectReportedBeforeFullPressIsExcludedEvenIfItAppearsOnCardLater() {
        val b = Body()
        b.open()
        b.queue(added(8)) // 刷新机身状态
        b.queue(added(9)) // 卡内基线读取后、半按前
        b.intercept = { op, args ->
            if (op == 0x9128 && args[0] == 1) b.queue(added(10)) // 半按时
            null
        }
        b.onPress = { b.handles = listOf(7, 11, 8, 9, 10) }
        assertTrue(b.capture().ok)
        assertArrayEquals(jpg, b.eos.jpeg { true })
        assertEquals(listOf(Ptp.OC_GET_OBJECT, 11), b.calls.last())
    }

    @Test fun midPressBulbSwitchReleasesHalfPressWithoutTakingAPhoto() {
        val b = Body()
        b.open()
        b.intercept = { op, args ->
            if (op == 0x9128 && args[0] == 1) b.queue(prop(0xd102, 0x0c))
            null
        }
        assertFalse(b.capture().ok)
        assertEquals(listOf(listOf(0x9128, 1, 1), listOf(0x9129, 1)), b.shutter)
    }

    @Test fun lostCardTargetDuringHalfPressReleasesWithoutTakingPhoto() {
        for (target in listOf(0, 4, 5)) for (jpeg in listOf(false, true)) {
            val b = Body()
            b.open()
            b.intercept = { op, args ->
                if (op == 0x9128 && args[0] == 1) b.queue(prop(0xd11c, target))
                null
            }
            assertEquals(Ptp.RC_STORE_NOT_AVAILABLE, b.capture(jpeg = jpeg).code)
            assertTrue(b.eos.error.contains("存储卡"))
            assertEquals(listOf(listOf(0x9128, 1, 1), listOf(0x9129, 1)), b.shutter)
            assertTrue(b.writes.isEmpty())
        }
    }

    @Test fun storageModesRequireAnAdvertisedPhotoReaderForDualSave() {
        val cardOnly = modern - Ptp.OC_GET_OBJECT
        val modes = setOf(PhotoDestination.CARD, PhotoDestination.BOTH)
        assertEquals(setOf(PhotoDestination.CARD), Body(cardOnly).eos.storageModes)
        assertEquals(modes, Body(modern).eos.storageModes)
        assertEquals(modes, Body(cardOnly + Ptp.OC_GET_PARTIAL_OBJECT).eos.storageModes)
    }

    @Test fun jpegEventBetweenReleasesIsKeptWithoutCardListingSupport() {
        val b = Body(modern - Ptp.OC_GET_OBJECT_HANDLES)
        b.open()
        assertTrue(b.capture().ok)
        val off = b.calls.indexOf(listOf(0x9129, 2))
        assertEquals(listOf(0x9116), b.calls[off + 1])
        assertEquals(listOf(0x9129, 1), b.calls[off + 2])
        assertArrayEquals(jpg, b.eos.jpeg { true })
    }

    @Test fun legacyBodyWithNoObjectEventUsesCardDifference() {
        val b = Body(legacy)
        b.open()
        b.onPress = { b.handles = listOf(7, 8) }
        assertTrue(b.capture().ok)
        assertTrue(b.nowMs >= 1000)
        assertEquals(listOf(listOf(0x910f)), b.shutter)
        assertArrayEquals(jpg, b.eos.jpeg { true })
        assertEquals(listOf(Ptp.OC_GET_OBJECT, 8), b.calls.last())
    }

    @Test fun failedBaselineDoesNotGuessMostRecentFileAndTimeoutBlocksNextShot() {
        val b = Body()
        b.open()
        assertTrue(b.capture().ok)
        b.handles = null
        b.onPress = { b.handles = listOf(7, 9) }
        assertFalse(b.capture().ok)
        assertNull(b.eos.jpeg { true })
        assertEquals(Ptp.RC_DEVICE_BUSY, b.capture().code)
        assertEquals(2, b.shutter.count { it == listOf(0x9128, 2, 1) })
        assertFalse(b.calls.any { it[0] == Ptp.OC_GET_OBJECT })
    }

    @Test fun cardOnlyCanUseRawButPhoneRequiresJpeg() {
        val b = Body()
        b.open()
        b.onPress = { b.queue(added(8, raw = true)) }
        assertTrue(b.capture(jpeg = false).ok)
        assertNull(b.eos.jpeg { true })
        b.onPress = { b.queue(added(9, raw = true)) }
        assertFalse(b.capture().ok)
        assertTrue(b.eos.error.contains("JPEG"))
        assertNull(b.eos.jpeg { true })
        val noReader = Body(modern - Ptp.OC_GET_OBJECT)
        noReader.open()
        assertEquals(Ptp.RC_OPERATION_NOT_SUPPORTED, noReader.capture().code)
        assertTrue(noReader.shutter.isEmpty())
        assertTrue(noReader.capture(jpeg = false).ok)
    }

    @Test fun repeatedObjectNotificationCannotConfirmASecondCaptureWithoutListing() {
        val b = Body(modern - Ptp.OC_GET_OBJECT_HANDLES)
        b.open()
        assertTrue(b.capture().ok)
        assertArrayEquals(jpg, b.eos.jpeg { true })
        // 机身重发的是同一个文件的通知，绝不能用作第二次拍摄的回传。
        assertFalse(b.capture().ok)
        assertNull(b.eos.jpeg { true })
        assertEquals(1, b.calls.count { it.first() == Ptp.OC_GET_OBJECT })
    }

    @Test fun hostOnlyRequiresACardTargetAndRestoresItOnDisconnect() {
        val noCard = Body(dest = 4)
        noCard.open()
        assertEquals(Ptp.RC_STORE_NOT_AVAILABLE, noCard.capture().code)
        assertTrue(noCard.shutter.isEmpty())
        val b = Body(dest = 4, extra = record(0xc18a, ints(0xd11c, 3, 2, 4, 2)))
        b.open()
        assertTrue(b.capture().ok)
        assertEquals(listOf(0xd11c to 2), b.writes)
        b.eos.close()
        assertEquals(listOf(0xd11c to 2, 0xd11c to 4), b.writes)
    }

    @Test fun unexpectedHostTransferIsNotAnOnCardFile() {
        val b = Body()
        b.open()
        b.onPress = { b.queue(record(0xc186, ints(2, 0x3801, 0, jpg.size, 0) + "NEW.JPG".toByteArray())) }
        assertEquals(Ptp.RC_STORE_NOT_AVAILABLE, b.capture().code)
        assertNull(b.eos.jpeg { true })
        assertEquals(Ptp.RC_DEVICE_BUSY, b.capture().code)
    }

    @Test fun onlyAdvertisedAndEchoedSettingsAreAccepted() {
        val b = Body(extra = record(0xc18a, ints(0xd102, 3, 3, 0x38, 0x30, 0x0c)) +
            record(0xc18a, ints(0xd103, 3, 2, 0x48, 0x50)))
        b.open()
        assertEquals(listOf(1.0, 2.0), b.eos.timedShutters)
        assertEquals(listOf(100, 200), b.eos.isoValues)
        assertTrue(b.eos.shutterRange.supportsBulb)
        assertFalse(b.eos.setIso(800))
        assertFalse(b.eos.setShutter(3.0, false))
        assertTrue(b.writes.isEmpty())
        assertTrue(b.eos.setShutter(2.0, false))
        assertTrue(b.eos.setIso(200))
        b.echoWrites = false
        assertFalse(b.eos.setIso(100))
        assertEquals(200, b.eos.iso)
        assertFalse(b.capture(sec = 1.0).ok)
        assertTrue(b.shutter.isEmpty())
    }

    @Test fun viewfinderMapsTemporarilyNotReadyAndRestoresOriginalOutputs() {
        val b = Body(modern + 0x9153, extra = prop(0xd1b0, 1) + prop(0xd1b1, 0))
        b.open()
        assertTrue(b.eos.startView().ok)
        b.intercept = { op, _ -> if (op == 0x9153) failure(0xa102) else null }
        assertEquals(Ptp.RC_DEVICE_BUSY, b.eos.liveFrame().code)
        b.intercept = { op, _ -> if (op == 0x9153) ok(record(1, jpg)) else null }
        assertArrayEquals(jpg, b.eos.liveFrame().data)
        assertTrue(b.capture().ok)
        assertEquals(listOf(0xd1b1 to 1, 0xd1b0 to 2, 0xd1b0 to 1, 0xd1b1 to 0), b.writes)
        assertFalse(b.eos.liveFrame().ok)
    }

    @Test fun shutterTimeoutReleasesBothStagesWithoutRetryOrLegacyFallback() {
        val b = Body()
        b.open()
        b.intercept = { op, args ->
            if (op == 0x9128 && args[0] == 2) failure(Ptp.RC_LOCAL_IO) else null
        }
        assertFalse(b.capture().ok)
        assertEquals(Ptp.RC_DEVICE_BUSY, b.capture().code)
        assertEquals(listOf(listOf(0x9128, 1, 1), listOf(0x9128, 2, 1),
            listOf(0x9129, 2), listOf(0x9129, 1)), b.shutter)
    }

    @Test fun cancellationAtHalfPressNeverFullyPresses() {
        val b = Body()
        b.open()
        val r = b.capture(cancelled = { b.shutter.isNotEmpty() })
        assertEquals(Ptp.RC_TRANSACTION_CANCELLED, r.code)
        assertEquals(listOf(listOf(0x9128, 1, 1), listOf(0x9129, 1)), b.shutter)
    }

    @Test fun oldShutterWithSuccessTransportButBodyErrorIsAFailure() {
        val b = Body(legacy)
        b.open()
        b.intercept = { op, _ ->
            if (op == 0x910f) Response(Ptp.RC_OK, intArrayOf(7), null) else null
        }
        assertFalse(b.capture().ok)
        assertTrue(b.eos.error.contains("存储卡"))
        assertEquals(listOf(listOf(0x910f)), b.shutter)
    }

    @Test fun missingBulbCapabilityOrConflictingDialBlocksShutter() {
        val legacyBulb = Body(legacy, mode = 4)
        legacyBulb.open()
        assertFalse(legacyBulb.capture(sec = 60.0, bulb = true).ok)
        assertTrue(legacyBulb.shutter.isEmpty())
        val modernBulb = Body(mode = 4)
        modernBulb.open()
        assertFalse(modernBulb.capture().ok)
        assertTrue(modernBulb.shutter.isEmpty())
    }

    @Test fun bulbUsesPairedPressForExactlyTheRequestedInterval() {
        val b = Body(tv = 0x0c)
        b.open()
        assertTrue(b.capture(sec = 32.5, bulb = true).ok)
        assertEquals(32500L, b.nowMs)
        assertEquals(listOf(listOf(0x9128, 3, 1), listOf(0x9129, 3)), b.shutter)
    }

    @Test fun cancellationOfDedicatedBulbSendsEndAndDoesNotReportAPhoto() {
        val b = Body(modern + setOf(0x9125, 0x9126), mode = 4)
        b.open()
        val r = b.capture(60.0, bulb = true, cancelled = { b.nowMs >= 1000 })
        assertEquals(Ptp.RC_TRANSACTION_CANCELLED, r.code)
        assertEquals(listOf(listOf(0x9125), listOf(0x9126)), b.shutter)
        assertNull(b.eos.jpeg { true })
    }

    @Test fun bulbKeepAliveFailureReleasesAndDoesNotReportShortenedPhotoAsSuccess() {
        val b = Body(modern + 0x911d, mode = 4)
        b.open()
        b.intercept = { op, _ ->
            if (op == 0x911d && b.nowMs >= 10000) failure(Ptp.RC_LOCAL_IO) else null
        }
        assertFalse(b.capture(60.0, bulb = true).ok)
        assertEquals(listOf(listOf(0x9128, 3, 1), listOf(0x9129, 3)), b.shutter)
        assertNull(b.eos.jpeg { true })
    }

    @Test fun failedReleaseIsRetriedOnCloseAndBlocksAnotherShutter() {
        val b = Body(mode = 4)
        b.open()
        b.intercept = { op, _ -> if (op == 0x9129) failure(Ptp.RC_LOCAL_IO) else null }
        assertFalse(b.capture(60.0, bulb = true).ok)
        assertEquals(Ptp.RC_DEVICE_BUSY, b.capture(60.0, bulb = true).code)
        b.intercept = { _, _ -> null }
        b.eos.close()
        assertEquals(listOf(listOf(0x9128, 3, 1), listOf(0x9129, 3), listOf(0x9129, 3)), b.shutter)
    }
}

package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.Response
import org.junit.Assert.*
import org.junit.Test

/** 在 USB 事务边界模拟富士机身，属性、对象列表及 JPEG 都通过正式解析路径。 */
class FujiRemoteTest {
    private val preview = 0x80000001.toInt()
    private val ops = setOf(0x1007, 0x1008, 0x1009, 0x100b, 0x100e, 0x1014, 0x1015, 0x1016, 0x1018, 0x101c, 0x902b)
    private val jpg = byteArrayOf(-1, -40, 78, 12, -1, -39)
    private fun ok(bytes: ByteArray? = null, tid: Int = 1) = Response(Ptp.RC_OK, intArrayOf(), bytes, tid)
    private fun fail(code: Int) = Response(code, intArrayOf(), null)
    private fun ints(vararg values: Int) = values.fold(byteArrayOf()) { data, v -> data + Ptp.uint32(v) }
    private fun desc(code: Int, type: Int, value: Int, vararg options: Int): ByteArray {
        fun bytes(x: Int) = if (type == Ptp.DT_UINT16 || type == Ptp.DT_INT16) Ptp.uint16(x) else Ptp.uint32(x)
        return Ptp.uint16(code) + Ptp.uint16(type) + byteArrayOf(1) + bytes(value) + bytes(value) +
            byteArrayOf(2) + Ptp.uint16(options.size) + options.fold(byteArrayOf()) { data, v -> data + bytes(v) }
    }

    private inner class Body(val operations: Set<Int> = ops, props: Set<Int> = setOf(0xd201, 0xd018)) {
        var clock = 0L
        var shutter = 1_000_000
        var iso = -3
        var af = 2
        var focusMode: Int? = null
        var priority = 1
        var mode = 1
        var quality = 2
        var action = 0
        var allowBulb = true
        var echo = true
        var initial = listOf(7)
        var after = listOf(7, 8, 9)
        var finished = false
        var intercept: (Int, IntArray) -> Response? = { _, _ -> null }
        val calls = mutableListOf<List<Int>>()
        val writes = mutableListOf<Pair<Int, Int>>()
        val triggers = mutableListOf<Int>()
        val deletes get() = calls.filter { it[0] == Ptp.OC_DELETE_OBJECT }
        val downloads get() = calls.filter { it[0] == Ptp.OC_GET_OBJECT }.map { it[1] }
        val remote = FujiRemote(operations, props, ::usb, now = { clock }, pause = { clock += it })

        private fun usb(op: Int, args: IntArray, payload: ByteArray?): Response {
            assertTrue(op in operations)
            calls += listOf(op) + args.toList()
            if (op == Ptp.OC_INITIATE_CAPTURE) {
                assertArrayEquals(intArrayOf(0, 0), args)
                triggers += action
            }
            intercept(op, args)?.let { return it }
            val code = args.firstOrNull()
            return when (op) {
                0x902b -> ok(ints(0))
                0x1014 -> when (code) {
                    0xd208 -> ok(if (allowBulb) desc(code, 4, 0, 0x200, 4, 0x304, 0x500, 12)
                        else desc(code, 4, 0, 0x200, 4, 0x304))
                    0x500d -> ok(desc(code, 6, shutter, 1_000_000, 2_000_000, 64_000_000, -1))
                    0x500f -> ok(desc(code, 5, iso, -3, 100, 800, 1600))
                    else -> fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                }
                0x1015 -> when (code) {
                    0xd207 -> ok(Ptp.uint16(priority))
                    0xd209 -> ok(Ptp.uint16(af))
                    0x500a -> focusMode?.let { ok(Ptp.uint16(it)) } ?: fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                    0xd201 -> ok(Ptp.uint16(mode))
                    0xd018 -> ok(Ptp.uint16(quality))
                    0x500d -> ok(ints(shutter))
                    0x500f -> ok(ints(iso))
                    else -> fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                }
                0x1016 -> {
                    val key = args.single()
                    val raw = requireNotNull(payload)
                    val expected = if (key == 0x500d || key == 0x500f) 4 else 2
                    assertEquals(expected, raw.size)
                    val v = if (expected == 4) Ptp.toUInt32(raw) else Ptp.toUInt16(raw)
                    writes += key to v
                    when (key) {
                        0xd207 -> priority = v
                        0xd208 -> action = v
                        0x500d -> if (echo) shutter = v
                        0x500f -> if (echo) iso = v
                        else -> error("不得切换存储位置、画质等其他机身设置")
                    }
                    ok()
                }
                0x101c -> ok(tid = 81)
                0x1018, 0x100b -> ok()
                0x1007 -> {
                    assertArrayEquals(intArrayOf(-1, 0, 0), args)
                    val handles = if (finished) after else initial
                    ok(ints(handles.size, *handles.toIntArray()))
                }
                0x1008 -> ok(ints(if (code == preview) 0x10000002 else 0x10000001,
                    if (code == 8) 0xb103 else 0x3801, jpg.size) + ByteArray(41))
                0x1009 -> ok(jpg)
                0x100e -> {
                    if (action == 0x304 || action == 12) finished = true
                    ok()
                }
                else -> error("unexpected PTP command $op")
            }
        }

        fun open() { assertNull(remote.open()) }
        fun shoot(duration: Double = 1.0, bulb: Boolean = false, jpeg: Boolean = true,
                  cancelled: () -> Boolean = { false }) =
            remote.capture(duration, bulb, jpeg, { _, _ -> }, {}, cancelled)
    }

    @Test fun noWritesInReaderOrUnknownModes() {
        val reader = Body(ops - Ptp.OC_INITIATE_CAPTURE)
        assertNotNull(reader.remote.open())
        assertTrue(reader.calls.isEmpty())
        val other = Body()
        other.intercept = { op, _ -> if (op in 0x1014..0x1015) fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED) else null }
        assertNotNull(other.remote.open())
        assertTrue(other.writes.isEmpty())
        assertTrue(other.triggers.isEmpty())
    }

    @Test fun handBackOnlyTheControlWeTook() {
        val b = Body()
        b.open()
        b.remote.close()
        assertEquals(listOf(0xd207 to 2, 0xd207 to 1), b.writes)
        val alreadyHost = Body().apply { priority = 2 }
        alreadyHost.open()
        alreadyHost.remote.close()
        assertTrue(alreadyHost.writes.isEmpty())
    }

    @Test fun useExtendedPropertiesAndRejectWrongModeBeforePress() {
        val b = Body(props = emptySet())
        val drive = desc(0xd201, 4, 1, 1, 2)
        b.intercept = { op, _ -> if (op == 0x902b) ok(ints(1, drive.size) + drive) else null }
        b.open()
        b.mode = 2
        assertFalse(b.shoot().ok)
        b.mode = 1
        assertFalse(b.shoot(jpeg = false).ok)
        assertTrue(b.triggers.isEmpty())
        val raw = Body().apply { quality = 1 }
        raw.open()
        assertFalse(raw.shoot().ok)
        assertTrue(raw.triggers.isEmpty())
    }

    @Test fun identifyDriveByDescriptorNotCodeFourAlone() {
        fun body(current: Int, vararg choices: Int): Body {
            val b = Body()
            val bytes = desc(0xd201, Ptp.DT_UINT32, current, *choices)
            b.intercept = { op, args -> if (op == 0x1014 && args[0] == 0xd201) ok(bytes) else null }
            b.open()
            return b
        }
        assertTrue(body(4, 4, 5, 16).shoot().ok)
        assertTrue(body(4, 4, 8).shoot().ok)
        assertTrue(body(4, 4, 6, 16).shoot().ok)
        assertTrue(body(1, 1, 2, 3, 4, 5).shoot().ok)
        assertFalse(body(4, 1, 2, 3, 4, 5).shoot().ok)
        assertFalse(body(4, 4).shoot().ok)
        assertFalse(body(16, 4, 5, 16).shoot().ok)
    }

    @Test fun parameterWritesUseOnlyListedCodesAndReadBack() {
        val b = Body()
        b.open()
        val r = b.remote
        assertTrue(r.isoAuto)
        assertEquals(listOf(100, 800, 1600), r.isoValues)
        assertEquals(listOf(1.0, 2.0, 60.0), r.timedShutters)
        assertEquals(60.0, r.shutterRange.maxSec!!, 0.001)
        assertFalse(r.shutterRange.supportsBulb)
        assertTrue(r.setIso(800))
        assertTrue(r.setShutter(2.0, false))
        assertEquals(800, r.iso)
        assertEquals(2_000_000, b.shutter)
        assertFalse(r.setIso(200))
        assertFalse(r.setShutter(4.0, false))
        assertEquals(3, b.writes.size) // priority + ISO + shutter
        b.echo = false
        assertFalse(r.setIso(1600))
        assertFalse(b.shoot(1.0).ok)
        assertTrue(b.triggers.isEmpty())
    }

    @Test fun currentShutterOnlyWithoutDescriptorNeverGuessesOtherSettings() {
        val b = Body(ops - Ptp.OC_GET_DEVICE_PROP_DESC)
        b.open()
        assertEquals(listOf(1.0), b.remote.timedShutters)
        assertFalse(b.remote.setShutter(2.0, false))
        assertFalse(b.remote.setIso(800))
        assertTrue(b.shoot().ok)
        assertFalse(b.writes.any { it.first == 0x500d || it.first == 0x500f })
    }

    @Test fun oldSignedShutterUsesD219WhenNativeTimeIsUnavailable() {
        val b = Body()
        var oldTime = 0
        b.intercept = { op, args ->
            when {
                args.firstOrNull() == 0x500d -> fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                op == 0x1014 && args.single() == 0xd219 -> ok(desc(0xd219, 3, oldTime, 0, -6, -31))
                op == 0x1015 && args.single() == 0xd219 -> ok(Ptp.uint16(oldTime))
                op == 0x1016 && args.single() == 0xd219 -> ok().also { oldTime = -6 }
                else -> null
            }
        }
        b.open()
        assertEquals(listOf(1.0, 2.0), b.remote.timedShutters)
        assertTrue(b.shoot(2.0).ok)
        assertEquals(2.0, b.remote.seconds!!, 0.001)
    }

    @Test fun fixedDialUsesReportedSpeedAcrossThreeIndependentSamples() {
        // X-T5 属性报告中的 0x500D=7812 和 0xD201=4。每次采样保留前面的拍照对象。
        val b = Body().apply { priority = 2 }
        b.intercept = { op, args ->
            when {
                op == 0x1014 && args.single() == 0x500d -> ok(desc(0x500d, 6, 7812, 7812))
                op == 0x1014 && args.single() == 0xd201 -> ok(desc(0xd201, 4, 4, 4, 6, 16))
                op == 0x1009 -> ok(jpg.clone().also { it[2] = args.single().toByte() })
                else -> null
            }
        }
        b.open()
        assertEquals(listOf(1.0 / 125), b.remote.timedShutters)
        for (id in 10..12) {
            b.finished = false
            b.after = b.initial + id
            assertTrue(b.shoot(1.0 / 125).ok)
            assertEquals(id, b.remote.jpeg { true }!![2].toInt())
            b.initial = b.after
        }
        assertEquals(listOf(10, 11, 12), b.downloads)
        assertEquals(3L, b.remote.sequence)
        assertTrue(b.writes.all { it.first == 0xd208 })
        assertTrue(b.deletes.isEmpty())
    }

    @Test fun shotRetrievesOnlyNewJpegAlongsideRaf() {
        val b = Body()
        b.open()
        assertTrue(b.shoot().ok)
        assertEquals(listOf(0x200, 0x304), b.triggers)
        assertTrue(b.clock >= 1300L)
        assertEquals(listOf(9), b.downloads)
        assertTrue(b.deletes.isEmpty())
        assertSame(jpg, b.remote.jpeg { true })
        assertNull(b.remote.jpeg { false })
        assertSame(jpg, b.remote.thumbnail())
        assertEquals(1L, b.remote.sequence)
        b.initial = b.after
        assertFalse(b.shoot().ok)
        assertEquals(2L, b.remote.sequence)
        assertNull(b.remote.jpeg { true })
        assertEquals(listOf(9), b.downloads)
    }

    @Test fun noBaselineNoPressAndNoOldFallback() {
        val b = Body()
        b.open()
        b.intercept = { op, _ -> if (op == 0x1007) ok(ints(2, 7)) else null }
        assertFalse(b.shoot().ok)
        assertTrue(b.triggers.isEmpty())
        assertTrue(b.downloads.isEmpty())
    }

    @Test fun oversizedCaptureStopsBeforeUsbDownload() {
        val b = Body()
        b.open()
        b.intercept = { op, args ->
            if (op == Ptp.OC_GET_OBJECT_INFO && args.single() == 9)
                ok(ints(0x10000001, 0x3801, 40 * 1024 * 1024) + ByteArray(41))
            else null
        }
        assertFalse(b.shoot().ok)
        assertTrue(b.remote.error.contains("32 MiB"))
        assertTrue(b.downloads.isEmpty())
        assertTrue(b.deletes.isEmpty())
    }

    @Test fun ambiguousMissingOrTruncatedJpegNeverAccepted() {
        for (newHandles in listOf(listOf(7, 8), listOf(7, 9, 10), listOf(7, preview), listOf(7, 9))) {
            val b = Body().apply { after = newHandles }
            b.open()
            b.intercept = { op, _ -> if (op == 0x1009) ok(jpg.copyOf(5)) else null }
            assertFalse(b.shoot().ok)
            assertNull(b.remote.thumbnail())
            assertTrue(b.deletes.isEmpty())
            assertEquals(if (newHandles == listOf(7, 9)) listOf(9) else emptyList<Int>(), b.downloads)
        }
    }

    @Test fun focusFailureTimeoutAndCancellationReleaseHalfPress() {
        for (status in listOf(3, 1, 2)) {
            val b = Body().apply { af = status }
            b.open()
            assertFalse(b.shoot { status == 2 && b.clock >= 50L }.ok)
            assertEquals(listOf(0x200, 4), b.triggers)
            assertTrue(b.clock <= 5000L)
        }
    }

    @Test fun manualFocusStillHalfPressesWithoutWaitingForAutofocus() {
        for (bulb in listOf(false, true)) {
            val b = Body().apply {
                focusMode = 1
                if (bulb) shutter = -1
            }
            b.open()
            b.calls.clear()
            // MF 半按后的 AF 状态可能不可用，不能用它决定是否合焦。
            b.af = if (bulb) 4 else 3
            b.intercept = { op, _ ->
                if (op == 0x100e && b.action in listOf(0x304, 0x500)) assertTrue(b.clock >= 300)
                null
            }
            assertTrue(b.shoot(if (bulb) 60.0 else 1.0, bulb).ok)
            assertEquals(if (bulb) listOf(0x200, 0x500, 12) else listOf(0x200, 0x304), b.triggers)
            assertFalse(b.calls.contains(listOf(0x1015, 0xd209)))
            assertEquals(listOf(9), b.downloads)
            assertSame(jpg, b.remote.jpeg { true })
            assertTrue(b.remote.diagnostic.contains("MF"))
        }
    }

    @Test fun manualFocusConnectsWithoutAfStatusAndCancelsBeforeFullPress() {
        val b = Body().apply { focusMode = 1 }
        b.intercept = { op, args ->
            if (op == 0x1015 && args.single() == 0xd209) fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED) else null
        }
        b.open()
        assertEquals(Ptp.RC_TRANSACTION_CANCELLED, b.shoot { b.clock >= 100 }.code)
        assertEquals(listOf(0x200, 4), b.triggers)
        assertTrue(b.downloads.isEmpty())
        assertTrue(b.shoot().ok)
    }

    @Test fun xt3DescriptorUsesCurrentModeNotDefaultAndKeepsBulbRelease() {
        // X-T3 实机属性表 https://github.com/gphoto/libgphoto2/issues/496
        val b = Body(props = setOf(0xd201, 0xd018, 0x500a)).apply {
            shutter = -1
            priority = 2
            quality = 4
            af = 4
        }
        var selected = 0x8001
        b.intercept = { op, args ->
            if (op != 0x1014) null else when (val code = args.single()) {
                0x500a -> ok(desc(code, 4, selected, 1, 0x8001, 0x8002).also {
                    Ptp.uint16(1).copyInto(it, 5) // 出厂值 MF，当前值取拨杆
                })
                0xd201 -> ok(desc(code, 4, 4, 4, 8))
                0xd208 -> ok(desc(code, 4, 772, 260, 512, 4, 772, 1280, 12, 40960, 6,
                    36864, 2, 37120, 1, 37376, 64, 37632, 5, 2052, 128))
                else -> null
            }
        }
        b.open()
        assertFalse(b.shoot(60.0, true).ok)
        assertEquals(listOf(0x200, 4), b.triggers)
        selected = 1
        assertTrue(b.shoot(60.0, true).ok)
        assertEquals(listOf(0x200, 4, 0x200, 0x500, 12), b.triggers)
        assertEquals(listOf(9), b.downloads)
        assertTrue(b.writes.all { it.first == 0xd208 })
    }

    @Test fun readFocusSwitchForEachFrameAndDoNotBypassAfFailure() {
        val b = Body().apply { focusMode = 0x8001 }
        b.open()
        b.focusMode = 1
        b.af = 3
        assertTrue(b.shoot().ok)
        for (mode in listOf(0x8001, 0x8002, 0x1234, null)) {
            b.focusMode = mode
            b.triggers.clear()
            assertFalse(b.shoot().ok)
            assertEquals(listOf(0x200, 4), b.triggers)
            assertNull(b.remote.thumbnail())
        }
        assertEquals(listOf(9), b.downloads)
    }

    @Test fun manualFocusDoesNotBypassIoErrorsOrFailedHalfPress() {
        for (code in listOf(Ptp.RC_LOCAL_IO, Ptp.RC_SESSION_NOT_OPEN)) {
            for (half in listOf(false, true)) {
                val b = Body().apply { focusMode = 1 }
                b.open()
                b.intercept = { op, args ->
                    when {
                        !half && op == 0x1015 && args.single() == 0x500a -> fail(code)
                        half && op == 0x100e && b.action == 0x200 -> fail(code)
                        else -> null
                    }
                }
                assertEquals(code, b.shoot().code)
                assertEquals(if (half) listOf(0x200, 4) else emptyList<Int>(), b.triggers)
                assertTrue(b.downloads.isEmpty())
            }
        }
    }

    @Test fun unknownAfStatusIsNotProofOfManualFocus() {
        val b = Body().apply { focusMode = 0x8001 }
        b.open()
        b.af = 4
        assertFalse(b.shoot().ok)
        assertEquals(listOf(0x200, 4), b.triggers)
        assertTrue(b.remote.error.contains("D209"))
        assertTrue(b.remote.error.contains("0x0004"))
    }

    @Test fun invalidModeAndUnavailableAfNeverBecomeManualFocus() {
        val b = Body().apply { focusMode = 1 }
        b.open()
        b.intercept = { op, args ->
            when {
                op == 0x1015 && args.single() == 0x500a -> ok(byteArrayOf(1)) // 截断的 UINT16
                op == 0x1015 && args.single() == 0xd209 -> fail(Ptp.RC_LOCAL_IO)
                else -> null
            }
        }
        assertEquals(Ptp.RC_LOCAL_IO, b.shoot().code)
        assertEquals(listOf(0x200, 4), b.triggers)
        assertTrue(b.remote.diagnostic.contains("0xFFFF"))
    }

    @Test fun unknownFullPressNeverFallsBackOrRepeats() {
        val b = Body()
        b.open()
        b.intercept = { op, _ -> if (op == 0x100e && b.action == 0x304) fail(Ptp.RC_LOCAL_IO) else null }
        assertFalse(b.shoot().ok)
        assertFalse(b.shoot().ok)
        assertEquals(listOf(0x200, 0x304, 4), b.triggers)
        assertTrue(b.downloads.isEmpty())
    }

    @Test fun bulbRequiresBodyDialAndBothRemoteCommands() {
        for (camera in listOf(Body(), Body().apply { shutter = -1; allowBulb = false })) {
            camera.open()
            assertFalse(camera.remote.shutterRange.supportsBulb)
            assertFalse(camera.shoot(45.0, true).ok)
            assertTrue(camera.triggers.isEmpty())
        }
        val b = Body().apply { shutter = -1 }
        b.open()
        assertTrue(b.remote.shutterRange.supportsBulb)
        assertFalse(b.shoot().ok)
        assertTrue(b.shoot(45.0, true).ok)
        assertEquals(listOf(0x200, 0x500, 12), b.triggers)
        assertTrue(b.clock >= 45300L)
    }

    @Test fun bulbClosesOnCancellationDisconnectOrLostResponse() {
        for (mode in 0..2) {
            val b = Body().apply { shutter = -1 }
            b.open()
            b.intercept = { op, _ ->
                if (mode == 2 && op == 0x100e && b.action == 0x500) fail(Ptp.RC_LOCAL_IO) else null
            }
            val result = b.remote.capture(60.0, true, true,
                { _, _ -> if (mode == 1) b.remote.close() }, {}, { mode == 0 && b.clock > 500 })
            assertFalse(result.ok)
            assertEquals(listOf(0x200, 0x500, 12), b.triggers)
            assertTrue(b.clock < 1000L)
        }
    }

    @Test fun rejectedBulbReleaseNeverReplaysAnArmedTrigger() {
        val b = Body().apply { shutter = -1 }
        b.open()
        b.intercept = { op, _ ->
            if (op == 0x1016 && b.action == 0x500) fail(Ptp.RC_LOCAL_IO) else null
        }
        assertFalse(b.shoot(45.0, true).ok)
        assertTrue(b.remote.error.contains("释放"))
        assertEquals(listOf(0x200, 0x500), b.triggers)
        b.intercept = { _, _ -> null }
        b.remote.close()
        assertEquals(listOf(0x200, 0x500, 12), b.triggers)
    }

    @Test fun previewRequiresCompleteCapabilityAndNonConflictingHandle() {
        val limited = Body(ops - Ptp.OC_DELETE_OBJECT)
        limited.open()
        assertFalse(limited.remote.previewSupported)
        assertFalse(limited.remote.startView().ok)
        val b = Body().apply { initial = listOf(7, preview) }
        b.open()
        assertFalse(b.remote.startView().ok)
        assertFalse(b.remote.liveFrame().ok)
        assertTrue(b.deletes.isEmpty())
        assertTrue(b.downloads.isEmpty())
    }

    @Test fun uncertainPreviewBlocksCaptureAndNeverAcknowledgesVirtualObject() {
        val b = Body()
        b.open()
        b.intercept = { op, _ -> if (op == 0x101c) ok(tid = 0) else null }
        assertFalse(b.remote.startView().ok)
        assertFalse(b.remote.liveFrame().ok)
        assertFalse(b.shoot().ok)
        assertTrue(b.deletes.isEmpty())
        assertTrue(b.triggers.isEmpty())

        val active = Body()
        active.open()
        assertTrue(active.remote.startView().ok)
        active.intercept = { op, _ -> if (op == 0x1018) fail(Ptp.RC_DEVICE_BUSY) else null }
        assertFalse(active.shoot().ok)
        assertTrue(active.triggers.isEmpty())
    }

    @Test fun previewHandleInStillStorageIsNeverReadOrDeleted() {
        val b = Body()
        b.open()
        assertTrue(b.remote.startView().ok)
        b.intercept = { op, _ ->
            if (op == Ptp.OC_GET_OBJECT_INFO)
                ok(ints(0x10000001, 0x3801, jpg.size) + ByteArray(41))
            else null
        }
        assertEquals(Ptp.RC_ACCESS_DENIED, b.remote.liveFrame().code)
        assertTrue(b.downloads.isEmpty())
        assertTrue(b.deletes.isEmpty())
    }

    @Test fun previewOnlyConsumesCompleteVirtualFrameAndTerminatesOriginalTransaction() {
        val b = Body()
        b.open()
        assertTrue(b.remote.startView().ok)
        b.intercept = { op, _ -> if (op == 0x1009) ok(jpg.copyOf(4)) else null }
        assertFalse(b.remote.liveFrame().ok)
        assertTrue(b.deletes.isEmpty())
        b.intercept = { op, _ -> if (op == 0x1008) fail(Ptp.RC_INVALID_OBJECT_HANDLE) else null }
        assertEquals(Ptp.RC_DEVICE_BUSY, b.remote.liveFrame().code)
        assertTrue(b.deletes.isEmpty())
        b.intercept = { _, _ -> null }
        assertArrayEquals(jpg, b.remote.liveFrame().data)
        assertTrue(b.shoot().ok)
        assertEquals(listOf(listOf(0x100b, preview, 0)), b.deletes)
        val stop = b.calls.indexOf(listOf(0x1018, 81))
        assertTrue(stop >= 0 && stop < b.calls.indexOf(listOf(0x100e, 0, 0)))
        assertFalse(b.remote.liveFrame().ok)
        assertEquals(1, b.deletes.size)
    }
}

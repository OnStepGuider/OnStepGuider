package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink as Ptp
import com.beichen.guider.link.PtpCameraLink.Response
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 在 USB 事务边界模拟富士机身，属性、对象列表及 JPEG 都通过正式解析路径。 */
class FujiRemoteTest {
    @get:Rule val files = TemporaryFolder()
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
        var media: Int? = null
        var mediaValues = intArrayOf(1, 2, 3, 4)
        val mediaWrites get() = writes.filter { it.first == 0xd20c }.map { it.second }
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
        var onPause: () -> Unit = {}
        val monitor = Any()
        val remote = FujiRemote(operations, props, ::usb, monitor, now = { clock }, pause = { clock += it; onPause() })

        private fun usb(op: Int, args: IntArray, payload: ByteArray?): Response {
            assertTrue(op in operations)
            assertTrue(Ptp.allowFujiCommand(op, args, remote))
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
                    0xd20c -> media?.let { ok(desc(0xd20c, 4, it, *mediaValues)) }
                        ?: fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                    else -> fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                }
                0x1015 -> when (code) {
                    0xd207 -> ok(Ptp.uint16(priority))
                    0xd209 -> ok(Ptp.uint16(af))
                    0x500a -> focusMode?.let { ok(Ptp.uint16(it)) } ?: fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
                    0xd201 -> ok(Ptp.uint16(mode))
                    0xd018 -> ok(Ptp.uint16(quality))
                    0xd20c -> media?.let { ok(Ptp.uint16(it)) } ?: fail(Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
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
                        0xd20c -> {
                            check(media != null && v in mediaValues)
                            if (echo) media = v
                        }
                        0x500d -> if (echo) shutter = v
                        0x500f -> if (echo) iso = v
                        else -> error("不得切换画质等其他机身设置")
                    }
                    ok()
                }
                0x101c -> ok(tid = 81)
                0x1018, 0x100b -> ok()
                Ptp.OC_GET_STORAGE_INFO -> {
                    assertArrayEquals(intArrayOf(0x10000001), args)
                    ok(stillStore())
                }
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

    @Test fun noD20cDoesNotBlockJpegOrClaimToControlTheCard() {
        val b = Body()
        b.open()
        assertNull(b.remote.storageMode)
        assertTrue(b.remote.storageModes.isEmpty())
        assertFalse(b.remote.setStorageMode(PhotoDestination.CARD))
        assertTrue(b.shoot().ok)
        assertArrayEquals(jpg, b.remote.jpeg { true })
        assertTrue(b.mediaWrites.isEmpty())
    }

    @Test fun xt3WithOnlyStillAndLiveRamDoesNotClaimCardOnly() {
        val b = Body(ops + setOf(0x1004, 0x1005)).apply {
            media = 2 // 用户原先另存 RAF，手机接收 JPEG。
            intercept = { op, _ -> if (op == 0x1004) ok(ints(2, 0x10000001, 0x10000002)) else null }
        }
        b.open()
        assertEquals(PhotoDestination.BOTH, b.remote.storageMode)
        assertEquals(setOf(PhotoDestination.PHONE, PhotoDestination.BOTH), b.remote.storageModes)
        assertFalse(b.remote.setStorageMode(PhotoDestination.CARD))
        assertTrue(b.remote.setStorageMode(PhotoDestination.BOTH))
        assertTrue(b.mediaWrites.isEmpty())
        assertTrue(b.remote.setStorageMode(PhotoDestination.PHONE))
        assertEquals(PhotoDestination.PHONE, b.remote.storageMode)
        assertTrue(b.remote.setStorageMode(PhotoDestination.BOTH))
        assertEquals(listOf(4, 2), b.mediaWrites)
        assertTrue(b.shoot().ok)
        assertArrayEquals(jpg, b.remote.jpeg { true })
        b.remote.close()
        assertEquals(listOf(4, 2), b.mediaWrites)
    }

    @Test fun useMatchingCardFormatAndRestoreUnlessUserChangedItOnBody() {
        for ((q, target) in listOf(2 to 3, 5 to 1)) {
            val b = Body().apply { media = 4; quality = q }
            b.open()
            assertTrue(b.remote.setStorageMode(PhotoDestination.BOTH))
            assertEquals(listOf(target), b.mediaWrites)
            assertTrue(b.remote.verifyStorageMode(PhotoDestination.BOTH))
            if (q == 5) {
                b.media = 2
                assertFalse(b.remote.verifyStorageMode(PhotoDestination.BOTH))
                assertTrue(b.remote.error.isNotEmpty())
            }
            b.remote.close()
            assertEquals(if (q == 2) listOf(target, 4) else listOf(target), b.mediaWrites)
        }
    }

    @Test fun neverWriteUnknownReadOnlyOrUnadvertisedCardFormats() {
        for (raw in listOf(
            desc(0xd20c, 4, 8, 1, 2, 3, 4, 8),
            desc(0xd20c, 4, 4, 1, 2, 4), // JPEG 不在枚举内，不擅自改成 RAW。
            desc(0xd20c, 4, 4, 1, 2, 3, 4).apply { this[4] = 0 },
            desc(0xd20c, 6, 4, 1, 2, 3, 4),
            desc(0xd20c, 4, 4, 1, 2, 3, 4).dropLast(1).toByteArray(),
        )) {
            val b = Body().apply {
                media = 4
                intercept = { op, args -> if (op == 0x1014 && args.single() == 0xd20c) ok(raw) else null }
            }
            b.open()
            assertFalse(b.remote.setStorageMode(PhotoDestination.BOTH))
            assertTrue(b.mediaWrites.isEmpty())
        }
        val ignored = Body().apply { media = 4; echo = false }
        ignored.open()
        assertFalse(ignored.remote.setStorageMode(PhotoDestination.BOTH))
        assertEquals(PhotoDestination.PHONE, ignored.remote.storageMode)
        assertEquals(listOf(3), ignored.mediaWrites)
    }

    private fun withCard(cardObjects: Set<Int> = setOf(9)) = Body(ops + setOf(0x1004, 0x1005)).apply {
        media = 3
        val cardId = 0x20000001
        intercept = { op, args ->
            when {
                op == 0x1004 -> ok(ints(2, 0x10000001, cardId))
                op == 0x1005 && args.single() == cardId ->
                    ok(Ptp.uint16(4) + Ptp.uint16(2) + Ptp.uint16(0) + ints(1000, 0, 500, 0, 20) + byteArrayOf(0, 0))
                op == 0x1008 && args.single() in cardObjects ->
                    ok(ints(cardId, if (args.single() == 8) 0xb103 else 0x3801, jpg.size) + ByteArray(41))
                else -> null
            }
        }
        open()
        assertTrue(remote.setStorageMode(PhotoDestination.CARD))
    }

    @Test fun cardOnlyRequiresANewCardObjectAndNeverDeletesOrDownloads() {
        val b = withCard()
        assertEquals(PhotoDestination.CARD, b.remote.storageMode)
        assertTrue(b.shoot(jpeg = false).ok)
        assertFalse(b.remote.framePending)
        assertNull(b.remote.jpeg { true })
        assertTrue(b.downloads.isEmpty() && b.deletes.isEmpty())
        val missing = withCard(setOf(7)) // 只有旧卡片照片，新增对象均位于临时 RAM。
        assertFalse(missing.shoot(jpeg = false).ok)
        assertTrue(missing.remote.error.contains("未能确认"))
        assertTrue(missing.remote.framePending)
        val count = missing.triggers.size
        assertFalse(missing.shoot(jpeg = false).ok)
        assertEquals(count, missing.triggers.size)
        assertTrue(missing.downloads.isEmpty() && missing.deletes.isEmpty())
    }

    @Test fun removedCardStopsBeforeReleaseAndBulbRequiresTheRequestedFormats() {
        val removed = withCard()
        removed.intercept = { op, _ -> if (op == 0x1004) ok(ints(0)) else null }
        assertFalse(removed.shoot(jpeg = false).ok)
        assertTrue(removed.triggers.isEmpty())
        val bulb = withCard(setOf(8, 9)).apply { media = 1; shutter = -1 }
        assertTrue(bulb.remote.setStorageMode(PhotoDestination.CARD))
        assertTrue(bulb.shoot(60.0, bulb = true, jpeg = false).ok)
        assertEquals(listOf(0x200, 0x500, 12), bulb.triggers)
        assertTrue(bulb.downloads.isEmpty() && bulb.deletes.isEmpty())
        val partial = withCard().apply { media = 1 }
        assertTrue(partial.remote.setStorageMode(PhotoDestination.CARD))
        assertFalse(partial.shoot(jpeg = false).ok)
    }

    @Test fun plateSolvingRequestsAJpegWithoutChangingCardOnly() {
        val b = withCard()
        assertTrue(b.shoot(jpeg = true).ok)
        assertArrayEquals(jpg, b.remote.jpeg { true })
        assertEquals(PhotoDestination.CARD, b.remote.storageMode)
        assertTrue(b.mediaWrites.isEmpty() && b.deletes.isEmpty())
    }

    @Test fun changingCardToBothUsesExistingFormatAndPrefersTheStillRamCopy() {
        for (ids in listOf(listOf(7, 9, 10), listOf(7, 10, 9))) {
            val b = withCard().apply { after = ids }
            assertTrue(b.remote.setStorageMode(PhotoDestination.BOTH))
            assertEquals(PhotoDestination.BOTH, b.remote.storageMode)
            assertTrue(b.shoot().ok)
            assertEquals(listOf(10), b.downloads)
            assertTrue(b.mediaWrites.isEmpty() && b.deletes.isEmpty())
        }
        val duplicate = withCard().apply { after = listOf(7, 9, 10, 11) }
        assertTrue(duplicate.remote.setStorageMode(PhotoDestination.BOTH))
        assertFalse(duplicate.shoot().ok)
        assertTrue(duplicate.downloads.isEmpty() && duplicate.deletes.isEmpty())
    }

    @Test fun manualStorageRefreshPicksUpChangedBodyAndCardWithoutPollingLiveView() {
        val b = withCard()
        val normal = b.intercept
        b.calls.clear()
        b.media = 4
        b.intercept = { op, args -> if (op == 0x1004) ok(ints(0)) else normal(op, args) }
        assertTrue(b.remote.refresh())
        assertFalse(b.calls.any { it.first() == 0x1004 || it.getOrNull(1) == 0xd20c })
        b.remote.refreshStorage()
        assertEquals(PhotoDestination.PHONE, b.remote.storageMode)
        assertFalse(PhotoDestination.CARD in b.remote.storageModes)
        b.intercept = normal
        b.remote.refreshStorage()
        assertTrue(PhotoDestination.CARD in b.remote.storageModes)
        assertTrue(b.mediaWrites.isEmpty())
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

    @Test fun halfPressFailureIsReportedWithStageAndCodeWithoutAnotherExposure() {
        val previous = com.beichen.guider.diagnostics.BugReportLog.current
        val log = com.beichen.guider.diagnostics.BugReportLog()
        try {
            val b = Body().apply { focusMode = 1 }
            b.open()
            com.beichen.guider.diagnostics.BugReportLog.current = log
            b.intercept = { op, _ -> if (op == 0x100e && b.action == 0x200) fail(0x2002) else null }
            assertEquals(0x2002, b.shoot().code)
            assertEquals(listOf(0x200, 4), b.triggers)
            val trace = log.snapshot(com.beichen.guider.diagnostics.BugCategory.CAPTURE)
            assertTrue(trace.contains("vendor=FUJI phase=HALF_PRESS state=CAPTURE_FAILED rc=0x2002"))
            assertTrue(b.downloads.isEmpty())
        } finally {
            com.beichen.guider.diagnostics.BugReportLog.current = previous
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

    private fun stillStore(type: Int = 3, name: String = "Still", access: Int = 2) =
        Ptp.uint16(type) + Ptp.uint16(2) + Ptp.uint16(access) + ByteArray(20) +
            byteArrayOf((name.length + 1).toByte()) + (name + "\u0000").toByteArray(Charsets.UTF_16LE) + byteArrayOf(0)

    private fun Body.save() {
        val jpeg = requireNotNull(remote.jpeg { true })
        remote.confirmSaved(remote.sequence, jpeg, files.newFile().apply { writeBytes(jpeg) })
    }

    @Test fun resumeAfterNormalOrBulbShotUsesNewViewTidAndNeverRepeatsShutter() {
        for (bulb in listOf(false, true)) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply {
                focusMode = 1
                after = listOf(7, 9)
                if (bulb) shutter = -1
            }
            b.open()
            assertTrue(b.remote.startView().ok)
            assertTrue(b.remote.liveFrame().ok)
            assertTrue(b.shoot(if (bulb) 60.0 else 1.0, bulb).ok)
            assertTrue(b.remote.framePending)
            b.save()
            assertFalse(b.remote.framePending)
            var lists = 0
            var starts = 0
            b.intercept = { op, _ ->
                when {
                    op == 0x1007 && ++lists == 1 -> fail(Ptp.RC_DEVICE_BUSY)
                    op == 0x1007 && lists == 2 -> ok(ints(2, 7, preview))
                    op == 0x101c && ++starts == 1 -> fail(Ptp.RC_DEVICE_BUSY)
                    op == 0x101c -> ok(tid = 124)
                    else -> null
                }
            }
            assertTrue(b.remote.startView().ok)
            assertTrue(b.remote.liveFrame().ok)
            assertTrue(b.remote.endView().ok)
            assertEquals(listOf(81, 124), b.calls.filter { it.first() == 0x1018 }.map { it[1] })
            assertEquals(if (bulb) listOf(0x200, 0x500, 12) else listOf(0x200, 0x304), b.triggers)
            assertEquals(listOf(preview, preview), b.deletes.map { it[1] })
            assertFalse(b.calls.any { it[0] == Ptp.OC_GET_STORAGE_INFO })
        }
    }

    @Test fun blockedPreviewReleasesOnlySavedCurrentStillRamAndWorksOnNextShot() {
        val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9) }
        b.open()
        var blocked = false
        var attempts = 0
        b.intercept = { op, args ->
            when {
                op == 0x101c && blocked -> { attempts++; fail(Ptp.RC_DEVICE_BUSY) }
                op == 0x100b && args.first() == 9 -> {
                    assertEquals(2, attempts)
                    assertFalse(Ptp.allowFujiCommand(op, intArrayOf(7, 0), b.remote))
                    assertFalse(Ptp.allowFujiCommand(op, intArrayOf(-1, 0), b.remote))
                    blocked = false
                    b.finished = false // 机身释放后复用该句柄
                    ok()
                }
                else -> null
            }
        }
        assertTrue(b.remote.startView().ok)
        repeat(2) {
            assertTrue(b.shoot().ok)
            b.save()
            blocked = true
            attempts = 0
            assertFalse(Ptp.allowFujiCommand(0x100b, intArrayOf(9, 0), b.remote))
            assertTrue(b.remote.startView().ok)
            assertFalse(Ptp.allowFujiCommand(0x100b, intArrayOf(9, 0), b.remote))
            assertTrue(b.remote.liveFrame().ok)
        }
        assertEquals(listOf(9, preview, 9, preview), b.deletes.map { it[1] })
        assertEquals(listOf(0x200, 0x304, 0x200, 0x304), b.triggers)
    }

    @Test fun dualSaveReleasesOnlyTheVerifiedRamJpegInEitherListingOrder() {
        for (ids in listOf(listOf(7, 9, 10), listOf(7, 10, 9))) {
            val b = withCard().apply { after = ids }
            assertTrue(b.remote.setStorageMode(PhotoDestination.BOTH))
            assertTrue(b.remote.startView().ok)
            assertTrue(b.shoot().ok)
            b.save()
            val original = b.intercept
            b.intercept = { op, args ->
                if (op == 0x101c && b.deletes.isEmpty()) fail(Ptp.RC_DEVICE_BUSY)
                else original(op, args)
            }
            assertTrue(b.remote.startView().ok)
            assertTrue(b.remote.liveFrame().ok)
            assertEquals(listOf(10, 10, preview), b.downloads)
            assertEquals(listOf(10, preview), b.deletes.map { it[1] })
            assertEquals(listOf(0x200, 0x304), b.triggers)
            assertEquals(PhotoDestination.BOTH, b.remote.storageMode)
        }
    }

    @Test fun slowDualSaveCanStayBusyWhileListingOrStartingLiveView() {
        for (busyOp in listOf(0x1007, 0x101c)) {
            val b = Body().apply { after = listOf(7, 9); media = 3; focusMode = 1 }
            b.open()
            assertTrue(b.remote.startView().ok)
            assertTrue(b.shoot().ok)
            b.save()
            val begin = b.clock
            b.intercept = { op, _ ->
                if (op == busyOp && b.clock - begin < 4_200L) fail(Ptp.RC_DEVICE_BUSY) else null
            }
            assertTrue(b.remote.startView().ok)
            assertTrue(b.clock - begin in 4_200L..6_000L)
            assertTrue(b.remote.liveFrame().ok)
            assertEquals(listOf(preview), b.deletes.map { it[1] })
            assertEquals(listOf(0x200, 0x304), b.triggers)
        }
    }

    @Test fun temporarilyBusyBufferCheckCanRecoverWithoutASecondExposure() {
        for (busyOp in listOf(0x1005, 0x1008, 0x1009)) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9); media = 3 }
            b.open()
            assertTrue(b.remote.startView().ok)
            assertTrue(b.shoot().ok)
            b.save()
            var busy = 2
            b.intercept = { op, _ -> when {
                op == 0x101c && b.deletes.isEmpty() -> fail(Ptp.RC_DEVICE_BUSY)
                op == busyOp && busy-- > 0 -> fail(Ptp.RC_DEVICE_BUSY)
                else -> null
            } }
            assertTrue(b.remote.startView().ok)
            assertTrue(b.remote.liveFrame().ok)
            assertEquals(listOf(9, preview), b.deletes.map { it[1] })
            assertEquals(listOf(0x200, 0x304), b.triggers)
        }
    }

    @Test fun slowSuccessfulBufferConfirmationGetsOneLastOpenAttempt() {
        for (canResume in listOf(true, false)) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9) }
            b.open()
            assertTrue(b.remote.startView().ok)
            assertTrue(b.shoot().ok)
            b.save()
            b.calls.clear()
            b.intercept = { op, _ -> when {
                op == 0x101c && (b.deletes.isEmpty() || !canResume) -> fail(Ptp.RC_DEVICE_BUSY)
                op == 0x1009 -> { b.clock += 8_100L; ok(jpg) }
                else -> null
            } }
            assertEquals(canResume, b.remote.startView().ok)
            assertEquals(3, b.calls.count { it.first() == 0x101c })
            assertEquals(listOf(9), b.deletes.map { it[1] })
            assertEquals(listOf(0x200, 0x304), b.triggers)
        }
    }

    @Test fun busyGlobalListingOrLiveQueueCanBlockTheFirstOpenCommand() {
        for (stage in listOf("all", "live")) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply {
                media = 3
                after = listOf(7, 9)
            }
            b.open()
            assertTrue(b.remote.startView().ok)
            assertTrue(b.shoot().ok)
            b.save()
            b.intercept = { op, args -> when {
                b.deletes.isNotEmpty() -> null
                op == 0x1007 && args.first() == 0x10000001 -> ok(ints(1, 9))
                op == 0x1007 && stage == "all" -> fail(Ptp.RC_DEVICE_BUSY)
                op == 0x1007 -> ok(ints(3, 7, 9, preview))
                op == 0x1008 && args.first() == preview -> fail(Ptp.RC_DEVICE_BUSY)
                else -> null
            } }
            assertTrue(stage, b.remote.startView().ok)
            assertEquals(listOf(9), b.deletes.map { it[1] })
            assertTrue(b.remote.liveFrame().ok)
            assertEquals(listOf(0x200, 0x304), b.triggers)
        }
    }

    @Test fun staleLiveHandleIsNeverConsumedBeforeAConfirmedNewView() {
        val b = Body().apply { after = listOf(7, 9) }
        b.open()
        assertTrue(b.remote.startView().ok)
        assertTrue(b.shoot().ok)
        b.save()
        b.after = b.after + preview
        var restarted = false
        b.intercept = { op, args -> when {
            op == 0x1008 && args.single() == preview && !restarted -> fail(Ptp.RC_INVALID_OBJECT_HANDLE)
            op == 0x101c -> { restarted = true; ok(tid = 96) }
            else -> null
        } }
        assertTrue(b.remote.startView().ok)
        assertTrue(b.deletes.isEmpty())
        assertEquals(listOf(9), b.downloads)
        assertEquals(Ptp.RC_DEVICE_BUSY, b.remote.liveFrame().code)
        assertTrue(b.remote.liveFrame().ok)
        assertTrue(b.remote.endView().ok)
        assertEquals(listOf(0x1018, 96), b.calls.last())
    }

    @Test fun stopDuringBusyWaitPreventsMoreUsbCommandsAndDoesNotHoldTheLink() {
        val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9) }
        b.open()
        assertTrue(b.remote.startView().ok)
        assertTrue(b.shoot().ok)
        b.save()
        b.calls.clear()
        b.intercept = { op, _ -> if (op == 0x101c) fail(Ptp.RC_DEVICE_BUSY) else null }
        b.onPause = {
            assertFalse(Thread.holdsLock(b.monitor))
            assertTrue(b.remote.endView().ok)
        }
        assertEquals(Ptp.RC_TRANSACTION_CANCELLED, b.remote.startView().code)
        assertEquals(listOf(0x1007, 0x101c), b.calls.map { it[0] })
        assertTrue(b.deletes.isEmpty())
    }

    @Test fun dualSaveNeverReleasesAnAlteredFileOrAFileOnTheCard() {
        val b = withCard().apply { after = listOf(7, 10, 9) }
        assertTrue(b.remote.setStorageMode(PhotoDestination.BOTH))
        assertTrue(b.remote.startView().ok)
        assertTrue(b.shoot().ok)
        val saved = files.newFile().apply { writeBytes(jpg) }
        b.remote.confirmSaved(1, jpg, saved)
        saved.writeBytes(jpg.clone().also { it[2] = 44 })
        val original = b.intercept
        b.intercept = { op, args -> if (op == 0x101c) fail(Ptp.RC_DEVICE_BUSY) else original(op, args) }
        assertEquals(Ptp.RC_DEVICE_BUSY, b.remote.startView().code)
        assertTrue(b.remote.error.contains("手机文件"))
        assertEquals(listOf(10), b.downloads)
        assertTrue(b.deletes.isEmpty())
    }

    @Test fun outstandingRawStaysOnCameraWithAnActionableBoundedTimeout() {
        val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { media = 1; quality = 4 }
        b.open()
        assertTrue(b.remote.startView().ok)
        assertTrue(b.shoot().ok)
        b.save()
        val begin = b.clock
        b.intercept = { op, _ -> if (op == 0x101c) fail(Ptp.RC_DEVICE_BUSY) else null }
        assertEquals(Ptp.RC_DEVICE_BUSY, b.remote.startView().code)
        assertTrue(b.clock - begin in 7_000L..8_000L)
        assertTrue(b.remote.error.contains("RAF") && b.remote.error.contains("0x2019"))
        assertTrue(b.remote.diagnostic.contains("开启取景"))
        assertEquals(listOf(9), b.downloads)
        assertTrue(b.deletes.isEmpty())
    }

    @Test fun noStillReleaseOnMissingSaveStaleSequenceOrChangedFile() {
        for (case in listOf("unsaved", "old", "different", "damaged", "missing")) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9) }
            b.open()
            assertTrue(b.shoot().ok)
            val saved = files.newFile().apply { writeBytes(jpg) }
            when (case) {
                "old" -> b.remote.confirmSaved(0, jpg, saved)
                "different" -> b.remote.confirmSaved(1, jpg.clone(), saved)
                "damaged" -> { b.remote.confirmSaved(1, jpg, saved); saved.writeBytes(ByteArray(jpg.size)) }
                "missing" -> { b.remote.confirmSaved(1, jpg, saved); saved.delete() }
            }
            b.intercept = { op, _ -> if (op == 0x101c) fail(Ptp.RC_DEVICE_BUSY) else null }
            assertFalse(b.remote.startView().ok)
            assertTrue(case, b.deletes.isEmpty())
            assertEquals(6, b.calls.count { it[0] == 0x101c })
        }
    }

    @Test fun blockedPreviewCannotConsumeCardRafOrReusedHandle() {
        for (case in listOf("card", "raf", "changed", "reused", "unknown", "live", "readonly", "removable", "gone")) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply {
                if (case != "raf") after = listOf(7, 9)
            }
            b.open()
            b.intercept = { op, _ ->
                if (case == "card" && op == 0x1008) ok(ints(0x00010001, 0x3801, jpg.size) + ByteArray(41))
                else null
            }
            assertTrue(case, b.shoot().ok)
            b.save()
            b.intercept = { op, _ ->
                when {
                    op == 0x101c -> fail(Ptp.RC_ACCESS_DENIED)
                    op == 0x1005 && case == "unknown" -> ok(byteArrayOf(3, 0))
                    op == 0x1005 && case == "live" -> ok(stillStore(name = "Live"))
                    op == 0x1005 && case == "readonly" -> ok(stillStore(access = 1))
                    op == 0x1005 && case == "removable" -> ok(stillStore(type = 4))
                    op == 0x1008 && case == "changed" -> ok(ints(0x10000001, 0xb103, jpg.size) + ByteArray(41))
                    op == 0x1009 && case == "reused" -> ok(jpg.clone().also { it[2] = 77 })
                    op == 0x1007 && case == "gone" -> ok(ints(1, 7))
                    else -> null
                }
            }
            assertFalse(case, b.remote.startView().ok)
            assertTrue(case, b.deletes.isEmpty())
        }
    }

    @Test fun lostOpenResponseAndLostBufferConfirmationAreNeverReplayed() {
        for (opCode in listOf(0x101c, 0x100b)) {
            val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9) }
            b.open()
            assertTrue(b.shoot().ok)
            b.save()
            b.intercept = { op, _ -> when (op) {
                opCode -> fail(Ptp.RC_LOCAL_IO)
                0x101c -> fail(Ptp.RC_DEVICE_BUSY)
                else -> null
            } }
            assertFalse(b.remote.startView().ok)
            assertNull(b.remote.releasingStill)
            assertFalse(b.remote.startView().ok)
            assertEquals(1, b.calls.count { it.first() == opCode })
            assertEquals(listOf(0x200, 0x304), b.triggers)
        }
    }

    @Test fun retainedPreviewIsAcceptedOnlyFromOurLiveStoreAndFirstFrameIsSkipped() {
        for (live in listOf(false, true)) {
            val b = Body()
            b.open()
            assertTrue(b.remote.startView().ok)
            assertTrue(b.shoot().ok)
            b.after = b.after + preview
            if (!live) b.intercept = { op, _ ->
                if (op == 0x1008) ok(ints(0x10000001, 0x3801, jpg.size) + ByteArray(41)) else null
            }
            assertEquals(live, b.remote.startView().ok)
            assertTrue(b.deletes.isEmpty())
            if (live) {
                assertEquals(Ptp.RC_DEVICE_BUSY, b.remote.liveFrame().code)
                assertTrue(b.remote.liveFrame().ok)
                assertEquals(listOf(preview, preview), b.deletes.map { it[1] })
            } else {
                assertTrue(b.remote.error.contains("0x200F"))
                assertFalse(b.remote.liveFrame().ok)
            }
        }
    }

    @Test fun stoppingDuringRecoveryPreventsStartAndBufferAcknowledgement() {
        val b = Body(ops + Ptp.OC_GET_STORAGE_INFO).apply { after = listOf(7, 9) }
        b.open()
        assertTrue(b.shoot().ok)
        b.save()
        var active = true
        b.intercept = { op, _ -> when (op) {
            0x101c -> fail(Ptp.RC_DEVICE_BUSY)
            0x1009 -> { active = false; ok(jpg) }
            else -> null
        } }
        assertEquals(Ptp.RC_TRANSACTION_CANCELLED, b.remote.startView { active }.code)
        assertEquals(2, b.calls.count { it.first() == 0x101c })
        assertTrue(b.deletes.isEmpty())
    }
}

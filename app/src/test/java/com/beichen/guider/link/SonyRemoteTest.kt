package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** 模拟 USB 事务。数据为合成的协议样本，不代表已在对应实体机上通过。 */
class SonyRemoteTest {
    private val ops = setOf(0x9201, 0x9202, 0x9205, 0x9207, 0x9209, 0x1008, 0x1009)

    private fun packed(block: ByteBuffer.() -> Unit): ByteArray {
        val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        b.block()
        return b.array().copyOf(b.position())
    }

    private fun capabilities(version: Int = 300) = packed {
        putShort(version.toShort())
        putInt(3).putShort(0xd20d.toShort()).putShort(0xd21e.toShort()).putShort(0xd25a.toShort())
        putInt(2).putShort(0xd2c1.toShort()).putShort(0xd2c2.toShort())
    }

    private val oneSecond = (10 shl 16) or 10
    private val twoSeconds = (20 shl 16) or 10
    private var shutter = oneSecond
    private var iso = 400
    private var store = 16
    private var storeType = 4
    private var storeAccess = 1
    private var storeChoices: List<Int>? = null
    private var storeAvailable: List<Int>? = null
    private var memory: Int? = null
    private var receiver: SonyPhotoReceiver? = null
    private var elapsed = 0L
    private var writable = true
    private val calls = mutableListOf<Triple<Int, List<Int>, Int?>>()
    private fun properties() = packed {
        putInt(5 + (if (store >= 0) 1 else 0) + (if (memory != null) 1 else 0)).putInt(0)
        fun header(code: Int, type: Int, access: Int = 1) {
            putShort(code.toShort()).putShort(type.toShort()).put(access.toByte()).put(if (writable) 1 else 2)
        }
        header(0xd001, 0xffff)
        put(0).put(2).putShort(65).putShort(0).put(0)
        header(0xd002, 0x4004)
        putInt(0).putInt(2).putShort(1).putShort(2).put(0)
        header(0xd20d, 6)
        putInt(0).putInt(shutter).put(2).putShort(3).putInt(0).putInt(oneSecond).putInt(twoSeconds)
        header(0xd21e, 6)
        putInt(100).putInt(iso).put(2).putShort(3).putInt(100).putInt(400).putInt(800)
        putShort(2).putInt(400).putInt(800)
        header(0xd218, 2)
        put(100).put(85).put(1).put(0).put(100).put(1)
        if (store >= 0) {
            header(0xd222, storeType, storeAccess)
            putShort(1).putShort(store.toShort())
            val choices = storeChoices
            if (choices == null) put(0) else {
                put(2)
                for (list in listOfNotNull(choices, storeAvailable)) {
                    putShort(list.size.toShort())
                    list.forEach { putShort(it.toShort()) }
                }
            }
        }
        memory?.let {
            header(0xd215, 4)
            putShort(0).putShort(it.toShort()).put(0)
        }
    }

    private fun ok(bytes: ByteArray? = null) = Response(0x2001, intArrayOf(), bytes)
    private fun body(
        operations: Set<Int> = ops,
        override: (Int, IntArray, Int?) -> Response? = { _, _, _ -> null },
    ) = SonyRemote(operations, { op, args, data ->
        val v = data?.let { PtpCameraLink.decodePropValue(when (it.size) { 1 -> 2; 2 -> 4; else -> 6 }, it) }
        calls += Triple(op, args.toList(), v)
        override(op, args, v) ?: when (op) {
            0x9201 -> ok()
            0x9202 -> ok(capabilities())
            0x9209 -> ok(properties())
            0x9205 -> {
                if (args.single() == 0xd20d) shutter = v!!
                if (args.single() == 0xd21e) iso = v!!
                if (args.single() == SonyRemote.STORE) {
                    assertEquals(2, data!!.size)
                    store = v!!
                }
                ok()
            }
            0x9207 -> {
                assertEquals(2, data!!.size)
                ok()
            }
            else -> error("意外操作码 ${op.toString(16)}")
        }
    }, { elapsed += it * 1_000_000 }, { elapsed }, receiver)

    private var received = 0
    private fun receivingCamera(
        destination: Int = -1, space: Boolean = true, ready: Boolean = true, fail: Boolean = false,
        operations: Set<Int> = ops,
        intercept: (Int, IntArray, Int?) -> Response? = { _, _, _ -> null },
    ): SonyRemote {
        store = destination
        memory = 0
        receiver = object : SonyPhotoReceiver {
            override fun canSave() = space
            override fun receive(info: ByteArray): SonyPhoto? {
                if (fail) return null
                received++
                memory = if (received == 1) 0x8001 else 0
                return SonyPhoto("file$received", "uri$received", received == 2)
            }
        }
        var processing = 0
        val remote = body(operations) { op, args, v ->
            intercept(op, args, v) ?: when {
                op == 0x9202 -> ok(capabilities(200))
                op == 0x9207 && args.single() == SonyRemote.FULL && v == 2 -> {
                    memory = 1
                    ok()
                }
                op == 0x9209 && memory == 1 && ++processing >= 3 && ready -> {
                    memory = 0x8002
                    ok(properties())
                }
                op == 0x1008 -> {
                    assertEquals(SonyRemote.PHOTO, args.single())
                    assertTrue((memory ?: 0) > 0x8000)
                    ok(ByteArray(60))
                }
                else -> null
            }
        }
        assertNull(remote.open())
        return remote
    }

    private fun shoot(remote: SonyRemote, expected: PhotoDestination? = null) =
        remote.capture(1.0, false, { _, _ -> }, {}, expected) { false }

    private var fNumber = 280
    private var fAccess = 1
    private var fEnabled = 1
    private var fStops: List<Int>? = listOf(280, 320, 400)
    private val fWrites = mutableListOf<Pair<Int, List<Byte>>>()

    private fun apertureBody(sdio: Int, apply: Boolean = true): SonyRemote {
        val remote = SonyRemote(ops, { op, args, data ->
            when (op) {
                SonyRemote.EXT_INFO -> ok(capabilities(sdio))
                SonyRemote.CONNECT -> ok()
                SonyRemote.PROPS -> ok(packed {
                    putInt(1).putInt(0)
                    putShort(0x5007).putShort(4).put(fAccess.toByte()).put(fEnabled.toByte())
                    putShort(280).putShort(fNumber.toShort())
                    val stops = fStops
                    if (stops == null) put(0) else {
                        put(2).putShort(stops.size.toShort())
                        stops.forEach { putShort(it.toShort()) }
                    }
                })
                else -> {
                    if (args.single() == 0x5007) {
                        fWrites += op to data!!.toList()
                        if (apply) fNumber = if (op == SonyRemote.SET) PtpCameraLink.toUInt32(data)
                            else fNumber + 40 * data.single()
                    } else assertEquals(SonyRemote.PRIORITY, args.single())
                    ok()
                }
            }
        }, { elapsed += it * 1_000_000 }, { elapsed })
        assertNull(remote.open())
        return remote
    }

    @Test fun sony3ApertureReadsU16ButWritesU32AndConfirms() {
        val remote = apertureBody(300)
        assertEquals(fStops, remote.apertureOptions().values)
        assertEquals(400, remote.setAperture(400).actual)
        assertEquals(SonyRemote.SET, fWrites.single().first)
        assertArrayEquals(byteArrayOf(0x90.toByte(), 1, 0, 0), fWrites.single().second.toByteArray())
    }

    @Test fun disabledMissingOrChangedApertureNeverWrites() {
        val remote = apertureBody(300)
        assertTrue(400 in remote.apertureOptions().values)
        fStops = listOf(280, 320)
        remote.setAperture(400)
        fAccess = 0
        remote.setAperture(320)
        fAccess = 1
        fEnabled = 2
        remote.setAperture(320)
        fEnabled = 1
        fNumber = 0
        assertEquals(CameraAperture.NO_LENS, remote.apertureOptions().hint)
        remote.setAperture(320)
        fNumber = 0xffff
        remote.setAperture(320)
        assertTrue(fWrites.isEmpty())
    }

    @Test fun sony2LegacyDialMovesOneStepEvenWithDirectAccessOff() {
        fAccess = 0
        fStops = null
        val remote = apertureBody(200)
        assertTrue(remote.apertureOptions().relative)
        assertEquals(320, remote.stepAperture(1).actual)
        assertEquals(280, remote.stepAperture(-1).actual)
        remote.stepAperture(2)
        fEnabled = 2
        remote.stepAperture(1)
        assertEquals(listOf(0x9207 to listOf(1.toByte()), 0x9207 to listOf((-1).toByte())), fWrites)
    }

    @Test fun sony2StalledDialDoesNotResendRelativeMove() {
        val result = apertureBody(200, apply = false).stepAperture(1)
        assertEquals(280, result.actual)
        assertTrue(result.message.contains("未变化"))
        assertEquals(1, fWrites.size)
    }

    @Test fun unenumeratedWritableSony3AllowsManualApertureAndChecksReadback() {
        fStops = null
        val remote = apertureBody(300, apply = false)
        assertTrue(560 in remote.apertureOptions().manual!!)
        remote.setAperture(65535)
        assertTrue(remote.setAperture(560).message.contains("未生效"))
        assertEquals(1, fWrites.size)
    }

    @Test fun a7iiWithoutStoreReceivesOnlyReadyImagesAndKeepsJpegPreview() {
        val camera = receivingCamera()
        assertTrue(shoot(camera).ok)
        assertEquals(SonyRemote.Destination.PHONE, camera.destination)
        assertNull(camera.storageMode)
        assertTrue(camera.storageModes.isEmpty())
        assertFalse(camera.setStorageMode(PhotoDestination.PHONE))
        assertEquals(2, received)
        assertTrue(camera.lastPhoto!!.jpeg)
        assertEquals(1, calls.count { it.first == 0x9207 && it.second.single() == 0xd2c2 && it.third == 2 })
    }

    private val storeWrites get() = calls.filter { it.first == SonyRemote.SET && it.second.single() == SonyRemote.STORE }
    private val allStores = listOf(1, 17, 16, 99)

    @Test fun storageSwitchesUseOneUint16WriteAndVerifyAllThreeDestinations() {
        storeChoices = allStores
        val camera = receivingCamera(16)
        assertTrue(camera.refresh())
        assertEquals(PhotoDestination.CARD, camera.storageMode)
        assertEquals(PhotoDestination.entries.toSet(), camera.storageModes)
        assertTrue(camera.setStorageMode(PhotoDestination.CARD))
        assertTrue(storeWrites.isEmpty())
        for (mode in listOf(PhotoDestination.PHONE, PhotoDestination.BOTH, PhotoDestination.CARD)) {
            assertTrue(camera.setStorageMode(mode))
            assertEquals(mode, camera.storageMode)
            assertTrue(camera.storageError.isBlank())
        }
        assertEquals(listOf(1, 17, 16), storeWrites.map { it.third })
        assertTrue(calls.none { it.first == SonyRemote.CONTROL })
    }

    @Test fun storageRequiresWritableEnabledUint16EnumAndCurrentChoice() {
        val camera = receivingCamera(16)
        assertTrue(camera.refresh())
        assertEquals(PhotoDestination.CARD, camera.storageMode)
        assertTrue(camera.storageModes.isEmpty())
        storeChoices = allStores
        storeAvailable = listOf(16, 17)
        assertTrue(camera.refresh())
        assertEquals(setOf(PhotoDestination.CARD, PhotoDestination.BOTH), camera.storageModes)
        assertFalse(camera.setStorageMode(PhotoDestination.PHONE))
        storeAvailable = emptyList()
        assertFalse(camera.setStorageMode(PhotoDestination.BOTH))
        storeAvailable = null
        storeAccess = 0
        assertFalse(camera.setStorageMode(PhotoDestination.BOTH))
        storeAccess = 1
        writable = false
        assertFalse(camera.setStorageMode(PhotoDestination.BOTH))
        writable = true
        storeType = 3 // INT16 不是 UINT16
        assertFalse(camera.setStorageMode(PhotoDestination.BOTH))
        assertNull(camera.storageMode)
        assertEquals(SonyRemote.Destination.UNKNOWN, camera.destination)
        storeType = 4
        for (missing in listOf(0x9205, 0x1008, 0x1009)) {
            assertFalse(receivingCamera(16, operations = ops - missing).setStorageMode(PhotoDestination.BOTH))
        }
        assertTrue(storeWrites.isEmpty())
    }

    @Test fun pendingPhotosMissingMemoryAndNoSpaceBlockStorageChanges() {
        storeChoices = allStores
        val camera = receivingCamera(1, ready = false)
        for (state in listOf(0x8001, 1, null)) {
            memory = state
            assertFalse(camera.setStorageMode(PhotoDestination.CARD))
        }
        assertFalse(receivingCamera(16, space = false).setStorageMode(PhotoDestination.PHONE))
        assertTrue(storeWrites.isEmpty())
        assertEquals(0, received)
    }

    @Test fun rejectedOrIgnoredStorageWriteNeverReportsSuccessOrRetriesWrite() {
        storeChoices = allStores
        for (code in listOf(0x200f, 0x2001)) {
            val camera = receivingCamera(16) { op, args, _ ->
                if (op == SonyRemote.SET && args.single() == SonyRemote.STORE) SonyRemote.result(code) else null
            }
            assertFalse(camera.setStorageMode(PhotoDestination.PHONE))
            assertTrue(camera.storageError.isNotEmpty())
            assertEquals(PhotoDestination.CARD, camera.storageMode)
        }
        assertEquals(2, storeWrites.size)
    }

    @Test fun delayedStorageChangeIsPolledWithoutRewritingAndHeldShutterBlocksSwitch() {
        storeChoices = allStores
        var reads = 0
        val camera = receivingCamera(16) { op, args, _ ->
            when {
                op == SonyRemote.SET && args.single() == SonyRemote.STORE -> ok()
                op == SonyRemote.PROPS && ++reads == 3 -> {
                    store = 17
                    ok(properties())
                }
                else -> null
            }
        }
        assertTrue(camera.setStorageMode(PhotoDestination.BOTH))
        assertEquals(3, reads)
        assertTrue(camera.press(full = false) {
            assertFalse(camera.setStorageMode(PhotoDestination.CARD))
        }.ok)
        assertEquals(1, storeWrites.size)
    }

    @Test fun missingStoreAfterWriteCannotFallBackToLegacyPhoneOrTrigger() {
        storeChoices = allStores
        val camera = receivingCamera(16) { op, args, _ ->
            if (op == SonyRemote.SET && args.single() == SonyRemote.STORE) {
                store = -1
                ok()
            } else null
        }
        assertFalse(camera.setStorageMode(PhotoDestination.PHONE))
        assertNull(camera.storageMode)
        assertEquals(SonyRemote.Destination.UNKNOWN, camera.destination)
        assertFalse(shoot(camera).ok)
        assertTrue(calls.none { it.first == SonyRemote.CONTROL })
    }

    @Test fun captureRechecksSelectedDestinationBeforeShutterAndUsesActualPath() {
        storeChoices = allStores
        val camera = receivingCamera(16)
        assertTrue(camera.setStorageMode(PhotoDestination.BOTH))
        store = 16 // 机身菜单或遥控软件另行修改
        assertFalse(shoot(camera, PhotoDestination.BOTH).ok)
        assertTrue(camera.transferMessage!!.contains("未触发"))
        assertTrue(calls.none { it.first == SonyRemote.CONTROL })
        assertTrue(shoot(camera, PhotoDestination.CARD).ok)
        assertEquals(0, received)
        memory = 0
        assertTrue(camera.setStorageMode(PhotoDestination.PHONE))
        assertTrue(shoot(camera, PhotoDestination.PHONE).ok)
        assertEquals(2, received)
    }

    @Test fun storageChangeDuringBulbSetupAbortsBeforeShutter() {
        val camera = body { op, args, _ ->
            if (op == SonyRemote.SET && args.single() == SonyRemote.SHUTTER) store = 1
            null
        }
        assertNull(camera.open())
        val result = camera.capture(60.0, true, { _, _ -> }, {}, PhotoDestination.CARD) { false }
        assertFalse(result.ok)
        assertTrue(camera.transferMessage!!.contains("已变化"))
        assertTrue(calls.none { it.first == SonyRemote.CONTROL })
    }

    @Test fun pcAndDualSaveBothUseTheReceiver() {
        for (mode in listOf(1, 17)) {
            received = 0
            val camera = receivingCamera(mode)
            assertTrue(shoot(camera).ok)
            assertEquals(2, received)
        }
    }

    @Test fun missingDestinationAndMemoryDoesNotTriggerOrSuggestCardMenu() {
        store = -1
        val camera = body()
        assertNull(camera.open())
        assertFalse(shoot(camera).ok)
        assertEquals(SonyRemote.Destination.UNKNOWN, camera.destination)
        assertTrue(camera.transferMessage!!.contains("未触发"))
        assertTrue(calls.none { it.first == 0x9207 })
    }

    @Test fun pendingImagesAreRecoveredWithoutTakingAnotherPhoto() {
        val camera = receivingCamera()
        memory = 0x8002
        assertFalse(shoot(camera).ok)
        assertEquals(2, received)
        assertTrue(calls.none { it.first == 0x9207 })
    }

    @Test fun noSpaceBlocksTriggerAndProcessingNeverReadsObject() {
        assertFalse(shoot(receivingCamera(space = false)).ok)
        assertTrue(calls.none { it.first == 0x9207 })
        assertFalse(shoot(receivingCamera(ready = false)).ok)
        assertTrue(calls.none { it.first == 0x1008 })
    }

    @Test fun storageFailureIsNotReportedAsCaptureSuccess() {
        val camera = receivingCamera(fail = true)
        assertFalse(shoot(camera).ok)
        assertNull(camera.lastPhoto)
        assertTrue(camera.transferMessage!!.contains("接收原片失败"))
    }

    @Test fun alpha7ivNegotiatesV3BeforeEnablingControls() {
        val info = PtpCameraLink.DeviceInfo("Sony Corporation", "ILCE-7M4", operations = ops)
        assertTrue(info.isSony)
        assertFalse(info.isNikon)
        assertTrue(info.supportLiveView)
        assertFalse(info.supportNikonCapture)
        val remote = body()
        assertNull(remote.open())
        assertEquals(300, remote.version)
        assertEquals(listOf(0x9201, 0x9201, 0x9202, 0x9201, 0x9205), calls.map { it.first })
        assertEquals(listOf(listOf(1,0,0), listOf(2,0,0), listOf(300,1), listOf(3,0,0), listOf(0xd25a)),
            calls.map { it.second })
        assertEquals(1, calls.last().third)
    }

    @Test fun mtpIsNotReportedAsRemoteAndNoHandshakeSent() {
        val mtp = setOf(0x1009, 0x9201, 0x9202)
        assertFalse(PtpCameraLink.DeviceInfo(vendorExtensionId = 17, operations = mtp).supportLiveView)
        assertTrue(body(mtp).open()!!.contains("PC Remote"))
        assertTrue(calls.isEmpty())
    }

    @Test fun olderBodyFallsBackWithoutSendingV3ShutterWrites() {
        val remote = body { op, args, _ ->
            if (op != 0x9202) null else if (args.first() == 300) SonyRemote.result(0x201d)
            else ok(capabilities(200))
        }
        assertNull(remote.open())
        assertEquals(200, remote.version)
        assertFalse(remote.setShutter(2.0, false))
        assertTrue(calls.none { it.first == 0x9205 && it.second == listOf(0xd20d) })
    }

    @Test fun failedThirdHandshakeDoesNotSetPriority() {
        val remote = body { op, args, _ ->
            if (op == 0x9201 && args.first() == 3) SonyRemote.result(0x200f) else null
        }
        assertTrue(remote.open()!!.contains("200F"))
        assertFalse(calls.any { it.first == 0x9205 })
    }

    @Test fun busyThenEmptyCapabilitiesAreRetriedButMalformedDataTimesOut() {
        var i = 0
        val remote = body { op, _, _ ->
            if (op != 0x9202) null else when (++i) {
                1 -> SonyRemote.result(0x2019)
                2 -> ok(byteArrayOf())
                else -> null
            }
        }
        assertNull(remote.open())
        assertEquals(3, i)
        val malformed = body { op, _, _ -> if (op == 0x9202) ok(capabilities().copyOf(7)) else null }
        assertNotNull(malformed.open())
    }

    @Test fun newBodySecondaryEnumAndVariableWidthFieldsStayAligned() {
        val remote = body()
        assertNull(remote.open())
        assertTrue(remote.refresh())
        assertEquals(listOf(400, 800), remote.isoValues)
        assertEquals(85, remote.properties[0xd218]?.value)
        assertEquals(SonyRemote.Destination.CARD, remote.destination)
        assertEquals(2.0, remote.shutterRange.maxSec!!, 0.0001)
        assertTrue(remote.shutterRange.supportsBulb)
        assertEquals(1.0 / 8000, SonyRemote.seconds(0x10000 or 8000)!!, 0.000001)
        assertNull(SonyRemote.seconds(0))
        val raw = properties()
        for (length in raw.indices) assertNull(SonyRemote.parseProperties(raw.copyOf(length)))
    }

    @Test fun writesUseCameraEnumerationAndRequireReadback() {
        val remote = body()
        assertNull(remote.open())
        assertTrue(remote.setShutter(2.0, false))
        assertEquals(twoSeconds, shutter)
        assertTrue(remote.setIso(800))
        assertEquals(800, iso)
        assertFalse(remote.setIso(100))
        writable = false
        assertFalse(remote.setIso(400))
        writable = true
        val ignored = body { op, _, _ -> if (op == 0x9205) ok() else null }
        assertNull(ignored.open())
        assertFalse(ignored.setIso(400))
    }

    @Test fun previewUsesVirtualObjectAndSkipsFalseJpegHeader() {
        val jpeg = byteArrayOf(-1, -40, 42, -1, -39)
        val remote = body { op, args, _ ->
            if (op == 0x1008 || op == 0x1009) {
                assertEquals(0xffffc002.toInt(), args.single())
                if (op == 0x1008) ok() else ok(PtpCameraLink.uint32(6) + byteArrayOf(-1, -40) + jpeg)
            } else null
        }
        assertNull(remote.open())
        assertArrayEquals(jpeg, remote.liveFrame().data)
        assertEquals(listOf(0x1008, 0x1009), calls.takeLast(2).map { it.first })
    }

    @Test fun timedReleaseAndBulbCancellationAlwaysReleaseBothButtons() {
        val remote = body()
        assertNull(remote.open())
        assertTrue(shoot(remote).ok)
        val buttons = listOf(0xd2c1 to 2, 0xd2c2 to 2, 0xd2c2 to 1, 0xd2c1 to 1)
        assertEquals(buttons, calls.takeLast(4).map { it.second.single() to it.third })
        var cancel = false
        var closed = false
        val r = remote.capture(60.0, true, { _, _ -> cancel = true }, { closed = true }) { cancel }
        assertEquals(0, shutter)
        assertEquals(0x201f, r.code)
        assertTrue(closed)
        assertEquals(buttons, calls.takeLast(4).map { it.second.single() to it.third })
    }

    @Test fun refusesPcOnlyStorageWithoutReceiverBeforePressingShutter() {
        store = 1
        val remote = body()
        assertNull(remote.open())
        assertFalse(shoot(remote).ok)
        assertTrue(calls.none { it.first == 0x9207 })
    }

    @Test fun rejectedFullPressStillReleasesInReverseOrder() {
        val remote = body { op, args, v ->
            if (op == 0x9207 && args.single() == 0xd2c2 && v == 2) SonyRemote.result(0x2019) else null
        }
        assertNull(remote.open())
        assertEquals(0x2019, remote.press(true) { fail() }.code)
        assertEquals(listOf(0xd2c2, 0xd2c1), calls.takeLast(2).map { it.second.single() })
        assertTrue(calls.takeLast(2).all { it.third == 1 })
    }

    @Test fun partialBatchReadsAdvertisedStoreAndNeverGuessesIfUnavailable() {
        store = -1
        memory = 0
        var readable = true
        val remote = body(ops + SonyRemote.PROP_DESC) { op, args, _ ->
            when (op) {
                SonyRemote.EXT_INFO -> ok(packed {
                    putShort(300).putInt(2).putShort(SonyRemote.STORE.toShort()).putShort(SonyRemote.MEMORY.toShort())
                })
                SonyRemote.PROP_DESC -> {
                    assertEquals(SonyRemote.STORE, args.single())
                    if (readable) ok(packed {
                        putShort(SonyRemote.STORE.toShort()).putShort(4).put(1).put(1)
                        putShort(1).putShort(16).put(0)
                    }) else SonyRemote.result(PtpCameraLink.RC_DEVICE_PROP_NOT_SUPPORTED)
                }
                else -> null
            }
        }
        assertNull(remote.open())
        assertTrue(remote.refresh())
        assertEquals(SonyRemote.Destination.CARD, remote.destination)
        assertEquals(400, remote.iso?.value)
        readable = false
        assertTrue(remote.refresh())
        assertEquals(SonyRemote.Destination.UNKNOWN, remote.destination)
        assertFalse(shoot(remote).ok)
        assertFalse(calls.any { it.first == SonyRemote.CONTROL })
    }

    @Test fun unreadableBulkPropertiesFallBackOnlyToAdvertisedDescriptors() {
        val remote = body(ops + 0x9203) { op, args, _ ->
            when (op) {
                0x9209 -> ok(byteArrayOf(1, 2))
                0x9203 -> ok(packed {
                    putShort(args.single().toShort()).putShort(6).put(1).put(1)
                    putInt(0).putInt(if (args.single() == 0xd20d) oneSecond else 400).put(0)
                })
                else -> null
            }
        }
        assertNull(remote.open())
        assertTrue(remote.refresh())
        assertEquals(400, remote.iso?.value)
        assertEquals(listOf(0xd20d, 0xd21e), calls.filter { it.first == 0x9203 }.map { it.second.single() })
    }

    @Test fun cancellingDuringHalfPressDoesNotTakeAPhoto() {
        val remote = body()
        assertNull(remote.open())
        val r = remote.press(true, cancelled = { true }) { fail() }
        assertEquals(0x201f, r.code)
        assertEquals(listOf(2, 1), calls.filter { it.first == 0x9207 }.map { it.third })
        assertFalse(calls.any { it.second == listOf(0xd2c2) })
    }

    @Test fun externalShutterChangeIsNotSilentlyIgnored() {
        val remote = body()
        assertNull(remote.open())
        assertEquals(0x201d, remote.capture(2.0, false, { _, _ -> }, {}) { false }.code)
        assertTrue(calls.none { it.first == 0x9207 })
    }
}

package com.beichen.guider.link

import android.bluetooth.BluetoothDevice.*
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.link.BluetoothProtocol.BLE
import com.beichen.guider.link.BluetoothProtocol.SPP
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BluetoothMountTest {
    private val address = "AB:CD:EF:00:01:02"
    private val dual = BluetoothMounts().found(address, "OnStep", DEVICE_TYPE_DUAL, paired = true)

    @Test fun mergeByAddressOnlyAndPreservePairingNameAndSelection() {
        val seen = BluetoothMounts()
        seen.found(address.lowercase(), "OnStep", DEVICE_TYPE_CLASSIC, paired = true)
        val other = seen.found("AB:CD:EF:00:01:03", "OnStep", DEVICE_TYPE_LE, false, leScan = true)
        val merged = seen.found(address, null, DEVICE_TYPE_LE, false, leScan = true)
        assertTrue(merged.paired)
        assertEquals("OnStep", merged.title)
        assertEquals(listOf(SPP, BLE), merged.protocols(null))
        assertEquals(listOf(BLE), other.protocols(SPP))
        assertEquals(merged, seen.found(address, "OnStep", DEVICE_TYPE_CLASSIC, true))
        assertEquals(other, seen.found(other.address, null, DEVICE_TYPE_LE, false))
    }

    @Test fun useOnlySupportedModesEvenWithStaleHistory() {
        val classic = BluetoothMounts().found(address, null, DEVICE_TYPE_CLASSIC, true)
        val le = BluetoothMounts().found(address, null, DEVICE_TYPE_LE, true)
        val unknown = BluetoothMounts().found(address, "X", DEVICE_TYPE_UNKNOWN, false, leScan = true)
        assertEquals(listOf(SPP), classic.protocols(BLE))
        assertEquals(listOf(BLE), le.protocols(SPP))
        assertEquals(listOf(BLE), unknown.protocols(null))
    }

    @Test fun usePriorSuccessThenServiceThenPairing() {
        assertEquals(listOf(BLE, SPP), dual.protocols(BLE))
        assertEquals(listOf(SPP, BLE), dual.protocols(null))
        assertEquals(listOf(BLE, SPP), dual.copy(paired = false).protocols(null))
        assertEquals(listOf(BLE, SPP), dual.copy(uartService = true).protocols(null))
        assertEquals(listOf(SPP, BLE), dual.copy(sppService = true, paired = false).protocols(null))
        assertEquals(listOf(SPP, BLE), dual.copy(uartService = true).protocols(SPP))
    }

    private class Fake(
        val response: List<String> = listOf(":GU#", "#", "Np", "EW1:0#"),
        val openError: Exception? = null,
        val gate: CountDownLatch? = null,
    ) : OnStepLink {
        override val displayName = "蓝牙 OnStep"
        override var callback: OnStepLink.Callback? = null
        val started = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        var closed = false
        override fun open() {
            started.complete(Unit)
            if (gate != null) check(gate.await(3, TimeUnit.SECONDS))
            if (openError != null) throw openError
            callback?.onState(true, null)
        }
        override fun write(data: ByteArray) {
            val command = data.toString(Charsets.US_ASCII)
            sent.add(command)
            if (command == ":GU#") response.forEach { callback?.onData(it.toByteArray()) }
        }
        override fun close() {
            closed = true
            gate?.countDown()
            callback?.onState(false, null)
        }
    }

    @Test fun failoverClosesFirstLinkBeforeOpeningSecondAndNeverReplaysCommands() = runBlocking {
        val failed = Fake(openError = IOException("no channel"))
        val good = Fake()
        val attempts = mutableListOf<BluetoothProtocol>()
        val states = mutableListOf<Boolean>()
        val received = mutableListOf<String>()
        val protocol = connectBluetoothMount(dual, SPP, { mode ->
            attempts.add(mode)
            if (mode == SPP) failed else good.also { assertTrue(failed.closed) }
        }) { link ->
            assertEquals("BLE", ConnectionDiagnostics.transport(link))
            link.callback = object : OnStepLink.Callback {
                override fun onData(data: ByteArray) { received.add(String(data)) }
                override fun onState(connected: Boolean, message: String?) { states.add(connected) }
            }
            link.open()
            link.write(":GR#".toByteArray())
        }
        assertEquals(BLE, protocol)
        assertEquals(listOf(SPP, BLE), attempts)
        assertTrue(failed.closed)
        assertNull(failed.callback)
        assertFalse(good.closed)
        assertEquals(listOf(":GU#", ":GR#"), good.sent)
        good.callback!!.onData("09:12:10#".toByteArray())
        good.callback!!.onState(false, "lost")
        assertEquals(listOf("09:12:10#"), received)
        assertEquals(listOf(true, false), states)
        assertEquals(2, attempts.size)
    }

    @Test fun echoEmptyAndErrorFramesDoNotCountAsAMount() = runBlocking {
        val invalid = Fake(listOf(":GU#", "#", "OK#", "ERROR#", "0#"))
        val good = Fake()
        val accepted = connectBluetoothMount(dual, BLE, { if (it == BLE) invalid else good }) { it.open() }
        assertTrue(invalid.closed)
        assertEquals(SPP, accepted)
        assertEquals(listOf(":GU#"), invalid.sent)
        assertEquals(listOf(":GU#"), good.sent)
    }

    @Test fun failedPermissionsDoNotTriggerFallback() = runBlocking {
        val attempts = mutableListOf<BluetoothProtocol>()
        val denied = Fake(openError = SecurityException())
        try {
            connectBluetoothMount(dual, null, { attempts.add(it); denied }) { fail() }
            fail()
        } catch (_: SecurityException) { }
        assertEquals(listOf(SPP), attempts)
        assertTrue(denied.closed)
    }

    @Test fun singleModeFailureDoesNotGuessAnotherProtocol() = runBlocking {
        val single = BluetoothMounts().found(address, "OnStep", DEVICE_TYPE_LE, false)
        val attempts = mutableListOf<BluetoothProtocol>()
        val offline = Fake(openError = IOException("offline"))
        try {
            connectBluetoothMount(single, SPP, { attempts.add(it); offline }) { fail() }
            fail()
        } catch (_: IOException) { }
        assertTrue(offline.closed)
        assertEquals(listOf(BLE), attempts)
    }

    @Test fun shortLegacyAndExtendedOnStepRepliesAndNoExtraConnection() = runBlocking {
        for (status in listOf("N000", "npP", "nNpEW180", "NpEW1::")) {
            val attempts = mutableListOf<BluetoothProtocol>()
            val fake = Fake(listOf("\r\n", status, "#"))
            val success = connectBluetoothMount(dual, BLE, { attempts.add(it); fake }) {
                it.open()
                it.close()
            }
            assertEquals(BLE, success)
            assertEquals(listOf(BLE), attempts)
            assertTrue(fake.closed)
        }
    }

    @Test fun twoFailedAttemptsLeaveNoReceiver() = runBlocking {
        val failed = List(2) { Fake(openError = IOException("offline")) }
        val attempts = mutableListOf<BluetoothProtocol>()
        try {
            connectBluetoothMount(dual, BLE, { attempts.add(it); failed[attempts.lastIndex] }) { fail() }
            fail()
        } catch (_: IOException) { }
        assertEquals(listOf(BLE, SPP), attempts)
        assertTrue(failed.all { it.closed && it.callback == null })
    }

    @Test fun cancelDuringBlockingOpenClosesSocketAndNeverAttemptsFallback() = runBlocking {
        val blocked = Fake(gate = CountDownLatch(1))
        val attempts = mutableListOf<BluetoothProtocol>()
        val job = launch {
            connectBluetoothMount(dual, null, { attempts.add(it); blocked }) { fail() }
        }
        withTimeout(1500) {
            blocked.started.await()
            job.cancelAndJoin()
        }
        assertTrue(blocked.closed)
        assertEquals(listOf(SPP), attempts)
        assertTrue(blocked.sent.isEmpty())
    }

    @Test fun handoffFailureMustNotReconnectToTheOtherProtocol() = runBlocking {
        val attempts = mutableListOf<BluetoothProtocol>()
        val connected = Fake()
        try {
            connectBluetoothMount(dual, null, { attempts.add(it); connected }) { throw IOException("late disconnect") }
            fail()
        } catch (_: IOException) { }
        assertTrue(connected.closed)
        assertEquals(listOf(SPP), attempts)
    }
}

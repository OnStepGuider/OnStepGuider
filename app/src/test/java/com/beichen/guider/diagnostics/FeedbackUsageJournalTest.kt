package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FeedbackUsageJournalTest {
    private val origin = "https://feedback.example"
    private val now = 1_700_000_000_000L
    private val camera = EquipmentKey("UVC", "GUIDE", 1, 0)
    private val journal = UsageJournal(origin, "0.2.2", 35)

    private fun restore(data: ByteArray, time: Long = now) = UsageJournal.restore(origin, "0.2.3", 36, data, time)

    @Test fun firstPromptWaitsForRestoredConsentAndAConfiguredReceiver() {
        val idle = EquipmentUsage.Status(ready = true)
        assertTrue(idle.needsPrompt(origin, null))
        assertFalse(EquipmentUsage.Status().needsPrompt(origin, null))
        assertFalse(idle.needsPrompt(null, null))
        assertFalse(idle.needsPrompt("", null))
        assertFalse(idle.copy(enabled = true).needsPrompt(origin, null))
        assertFalse(idle.copy(message = "存储异常").needsPrompt(origin, null))
    }

    @Test fun answerSuppressesOnlyTheSameReceiverAndConsentVersion() {
        val idle = EquipmentUsage.Status(ready = true)
        val answered = UsageJournal.promptKey(origin)
        assertFalse(idle.needsPrompt(origin, answered))
        assertTrue(idle.needsPrompt("https://another.example", answered))
        assertTrue(idle.needsPrompt(origin, "0:$origin"))
        assertFalse(idle.enabled)
    }

    @Test fun countsEachDeviceRoleAndStageOncePerProcessEvenAfterAcknowledgement() {
        val main = camera.copy(role = "MAIN")
        assertFalse(journal.record(camera.copy(driver = "serial"), Stage.OPEN, now))
        assertFalse(journal.record(EquipmentKey("BLE", "MOUNT"), Stage.CAPTURED, now))
        assertTrue(journal.seen.isEmpty())
        assertEquals(0, journal.pending)
        assertTrue(journal.record(camera, Stage.OPEN, now))
        assertFalse(journal.record(camera, Stage.OPEN, now))
        assertTrue(journal.record(camera, Stage.CONNECTED, now))
        assertTrue(journal.record(main, Stage.OPEN, now))
        val expected = mapOf(camera to setOf(Stage.OPEN, Stage.CONNECTED), main to setOf(Stage.OPEN))
        assertEquals(expected, journal.seen)
        assertEquals(1, journal.pending)
        val batch = checkNotNull(journal.next(now))
        assertEquals(expected, batch.devices)
        journal.acknowledge(batch.id)
        assertFalse(journal.record(camera, Stage.CONNECTED, now))
        assertNull(journal.next(now))

        val fresh = checkNotNull(restore(journal.encode()))
        assertTrue(fresh.seen.isEmpty())
        assertTrue(fresh.record(camera, Stage.CONNECTED, now))
        assertNotEquals(batch.id, fresh.next(now)?.id)
    }

    @Test fun retriesKeepTheirOriginalIdVersionAndDataWhileNewEventsRemainSeparate() {
        journal.record(camera, Stage.OPEN, now)
        val sent = checkNotNull(journal.next(now))
        journal.record(camera, Stage.CAPTURED, now + 1)
        assertEquals(2, journal.pending)
        assertEquals(sent, journal.next(now + 1))
        assertEquals(mapOf(camera to setOf(Stage.OPEN)), sent.devices)
        val restarted = checkNotNull(restore(journal.encode(), now + 2))
        assertEquals(sent, restarted.next(now + 2))
        assertTrue(restarted.record(camera, Stage.OPEN, now + 2))
        restarted.acknowledge("another request")
        assertEquals(3, restarted.pending)
        restarted.acknowledge(sent.id)
        restarted.acknowledge(sent.id)
        assertEquals(2, restarted.pending)
        val delta = checkNotNull(restarted.next(now + 2))
        assertNotEquals(sent.id, delta.id)
        assertEquals(mapOf(camera to setOf(Stage.CAPTURED)), delta.devices)
        assertEquals("0.2.2", delta.version)
        assertEquals(35, delta.api)
        restarted.acknowledge(delta.id)
        val new = checkNotNull(restarted.next(now + 2))
        assertEquals("0.2.3", new.version)
        assertEquals(36, new.api)
        assertNotEquals(sent.id, new.id)
    }

    @Test fun expiresAfterSevenDaysAndDropsFutureDatedBatchesOnClockRollback() {
        val week = 7 * 24 * 60 * 60 * 1000L
        journal.record(camera, Stage.OPEN, now)
        val original = journal.encode()
        assertEquals(0, restore(original, now - 1)?.pending)
        assertEquals(1, restore(original, now + week)?.pending)
        assertEquals(0, restore(original, now + week + 1)?.pending)
        assertNotNull(journal.next(now + week))
        journal.record(camera, Stage.FAILED, now + week)
        assertEquals(mapOf(camera to setOf(Stage.FAILED)), journal.next(now + week + 1)?.devices)
        assertEquals(1, journal.pending)
    }

    @Test fun deviceLimitStillAllowsNewStagesForKnownDevices() {
        repeat(48) { assertTrue(journal.record(camera.copy(pid = it), Stage.OPEN, now)) }
        assertFalse(journal.record(camera.copy(pid = 48), Stage.OPEN, now))
        assertTrue(journal.record(camera, Stage.CONNECTED, now))
        val devices = checkNotNull(journal.next(now)).devices
        assertEquals(48, devices.size)
        assertEquals(setOf(Stage.OPEN, Stage.CONNECTED), devices[camera])
    }

    @Test fun offlineProcessRestartsEvictOnlyOldestBatchesAtCapacity() {
        var state = journal
        repeat(UsageJournal.CAPACITY + 1) { pid ->
            assertTrue(state.record(camera.copy(pid = pid), Stage.OPEN, now))
            state = checkNotNull(restore(state.encode()))
        }
        assertEquals(UsageJournal.CAPACITY, state.pending)
        for (pid in 1..UsageJournal.CAPACITY) {
            val packet = checkNotNull(state.next(now))
            assertEquals(camera.copy(pid = pid), packet.devices.keys.single())
            state.acknowledge(packet.id)
        }
        assertNull(state.next(now))
    }

    @Test fun neverRestoresBugTextAsAnAutomaticRetry() {
        journal.record(camera, Stage.OPEN, now)
        val packet = checkNotNull(journal.next(now))
        val report = packet.copy(category = BugCategory.CAMERA, description = "private report")
        val data = JSONObject(journal.encode().decodeToString())
        data.getJSONArray("pending").getJSONObject(0).put("packet", report.json())
        assertNull(restore(data.toString().toByteArray()))
    }

    @Test fun rejectsExtraFieldsDuplicateDevicesAndDuplicateOrUnknownStagesOnRestore() {
        journal.record(camera, Stage.OPEN, now)
        val encoded = journal.encode().decodeToString()
        for (corruption in listOf("serial", "duplicate device", "duplicate stage", "unknown stage")) {
            val data = JSONObject(encoded)
            val packet = data.getJSONArray("pending").getJSONObject(0).getJSONObject("packet")
            val devices = packet.getJSONArray("devices")
            val device = devices.getJSONObject(0)
            when (corruption) {
                "serial" -> device.put("serial", "private")
                "duplicate device" -> devices.put(device)
                "duplicate stage" -> device.getJSONArray("stages").put("OPEN")
                "unknown stage" -> device.getJSONArray("stages").put("UNKNOWN")
            }
            assertNull(corruption, restore(data.toString().toByteArray()))
        }
    }

    @Test fun restoresOnlyIntegerMetadataAndDeviceIdsWithoutCoercion() {
        journal.record(camera, Stage.OPEN, now)
        val encoded = journal.encode().decodeToString()
        for (field in listOf("consent", "created", "schema", "api", "vid", "pid")) {
            val data = JSONObject(encoded)
            val entry = data.getJSONArray("pending").getJSONObject(0)
            val packet = entry.getJSONObject("packet")
            val target = when (field) {
                "consent" -> data
                "created" -> entry
                "schema", "api" -> packet
                else -> packet.getJSONArray("devices").getJSONObject(0)
            }
            val value = target.getLong(field)
            for (invalid in listOf(value.toString(), value + 0.5)) {
                target.put(field, invalid)
                assertNull("$field=$invalid", restore(data.toString().toByteArray()))
            }
        }
    }

    @Test fun requiresMatchingEndpointAndConsentAndRejectsCorruptOrOversizedQueues() {
        journal.record(camera, Stage.OPEN, now)
        val bytes = journal.encode()
        for (other in listOf("", "https://other.example", "$origin:8443")) {
            assertNull(UsageJournal.restore(other, "0.2.2", 35, bytes, now))
        }
        val data = JSONObject(bytes.decodeToString())
        assertNull(restore(data.put("consent", 2).toString().toByteArray()))
        assertNull(restore(bytes.copyOf(bytes.size / 2)))
        assertNull(restore(bytes + " ".repeat(256 * 1024).toByteArray()))
        val pending = data.put("consent", 1).getJSONArray("pending")
        repeat(UsageJournal.CAPACITY) { pending.put(pending.getJSONObject(0)) }
        assertNull(restore(data.toString().toByteArray()))
    }
}

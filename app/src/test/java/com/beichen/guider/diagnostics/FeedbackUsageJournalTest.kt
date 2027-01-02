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
    private val UsageBatch.devices get() = counts.mapValues { (_, metrics) ->
        metrics.keys.mapNotNull { it.stage }.toSet()
    }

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

    @Test fun separatesRunningSessionPreviewFromAttemptCounters() {
        val main = camera.copy(role = "MAIN")
        assertFalse(journal.record(camera.copy(driver = "serial"), Stage.OPEN, now))
        assertFalse(journal.record(EquipmentKey("BLE", "MOUNT"), Stage.CAPTURED, now))
        assertTrue(journal.seen.isEmpty())
        assertEquals(0, journal.pending)
        assertFalse(journal.record(camera, Stage.CONNECTED, now))
        assertTrue(journal.record(camera, Stage.OPEN, now))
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
        assertFalse(fresh.record(camera, Stage.CONNECTED, now))
        assertTrue(fresh.record(camera, Stage.OPEN, now))
        assertTrue(fresh.record(camera, Stage.CONNECTED, now))
        assertNotEquals(batch.id, fresh.next(now)?.id)
        assertEquals(batch.install, fresh.next(now)?.install)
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
        val report = FeedbackPacket("0.2.2", 35, packet.devices, BugCategory.CAMERA, "private report")
        val data = JSONObject(journal.encode().decodeToString())
        data.getJSONArray("pending").getJSONObject(0).put("packet", report.json())
        assertNull(restore(data.toString().toByteArray()))
    }

    @Test fun rejectsExtraFieldsDuplicateDevicesAndInvalidCountersOnRestore() {
        journal.record(camera, Stage.OPEN, now)
        val encoded = journal.encode().decodeToString()
        for (corruption in listOf("serial", "duplicate device", "negative count", "unknown stage", "wrong key")) {
            val data = JSONObject(encoded)
            val packet = data.getJSONArray("pending").getJSONObject(0).getJSONObject("packet")
            val devices = packet.getJSONArray("devices")
            val device = devices.getJSONObject(0)
            when (corruption) {
                "serial" -> device.put("serial", "private")
                "duplicate device" -> devices.put(device)
                "negative count" -> device.getJSONObject("counts").put("OPEN", -1)
                "unknown stage" -> device.getJSONObject("counts").put("UNKNOWN", 1)
                "wrong key" -> packet.put("install", java.util.UUID.randomUUID().toString())
            }
            assertNull(corruption, restore(data.toString().toByteArray()))
        }
    }

    @Test fun restoresOnlyIntegerMetadataAndDeviceIdsWithoutCoercion() {
        journal.record(camera, Stage.OPEN, now)
        val encoded = journal.encode().decodeToString()
        for (field in listOf("consent", "created", "schema", "api", "day", "vid", "pid")) {
            val data = JSONObject(encoded)
            val entry = data.getJSONArray("pending").getJSONObject(0)
            val packet = entry.getJSONObject("packet")
            val target = when (field) {
                "consent" -> data
                "created" -> entry
                "schema", "api", "day" -> packet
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
        assertNull(restore(data.put("consent", 1).toString().toByteArray()))
        assertNull(restore(bytes.copyOf(bytes.size / 2)))
        assertNull(restore(bytes + " ".repeat(256 * 1024).toByteArray()))
        val pending = data.put("consent", 2).getJSONArray("pending")
        repeat(UsageJournal.CAPACITY) { pending.put(pending.getJSONObject(0)) }
        assertNull(restore(data.toString().toByteArray()))
    }

    @Test fun foregroundOncePerBeijingDayAndVersionEvenAfterRestartWithoutEquipment() {
        val midnight = 1_704_038_400_000L // 2024-01-01 00:00 UTC+8
        val start = midnight - 1
        assertTrue(journal.foreground(start))
        assertFalse(journal.foreground(start))
        val batch = checkNotNull(journal.next(start))
        assertTrue(batch.counts.isEmpty())
        journal.acknowledge(batch.id)
        val restart = checkNotNull(UsageJournal.restore(origin, "0.2.2", 35, journal.encode(), start))
        assertFalse(restart.foreground(start))
        assertTrue(restart.foreground(midnight))
        val next = checkNotNull(restart.next(midnight))
        assertEquals(batch.day + 1, next.day)
        assertEquals(batch.install, next.install)
        restart.acknowledge(next.id)
        val upgrade = checkNotNull(restore(restart.encode(), midnight))
        assertTrue(upgrade.foreground(midnight))
        assertEquals(batch.install, upgrade.next(midnight)?.install)
        assertNotEquals(batch.install, UsageJournal(origin, "0.2.3", 36).install)
        val legacy = JSONObject().put("origin", origin).put("consent", 1).put("pending", org.json.JSONArray())
        assertNull(restore(legacy.toString().toByteArray()))
        assertNotEquals("1:$origin", UsageJournal.promptKey(origin))
    }

    @Test fun reconnectsCountOncePerOutcomeAndKeepCancelledAttemptsUnresolved() {
        for (stage in listOf(Stage.OPEN, Stage.OPEN, Stage.FAILED, Stage.OPEN, Stage.CONNECTED,
            Stage.CAPTURED, Stage.CAPTURED, Stage.LOST, Stage.OPEN, Stage.CONNECTED)) {
            assertTrue(journal.record(camera, stage, now))
            if (stage == Stage.CONNECTED || stage == Stage.FAILED) {
                assertFalse(journal.record(camera, Stage.CONNECTED, now))
                assertFalse(journal.record(camera, Stage.FAILED, now))
            }
            if (stage == Stage.LOST) assertFalse(journal.record(camera, Stage.LOST, now))
        }
        val counts = journal.next(now)!!.counts.getValue(camera)
        assertEquals(mapOf(UsageMetric.OPEN to 4, UsageMetric.CONNECTED to 2, UsageMetric.FAILED to 1,
            UsageMetric.LOST to 1, UsageMetric.CAPTURED to 2), counts)
        assertEquals(5, journal.seen.getValue(camera).size)
    }

    @Test fun midnightDoesNotSplitAnAttemptAndLiveFailureIsNotLinkLost() {
        val midnight = 1_704_038_400_000L
        val fuji = EquipmentKey("PTP", "MAIN", 0x04cb, 0x02dd)
        journal.record(fuji, Stage.OPEN, midnight - 1)
        val start = journal.next(midnight - 1)!!
        journal.acknowledge(start.id)
        journal.record(fuji, Stage.CONNECTED, midnight)
        val result = journal.next(midnight)!!
        assertEquals(start.day, result.day)
        journal.acknowledge(result.id)
        assertFalse(journal.record(camera, UsageMetric.LIVE_RESUMED, midnight))
        assertTrue(journal.record(fuji, UsageMetric.LIVE_RESUME_FAILED, midnight))
        val live = journal.next(midnight)!!
        assertEquals(start.day + 1, live.day)
        assertEquals(mapOf(UsageMetric.LIVE_RESUME_FAILED to 1), live.counts[fuji])
        assertEquals(setOf(Stage.OPEN, Stage.CONNECTED), journal.seen[fuji])
    }
}

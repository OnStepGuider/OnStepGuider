package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FeedbackProtocolTest {
    private val camera = EquipmentKey("UVC", "GUIDE", 1, 0)
    private val mount = EquipmentKey("TCP", "MOUNT")
    private val usage = FeedbackPacket("0.2.2", 35, mapOf(camera to setOf(Stage.OPEN, Stage.CONNECTED)))
    private fun JSONObject.fields() = keys().asSequence().toSet()

    @Test fun automaticPacketContainsOnlyModelAndUsageFields() {
        val json = usage.json()
        assertEquals(setOf("schema", "id", "version", "api", "devices"), json.fields())
        assertEquals(1, json.getInt("schema"))
        val device = json.getJSONArray("devices").getJSONObject(0)
        assertEquals(setOf("driver", "role", "vid", "pid", "stages"), device.fields())
        val stages = device.getJSONArray("stages")
        assertEquals(setOf("OPEN", "CONNECTED"), (0 until stages.length()).map(stages::getString).toSet())
        assertEquals(usage, FeedbackPacket.readUsage(JSONObject(json.toString())))
        assertNotEquals(usage.id, FeedbackPacket(usage.version, usage.api, usage.devices).id)
        assertThrows(IllegalArgumentException::class.java) { usage.copy(description = "private log") }
        assertThrows(IllegalArgumentException::class.java) { usage.copy(devices = emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) {
            FeedbackPacket.readUsage(json.put("serial", "private"))
        }
    }

    @Test fun reportsAllowNoDevicesButRequireExplicitCategoryAndBoundedText() {
        val report = usage.copy(category = BugCategory.CAMERA, description = "连接失败\n重试\t失败", devices = emptyMap())
        val json = report.json()
        assertEquals(usage.json().fields() + setOf("category", "description"), json.fields())
        assertEquals("CAMERA", json.getString("category"))
        assertEquals(report.description, json.getString("description"))
        assertEquals(0, json.getJSONArray("devices").length())
        report.copy(description = "测".repeat(1500))
        for (text in listOf("", " \t\n", "a\u0000b", "a\u001bb", "测".repeat(1501))) {
            assertThrows(IllegalArgumentException::class.java) { report.copy(description = text) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            FeedbackPacket.readUsage(report.copy(devices = usage.devices).json())
        }
    }

    @Test fun onlySupportedDriverRoleAndIdCombinationsAreAccepted() {
        val allowed = mutableListOf(EquipmentKey("CAMERA2", "GUIDE"))
        for (driver in listOf("PTP", "FRELIT")) allowed += EquipmentKey(driver, "MAIN", 1, 0)
        for (driver in listOf("UVC", "ZWO", "PLAYER_ONE", "TOUPTEK", "QHY")) {
            for (role in listOf("MAIN", "GUIDE")) allowed += EquipmentKey(driver, role, 65535, 65535)
        }
        for (driver in listOf("TCP", "SPP", "BLE", "USB")) allowed += EquipmentKey(driver, "MOUNT")
        val packet = usage.copy(devices = allowed.associateWith { setOf(Stage.OPEN) })
        assertEquals(packet, FeedbackPacket.readUsage(packet.json()))

        for (key in listOf(
            camera.copy(driver = "PTP"), camera.copy(driver = "FRELIT"), camera.copy(driver = "private name"),
            camera.copy(role = "MOUNT"), camera.copy(vid = 0), camera.copy(vid = 65536),
            camera.copy(pid = -1), camera.copy(pid = 65536), EquipmentKey("CAMERA2", "MAIN"),
            camera.copy(driver = "CAMERA2"), mount.copy(vid = 1), mount.copy(pid = 1),
            mount.copy(role = "GUIDE"), mount.copy(driver = "192.168.1.10"),
        )) {
            assertThrows(key.toString(), IllegalArgumentException::class.java) {
                usage.copy(devices = mapOf(key to setOf(Stage.OPEN)))
            }
        }
    }

    @Test fun validatesCaptureStagesAndDeviceCount() {
        val max = (1..48).associate { camera.copy(pid = it) to Stage.entries.toSet() }
        usage.copy(devices = max)
        assertThrows(IllegalArgumentException::class.java) { usage.copy(devices = max + usage.devices) }
        assertThrows(IllegalArgumentException::class.java) { usage.copy(devices = mapOf(camera to emptySet())) }
        for (stage in listOf(Stage.CAPTURED, Stage.CAPTURE_FAILED)) {
            assertThrows(IllegalArgumentException::class.java) { usage.copy(devices = mapOf(mount to setOf(stage))) }
        }
    }

    @Test fun validatesVersionApiAndCanonicalRandomRequestId() {
        usage.copy(version = "A", api = 21)
        usage.copy(version = "v1._+-" + "a".repeat(58), api = 99)
        for (version in listOf("", "-beta", "版", "1/path", "1\n", "a".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { usage.copy(version = version) }
        }
        for (api in listOf(20, 100)) {
            assertThrows(IllegalArgumentException::class.java) { usage.copy(api = api) }
        }
        val id = "12345678-9abc-4def-89ab-0123456789ab"
        usage.copy(id = id)
        for (bad in listOf(id.uppercase(), id.replace("-4", "-1"), id.replace("-8", "-0"), "serial")) {
            assertThrows(IllegalArgumentException::class.java) { usage.copy(id = bad) }
        }
    }
}

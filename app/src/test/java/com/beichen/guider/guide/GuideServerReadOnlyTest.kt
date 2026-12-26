package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** N.I.N.A. PHD2Guider.Connect 和 GetROI 的实际 JSON 请求，包含字符串 id 和省略的 params。 */
class GuideServerReadOnlyTest {
    private var profile = ""
    private var camera = true
    private val hooks = object : GuideServer.Hooks {
        override fun profileName() = profile
        override fun isConnected() = true
        override fun hasCamera() = camera
        override fun darkCapturing() = false
        override fun pixelScale() = 1.75
        override fun lastErrors(): DoubleArray? = null
        override fun exposureMs() = 2000
        override suspend fun setExposureMs(ms: Int): Boolean = error("Read-only")
        override fun guideOutput() = true
        override fun setGuideOutput(enabled: Boolean): Unit = error("Read-only")
        override fun captureChanged(): Unit = error("Read-only")
        override val versionName = "test"
    }

    @Before @After fun resetFrames() = FrameHub.resetGateStateForTest()

    private fun withServer(test: suspend GuideServer.() -> Unit) = runBlocking {
        val engine = GuideEngine(OnStepClient(), this, Prefs(GuideTestSettings()), {}, { _, _ -> }, {}, {})
        GuideServer(this, engine, hooks).test()
    }

    private suspend fun GuideServer.request(method: String): JSONObject {
        val id = "23550ee1-df29-487c-b3c2-e8e23388914e"
        val msg = JSONObject(handle("""{"id":"$id","method":"$method"}""", Dispatchers.Unconfined))
        assertEquals(id, msg.getString("id"))
        assertEquals("2.0", msg.getString("jsonrpc"))
        return msg
    }

    @Test fun connectReadsTheSingleActiveProfileAndDisabledShift() = withServer {
        profile = "导星镜 \"A\""
        val active = request("get_profile").getJSONObject("result")
        assertEquals(profile, active.getString("name"))
        assertTrue(active.getInt("id") > 0)
        val profiles = request("get_profiles").getJSONArray("result")
        assertEquals(1, profiles.length())
        val selected = profiles.getJSONObject(0)
        assertTrue(selected.getBoolean("selected"))
        assertEquals(profile, selected.getString("name"))
        assertEquals(active.getInt("id"), selected.getInt("id"))
        assertEquals(true, request("get_connected").get("result"))
        assertEquals(false, request("get_lock_shift_params").getJSONObject("result").get("enabled"))
        assertEquals(1.75, request("get_pixel_scale").getDouble("result"), 0.0)
        assertEquals("Stopped", request("get_app_state").getString("result"))
    }

    @Test fun unnamedProfileHasANonEmptyNameAndStablePositiveId() = withServer {
        val fallback = request("get_profile").getJSONObject("result")
        assertTrue(fallback.getString("name").isNotBlank())
        assertTrue(fallback.getInt("id") > 0)
        profile = "调试档案"
        val named = request("get_profile").getJSONObject("result")
        assertEquals(profile, named.getString("name"))
        assertNotEquals(fallback.getInt("id"), named.getInt("id"))
        profile = ""
        assertEquals(fallback.getInt("id"), request("get_profile").getJSONObject("result").getInt("id"))
    }

    @Test fun cameraSizeRequiresAnActualFrameAndConnectedCamera() = withServer {
        val method = "get_camera_frame_size"
        assertEquals(1, request(method).getJSONObject("error").getInt("code"))
        FrameHub.push(ByteArray(160 * 120), 160, 120)
        val size = request(method).getJSONArray("result")
        assertEquals(2, size.length())
        assertEquals(160, size.getInt(0))
        assertEquals(120, size.getInt(1))
        camera = false
        assertEquals(1, request(method).getJSONObject("error").getInt("code"))
        camera = true
        FrameHub.stopRemoteCapture()
        assertEquals(1, request(method).getJSONObject("error").getInt("code"))
        assertTrue(FrameHub.remoteStopped)
    }

    @Test fun readingShiftSettingsDoesNotExposeEquipmentOrProfileWrites() = withServer {
        val shift = request("get_lock_shift_params").getJSONObject("result")
        assertFalse(shift.getBoolean("enabled"))
        assertFalse(shift.has("rate"))
        for (method in listOf("set_lock_shift_params", "set_lock_shift_enabled", "set_profile", "set_connected")) {
            assertEquals(-32601, request(method).getJSONObject("error").getInt("code"))
        }
    }
}

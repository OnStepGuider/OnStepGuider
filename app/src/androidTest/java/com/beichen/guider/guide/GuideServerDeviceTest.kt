package com.beichen.guider.guide

import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.FrameHub
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Exercise the Android JSON codec and Main dispatcher without connecting equipment or opening a port. */
class GuideServerDeviceTest {
    private class Settings : GuideServer.Hooks {
        var exposure = 2000
        var output = true
        var camera = true
        var busy = false
        override val versionName = "test"
        override fun isConnected() = true
        override fun hasCamera() = camera
        override fun profileName() = "测试导星镜"
        override fun darkCapturing() = busy
        override fun pixelScale() = 1.0
        override fun lastErrors(): DoubleArray? = null
        override fun exposureMs() = exposure
        override suspend fun setExposureMs(ms: Int): Boolean {
            if (ms > 5000) return false
            exposure = ms
            return true
        }
        override fun guideOutput() = output
        override fun setGuideOutput(enabled: Boolean) { output = enabled }
        override fun captureChanged() {}
    }

    private fun withServer(test: suspend (GuideServer, Settings) -> Unit) = runBlocking {
        val settings = Settings()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val prefs = Prefs(InstrumentationRegistry.getInstrumentation().targetContext)
        val engine = GuideEngine(OnStepClient(), scope, prefs, {}, { _, _ -> }, {}, {})
        val server = GuideServer(scope, engine, settings)
        try {
            test(server, settings)
        } finally {
            withContext(Dispatchers.Main) { server.stop() }
            scope.cancel()
            FrameHub.resetGateStateForTest()
        }
    }

    private suspend fun GuideServer.call(name: String, args: String = "[]", error: Boolean = false): Any {
        val msg = JSONObject(handle("""{"jsonrpc":"2.0","id":17,"method":"$name","params":$args}"""))
        assertEquals(17, msg.getInt("id"))
        assertEquals(msg.toString(), error, msg.has("error"))
        return if (error) msg.getJSONObject("error").getInt("code") else msg.get("result")
    }

    @Test fun ninaReadsCurrentProfileShiftAndRealFrameSize() = withServer { server, settings ->
        FrameHub.resetGateStateForTest()
        val profile = server.call("get_profile") as JSONObject
        val available = server.call("get_profiles") as JSONArray
        assertEquals("测试导星镜", profile.getString("name"))
        assertEquals(1, available.length())
        assertEquals(profile.getInt("id"), available.getJSONObject(0).getInt("id"))
        assertTrue(available.getJSONObject(0).getBoolean("selected"))
        assertFalse((server.call("get_lock_shift_params") as JSONObject).getBoolean("enabled"))
        assertEquals(1, server.call("get_camera_frame_size", error = true))
        FrameHub.push(ByteArray(320 * 240), 320, 240)
        val size = server.call("get_camera_frame_size") as JSONArray
        assertEquals(320, size.getInt(0))
        assertEquals(240, size.getInt(1))
        settings.camera = false
        assertEquals(1, server.call("get_camera_frame_size", error = true))
    }

    @Test fun millisecondsAndGuideOutputAreRoundTrippedWithoutSilentCoercion() = withServer { server, settings ->
        assertEquals(0, server.call("set_exposure", "[1500]"))
        assertEquals(1500, settings.exposure)
        assertEquals(1500, server.call("get_exposure"))
        for (bad in listOf("[]", "[-1]", "[0]", "[1.5]", "[true]", "[\"1500\"]", "[30001]")) {
            assertEquals(-32602, server.call("set_exposure", bad, true))
        }
        assertEquals(1, server.call("set_exposure", "[6000]", true))
        assertEquals(1500, server.call("get_exposure"))
        assertEquals(0, server.call("set_guide_output_enabled", "[false]"))
        assertFalse(settings.output)
        assertEquals(false, server.call("get_guide_output_enabled"))
        assertEquals(-32602, server.call("set_guide_output_enabled", "[1]", true))
        assertEquals(0, server.call("set_guide_output_enabled", """{"enabled":true}"""))
        assertEquals(true, server.call("get_guide_output_enabled"))
        settings.output = false
        assertEquals(false, server.call("get_guide_output_enabled"))
    }

    @Test fun loopAndStopUseTheCaptureGateAndRejectUnusableRequests() = withServer { server, settings ->
        settings.camera = false
        assertEquals(false, server.call("get_connected"))
        assertEquals(1, server.call("loop", error = true))
        settings.camera = true
        settings.busy = true
        assertEquals(1, server.call("set_exposure", "[1500]", true))
        assertEquals(1, server.call("loop", error = true))
        settings.busy = false
        assertEquals(-32602, server.call("dither", "[1,false,{}]", true))
        assertEquals(1, server.call("dither", """[2,true,{"pixels":1,"time":1,"timeout":3}]""", true))
        assertEquals(0, server.call("loop"))
        assertEquals("Looping", server.call("get_app_state"))
        assertEquals(0, server.call("stop_capture"))
        assertEquals("Stopped", server.call("get_app_state"))
        assertTrue(FrameHub.remoteStopped)
        assertEquals(0, server.call("loop"))
        assertFalse(FrameHub.remoteStopped)
    }
}

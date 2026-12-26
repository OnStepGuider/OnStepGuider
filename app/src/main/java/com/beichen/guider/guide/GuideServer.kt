package com.beichen.guider.guide

import android.util.Log
import com.beichen.guider.camera.FrameHub
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** PHD2 EventMonitoring. Socket I/O stays off Main. Commands from all clients share one controller. */
class GuideServer(
    private val scope: CoroutineScope,
    private val engine: GuideEngine,
    private val hooks: Hooks,
    private val port: Int = PORT,
) {
    interface Hooks {
        fun isConnected(): Boolean
        fun hasCamera(): Boolean
        fun profileName(): String = ""
        fun darkCapturing(): Boolean
        fun pixelScale(): Double
        fun lastErrors(): DoubleArray?
        fun exposureMs(): Int
        suspend fun setExposureMs(ms: Int): Boolean
        fun guideOutput(): Boolean
        fun setGuideOutput(enabled: Boolean)
        fun captureChanged()
        val versionName: String
    }

    companion object {
        private const val TAG = "GuideServer"
        const val PORT = 4400
    }

    private val commands = Mutex()
    private var serverJob: Job? = null
    @Volatile private var serverSocket: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Client>()
    private val outExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "guide-server-out").apply { isDaemon = true }
    }

    private inner class Client(private val socket: Socket) {
        private val output = socket.getOutputStream()
        private val lock = Any()
        fun send(line: String) {
            try {
                synchronized(lock) {
                    output.write((line + "\r\n").toByteArray())
                    output.flush()
                }
            } catch (_: Exception) { close() }
        }
        fun close() {
            runCatching { socket.close() }
            clients.remove(this)
        }
        suspend fun serve() {
            try {
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) send(handle(line))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: java.io.IOException) {
                // Peer disconnected.
            } finally { close() }
        }
    }

    val running: Boolean get() = serverJob?.isActive == true
    @Volatile private var loop: Job? = null
    internal val remoteCaptureActive get() = loop?.isActive == true
    private var watchdog: Job? = null
    private var previousState = GuideState.IDLE
    private var guideStartNs = 0L
    private var guideFrames = 0

    fun start() {
        if (running) return
        val version = hooks.versionName
        previousState = engine.state
        engine.settling.listener = ::notifySettling
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                ServerSocket().use { ss ->
                    ss.reuseAddress = true
                    ss.bind(InetSocketAddress(port))
                    serverSocket = ss
                    if (!isActive) return@use
                    while (isActive) {
                        val socket = try { ss.accept() } catch (_: java.io.IOException) { break }
                        if (!isActive) { socket.close(); break }
                        val client = Client(socket)
                        client.send(event("Version").put("PHDVersion", version).put("PHDSubver", "")
                            .put("MsgVersion", 1).put("OverlapSupport", false).toString())
                        clients.add(client)
                        if (!isActive) { client.close(); break }
                        engine.lockPosition()?.let {
                            client.send(event("LockPositionSet").put("X", it[0]).put("Y", it[1]).toString())
                        }
                        when (engine.state) {
                            GuideState.GUIDING -> client.send(event("StartGuiding").toString())
                            GuideState.CALIBRATING -> client.send(event("StartCalibration").put("Mount", "OnStep").toString())
                            else -> Unit
                        }
                        client.send(event("AppState").put("State", appState()).toString())
                        launch { client.serve() }
                    }
                }
            } catch (e: java.io.IOException) {
                if (isActive) Log.e(TAG, "服务器启动失败", e)
            }
        }
    }

    fun stop() {
        engine.settling.cancel(null, "Server stopped")
        engine.settling.listener = null
        watchdog?.cancel()
        endLoop()
        serverJob?.cancel()
        serverJob = null
        for (c in clients) c.close()
        runCatching { serverSocket?.close() }
        serverSocket = null
        FrameHub.resumeRemoteCapture()
    }

    private fun appState(state: GuideState = engine.state): String = when (state) {
        GuideState.IDLE -> if (loop?.isActive == true) "Looping" else "Stopped"
        GuideState.ACQUIRING -> "Looping"
        GuideState.CALIBRATING, GuideState.ASSISTANT -> "Calibrating"
        GuideState.GUIDING -> "Guiding"
        GuideState.STAR_LOST -> "LostLock"
        GuideState.ERROR -> "Stopped"
    }

    private fun pingState() = broadcast(event("AppState").put("State", appState()))

    fun notifyAppState(state: GuideState) {
        val previous = previousState
        previousState = state
        if (previous == state) return
        if (state == GuideState.GUIDING && previous != GuideState.STAR_LOST) {
            guideStartNs = System.nanoTime()
            guideFrames = 0
        }
        if (!running) return
        if (state != GuideState.IDLE) endLoop()
        when (state) {
            GuideState.CALIBRATING -> broadcast(event("StartCalibration").put("Mount", "OnStep"))
            GuideState.GUIDING -> broadcast(event("StartGuiding"))
            GuideState.STAR_LOST -> broadcast(event("StarLost"))
            GuideState.IDLE, GuideState.ERROR -> if (previous == GuideState.GUIDING || previous == GuideState.STAR_LOST)
                broadcast(event("GuidingStopped"))
            else -> Unit
        }
        broadcast(event("AppState").put("State", appState(state)))
    }

    private fun endLoop() {
        val current = loop ?: return
        loop = null
        current.cancel()
        broadcast(event("LoopingExposuresStopped"))
    }

    private suspend fun resumeCamera() {
        check(hooks.hasCamera()) { "Guide camera not connected" }
        if (FrameHub.remoteStopped) {
            check(withContext(Dispatchers.IO) { FrameHub.resumeRemoteCapture() }) { "Camera restart failed" }
            hooks.captureChanged()
        }
    }

    private suspend fun startLoop() {
        if (loop?.isActive == true) return
        resumeCamera()
        if (engine.state != GuideState.IDLE) engine.stopAndJoin()
        val baseline = FrameHub.latest?.seq ?: 0L
        loop = scope.launch {
            var last = baseline
            var count = 0
            var lastRead = System.nanoTime()
            while (isActive) {
                delay(50)
                val elapsed = (System.nanoTime() - lastRead) / 1_000_000
                val interval = hooks.exposureMs()
                val frame = FrameHub.latest
                if (frame != null && frame.seq > last && elapsed >= interval) {
                    last = frame.seq
                    lastRead = System.nanoTime()
                    broadcast(event("LoopingExposures").put("Frame", ++count))
                } else if (elapsed > FrameHub.frameWaitMs(maxOf(5000L, 2L * interval + 1500))) {
                    endLoop()
                    pingState()
                    break
                }
            }
        }
        pingState()
    }

    private suspend fun stopCapture() {
        endLoop()
        engine.stopAndJoin()
        if (hooks.hasCamera()) withContext(Dispatchers.IO) { FrameHub.stopRemoteCapture() }
        hooks.captureChanged()
        pingState()
    }

    private fun watchSettling() {
        watchdog?.cancel()
        watchdog = scope.launch {
            while (engine.settling.active) {
                delay(100)
                engine.settling.expire()
            }
        }
    }

    internal suspend fun handle(line: String, dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate): String {
        val response = JSONObject().put("jsonrpc", "2.0").put("id", JSONObject.NULL)
        fun failure(code: Int, reason: String?) = response.put("error", JSONObject()
            .put("code", code).put("message", reason ?: "Request failed")).toString()
        val req = try { JSONObject(line) } catch (_: Exception) { return failure(-32700, "Invalid JSON") }
        response.put("id", req.opt("id") ?: JSONObject.NULL)
        val method = req.optString("method", "")
        if (method.isEmpty()) return failure(-32600, "Missing method")
        return try {
            val args = RemoteArgs(req.opt("params"))
            val result = commands.withLock {
                withContext(dispatcher) { dispatch(method, args) }
            }
            response.put("result", result ?: JSONObject.NULL).toString()
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoSuchMethodException) {
            failure(-32601, "Method not found: $method")
        } catch (e: IllegalArgumentException) {
            failure(-32602, e.message)
        } catch (e: IllegalStateException) {
            failure(1, e.message)
        } catch (e: Exception) {
            Log.e(TAG, "RPC $method", e)
            failure(-32603, "Internal error")
        }
    }

    /** N.I.N.A. 连接时会读取当前档和档案列表。仅公布当前档，不能借查询切换设备。 */
    private fun activeProfile(): JSONObject {
        val name = hooks.profileName()
        // JSON-RPC 使用有符号 int。保留 1 作为未命名档，名称不变时重启也能匹配。
        val id = if (name.isBlank()) 1 else (name.hashCode() and Int.MAX_VALUE).coerceAtLeast(2)
        return JSONObject().put("id", id).put("name", name.ifBlank { "OnStepGuider" })
    }

    private suspend fun dispatch(method: String, args: RemoteArgs): Any? {
        when (method) {
            "get_version" -> return JSONObject().put("PHD2 Version", hooks.versionName)
                .put("API Version", "2.6.14-beichen")
            "get_profile" -> return activeProfile()
            "get_profiles" -> return JSONArray().put(activeProfile().put("selected", true))
            // 未实现非恒星时锁点移动。PHD2 在无有效速率时只返回 enabled。
            "get_lock_shift_params" -> return JSONObject().put("enabled", false)
            "get_camera_frame_size" -> {
                check(hooks.hasCamera()) { "Guide camera not connected" }
                val frame = FrameHub.latest
                check(frame != null && FrameHub.isCameraFresh() && frame.width > 0 && frame.height > 0) {
                    "No recent guide camera frame"
                }
                return JSONArray().put(frame.width).put(frame.height)
            }
            "get_app_state" -> return appState()
            "get_connected" -> return hooks.isConnected() && hooks.hasCamera()
            "get_calibrated" -> return engine.calibrated
            "get_pixel_scale" -> return hooks.pixelScale()
            "get_lock_position" -> return engine.lockPosition()?.let { JSONArray().put(it[0]).put(it[1]) }
            "get_guide_output_enabled" -> return hooks.guideOutput()
            "get_exposure" -> return hooks.exposureMs()
            "get_last_error" -> return hooks.lastErrors()?.let { JSONArray().put(abs(it[0])).put(abs(it[1])) }
            "set_guide_output_enabled" -> {
                val enabled = args.boolean(0, "enabled")
                hooks.setGuideOutput(enabled)
                if (!enabled) engine.settling.finish("Guide output disabled")
                return 0
            }
            "set_lock_position" -> {
                val x = args.number(0, "x")
                val y = args.number(1, "y")
                val frame = checkNotNull(FrameHub.latest) { "No camera frame" }
                require(x >= 0 && y >= 0 && x < frame.width && y < frame.height) { "Position outside frame" }
                require(args.boolean(2, "exact", true)) { "Only exact lock positions supported" }
                check(engine.setLockPosition(x, y)) { "Cannot change lock position while guiding" }
                return 0
            }
            "set_exposure", "loop", "stop_capture", "guide", "dither" -> Unit
            else -> throw NoSuchMethodException()
        }
        check(!hooks.darkCapturing() && engine.state != GuideState.ASSISTANT) { "Camera is busy" }
        when (method) {
            "set_exposure" -> {
                val ms = args.integer(0, "exposure")
                require(ms in 10..30000) { "Invalid exposure in milliseconds" }
                check(engine.state != GuideState.CALIBRATING) { "Calibration in progress" }
                check(hooks.setExposureMs(ms)) { "Could not set exposure duration" }
            }
            "loop" -> startLoop()
            "stop_capture" -> stopCapture()
            "guide" -> {
                val settle = args.settle(0)
                val recalibrate = args.boolean(1, "recalibrate", false)
                val roi = args.region()
                check(hooks.isConnected()) { "Mount not connected" }
                check(hooks.guideOutput()) { "Guide output disabled" }
                check(!engine.settling.active) { "Already settling" }
                resumeCamera()
                endLoop()
                engine.guideRemote(settle, recalibrate, roi)
                watchSettling()
            }
            "dither" -> {
                check(hooks.isConnected() && hooks.hasCamera()) { "Equipment not connected" }
                engine.dither(args.number(0, "amount"), args.boolean(1, "raOnly", false), args.settle(2))
                watchSettling()
            }
        }
        return 0
    }

    private fun event(name: String) = JSONObject().put("Event", name)
        .put("Timestamp", System.currentTimeMillis() / 1000.0).put("Host", "OnStepGuider").put("Inst", 1)

    private fun notifySettling(update: SettleEvent) {
        val data = when (update) {
            SettleEvent.Begin -> event("SettleBegin")
            is SettleEvent.Moved -> {
                broadcast(event("LockPositionSet").put("X", update.x).put("Y", update.y))
                event("GuidingDithered").put("dx", update.move.dx).put("dy", update.move.dy)
            }
            is SettleEvent.Progress -> event("Settling")
                .put("Distance", update.distance ?: 0.0).put("StarLocked", update.distance != null)
                .put("Time", update.time).put("SettleTime", update.required)
            is SettleEvent.Done -> event("SettleDone").put("Status", if (update.error == null) 0 else 1)
                .put("Error", update.error).put("TotalFrames", update.frames).put("DroppedFrames", update.dropped)
        }
        broadcast(data)
    }

    fun notifyGuideStep(s: GuideSample) {
        guideFrames++
        if (clients.isEmpty()) return
        broadcast(event("GuideStep").put("Timestamp", s.timestampMs / 1000.0)
            .put("Frame", guideFrames).put("Time", (System.nanoTime() - guideStartNs) / 1e9)
            .put("Mount", "OnStep")
            .put("dx", s.errX).put("dy", s.errY)
            .put("RADistanceRaw", s.raErrorPx).put("DECDistanceRaw", s.decErrorPx)
            .put("RADuration", abs(s.pulseRaMs)).put("DECDuration", abs(s.pulseDecMs))
            .put("RADirection", if (s.pulseRaMs > 0) "West" else "East")
            .put("DECDirection", if (s.pulseDecMs > 0) "North" else "South")
            .put("SNR", s.snr))
    }

    private fun broadcast(message: JSONObject) {
        if (clients.isEmpty()) return
        val targets = clients.toList()
        val line = message.toString()
        outExec.execute { for (c in targets) c.send(line) }
    }
}

/** PHD2 clients use either positional arrays or named objects. Do not coerce strings or booleans to numbers. */
private class RemoteArgs(private val params: Any?) {
    private fun value(index: Int, name: String): Any? = when (params) {
        is JSONArray -> params.opt(index)
        is JSONObject -> params.opt(name)
        else -> if (index == 0) params else null
    }

    fun number(index: Int, name: String): Double {
        val raw = value(index, name)
        require(raw is Number && raw.toDouble().isFinite()) { "Invalid $name" }
        return raw.toDouble()
    }

    fun integer(index: Int, name: String): Int {
        val v = number(index, name)
        require(v == v.toInt().toDouble()) { "Expected integer $name" }
        return v.toInt()
    }

    fun boolean(index: Int, name: String, default: Boolean? = null): Boolean {
        val raw = value(index, name) ?: default
        require(raw is Boolean) { "Expected boolean $name" }
        return raw
    }

    fun settle(index: Int): SettleRequest {
        val raw = value(index, "settle")
        require(raw is JSONObject) { "Missing settle" }
        val args = RemoteArgs(raw)
        return SettleRequest(args.number(0, "pixels"), args.number(1, "time"), args.number(2, "timeout"))
    }

    fun region(): IntArray? {
        val roi = value(2, "roi") ?: return null
        require(roi is JSONArray && roi.length() == 4) { "Invalid ROI" }
        val args = RemoteArgs(roi)
        return IntArray(4) { args.integer(it, "roi") }.also { require(it[2] > 0 && it[3] > 0) }
    }
}

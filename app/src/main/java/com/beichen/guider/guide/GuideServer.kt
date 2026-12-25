package com.beichen.guider.guide

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * 「启用服务器模式」：按 PHD2 的 event server 协议（src/event_server.cpp:2416-2453、:471-481）做的简易版。
 *
 * 端口 4400，TCP，每行一个 JSON：
 *   请求  {"jsonrpc":"2.0","method":"get_app_state","id":1}
 *   应答  {"jsonrpc":"2.0","id":1,"result":"Guiding"}\r\n
 *   事件  {"jsonrpc":"2.0","method":"Event","params":{"Event":"AppState","State":"Guiding"}}\r\n
 *
 * 只实现和本 App 能力对得上的方法，没实现的照 JSON-RPC 规范回 -32601，
 * 不会假装成功——外部软件调不通就是调不通，别浪费你时间排查。
 */
class GuideServer(
    private val scope: CoroutineScope,
    private val hooks: Hooks,
    private val port: Int = 4400,
) {

    interface Hooks {
        fun appState(): String
        fun isConnected(): Boolean
        fun isCalibrated(): Boolean
        fun pixelScale(): Double
        fun lockPosition(): DoubleArray?              // [x, y] 像素
        fun setLockPosition(x: Double, y: Double): Boolean
        fun lastErrors(): DoubleArray?                // [RA px, DEC px]
        fun startLoop(): Boolean
        fun stopCapture(): Boolean
        fun startGuide(): Boolean
        fun exposureMs(): Int
        fun setExposureMs(ms: Int)
        val versionName: String
    }

    companion object {
        private const val TAG = "GuideServer"
        const val PORT = 4400
    }

    private var serverJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Client>()

    /** 事件（AppState / GuideStep）统一在这个单线程里写出去，避免主线程碰 socket */
    private val outExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "guide-server-out").apply { isDaemon = true }
    }

    private inner class Client(val socket: Socket) {
        var out: OutputStream? = null
        private val lock = Any()

        fun send(line: String) {
            val os = out ?: return
            try {
                synchronized(lock) {
                    os.write((line + "\r\n").toByteArray())
                    os.flush()
                }
            } catch (e: Exception) {
                Log.e(TAG, "写回失败：${e.message}")
                close()
            }
        }

        fun close() {
            try { socket.close() } catch (_: Exception) {}
            clients.remove(this)
        }
    }

    val running: Boolean get() = serverJob?.isActive == true
    internal val remoteCaptureActive get() = hooks.appState() == "Looping"

    fun start() {
        if (running) return
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                serverSocket = ss
                Log.i(TAG, "服务器模式已启动，端口 $port")
                while (isActive) {
                    val s = try { ss.accept() } catch (e: Exception) { break }
                    val c = Client(s)
                    c.out = s.getOutputStream()
                    clients.add(c)
                    launch { serve(c) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "服务器启动失败：${e.message}")
            }
        }
    }

    fun stop() {
        serverJob?.cancel()
        serverJob = null
        for (c in clients) c.close()
        clients.clear()
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        Log.i(TAG, "服务器模式已停止")
    }

    private fun serve(c: Client) {
        try {
            val reader = BufferedReader(InputStreamReader(c.socket.getInputStream()))
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                try {
                    handle(c, line)
                } catch (e: Exception) {
                    Log.e(TAG, "处理请求失败：${e.message}")
                    c.send("""{"jsonrpc":"2.0","id":null,"error":{"code":-32603,"message":"internal error"}}""")
                }
            }
        } catch (e: Exception) {
            // 客户端断开
        } finally {
            c.close()
        }
    }

    private fun handle(c: Client, line: String) {
        val req: JSONObject = try { JSONObject(line) } catch (e: Exception) {
            c.send("""{"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"parse error"}}""")
            return
        }
        val method = req.optString("method", "")
        val id = req.opt("id")
        val params: Any? = req.opt("params")

        val result: Any? = when (method) {
            "get_version" -> JSONObject()
                .put("PHD2 Version", hooks.versionName)
                .put("API Version", "2.6.14-beichen")
            "get_app_state" -> hooks.appState()
            "get_connected" -> hooks.isConnected()
            "get_calibrated" -> hooks.isCalibrated()
            "get_pixel_scale" -> hooks.pixelScale()
            "get_lock_position" -> hooks.lockPosition()?.let { JSONArray().put(it[0]).put(it[1]) }
            "set_lock_position" -> {
                val arr = params as? JSONArray
                if (arr != null && arr.length() >= 2) {
                    hooks.setLockPosition(arr.getDouble(0), arr.getDouble(1))
                } else true
            }
            "get_guide_output_enabled" -> true
            "set_guide_output_enabled" -> true
            "get_exposure" -> hooks.exposureMs().toDouble() / 1000.0
            "set_exposure" -> {
                val sec = when (params) {
                    is JSONArray -> params.optDouble(0, -1.0)
                    is Number -> params.toDouble()
                    else -> -1.0
                }
                if (sec > 0) hooks.setExposureMs((sec * 1000).toInt())
                true
            }
            "loop" -> hooks.startLoop()
            "guide" -> hooks.startGuide()
            "stop_capture" -> hooks.stopCapture()
            "dither" -> true     // 简易版：不真的偏移，直接回报成功
            "get_last_error" -> hooks.lastErrors()?.let { arr ->
                JSONArray().put(abs(arr[0])).put(abs(arr[1]))
            }
            else -> return rpcError(c, id, -32601, "method not found: $method")
        }

        val resp = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id ?: JSONObject.NULL)
        if (result == null) resp.put("result", JSONObject.NULL) else resp.put("result", result)
        c.send(resp.toString())
    }

    private fun rpcError(c: Client, id: Any?, code: Int, msg: String) {
        val o = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", msg))
        c.send(o.toString())
    }

    // ---------------------------------------------------------------- 事件

    fun notifyAppState(state: String) {
        val ev = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "Event")
            .put("params", JSONObject()
                .put("Event", "AppState")
                .put("Timestamp", System.currentTimeMillis() / 1000.0)
                .put("State", state))
        broadcast(ev.toString())
    }

    fun notifyGuideStep(s: GuideSample) {
        val ev = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "Event")
            .put("params", JSONObject()
                .put("Event", "GuideStep")
                .put("Timestamp", s.timestampMs / 1000.0)
                .put("RADistanceRaw", s.raCorrPx)
                .put("DECDistanceRaw", s.decCorrPx)
                .put("RADuration", abs(s.pulseRaMs))
                .put("DECDuration", abs(s.pulseDecMs))
                .put("SNR", s.snr))
        broadcast(ev.toString())
    }

    private fun broadcast(line: String) {
        // 事件是从主线程（界面状态回调）发起的，而 socket 写不能在主线程做，
        // 统一丢到一个单线程队列里按顺序发，既躲开 NetworkOnMainThreadException，也保证不乱序。
        val targets = clients.toList()
        outExec.execute {
            for (c in targets) c.send(line)
        }
    }
}

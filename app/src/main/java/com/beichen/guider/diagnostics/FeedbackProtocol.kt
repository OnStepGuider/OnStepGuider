package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** 设备键只标识型号和用途，不含设备名、序列号或主机地址。 */
internal data class EquipmentKey(val driver: String, val role: String, val vid: Int = 0, val pid: Int = 0) {
    fun valid(): Boolean {
        val usb = vid in 1..65535 && pid in 0..65535
        return when (driver) {
            "PTP", "FRELIT" -> role == "MAIN" && usb
            "ZWO", "PLAYER_ONE", "TOUPTEK", "QHY", "UVC" -> (role == "GUIDE" || role == "MAIN") && usb
            "CAMERA2" -> role == "GUIDE" && vid == 0 && pid == 0
            "TCP", "BLE", "SPP", "USB" -> role == "MOUNT" && vid == 0 && pid == 0
            else -> false
        }
    }

    fun accepts(stage: Stage) = role != "MOUNT" || (stage != Stage.CAPTURED && stage != Stage.CAPTURE_FAILED)

    fun label(): String {
        val use = when (role) {
            "MAIN" -> "主相机"
            "MOUNT" -> "赤道仪"
            else -> "导星"
        }
        val model = when {
            vid == 0x04b0 && pid == 0x0452 -> "尼康 Z30 · $driver"
            vid == 0x04b0 && pid == 0x0429 -> "尼康 D5100 · $driver"
            vid == 0x04cb && pid == 0x02dd -> "富士 X-T3 · $driver"
            driver == "CAMERA2" -> "系统相机（Camera2）"
            else -> driver
        }
        val ids = if (vid == 0) "" else " %04X:%04X".format(Locale.ROOT, vid, pid)
        return "$use · $model$ids"
    }
}

internal typealias DeviceStages = Map<EquipmentKey, Set<Stage>>

internal enum class BugCategory(val title: String) {
    CAMERA("相机连接"), MOUNT("赤道仪"), GUIDING("导星"), CAPTURE("拍摄"),
    POLAR("极轴"), GOTO("GOTO"), CRASH("闪退"), OTHER("其他")
}

internal sealed interface FeedbackRequest {
    val id: String
    fun json(): JSONObject
}

internal data class FeedbackPacket(
    val version: String,
    val api: Int,
    val devices: DeviceStages,
    val category: BugCategory? = null,
    val description: String = "",
    override val id: String = UUID.randomUUID().toString(),
    val log: String = "",
    val crashId: String? = null,
) : FeedbackRequest {
    val timeline get() = if (crashId != null) "【诊断日志 · 距上次闪退时间】\n$log" else "${BugReportLog.HEADER}\n$log"

    init {
        require(crashId == null || (category == BugCategory.CRASH && log.startsWith("previous_exit reason=CRASH\n")))
        require(version.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")) && api in 21..99)
        require(UUID.fromString(id).let { it.version() == 4 && it.variant() == 2 && it.toString() == id })
        require(devices.size <= MAX_DEVICES && devices.all { (key, stages) ->
            key.valid() && stages.isNotEmpty() && stages.all(key::accepts)
        })
        if (category == null) require(description.isEmpty() && log.isEmpty() && devices.isNotEmpty())
        else require(description.isNotBlank() && description.length <= MAX_DESCRIPTION &&
            description.none { it.isISOControl() && it !in "\n\r\t" } &&
            log.length <= BugReportLog.MAX_BYTES && log.all { it == '\n' || it in ' '..'~' } &&
            log.count { it == '\n' } < BugReportLog.MAX_LINES)
    }

    override fun json(): JSONObject = JSONObject().apply {
        put("schema", if (log.isEmpty()) 1 else 2)
        put("id", id)
        put("version", version)
        put("api", api)
        if (category != null) {
            put("category", category.name)
            put("description", description)
            if (log.isNotEmpty()) put("diagnostics", log)
        }
        put("devices", JSONArray().apply {
            devices.forEach { (key, stages) ->
                put(JSONObject().apply {
                    put("driver", key.driver)
                    put("role", key.role)
                    put("vid", key.vid)
                    put("pid", key.pid)
                    put("stages", JSONArray(stages.map { it.name }))
                })
            }
        })
    }

    companion object {
        const val MAX_DEVICES = 48
        const val MAX_DESCRIPTION = 1500

        /** 预览时冻结日志，确认、分享和重试都复用同一个快照。 */
        fun report(
            version: String, api: Int, devices: DeviceStages, category: BugCategory, description: String,
            journal: BugReportLog?, exit: PreviousExit? = null,
            saved: CrashArchive.Saved? = null,
        ): FeedbackPacket {
            val text = description.trim()
            if (journal != null && category == BugCategory.CRASH && saved != null) {
                return FeedbackPacket(version, api, devices, category, text, log = saved.log, crashId = saved.id)
            }
            val log = journal?.snapshot(category, exit).orEmpty()
            return FeedbackPacket(version, api, devices, category, text, log = log)
        }

        /** 只从本机队列恢复设备统计。报告正文永远不能进入自动重试队列。 */
        fun readUsage(json: JSONObject): FeedbackPacket {
            require(json.length() == 5 && json.get("schema") == 1)
            val items = json.getJSONArray("devices")
            require(items.length() in 1..MAX_DEVICES)
            val devices = (0 until items.length()).associate { i ->
                val device = items.getJSONObject(i)
                require(device.length() == 5)
                val key = EquipmentKey(device.getString("driver"), device.getString("role"),
                    device.get("vid") as Int, device.get("pid") as Int)
                val stages = device.getJSONArray("stages")
                require(stages.length() in 1..Stage.entries.size)
                val values = (0 until stages.length()).map { Stage.valueOf(stages.getString(it)) }.toSet()
                require(values.size == stages.length())
                key to values
            }
            require(devices.size == items.length())
            return FeedbackPacket(json.getString("version"), json.get("api") as Int, devices, id = json.getString("id"))
        }
    }
}

/** 仅接受本次请求的回执。禁止跟随跳转或传递 Android 自带的详细机型 UA。 */
internal class FeedbackClient(
    val origin: String,
    private val openConnection: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    init {
        val uri = URI(origin)
        require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
            uri.rawPath.isEmpty() && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.port == -1 || uri.port in 1..65535) && '%' !in origin)
    }

    enum class Delivery { ACCEPTED, REJECTED, RETRY, LIMITED }

    fun send(packet: FeedbackRequest, allowed: () -> Boolean = { true }) =
        deliver(packet, allowed) == Delivery.ACCEPTED

    fun deliver(packet: FeedbackRequest, allowed: () -> Boolean): Delivery = runCatching {
        val path = if (packet is FeedbackPacket && packet.category != null) "/v1/bugs" else "/v1/usage"
        val bytes = packet.json().toString().toByteArray()
        val conn = openConnection(URI(origin + path).toURL())
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 7000
            conn.useCaches = false
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("User-Agent", "OnStepGuider-Feedback/1")
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setFixedLengthStreamingMode(bytes.size)
            if (!allowed()) return Delivery.RETRY
            conn.outputStream.use {
                if (!allowed()) return Delivery.RETRY
                it.write(bytes)
            }
            when (conn.responseCode) {
                200 -> Unit
                429 -> return Delivery.LIMITED
                400, 409, 413, 415, 422 -> return Delivery.REJECTED
                else -> return Delivery.RETRY
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val line = StringBuilder()
                while (line.length < 256) {
                    val ch = reader.read()
                    if (ch < 0) {
                        val receipt = JSONObject(line.toString())
                        return@use if (receipt.length() == 1 && receipt.optString("id") == packet.id)
                            Delivery.ACCEPTED else Delivery.RETRY
                    }
                    line.append(ch.toChar())
                }
                Delivery.RETRY
            }
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(Delivery.RETRY)
}

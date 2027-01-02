package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 取景恢复与 USB 断联是两个独立指标。报告仍用原先的阶段集合，不带计数或安装标识。 */
internal enum class UsageMetric(val stage: Stage?) {
    OPEN(Stage.OPEN), CONNECTED(Stage.CONNECTED), FAILED(Stage.FAILED), LOST(Stage.LOST),
    CAPTURED(Stage.CAPTURED), CAPTURE_FAILED(Stage.CAPTURE_FAILED),
    LIVE_RESUMED(null), LIVE_RESUME_FAILED(null);

    fun validFor(key: EquipmentKey): Boolean =
        stage?.let(key::accepts) ?: (key.driver == "PTP" && key.vid == 0x04cb)
}

internal fun randomId(value: String) = UUID.fromString(value).let {
    it.version() == 4 && it.variant() == 2 && it.toString() == value
}

/** schema 3 只允许按北京时间自然日汇总的增量。空设备表表示当天前台活跃。 */
internal data class UsageBatch(
    val install: String,
    val day: Int,
    val version: String,
    val api: Int,
    val counts: Map<EquipmentKey, Map<UsageMetric, Int>> = emptyMap(),
    val id: String = UUID.randomUUID().toString(),
) {
    init {
        require(randomId(install) && randomId(id) && install != id && day >= 0)
        require(api in 21..99 && version.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")))
        require(counts.size <= FeedbackPacket.MAX_DEVICES && counts.all { (key, values) ->
            key.valid() && values.isNotEmpty() && values.all { (metric, n) ->
                metric.validFor(key) && n in 1..MAX_INCREMENT
            }
        })
    }

    /** 本地队列私有格式。install 仅用于选择本机 Keystore 别名，不是线上身份。 */
    fun json() = JSONObject().apply {
        put("schema", 3)
        put("id", id)
        put("install", install)
        put("day", day)
        put("version", version)
        put("api", api)
        put("devices", JSONArray().apply {
            counts.forEach { (key, values) ->
                put(JSONObject().apply {
                    put("driver", key.driver)
                    put("role", key.role)
                    put("vid", key.vid)
                    put("pid", key.pid)
                    put("counts", JSONObject().apply {
                        values.forEach { (metric, n) -> put(metric.name, n) }
                    })
                })
            }
        })
    }

    companion object {
        const val MAX_INCREMENT = 1000
        fun dayAt(ms: Long): Int = ((ms + 8 * 3_600_000L) / 86_400_000L).toInt()

        fun read(json: JSONObject): UsageBatch {
            require(json.length() == 7 && json.get("schema") == 3)
            val items = json.getJSONArray("devices")
            require(items.length() <= FeedbackPacket.MAX_DEVICES)
            val devices = (0 until items.length()).associate { i ->
                val device = items.getJSONObject(i)
                require(device.length() == 5)
                val key = EquipmentKey(device.get("driver") as String, device.get("role") as String,
                    device.get("vid") as Int, device.get("pid") as Int)
                val counts = device.getJSONObject("counts")
                key to counts.keys().asSequence().associate { UsageMetric.valueOf(it) to counts.get(it) as Int }
            }
            require(devices.size == items.length())
            return UsageBatch(json.get("install") as String, json.get("day") as Int,
                json.get("version") as String, json.get("api") as Int, devices, json.get("id") as String)
        }
    }
}

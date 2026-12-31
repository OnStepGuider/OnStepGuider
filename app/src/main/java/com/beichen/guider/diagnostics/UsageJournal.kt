package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一个进程中每种设备/用途的每个阶段最多记一次。只持久化待发增量。
 * 批次一经交给网络层其内容和 ID 就固定，超时重发不会覆盖后到的事件。
 */
internal class UsageJournal(private val origin: String, private val version: String, private val api: Int) {
    private data class Entry(val created: Long, val packet: FeedbackPacket)
    private val queue = mutableListOf<Entry>()
    private var draft: String? = null
    var seen: DeviceStages = emptyMap()
        private set
    val pending get() = queue.size

    fun record(key: EquipmentKey, stage: Stage, now: Long): Boolean {
        if (!key.valid() || !key.accepts(stage)) return false
        if (key !in seen && seen.size >= FeedbackPacket.MAX_DEVICES) return false
        if (stage in seen[key].orEmpty()) return false
        prune(now)
        val last = queue.lastOrNull()?.takeIf { it.packet.id == draft }
        if (last == null) {
            if (queue.size >= CAPACITY) queue.removeAt(0)
            val packet = FeedbackPacket(version, api, mapOf(key to setOf(stage)))
            queue.add(Entry(now, packet))
            draft = packet.id
        } else {
            val devices = last.packet.devices
            val delta = devices + (key to (devices[key].orEmpty() + stage))
            queue[queue.lastIndex] = last.copy(packet = last.packet.copy(devices = delta))
        }
        seen = seen + (key to (seen[key].orEmpty() + stage))
        return true
    }

    fun next(now: Long): FeedbackPacket? {
        prune(now)
        val packet = queue.firstOrNull()?.packet ?: return null
        if (packet.id == draft) draft = null
        return packet
    }

    fun acknowledge(id: String) {
        if (queue.firstOrNull()?.packet?.id == id) queue.removeAt(0)
    }

    private fun prune(now: Long) {
        queue.removeAll { it.created !in (now - TTL)..now }
    }

    fun encode(): ByteArray = JSONObject().apply {
        put("origin", origin)
        put("consent", CONSENT_VERSION)
        put("pending", JSONArray().apply {
            queue.forEach {
                put(JSONObject().put("created", it.created).put("packet", it.packet.json()))
            }
        })
    }.toString().toByteArray()

    companion object {
        private const val CONSENT_VERSION = 1
        fun promptKey(origin: String) = "$CONSENT_VERSION:$origin"

        const val TTL = 7 * 24 * 60 * 60 * 1000L
        const val CAPACITY = 16
        const val MAX_BYTES = 256 * 1024

        // 更换接收端或同意条款需要重新征得同意，不能把旧队列转发给新域名。
        fun restore(origin: String, version: String, api: Int, data: ByteArray, now: Long): UsageJournal? =
            runCatching {
                require(data.size <= MAX_BYTES && origin.isNotBlank())
                val json = JSONObject(data.toString(Charsets.UTF_8))
                require(json.length() == 3 && json.get("origin") == origin && json.get("consent") == CONSENT_VERSION)
                val entries = json.getJSONArray("pending")
                require(entries.length() <= CAPACITY)
                val journal = UsageJournal(origin, version, api)
                repeat(entries.length()) {
                    val item = entries.getJSONObject(it)
                    val packet = FeedbackPacket.readUsage(item.getJSONObject("packet"))
                    val created = item.get("created")
                    require(item.length() == 2 && (created is Long || created is Int))
                    journal.queue.add(Entry((created as Number).toLong(), packet))
                }
                journal.prune(now)
                journal
            }.getOrNull()
    }
}

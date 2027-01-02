package com.beichen.guider.diagnostics

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 只在同意后创建。安装号与队列在同一个免备份文件中，关闭统计时一起删除。 */
internal class UsageJournal private constructor(
    private val origin: String,
    private val version: String,
    private val api: Int,
    val install: String,
) {
    constructor(origin: String, version: String, api: Int) : this(origin, version, api, UUID.randomUUID().toString())

    private data class Entry(val created: Long, val packet: UsageBatch)
    private val queue = mutableListOf<Entry>()
    private var draft: String? = null
    private var lastActive = ""
    private val opening = mutableMapOf<EquipmentKey, Int>()
    private val connected = mutableSetOf<EquipmentKey>()
    // 仅供手动报告勾选。本进程的设备状态与累计次数分开，前者不跨进程恢复。
    var seen: DeviceStages = emptyMap()
        private set
    val pending get() = queue.size

    private fun activeKey(day: Int) = "$day:$api:$version"

    fun foreground(now: Long): Boolean {
        val day = UsageBatch.dayAt(now)
        if (lastActive == activeKey(day)) return false
        append(day, now, emptyMap())
        return true
    }

    fun record(key: EquipmentKey, stage: Stage, now: Long) =
        record(key, UsageMetric.valueOf(stage.name), now)

    fun record(key: EquipmentKey, metric: UsageMetric, now: Long): Boolean {
        if (!key.valid() || !metric.validFor(key)) return false
        if (key !in seen && seen.size >= FeedbackPacket.MAX_DEVICES) return false
        val today = UsageBatch.dayAt(now)
        // 每个 OPEN 对应一次驱动尝试。取消、进程退出、缺回调均不猜测结果。
        // 首次成功或失败后忽略多余回调，跨午夜的结果仍记入开始当天。
        val day = when (metric) {
            UsageMetric.OPEN -> {
                opening[key] = today
                connected.remove(key)
                today
            }
            UsageMetric.CONNECTED, UsageMetric.FAILED -> {
                val start = opening.remove(key) ?: return false
                if (metric == UsageMetric.CONNECTED) connected.add(key)
                if (start !in today - 7..today) return false
                start
            }
            UsageMetric.LOST -> {
                if (!connected.remove(key)) return false
                today
            }
            else -> today
        }
        metric.stage?.let { seen = seen + (key to (seen[key].orEmpty() + it)) }
        prune(now)
        val entry = queue.lastOrNull()?.takeIf { it.packet.id == draft && it.packet.day == day }
        val old = entry?.packet?.counts?.get(key).orEmpty()
        val count = old[metric] ?: 0
        if (entry == null || count == UsageBatch.MAX_INCREMENT) {
            append(day, now, mapOf(key to mapOf(metric to 1)))
        } else {
            val counts = entry.packet.counts + (key to (old + (metric to count + 1)))
            queue[queue.lastIndex] = entry.copy(packet = entry.packet.copy(counts = counts))
        }
        return true
    }

    private fun append(day: Int, now: Long, counts: Map<EquipmentKey, Map<UsageMetric, Int>>) {
        prune(now)
        if (queue.size >= CAPACITY) queue.removeAt(0)
        val packet = UsageBatch(install, day, version, api, counts)
        queue.add(Entry(now, packet))
        draft = packet.id
        if (day == UsageBatch.dayAt(now)) lastActive = activeKey(day)
    }

    fun next(now: Long): UsageBatch? {
        prune(now)
        val packet = queue.firstOrNull()?.packet ?: return null
        // 即使首个回执丢失，重试也必须携带相同 ID 和增量。
        if (packet.id == draft) draft = null
        return packet
    }

    fun acknowledge(id: String) {
        if (queue.firstOrNull()?.packet?.id == id) queue.removeAt(0)
    }

    private fun prune(now: Long) {
        queue.removeAll { it.created !in (now - TTL)..now || it.packet.day < UsageBatch.dayAt(now) - 7 }
    }

    fun encode(): ByteArray = JSONObject().apply {
        put("origin", origin)
        put("consent", CONSENT_VERSION)
        put("install", install)
        put("lastActive", lastActive)
        put("pending", JSONArray().apply {
            queue.forEach {
                put(JSONObject().put("created", it.created).put("packet", it.packet.json()))
            }
        })
    }.toString().toByteArray()

    companion object {
        private const val CONSENT_VERSION = 2
        fun promptKey(origin: String) = "$CONSENT_VERSION:$origin"

        const val TTL = 7 * 24 * 60 * 60 * 1000L
        const val CAPACITY = 16
        const val MAX_BYTES = 256 * 1024

        // 新增跨运行去重必须重新征得同意。旧版队列不得补入新标识。
        fun restore(origin: String, version: String, api: Int, data: ByteArray, now: Long): UsageJournal? =
            runCatching {
                require(origin.isNotBlank() && data.size <= MAX_BYTES)
                val json = JSONObject(data.toString(Charsets.UTF_8))
                require(json.length() == 5 && json.get("origin") == origin && json.get("consent") == CONSENT_VERSION)
                val install = json.get("install") as String
                require(randomId(install))
                val entries = json.getJSONArray("pending")
                require(entries.length() <= CAPACITY)
                val journal = UsageJournal(origin, version, api, install)
                journal.lastActive = json.get("lastActive") as String
                val ids = mutableSetOf<String>()
                repeat(entries.length()) {
                    val item = entries.getJSONObject(it)
                    val created = item.get("created")
                    require(item.length() == 2 && (created is Long || created is Int))
                    val packet = UsageBatch.read(item.getJSONObject("packet"))
                    require(packet.install == install && ids.add(packet.id))
                    journal.queue.add(Entry((created as Number).toLong(), packet))
                }
                journal.prune(now)
                journal
            }.getOrNull()
    }
}

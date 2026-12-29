package com.beichen.guider.onstep

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 手动读写限位。以固件的整数单位做比较，不能用界面四舍五入后的角度比较。 */
internal object MountLimits {
    enum class Field(
        val label: String,
        val query: String,
        val degrees: IntRange,
        val scale: Int,
        val write: (Int) -> String,
    ) {
        OVERHEAD("天顶限位", MountCmd.GET_OVERHEAD, 60..90, 1, MountCmd::setOverhead),
        HORIZON("地平限位", MountCmd.GET_HORIZON, -30..30, 1, MountCmd::setHorizon),
        EAST("中天东限位", MountCmd.GET_MERIDIAN_E, -360..360, 4, MountCmd::setMeridianEast),
        WEST("中天西限位", MountCmd.GET_MERIDIAN_W, -360..360, 4, MountCmd::setMeridianWest);

        // 沿用既有的中天限位换算，1 时间分钟 = 0.25°，向零截取。
        fun encode(input: String): Int? {
            if (scale == 1) return input.trim().toIntOrNull()?.takeIf { it in degrees }
            val value = input.trim().toDoubleOrNull() ?: return null
            if (!value.isFinite() || value < degrees.first || value > degrees.last) return null
            return (value * scale).toInt()
        }

        fun display(value: Int) = (value.toDouble() / scale).toString().removeSuffix(".0")

        fun parse(reply: String): Int? {
            val raw = reply.trim().removeSuffix("#").trim()
            val number = if (scale == 1) raw.removeSuffix("*") else raw
            return number.toIntOrNull()?.takeIf { it in degrees.first * scale..degrees.last * scale }
        }
    }

    data class Result(
        val confirmed: Int,
        val summary: String,
        val details: String,
        val values: Map<Field, Int>,
        val verified: Set<Field>,
    )

    /** 手动操作不走轮询的失败缓存。写命令只发一次，即使 ACK 丢失也要尝试回读。 */
    suspend fun run(
        target: Map<Field, Int>?,
        ready: () -> Boolean,
        progress: (String) -> Unit,
        command: suspend (String) -> String,
    ): Result {
        val fields = Field.entries
        val failures = mutableMapOf<Field, String>()
        val values = mutableMapOf<Field, Int>()
        var disconnected = false

        suspend fun request(cmd: String): String? {
            currentCoroutineContext().ensureActive()
            if (disconnected || !ready()) {
                disconnected = true
                return null
            }
            val reply = try {
                command(cmd).trim().removeSuffix("#").trim().ifEmpty { null }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // 连接层已记录原始超时或 IO 失败原因
            }
            currentCoroutineContext().ensureActive()
            if (!ready()) disconnected = true
            return reply.takeUnless { disconnected }
        }

        if (target != null) {
            require(fields.all { it in target })
            for (field in fields) {
                progress("正在上传${field.label} · ${field.ordinal + 1}/4")
                val reply = request(field.write(target.getValue(field)))
                when (reply) {
                    "1" -> Unit
                    "0" -> failures[field] = "被赤道仪拒绝"
                    null -> failures[field] = "写入无应答"
                    else -> failures[field] = "写入应答异常"
                }
                if (disconnected) break
            }
        }

        val checked = mutableSetOf<Field>()
        for (field in fields) {
            val label = field.label
            progress("正在回读$label · ${field.ordinal + 1}/4")
            val reply = request(field.query)
            if (disconnected) {
                failures[field] = "未确认"
                continue
            }
            val actual = reply?.let(field::parse)
            if (actual != null) values[field] = actual
            val expected = target?.get(field)
            val issue = when {
                reply == null -> "回读无应答"
                actual == null -> "回读格式或数值异常"
                expected != null && actual != expected ->
                    "回读 ${field.display(actual)}°，预期 ${field.display(expected)}°"
                else -> null
            }
            if (issue != null) {
                failures[field] = failures[field]?.let { "$it，$issue" } ?: issue
            } else if (field in failures) {
                failures[field] = "${failures[field]}，回读值已匹配"
            } else {
                checked.add(field)
            }
        }

        val count = checked.size
        val action = if (target == null) "读取" else "上传"
        val summary = when {
            disconnected -> "连接中断，限位已确认 $count/4 项"
            count == 4 && target == null -> "已读取全部 4 项限位"
            count == 4 -> "限位上传成功，4 项均已回读确认"
            count == 0 -> "限位${action}失败，4 项均未确认"
            else -> "限位部分成功，已确认 $count/4 项"
        }
        val details = fields.filter { it in failures }.joinToString("\n") { "${it.label}${failures[it]}" }
        return Result(count, summary, details, values, checked)
    }
}

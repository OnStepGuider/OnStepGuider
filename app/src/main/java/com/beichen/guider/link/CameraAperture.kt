package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink.Companion as Ptp
import com.beichen.guider.link.PtpCameraLink.PropDesc

/** 照片光圈 0x5007。保留机身给出的百分之一档数值，显示时才格式化。 */
internal class CameraAperture(
    private val describe: () -> PropDesc?,
    private val read: () -> ByteArray?,
    private val write: (ByteArray) -> Int,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    companion object {
        const val NO_LENS = "未读到电子光圈。望远镜通常为固定光圈，手动镜头请使用光圈环"
        const val MODE_HINT = "请检查照片 A/M 档及电子光圈。望远镜或手动镜头可直接使用对焦工具"
        private fun decode(raw: ByteArray?) = raw?.takeIf { it.size == 2 }
            ?.let(Ptp::toUInt16)?.takeIf { it in 50..12800 }

        fun label(raw: Int) = Ptp.fnumberText(Ptp.uint16(raw))
    }

    data class Options(
        val current: Int?, val values: List<Int>, val hint: String = "",
        val relative: Boolean = false, val manual: IntProgression? = null,
    )
    data class Result(val actual: Int?, val message: String, val detail: String, val retryAfterLive: Boolean = false)

    fun options(): Options {
        val d = describe()
        if (d == null || d.code != Ptp.DPC_FNUMBER || d.dataType != Ptp.DT_UINT16)
            return Options(null, emptyList(), NO_LENS)
        val current = decode(d.currentRaw) ?: return Options(null, emptyList(), NO_LENS)
        if (d.readOnly) return Options(current, emptyList(), "光圈只读，$MODE_HINT")
        val values = if (d.enumValues.isNotEmpty()) {
            d.enumValues.mapNotNull(::decode).distinct().sorted()
        } else {
            val min = d.rangeMin?.takeIf { it.size == 2 }?.let(Ptp::toUInt16)
            val max = d.rangeMax?.takeIf { it.size == 2 }?.let(Ptp::toUInt16)
            val step = d.rangeStep?.takeIf { it.size == 2 }?.let(Ptp::toUInt16) ?: 0
            if (d.allowManual && d.rangeMin == null && d.rangeMax == null && d.rangeStep == null)
                return Options(current, emptyList(), manual = 50..12800)
            if (min != null && max != null && min <= max && step > 0) {
                // 部分机身返回 0..65535 的完整 UINT16 范围。保留基准和步长，排除无效 F 值。
                val start = min + ((50 - min).coerceAtLeast(0) + step - 1) / step * step
                val range = start..minOf(max, 12800) step step
                if (range.isEmpty()) return Options(current, emptyList(), MODE_HINT)
                if ((max - min) / step >= 256) return Options(current, emptyList(), manual = range)
                range.toList()
            } else emptyList()
        }
        if (values.isEmpty() || (values.size == 1 && values.first() == current))
            return Options(current, emptyList(), "镜头未提供可调光圈，$MODE_HINT")
        return Options(current, values)
    }

    fun set(target: Int): Result {
        // 选档期间变焦、换镜头或切换拍摄模式都会改变可用档位，不能使用旧列表。
        val state = options()
        val trace = mutableListOf("0x5007 目标=$target 原值=${state.current} 档位数=${state.values.size}")
        fun result(actual: Int?, message: String, retry: Boolean = false) =
            Result(actual, message, trace.joinToString(" / "), retry)
        if (state.hint.isNotEmpty()) return result(state.current, state.hint)
        if (target !in state.values && state.manual?.contains(target) != true)
            return result(state.current, "当前光圈档位已变化或不可用，请重新选择")
        if (state.current == target) return result(target, "当前光圈 ${label(target)}")

        val raw = Ptp.uint16(target)
        var rc = write(raw)
        for (delay in listOf(120L, 240L)) {
            if (rc != Ptp.RC_DEVICE_BUSY && rc != Ptp.RC_NIKON_NOT_READY) break
            pause(delay)
            rc = write(raw)
        }
        trace += "响应=0x%04X".format(rc)
        when (rc) {
            Ptp.RC_OK -> Unit
            Ptp.RC_DEVICE_BUSY, Ptp.RC_NIKON_NOT_READY -> return result(state.current, "机身忙，请稍后重试", true)
            Ptp.RC_ACCESS_DENIED -> return result(state.current, "机身拒绝调节，$MODE_HINT", true)
            Ptp.RC_LOCAL_IO, Ptp.RC_SESSION_NOT_OPEN -> return result(null, "USB 通信异常，请重新连接")
            else -> return result(state.current, "光圈写入失败（0x%04X），$MODE_HINT".format(rc))
        }
        var actual: Int? = null
        repeat(3) { attempt ->
            if (attempt > 0) pause(100)
            actual = decode(read()) ?: describe()?.takeIf {
                it.code == Ptp.DPC_FNUMBER && it.dataType == Ptp.DT_UINT16
            }?.let { decode(it.currentRaw) }
            trace += "回读=${actual ?: "无"}"
            if (actual == target) return result(target, "已确认光圈 ${label(target)}")
        }
        return result(actual, actual?.let { "光圈未生效，机身仍为 ${label(it)}" } ?: "未能确认光圈，请刷新")
    }
}

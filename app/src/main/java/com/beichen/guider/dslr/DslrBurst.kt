package com.beichen.guider.dslr

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class DslrShot {
    SUCCESS, PHONE_UNCONFIRMED, SHUTTER_UNCONFIRMED, FAILED;

    companion object {
        fun from(ok: Boolean) = if (ok) SUCCESS else FAILED

        // 兜底下载的最近文件可能是上一张，只能凭本次曝光的对象和实际写入结果确认。
        fun phone(currentFrame: Boolean, saved: Boolean) =
            if (currentFrame && saved) SUCCESS else PHONE_UNCONFIRMED
    }
}

/** 每组连拍独立计数。target == 0 表示不限张数。 */
internal class DslrBurst(private val target: Int) {
    enum class Step { NEXT, COMPLETE, FAILED, STOPPED }

    var taken = 0
        private set

    fun record(shot: DslrShot, active: Boolean, connected: Boolean): Step {
        if (!active || !connected) return Step.STOPPED
        if (shot != DslrShot.SUCCESS) return Step.FAILED
        taken++
        return if (target > 0 && taken >= target) Step.COMPLETE else Step.NEXT
    }

    /** 仅在下一张确实要拍时检查导星、抖动并等待稳定。断开或取消时不报告完成。 */
    suspend fun run(
        connected: () -> Boolean,
        beforeNext: suspend (completed: Int) -> Unit,
        shoot: suspend (index: Int) -> DslrShot,
        interval: suspend (completed: Int) -> Unit,
    ): DslrShot? {
        val task = currentCoroutineContext()
        while (task.isActive && connected()) {
            beforeNext(taken)
            // 稳定等待期间可能拔线或停止连拍，即使底层吞掉取消也不能再按快门。
            task.ensureActive()
            if (!connected()) return null
            val shot = shoot(taken + 1)
            when (record(shot, task.isActive, connected())) {
                Step.STOPPED -> return null
                Step.COMPLETE, Step.FAILED -> return shot
                Step.NEXT -> interval(taken)
            }
        }
        return null
    }

    companion object {
        private val stillExtensions = setOf("jpg", "jpeg", "heif", "heic", "dng", "nef", "nrw",
            "crw", "cr2", "cr3", "arw", "raf", "pef", "rw2", "orf", "raw", "srw")

        // 厂商自定义的 RAW 格式码并不统一，优先确认 PTP ObjectInfo 的 UTF-16LE 文件名。
        private fun isStillImage(bytes: ByteArray): Boolean {
            if (bytes.size < 12) return false
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val format = data.getShort(4).toInt() and 0xffff
            if (format == 0x3001 || data.getInt(8) <= 0) return false
            if (format in 0x3800..0x38ff) return true
            if (bytes.size < 53) return false
            val length = (bytes[52].toInt() and 0xff) * 2
            if (length < 4 || 53 + length > bytes.size || data.getShort(53 + length - 2).toInt() != 0) return false
            val name = String(bytes, 53, length - 2, Charsets.UTF_16LE)
            return name.substringAfterLast('.', "").lowercase() in stillExtensions
        }

        // 普通 PTP 触发应答不能证明快门已关闭，存卡时只认本次新增的、大小已知的图像。
        fun hasNewImage(before: Set<Int>, after: List<Int>?, info: (Int) -> ByteArray?): Boolean =
            after?.asReversed()?.asSequence()?.filterNot { it in before }?.take(4)?.any { handle ->
                info(handle)?.let(::isStillImage) == true
            } == true
    }
}

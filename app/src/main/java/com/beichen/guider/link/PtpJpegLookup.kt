package com.beichen.guider.link

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 同一次曝光内只接受新增文件或新事件明确指向的对象。SDRAM 可能反复使用同一编号。 */
internal class PtpJpegLookup(
    private val before: Set<Int>?,
    private val sdramFallback: Int? = null,
    private val source: Source = Source.AUTO,
) {
    enum class Source { AUTO, NEW_CARD, SDRAM }

    private val candidates = linkedSetOf<Int>()
    private val skipped = mutableSetOf<Int>()
    private var otherFormat = false
    private var oversized = false
    private var sdramProbed = false
    private var ambiguous = false

    fun find(
        events: List<Int>,
        handles: () -> List<Int>?,
        info: (Int) -> ByteArray?,
        read: (Int) -> ByteArray?,
    ): ByteArray? {
        when (source) {
            Source.NEW_CARD -> {
                // 迟到的事件也可能指向旧片。只用拍摄前后完整目录之差，绝不借用内存或最近照片。
                if (before == null || ambiguous) return null
                val now = handles() ?: return null
                candidates.clear()
                now.filterTo(candidates) {
                    it != 0 && !PtpCameraLink.isSdramHandle(it) && it !in before
                }
            }
            Source.SDRAM, Source.AUTO -> {
                // 同一内存编号也可能先后代表不同的文件，仅在确有新事件时重新检查。
                val added = if (source == Source.SDRAM) events.filter(NikonStorage::memoryObject) else events
                skipped.removeAll(added.toSet())
                candidates.addAll(added)
                if (source == Source.AUTO && before != null && events.isEmpty()) {
                    handles()?.asReversed()?.filterTo(candidates) { it !in before }
                }
            }
        }
        val pool = candidates.filterNot { it in skipped }.toMutableList()
        if (source == Source.NEW_CARD && pool.size > 1) {
            // 新目录、RAW+JPEG 是正常情况。若有多个可能的 JPEG，不猜哪一张属于本次快门。
            if (pool.size > 5) {
                ambiguous = true
                return null
            }
            for (handle in pool) {
                val metadata = info(handle)?.takeIf { it.size >= 12 } ?: return null
                skipNonPhoto(handle, metadata)
            }
            pool.removeAll(skipped)
            if (pool.size > 1) {
                ambiguous = true
                return null
            }
        }
        // 尼康 SDRAM 对象可能不发 0xC101 事件（或事件被吞），libgphoto2 默认直接探测 0xFFFF0001
        if (source != Source.NEW_CARD && sdramFallback != null && NikonStorage.memoryObject(sdramFallback) &&
            sdramFallback !in skipped && sdramFallback !in pool) {
            pool += sdramFallback
        }
        for (handle in pool.take(5)) {
            if (handle == sdramFallback) sdramProbed = true
            val meta = info(handle)
            if (source != Source.AUTO && (meta == null || meta.size < 12)) continue
            var expected = 0
            if (meta != null && meta.size >= 12) {
                val buf = ByteBuffer.wrap(meta).order(ByteOrder.LITTLE_ENDIAN)
                val bytes = buf.getInt(8)
                if (skipNonPhoto(handle, meta)) continue
                if (bytes > 32 * 1024 * 1024 - 12 || (source != Source.AUTO && bytes < 0)) {
                    oversized = true
                    skipped.add(handle)
                    continue
                }
                if (source != Source.AUTO && bytes < 4) continue
                expected = bytes
            }
            val data = read(handle) ?: continue
            if (data.size < 4) continue
            if (data[0] == 0xff.toByte() && data[1] == 0xd8.toByte()) {
                if (source == Source.AUTO) return data
                // 写卡未完成时也可能读到开头正常的残片，暂不交给保存流程。
                if (data.size != expected) continue
                var end = data.lastIndex
                while (end > 2 && data[end] == 0.toByte()) end--
                if (data[end - 1] == 0xff.toByte() && data[end] == 0xd9.toByte()) return data
                continue
            }
            // RAW 容器中可能有内嵌缩略图，不能按原片的像素尺度去解算。
            otherFormat = true
            skipped.add(handle)
        }
        return null
    }

    fun failure(): String = when {
        ambiguous -> "存储卡出现多张新照片，无法确认本次 JPEG。请使用单拍并检查机身文件。"
        oversized -> "原片超过 32 MB，请在机身选择 JPEG 并降低 JPEG 品质，保持原尺寸。"
        otherFormat -> "收到非 JPEG 文件，请在机身的「图像品质」选择 JPEG，图像尺寸选 L。"
        source == Source.SDRAM -> "未从尼康内存取回本次完整 JPEG，请检查图像品质和 USB 连接。"
        candidates.isNotEmpty() -> "发现新照片，但读取原片超时。请等机身写卡完成并检查 USB 连接。"
        before == null -> "无法读取机身文件列表，也未收到新照片事件。请检查 USB 拍摄模式。"
        sdramProbed -> "已发出快门指令，但未能从机身 SDRAM 取回照片。请确认机身使用 JPEG，并查看主相机页诊断报告的「最近取图」。"
        else -> "已发出快门指令，未检测到新照片。请检查机身是否拍下照片、对焦及写卡状态。"
    }

    private fun skipNonPhoto(handle: Int, meta: ByteArray): Boolean {
        val folder = ByteBuffer.wrap(meta).order(ByteOrder.LITTLE_ENDIAN).getShort(4).toInt() == 0x3001
        if (!folder && !nonJpegExtension(meta)) return false
        if (!folder) otherFormat = true
        skipped.add(handle)
        return true
    }

    private fun nonJpegExtension(info: ByteArray): Boolean {
        if (info.size < 53) return false
        val length = (info[52].toInt() and 255) * 2
        if (length == 0 || 53 + length > info.size) return false
        val name = String(info, 53, length, Charsets.UTF_16LE).trimEnd('\u0000')
        return name.substringAfterLast('.', "").lowercase() in
            setOf("nef", "nrw", "arw", "cr2", "cr3", "raf", "orf", "dng", "rw2", "hif", "heif", "heic")
    }
}

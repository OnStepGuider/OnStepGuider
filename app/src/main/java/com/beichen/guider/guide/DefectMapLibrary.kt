package com.beichen.guider.guide

import com.beichen.guider.camera.DarkSource
import com.beichen.guider.guide.DarkFrameManager.Key
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/** 缓存当前采集模式的查询结果（含缺档）。曝光和增益仅记录建图条件，不影响选图。 */
internal class DefectMapLibrary(private val dir: File, private val sessionCache: File = dir) {
    private companion object {
        const val MAGIC = 0x444D5031 // DMP1
    }

    private var lastKey: Key? = null
    @Volatile private var current: DefectMap? = null
    // 未提供独立缓存目录时，无设备序列号的图只保留在内存中。
    private var sessionOnly: DefectMap? = null

    private fun Key.sameMode(other: Key) =
        this == other || copy(exposureMs = other.exposureMs, gain = other.gain) == other

    /** 仅供界面读取，避免在主线程等待磁盘或采集线程的锁。 */
    fun selected(key: Key): DefectMap? = current?.takeIf { it.matches(key) }

    @Synchronized
    fun select(key: Key): DefectMap? {
        if (lastKey?.sameMode(key) != true) current = load(key)
        lastKey = key
        return current
    }

    @Synchronized
    fun store(map: DefectMap): Boolean {
        if (map.size == 0 || map.key.darkSource.isBlank() || map.key.exposureMs <= 0 ||
            map.key.bin <= 0 || map.createdAt < 0) return false
        val file = file(map.key)
        if (file == null) sessionOnly = map else if (!write(file, map)) return false
        current = map
        lastKey = map.key
        return true
    }

    @Synchronized
    fun remove(map: DefectMap): Boolean {
        // 对话框可能在重新建图前已打开，不能删除后来替换的版本。
        val saved = load(map.key) ?: return false
        if (saved.key != map.key || saved.createdAt != map.createdAt ||
            saved.hotAggression != map.hotAggression || saved.coldAggression != map.coldAggression ||
            !saved.hot.contentEquals(map.hot) || !saved.cold.contentEquals(map.cold)) return false
        val file = file(map.key)
        if (file == null) sessionOnly = null else if (!file.delete()) return false
        if (selected(map.key) != null) current = null
        return true
    }

    private fun file(key: Key): File? {
        val temporary = DarkSource.temporary(key.darkSource)
        if (temporary && sessionCache == dir) return null
        val root = if (temporary) sessionCache else dir
        val id = DarkSource.stable("${key.darkSource.length}:${key.darkSource}${key.profile}")
        return File(File(root, "defect_maps"), "${key.width}x${key.height}_${key.wideBits}_${key.bin}_$id.bin")
    }

    private fun write(target: File, map: DefectMap): Boolean = try {
        val folder = checkNotNull(target.parentFile)
        if (!folder.isDirectory) folder.mkdirs()
        val tmp = File.createTempFile("defects", ".tmp", folder)
        try {
            val crc = CRC32()
            tmp.outputStream().use { stream ->
                val out = DataOutputStream(CheckedOutputStream(stream.buffered(), crc))
                with(map.key) {
                    out.writeInt(MAGIC)
                    out.writeInt(width)
                    out.writeInt(height)
                    out.writeInt(exposureMs)
                    out.writeInt(gain)
                    out.writeInt(bin)
                    out.writeInt(wideBits)
                    out.writeUTF(darkSource)
                    out.writeUTF(profile)
                }
                out.writeLong(map.createdAt)
                out.writeInt(map.hotAggression)
                out.writeInt(map.coldAggression)
                out.writeInt(map.hot.size)
                out.writeInt(map.cold.size)
                for (i in map.hot) out.writeInt(i)
                for (i in map.cold) out.writeInt(i)
                out.writeInt(crc.value.toInt())
                out.flush()
                stream.fd.sync()
            }
            // 同目录重命名在 Android 上可直接替换；Windows JVM 需要先备份。
            if (tmp.renameTo(target)) true else {
                val backup = File(folder, tmp.name + ".bak")
                if (!target.isFile || !target.renameTo(backup)) false
                else if (tmp.renameTo(target)) {
                    backup.delete()
                    true
                } else {
                    backup.renameTo(target)
                    false
                }
            }
        } finally {
            tmp.delete()
        }
    } catch (_: java.io.IOException) {
        false
    }

    private fun load(expected: Key): DefectMap? = runCatching {
        if (expected.darkSource.isBlank()) return null
        val file = file(expected) ?: return sessionOnly?.takeIf { it.matches(expected) }
        if (!file.isFile) return null
        val crc = CRC32()
        DataInputStream(CheckedInputStream(file.inputStream().buffered(), crc)).use { input ->
            with(input) {
                require(readInt() == MAGIC)
                val key = Key(readInt(), readInt(), readInt(), readInt(), readInt(), readInt(), readUTF(), readUTF())
                require(key.sameMode(expected))
                require(key.exposureMs > 0 && key.bin > 0 && (key.wideBits == 0 || key.wideBits in 8..16))
                val created = readLong()
                require(created >= 0)
                val hotAggression = readInt()
                val coldAggression = readInt()
                val nHot = readInt()
                val nCold = readInt()
                val total = nHot.toLong() + nCold
                val limit = DefectMap.maxDefects(key.planeBytes / key.stride)
                require(nHot >= 0 && nCold >= 0 && total in 1L..limit.toLong())
                require(available().toLong() == 4L * (total + 1))
                val hot = IntArray(nHot) { readInt() }
                val cold = IntArray(nCold) { readInt() }
                require(crc.value.toInt() == readInt() && read() == -1)
                DefectMap(key, hot, cold, hotAggression, coldAggression, created)
            }
        }
    }.getOrNull()
}

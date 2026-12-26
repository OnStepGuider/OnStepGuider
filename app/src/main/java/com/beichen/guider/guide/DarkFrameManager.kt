package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import com.beichen.guider.camera.DarkSource
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.min

/** 暗场与检星使用同一量化域，按相机、档案、位深和拍摄参数分别选库。 */
object DarkFrameManager {
    data class Key(
        val width: Int, val height: Int, val exposureMs: Int, val gain: Int, val bin: Int,
        val wideBits: Int = 0, val darkSource: String = "", val profile: String = "",
    ) {
        val stride get() = if (wideBits == 0) 1 else 2
        val planeBytes: Int get() {
            val pixels = width.toLong() * height
            require(width > 0 && height > 0 && pixels <= Int.MAX_VALUE / stride)
            return pixels.toInt() * stride
        }

        fun matches(other: Key) = width == other.width && height == other.height &&
            abs(exposureMs.toLong() - other.exposureMs) <= 1 && gain == other.gain && bin == other.bin &&
            wideBits == other.wideBits && darkSource == other.darkSource && profile == other.profile
    }

    /** 以实际送达的宽帧为准，SDK 切换失败时可能回退 8 位。 */
    fun key(frame: FrameHub.Frame, exposureMs: Int, gain: Int, bin: Int, profile: String = "") =
        Key(frame.width, frame.height, exposureMs, gain, bin, frame.wideBits, frame.darkSource, profile)

    data class MasterDark(
        val width: Int,
        val height: Int,
        val exposureMs: Int,
        val gain: Int,
        val bin: Int,
        val frameCount: Int,
        /** 每像素 1 字节，或 2 字节小端无符号数（与 Frame.wide 一样已对齐至 16 位域）。 */
        val data: ByteArray,
        val createdAt: Long,
        val wideBits: Int = 0,
        val darkSource: String = "",
        val profile: String = "",
    ) {
        val key = Key(width, height, exposureMs, gain, bin, wideBits, darkSource, profile)
        // 暗场像素在安装后只读。只计算实际使用的主暗场，列出暗场库时不扫描整库。
        internal val background by lazy {
            median(width * height, wideBits != 0) { i ->
                if (wideBits == 0) data[i].toInt() and 255 else data.unsigned16(2 * i)
            }
        }
        fun matches(w: Int, h: Int, expMs: Int, g: Int, binValue: Int) =
            key.matches(Key(w, h, expMs, g, binValue))
    }

    @Volatile private var currentDark: MasterDark? = null
    @Volatile var enabled: Boolean = false
    private const val DARK_DIR = "dark_library"
    private const val MAGIC = 0x4441524B // 旧版 DARK
    private const val WIDE_MAGIC = 0x44574B31 // DWK1
    private const val SCOPED_MAGIC = 0x444B5332 // DKS2

    fun current(): MasterDark? = currentDark

    fun setCurrent(dark: MasterDark?, applyEnabled: Boolean = true) {
        currentDark = dark
        enabled = dark != null && applyEnabled
    }

    fun clearCurrent() = setCurrent(null)

    /** 只在实际相机、位深或参数变化时查盘，不用启动时猜的 640×480 去挑一张暗场。 */
    class Library(private val dir: File, private val sessionCache: File = dir) {
        private var selected: Key? = null
        private var indexed: Key? = null
        private var levels: List<Int> = emptyList()
        private fun root(key: Key) = if (DarkSource.temporary(key.darkSource)) sessionCache else dir

        fun store(master: MasterDark): Boolean {
            if (!save(root(master.key), master)) return false
            synchronized(this) {
                indexed = null
                if (selected?.matches(master.key) == true) selected = null
            }
            return true
        }

        /** 对应 PHD2 的按曝光选档。只缓存当前相机的档位列表，查档不分配整张暗场。 */
        @Synchronized
        fun exposures(key: Key, refresh: Boolean = false): List<Int> {
            val group = key.copy(exposureMs = 0)
            if (refresh || group != indexed) {
                levels = files(root(key)).mapNotNull { file ->
                    val k = readKey(file) ?: return@mapNotNull null
                    k.exposureMs.takeIf { k.copy(exposureMs = 0) == group }
                }.distinct().sorted()
                indexed = group
            }
            return levels
        }

        /** 在 IO 线程预热一个档位，保留旧暗场至相机确认新曝光。只允许已有的 ±1ms 误差。 */
        fun prepare(key: Key): MasterDark? {
            val dark = load(root(key), key)
            if (dark == null) synchronized(this) { indexed = null }
            else dark.background
            return dark
        }

        @Synchronized
        fun select(key: Key, useDark: Boolean) {
            if (selected == key) {
                enabled = useDark && currentDark != null
                return
            }
            setCurrent(load(root(key), key), useDark)
            selected = key
        }

        @Synchronized
        fun install(master: MasterDark, useDark: Boolean) {
            setCurrent(master, useDark)
            selected = master.key
        }

        @Synchronized
        fun remove(master: MasterDark): Boolean {
            if (!delete(root(master.key), master)) return false
            if (currentDark?.key == master.key) clearCurrent()
            if (selected?.matches(master.key) == true) selected = null
            indexed = null
            return true
        }
    }

    /** NV21 只取前 width × height 字节亮度。 */
    fun medianCombine(frames: List<ByteArray>, width: Int, height: Int): ByteArray {
        val plane = Key(width, height, 0, 0, 1).planeBytes
        val valid = frames.filter { it.size >= plane }
        require(valid.isNotEmpty()) { "无有效暗场帧" }
        return ByteArray(plane).also { combineBlock(valid, 1, plane, it, 0) }
    }

    private fun ByteArray.unsigned16(offset: Int) =
        (this[offset].toInt() and 255) or ((this[offset + 1].toInt() and 255) shl 8)

    /** 先还原整像素再排序，不能对 16 位像素的高低字节分别取中值。 */
    internal fun combineBlock(frames: List<ByteArray>, stride: Int, bytes: Int, out: ByteArray, offset: Int) {
        val buf = IntArray(frames.size)
        val mid = buf.size / 2
        for (i in 0 until bytes step stride) {
            for (j in frames.indices) {
                val f = frames[j]
                buf[j] = if (stride == 1) f[i].toInt() and 255 else f.unsigned16(i)
            }
            Arrays.sort(buf)
            val value = if (buf.size % 2 == 1) buf[mid] else (buf[mid - 1] + buf[mid]) / 2
            out[offset + i] = value.toByte()
            if (stride == 2) out[offset + i + 1] = (value ushr 8).toByte()
        }
    }

    /**
     * PHD2 usImage::CalcStats 取排序后第 n/2 个值。小于 3×3 的样本不估计背景。
     * 亮场中位数若不低于暗场，已经能确定无需补偿。宽帧先按高字节定位，
     * 再只统计所在桶的低字节，每帧只需 256 个计数器，不量化低位。
     */
    private inline fun median(pixels: Int, wide: Boolean, ceiling: Int = 65535, value: (Int) -> Int): Int {
        if (pixels < 9 || ceiling == 0) return 0
        val counts = IntArray(256)
        val shift = if (wide) 8 else 0
        var rank = pixels / 2
        var needed = pixels - rank
        for (i in 0 until pixels) {
            val v = value(i)
            if (v >= ceiling && --needed == 0) return ceiling
            counts[v ushr shift]++
        }
        var high = 0
        while (rank >= counts[high]) rank -= counts[high++]
        if (!wide) return high
        counts.fill(0)
        for (i in 0 until pixels) {
            val v = value(i)
            if (v ushr 8 == high) counts[v and 255]++
        }
        var low = 0
        while (rank >= counts[low]) rank -= counts[low++]
        return (high shl 8) or low
    }

    /** PHD2 image_math.cpp Subtract，先补足偏低的亮场背景再扣暗场，避免暗星被截断。 */
    private fun MasterDark.correctLuma(frame: ByteArray): ByteArray {
        val darkMedian = background
        val lightMedian = median(width * height, false, darkMedian) { frame[it].toInt() and 255 }
        return subtract(frame, data, darkMedian - lightMedian)
    }

    /** 8 位亮度饱和减法，不改变 NV21 色度平面。 */
    fun subtract(frame: ByteArray, dark: ByteArray): ByteArray = subtract(frame, dark, 0)

    private fun subtract(frame: ByteArray, dark: ByteArray, pedestal: Int): ByteArray {
        val out = frame.copyOf()
        for (i in 0 until min(frame.size, dark.size)) {
            val raw = frame[i].toInt() and 255
            val v = raw + pedestal - (dark[i].toInt() and 255)
            out[i] = v.coerceIn(0, 255).toByte()
        }
        return out
    }

    fun apply(frame: ByteArray, width: Int, height: Int, exposureMs: Int, gain: Int, bin: Int): ByteArray {
        val d = currentDark ?: return frame
        if (!enabled || !d.matches(width, height, exposureMs, gain, bin) ||
            frame.size < width * height || d.data.size != width * height) return frame
        return d.correctLuma(frame)
    }

    fun apply(frame: FrameHub.Frame, key: Key): FrameHub.Frame {
        val d = currentDark ?: return frame
        if (!enabled || !d.key.matches(key) || frame.width != key.width || frame.height != key.height ||
            frame.wideBits != key.wideBits || frame.darkSource != key.darkSource ||
            d.data.size != key.planeBytes || frame.data.size < key.width * key.height) return frame
        // 不改原帧。暗场能去除底噪，但无法恢复已经削平的星核。
        if (key.wideBits == 0) {
            if (frame.wide != null) return frame
            return frame.copy(data = d.correctLuma(frame.data), sourceLuma = frame.sourceLuma ?: frame.data)
        }
        val raw = frame.wide ?: return frame
        val pixels = key.width * key.height
        if (raw.size < pixels) return frame
        val darkMedian = d.background
        val pedestal = darkMedian - median(pixels, true, darkMedian) { raw[it].toInt() and 65535 }
        val wide = ShortArray(pixels)
        val preview = ByteArray(pixels)
        for (i in 0 until pixels) {
            val value = raw[i].toInt() and 0xffff
            val v = (value + pedestal - d.data.unsigned16(2 * i)).coerceIn(0, 65535)
            wide[i] = v.toShort()
            preview[i] = (v ushr 8).toByte()
        }
        return frame.copy(data = preview, wide = wide, sourceWide = frame.sourceWide ?: raw)
    }

    private fun fileName(k: Key): String {
        val base = "dark_%dx%d_%dms_g%d_b%d".format(k.width, k.height, k.exposureMs, k.gain, k.bin)
        if (k.profile.isNotEmpty() || k.wideBits == 0 && k.darkSource.isNotEmpty()) {
            val id = DarkSource.stable("${k.darkSource.length}:${k.darkSource}${k.profile}")
            return "${base}_s${k.wideBits}_$id.bin"
        }
        if (k.wideBits == 0) return "$base.bin"
        require(k.wideBits in 8..16 && k.darkSource.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        return "${base}_w${k.wideBits}_${k.darkSource}.bin"
    }

    fun save(dir: File, dark: MasterDark): Boolean = runCatching {
        val key = dark.key
        require(dark.data.size == key.planeBytes && dark.frameCount > 0)
        require(key.exposureMs > 0 && key.bin > 0 && (key.wideBits == 0 || key.wideBits in 8..16))
        val library = File(dir, DARK_DIR).also { it.mkdirs() }
        val target = File(library, fileName(key))
        val tmp = File.createTempFile("master", ".tmp", library)
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                if (key.profile.isNotEmpty() || key.wideBits == 0 && key.darkSource.isNotEmpty()) {
                    out.writeInt(SCOPED_MAGIC)
                    out.writeInt(key.wideBits)
                    out.writeUTF(key.darkSource)
                    out.writeUTF(key.profile)
                } else if (key.wideBits == 0) out.writeInt(MAGIC)
                else {
                    out.writeInt(WIDE_MAGIC)
                    out.writeInt(key.wideBits)
                    out.writeUTF(key.darkSource)
                }
                out.writeInt(dark.width)
                out.writeInt(dark.height)
                out.writeInt(dark.exposureMs)
                out.writeInt(dark.gain)
                out.writeInt(dark.bin)
                out.writeInt(dark.frameCount)
                out.writeLong(dark.createdAt)
                out.writeInt(dark.data.size)
                out.write(dark.data)
            }
            // Android 同目录 rename 可原子替换；部分文件系统（包括 Windows JVM）
            // 不覆盖已存在的目标文件。先保留旧档，第二次重命名失败时回滚。
            if (tmp.renameTo(target)) return true
            val backup = File(library, tmp.name + ".bak")
            if (!target.isFile || !target.renameTo(backup)) return false
            if (tmp.renameTo(target)) {
                backup.delete()
                true
            } else {
                backup.renameTo(target)
                false
            }
        } finally {
            tmp.delete()
        }
    }.getOrDefault(false)

    fun load(dir: File, width: Int, height: Int, exposureMs: Int, gain: Int, bin: Int) =
        load(dir, Key(width, height, exposureMs, gain, bin))

    fun load(dir: File, key: Key): MasterDark? {
        val library = File(dir, DARK_DIR)
        for (delta in intArrayOf(0, -1, 1)) {
            val file = File(library, fileName(key.copy(exposureMs = key.exposureMs + delta)))
            if (file.isFile) readFile(file, key)?.let { return it }
        }
        return null
    }

    private fun files(dir: File) =
        File(dir, DARK_DIR).listFiles { f -> f.name.startsWith("dark_") && f.name.endsWith(".bin") }
            .orEmpty()

    fun listLibrary(dir: File): List<MasterDark> = files(dir).mapNotNull { readFile(it, null) }

    private data class Header(val key: Key, val count: Int, val created: Long)

    private fun DataInputStream.header(): Header {
        val format = readInt()
        val bits = when (format) {
            MAGIC -> 0
            WIDE_MAGIC -> readInt().also { require(it in 8..16) }
            SCOPED_MAGIC -> readInt().also { require(it == 0 || it in 8..16) }
            else -> error("未知暗场格式")
        }
        val source = if (format == MAGIC) "" else readUTF()
        val profile = if (format == SCOPED_MAGIC) readUTF() else ""
        val key = Key(readInt(), readInt(), readInt(), readInt(), readInt(), bits, source, profile)
        val count = readInt()
        val created = readLong()
        val size = readInt()
        require(key.exposureMs > 0 && key.bin > 0 && count > 0 && size == key.planeBytes && available() == size)
        return Header(key, count, created)
    }

    private fun readKey(file: File): Key? = runCatching {
        DataInputStream(file.inputStream().buffered(256)).use { it.header().key }
            .takeIf { file.name == fileName(it) }
    }.getOrNull()

    private fun readFile(f: File, expected: Key?): MasterDark? = runCatching {
        DataInputStream(f.inputStream().buffered()).use { io ->
            val (key, count, created) = io.header()
            if (expected != null && !key.matches(expected)) return null
            val data = ByteArray(key.planeBytes)
            io.readFully(data)
            MasterDark(key.width, key.height, key.exposureMs, key.gain, key.bin, count, data, created,
                key.wideBits, key.darkSource, key.profile)
        }
    }.getOrNull()

    fun delete(dir: File, dark: MasterDark): Boolean =
        runCatching { File(File(dir, DARK_DIR), fileName(dark.key)).delete() }.getOrDefault(false)
}

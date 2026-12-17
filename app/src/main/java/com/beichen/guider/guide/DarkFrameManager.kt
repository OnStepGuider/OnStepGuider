package com.beichen.guider.guide

import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Arrays
import kotlin.math.max
import kotlin.math.min

/**
 * 暗场（Dark Frame）管理 —— 逻辑对齐 PHD2 的 Dark Library：
 *
 * 1. 暗场必须在「镜头盖遮光」下拍摄，且与导星帧使用相同的曝光时长、增益、bin、分辨率；
 * 2. 采集 N 帧后按像素做中值合成（median combine）得到 master dark：
 *    中值比均值更能剔除单帧的宇宙射线/热像素尖峰，这是 PHD2 的作法；
 * 3. 导星时从每一帧逐像素减去 master dark，结果 clamp 到 [0,255]，
 *    消掉热噪声/暗电流，提升 SNR；
 * 4. 暗场按「尺寸 + 曝光ms + 增益 + bin」匹配，参数不一致时拒绝应用（PHD2 同样按这套 key 归档）。
 *
 * 这里只处理 8 位灰度帧（FrameHub 的 data），和导星检星用的是同一份数据，减完直接进检星，
 * 所以显示画面与导星计算一致，不会出现「看到的和算的不是一帧」。
 */
object DarkFrameManager {

    /** 暗场库元数据 + 像素数据 */
    data class MasterDark(
        val width: Int,
        val height: Int,
        val exposureMs: Int,
        val gain: Int,
        val bin: Int,
        val frameCount: Int,
        val data: ByteArray,
        val createdAt: Long,
    ) {
        /** 是否与当前导星参数匹配（PHD2：曝光/gain/bin/尺寸都必须一致） */
        fun matches(w: Int, h: Int, expMs: Int, g: Int, binValue: Int): Boolean =
            width == w && height == h &&
                kotlin.math.abs(exposureMs - expMs) <= 1 &&   // 允许 1ms 舍入误差
                gain == g && bin == binValue
    }

    /** 进程内当前 master dark（从文件加载或刚合成） */
    @Volatile
    private var currentDark: MasterDark? = null

    /** 是否启用暗场减法（用户开关） */
    @Volatile
    var enabled: Boolean = false

    private const val DARK_DIR = "dark_library"
    private const val MAGIC = 0x4441524B // 'DARK'

    fun current(): MasterDark? = currentDark

    fun setCurrent(dark: MasterDark?, applyEnabled: Boolean = true) {
        currentDark = dark
        enabled = dark != null && applyEnabled
    }

    fun clearCurrent() {
        currentDark = null
        enabled = false
    }

    /**
     * 逐像素中值合成。
     *
     * 关键：UVC（AUSBC）给的原始帧是 NV21，字节数 = width*height*3/2，
     * 其中前 width*height 字节是亮度(Y)平面，正是检星器实际使用的部分。
     * 旧实现用 `it.size == width*height` 过滤，把 NV21 帧全判为无效 →
     * "无有效暗场帧" → 合成失败。这里放宽为 `size >= width*height`，
     * 只取前 width*height 字节的亮度平面做中值合成，兼容纯灰度帧与 NV21 帧。
     */
    fun medianCombine(frames: List<ByteArray>, width: Int, height: Int): ByteArray {
        val plane = width * height
        require(plane > 0) { "无效暗场尺寸" }
        val valid = frames.filter { it.size >= plane }
        require(valid.isNotEmpty()) { "无有效暗场帧" }
        if (valid.size == 1) return valid[0].copyOf(plane)
        val out = ByteArray(plane)
        val buf = IntArray(valid.size)
        val odd = valid.size % 2 == 1
        val mid = valid.size / 2
        for (i in 0 until plane) {
            for (j in valid.indices) buf[j] = valid[j][i].toInt() and 0xFF
            Arrays.sort(buf, 0, valid.size)
            out[i] = (if (odd) buf[mid] else ((buf[mid - 1] + buf[mid]) / 2)).toByte()
        }
        return out
    }

    /** 合成并安装 master dark，同时落盘。 */
    fun buildAndInstall(
        frames: List<ByteArray>,
        width: Int,
        height: Int,
        exposureMs: Int,
        gain: Int,
        binValue: Int,
        dir: File,
    ): MasterDark? {
        if (width <= 0 || height <= 0) return null
        val master = runCatching { medianCombine(frames, width, height) }.getOrNull() ?: return null
        val md = MasterDark(
            width = width, height = height, exposureMs = exposureMs, gain = gain,
            bin = binValue, frameCount = frames.size, data = master,
            createdAt = System.currentTimeMillis(),
        )
        runCatching { save(dir, md) }
        setCurrent(md, applyEnabled = true)
        return md
    }

    /** 从帧里减去 master dark（返回新数组，不修改入参） */
    fun subtract(frame: ByteArray, dark: ByteArray): ByteArray {
        val n = min(frame.size, dark.size)
        val out = ByteArray(frame.size)
        for (i in frame.indices) {
            out[i] = if (i < n) {
                val v = (frame[i].toInt() and 0xFF) - (dark[i].toInt() and 0xFF)
                max(0, min(255, v)).toByte()
            } else frame[i]
        }
        return out
    }

    /** 用当前 master dark 处理一帧；参数不匹配或未启用则原样返回。 */
    fun apply(frame: ByteArray, width: Int, height: Int, exposureMs: Int, gain: Int, bin: Int): ByteArray {
        val d = currentDark ?: return frame
        if (!enabled || !d.matches(width, height, exposureMs, gain, bin)) return frame
        // 亮度平面 = width*height。frame 可能是 NV21(×1.5) 或纯灰度(×1)，
        // 只要亮度平面够长就能减；subtract 内部按 min 长度处理，色度平面原样保留。
        val plane = width * height
        if (frame.size < plane || d.data.size < plane) return frame
        return subtract(frame, d.data)
    }

    // ---------------- 持久化 -------------------------------------------------------

    private fun libraryDir(dir: File): File {
        val d = File(dir, DARK_DIR)
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun fileName(m: MasterDark): String =
        "dark_%dx%d_%dms_g%d_b%d.bin".format(m.width, m.height, m.exposureMs, m.gain, m.bin)

    fun save(dir: File, dark: MasterDark): Boolean = runCatching {
        val f = File(libraryDir(dir), fileName(dark))
        DataOutputStream(f.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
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
        true
    }.getOrDefault(false)

    fun load(dir: File, width: Int, height: Int, exposureMs: Int, gain: Int, bin: Int): MasterDark? {
        val probe = MasterDark(width, height, exposureMs, gain, bin, 0, ByteArray(0), 0)
        val f = File(libraryDir(dir), fileName(probe))
        if (!f.exists()) return null
        return readFile(f)
    }

    /** 列出暗场库里的所有文件（供 UI 展示/清理） */
    fun listLibrary(dir: File): List<MasterDark> {
        val d = File(dir, DARK_DIR)
        if (!d.exists()) return emptyList()
        return d.listFiles { f -> f.name.startsWith("dark_") && f.name.endsWith(".bin") }
            .orEmpty().mapNotNull { f -> runCatching { readFile(f) }.getOrNull() }
    }

    private fun readFile(f: File): MasterDark? = runCatching {
        DataInputStream(f.inputStream().buffered()).use { io ->
            if (io.readInt() != MAGIC) return null
            val w = io.readInt(); val h = io.readInt()
            val exp = io.readInt(); val g = io.readInt(); val b = io.readInt()
            val cnt = io.readInt(); val created = io.readLong(); val size = io.readInt()
            val data = ByteArray(size); io.readFully(data)
            MasterDark(w, h, exp, g, b, cnt, data, created)
        }
    }.getOrNull()

    fun delete(dir: File, dark: MasterDark): Boolean =
        runCatching { File(libraryDir(dir), fileName(dark)).delete() }.getOrDefault(false)
}

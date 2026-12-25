package com.beichen.guider.guide

import com.beichen.guider.camera.FrameHub
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 原始暗场按帧暂存于应用缓存，按块读回做中值合成。
 * 即使拍 60 张高位帧，合成缓冲也只占约 4 MiB，另加一张主暗场。
 * 所有读写、合成都在 IO 调度器执行。
 */
internal class DarkFrameStack(cacheDir: File, val key: DarkFrameManager.Key) : Closeable {
    private val blockSize = minOf(key.planeBytes, 64 * 1024)
    private val scratch = File.createTempFile("guide-dark-", ".raw", cacheDir)
    private val file = RandomAccessFile(scratch, "rw")
    private val block = ByteArray(blockSize)
    private val shorts = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    var count = 0
        private set

    fun add(frame: FrameHub.Frame) {
        require(frame.width == key.width && frame.height == key.height &&
            frame.wideBits == key.wideBits && frame.darkSource == key.darkSource) { "暗场采集期间相机或格式变化" }
        val pixels = key.width * key.height
        if (key.wideBits == 0) {
            require(frame.wide == null && frame.data.size >= pixels) { "无效的 8 位暗场帧" }
            file.write(frame.data, 0, pixels)
        } else {
            val raw = frame.wide
            require(key.wideBits in 8..16 && raw != null && raw.size >= pixels) { "缺少完整的高位暗场帧" }
            var i = 0
            while (i < pixels) {
                val n = minOf(pixels - i, shorts.capacity())
                shorts.clear()
                shorts.put(raw, i, n)
                file.write(block, 0, n * 2)
                i += n
            }
        }
        count++
    }

    suspend fun combine(): DarkFrameManager.MasterDark {
        require(count > 0) { "无有效暗场帧" }
        val context = currentCoroutineContext()
        val buffers = List(count) { ByteArray(blockSize) }
        val master = ByteArray(key.planeBytes)
        for (offset in master.indices step blockSize) {
            context.ensureActive()
            val bytes = minOf(blockSize, master.size - offset)
            for (j in buffers.indices) {
                file.seek(j.toLong() * master.size + offset)
                file.readFully(buffers[j], 0, bytes)
            }
            DarkFrameManager.combineBlock(buffers, key.stride, bytes, master, offset)
        }
        return DarkFrameManager.MasterDark(key.width, key.height, key.exposureMs, key.gain, key.bin,
            count, master, System.currentTimeMillis(), key.wideBits, key.darkSource, key.profile)
    }

    override fun close() {
        try {
            file.close()
        } finally {
            scratch.delete()
        }
    }
}

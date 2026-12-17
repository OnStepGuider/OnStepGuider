package com.beichen.guider.guide

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DarkFrameManagerTest {

    /** 3 帧同一像素 [10, 20, 30] → 中值 20；尖峰 [10, 250, 30] 仍取中值 30（抗宇宙射线） */
    @Test
    fun medianCombinePicksMiddleAndRejectsOutlier() {
        val w = 2; val h = 1
        val f1 = byteArrayOf(10, 100.toByte())
        val f2 = byteArrayOf(20, 250.toByte()) // 尖峰
        val f3 = byteArrayOf(30, 110.toByte())
        val out = DarkFrameManager.medianCombine(listOf(f1, f2, f3), w, h)
        assertEquals(20, out[0].toInt() and 0xFF)
        assertEquals(110, out[1].toInt() and 0xFF) // 250 被中值剔除
    }

    /** 偶数帧取中间两值平均 */
    @Test
    fun medianCombineEvenFramesAveragesMiddle() {
        val out = DarkFrameManager.medianCombine(
            listOf(byteArrayOf(10), byteArrayOf(20), byteArrayOf(30), byteArrayOf(40)), 1, 1
        )
        assertEquals(25, out[0].toInt() and 0xFF)
    }

    /** 尺寸不一致的帧被丢弃 */
    @Test
    fun medianCombineIgnoresWrongSizedFrames() {
        val out = DarkFrameManager.medianCombine(
            listOf(byteArrayOf(1, 2, 3), byteArrayOf(9), byteArrayOf(3, 4, 5)), 3, 1
        )
        // 只有第 1、3 帧有效 → 中值 [2,3,4]
        assertEquals(2, out[0].toInt() and 0xFF)
        assertEquals(3, out[1].toInt() and 0xFF)
        assertEquals(4, out[2].toInt() and 0xFF)
    }

    /** 减法 clamp 到 [0,255] */
    @Test
    fun subtractClampsToByteRange() {
        val dark = byteArrayOf(30, 100, 5)
        val out = DarkFrameManager.subtract(byteArrayOf(100, 80, 3), dark)
        assertEquals(70, out[0].toInt() and 0xFF)
        assertEquals(0, out[1].toInt() and 0xFF)  // 80-100 → 0
        assertEquals(0, out[2].toInt() and 0xFF)  // 3-5 → 0
    }

    /** 参数匹配：曝光允许 1ms 误差，gain/bin/尺寸必须一致 */
    @Test
    fun masterDarkMatchesOnlyWithSameParams() {
        val md = DarkFrameManager.MasterDark(640, 480, 1000, 50, 1, 10, ByteArray(640 * 480), 0L)
        assertTrue(md.matches(640, 480, 1001, 50, 1))
        assertFalse(md.matches(320, 240, 1000, 50, 1))
        assertFalse(md.matches(640, 480, 2000, 50, 1))
        assertFalse(md.matches(640, 480, 1000, 100, 1))
        assertFalse(md.matches(640, 480, 1000, 50, 2))
    }

    /** 未启用 / 参数不匹配时 apply 原样返回 */
    @Test
    fun applyNoopWhenDisabledOrMismatched() {
        val md = DarkFrameManager.MasterDark(2, 1, 1000, 50, 1, 5, byteArrayOf(10, 10), 0L)
        val frame = byteArrayOf(50, 60)

        DarkFrameManager.setCurrent(md, applyEnabled = false)
        assertArrayEquals(frame, DarkFrameManager.apply(frame, 2, 1, 1000, 50, 1))

        DarkFrameManager.setCurrent(md, applyEnabled = true)
        assertArrayEquals(frame, DarkFrameManager.apply(frame, 2, 1, 2000, 50, 1)) // 曝光不符

        val applied = DarkFrameManager.apply(frame, 2, 1, 1000, 50, 1)
        assertEquals(40, applied[0].toInt() and 0xFF)
        assertEquals(50, applied[1].toInt() and 0xFF)
        DarkFrameManager.clearCurrent()
    }

    /** UVC 的 NV21 帧（w*h*1.5）应能被合成：只取前 w*h 亮度平面，不再误判为无效帧 */
    @Test
    fun medianCombineAcceptsNv21Frames() {
        // 2×1 图：亮度平面 2 字节，NV21 帧额外带 3 字节色度 = 5 字节
        val nv21a = byteArrayOf(10, 20, 99, 99, 99)
        val nv21b = byteArrayOf(30, 40, 88, 88, 88)
        val nv21c = byteArrayOf(50, 60, 77, 77, 77)
        val out = DarkFrameManager.medianCombine(listOf(nv21a, nv21b, nv21c), 2, 1)
        assertEquals(2, out.size) // 只输出亮度平面
        assertEquals(30, out[0].toInt() and 0xFF)
        assertEquals(40, out[1].toInt() and 0xFF)
    }

    /** NV21 导星帧减灰度暗场：只减前 w*h 亮度平面，色度平面原样保留 */
    @Test
    fun applyNv21FrameSubtractsLumaOnly() {
        val md = DarkFrameManager.MasterDark(2, 1, 1000, 50, 1, 5, byteArrayOf(10, 10), 0L)
        DarkFrameManager.setCurrent(md, applyEnabled = true)
        // 亮度 [50,60]，色度 [111,111,111]
        val nv21 = byteArrayOf(50, 60, 111, 111, 111)
        val applied = DarkFrameManager.apply(nv21, 2, 1, 1000, 50, 1)
        assertEquals(40, applied[0].toInt() and 0xFF)
        assertEquals(50, applied[1].toInt() and 0xFF)
        assertEquals(111, applied[2].toInt() and 0xFF) // 色度未动
        assertEquals(applied.size, nv21.size)
        DarkFrameManager.clearCurrent()
    }

    /** 持久化往返：保存后加载回来数据一致 */
    @Test
    fun saveAndLoadRoundTrip() {
        val dir = File(System.getProperty("java.io.tmpdir"), "dark_test_" + System.nanoTime())
        dir.mkdirs()
        val data = ByteArray(9) { (it * 10).toByte() }
        val md = DarkFrameManager.MasterDark(3, 3, 2000, 77, 2, 12, data, 12345L)
        assertTrue(DarkFrameManager.save(dir, md))
        val loaded = DarkFrameManager.load(dir, 3, 3, 2000, 77, 2)
        assertNotNull(loaded)
        assertEquals(12, loaded!!.frameCount)
        assertEquals(77, loaded.gain)
        assertArrayEquals(data, loaded.data)
        // 清理
        DarkFrameManager.delete(dir, md)
        dir.deleteRecursively()
    }
}

package com.beichen.guider.sky

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 手机姿态 → 地平坐标的推导校验。
 *
 * 用「手算能得出答案的 R 矩阵」反推，确认没把 Android 的约定搞反：
 *   R 行主序 9 个数、world = R * device、世界轴 x=东 y=北 z=天顶、
 *   设备 +Z 轴指向屏幕外、后置摄像头朝 −Z。
 * 矩阵按「行」写，每行是某个世界轴上的三个分量（device x, y, z）。
 */
class SkyCameraDirectionTest {

    @Test
    fun 手机竖直朝北_相机水平指正北() {
        // device x→东, y→天顶, z→南（屏幕朝自己、人朝北）
        val r = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f
        )
        val (alt, az) = SkyMath.cameraAltAz(r)
        assertEquals(0.0, alt, 0.001)
        assertEquals(0.0, az, 0.001)
    }

    @Test
    fun 手机平放屏幕朝上_相机朝地心() {
        // device z→天顶，摄像头朝下
        val r = floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f
        )
        val (alt, _) = SkyMath.cameraAltAz(r)
        assertEquals(-90.0, alt, 0.001)
    }

    @Test
    fun 后仰45度_高度45度() {
        val c = 0.7071068f
        val r = floatArrayOf(
            1f, 0f, 0f,
            0f, c, -c,
            0f, c, -c
        )
        val (alt, az) = SkyMath.cameraAltAz(r)
        assertEquals(45.0, alt, 0.01)
        assertEquals(0.0, az, 0.01)
    }

    @Test
    fun 人朝正东_方位90度() {
        // device x→南, y→天顶, z→西
        val r = floatArrayOf(
            0f, 0f, -1f,
            -1f, 0f, 0f,
            0f, 1f, 0f
        )
        val (alt, az) = SkyMath.cameraAltAz(r)
        assertEquals(0.0, alt, 0.001)
        assertEquals(90.0, az, 0.001)
    }

    @Test
    fun 磁偏角按真北修正() {
        val r = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f
        )
        // 华东磁偏角约 −5.6°：真方位 = 磁方位 − 5.6°
        val (_, az) = SkyMath.cameraAltAz(r, -5.6)
        assertEquals(354.4, az, 0.01)
    }
}

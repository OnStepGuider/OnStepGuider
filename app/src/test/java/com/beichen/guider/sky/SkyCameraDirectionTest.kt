package com.beichen.guider.sky

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    @Test
    fun 横竖屏四种屏幕方向下朝正北举起手机_右东上天顶前正北永不反转() {
        // 1) ROTATION_0 (竖屏)：devX=东, devY=天顶, devZ=南
        val r0 = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f,
        )
        // 2) ROTATION_90 (左横屏/逆时针90°)：听筒devY朝西, 侧键devX朝天顶, devZ朝南
        val r90 = floatArrayOf(
            0f, -1f, 0f,
            0f, 0f, -1f,
            1f, 0f, 0f,
        )
        // 3) ROTATION_270 (右横屏/顺时针90°)：听筒devY朝东, 侧键devX朝地心, devZ朝南
        val r270 = floatArrayOf(
            0f, 1f, 0f,
            0f, 0f, -1f,
            -1f, 0f, 0f,
        )
        // 4) ROTATION_180 (倒竖屏)：devX=西, devY=地心, devZ=南
        val r180 = floatArrayOf(
            -1f, 0f, 0f,
            0f, 0f, -1f,
            0f, -1f, 0f,
        )

        val cases = listOf(
            Surface.ROTATION_0 to r0,
            Surface.ROTATION_90 to r90,
            Surface.ROTATION_270 to r270,
            Surface.ROTATION_180 to r180,
        )
        for ((rot, mat) in cases) {
            val b = SkyMath.cameraBasisFromRotationMatrix(mat, rot, declinationDeg = 0.0)
            // 屏幕右 = 东 (1,0,0), 屏幕上 = 天顶 (0,0,1), 相机前 = 北 (0,1,0)
            assertEquals("rot=$rot right.x", 1.0, b.right.x, 1e-5)
            assertEquals("rot=$rot right.y", 0.0, b.right.y, 1e-5)
            assertEquals("rot=$rot right.z", 0.0, b.right.z, 1e-5)
            assertEquals("rot=$rot up.x", 0.0, b.up.x, 1e-5)
            assertEquals("rot=$rot up.y", 0.0, b.up.y, 1e-5)
            assertEquals("rot=$rot up.z", 1.0, b.up.z, 1e-5)
            assertEquals("rot=$rot fwd.x", 0.0, b.forward.x, 1e-5)
            assertEquals("rot=$rot fwd.y", 1.0, b.forward.y, 1e-5)
            assertEquals("rot=$rot fwd.z", 0.0, b.forward.z, 1e-5)

            // 东北偏上的一颗星 (alt=20°, az=25°) 在所有屏幕方向下都必须落在屏幕右上方 (px>0, py>0)
            val p = SkyMath.project3D(20.0, 25.0, b)
            assertNotNull("rot=$rot star projected", p)
            assertTrue("rot=$rot px>0 (东在右)", p!!.first > 0.1)
            assertTrue("rot=$rot py>0 (天顶在上)", p.second > 0.1)
        }
    }

    @Test
    fun 天顶穿越与四元数SLERP无万向锁无NaN() {
        val b1 = SkyMath.CameraBasis.fromAltAzRoll(85.0, 0.0, 0.0)
        // 越过天顶继续后仰（相当于从北仰 85° 过天顶到南仰 85°，保持屏幕上方指向南方）
        val b2 = SkyMath.CameraBasis.fromAltAzRoll(85.0, 180.0, 180.0)
        val q1 = SkyMath.Quat.fromCameraBasis(b1)
        val q2 = SkyMath.Quat.fromCameraBasis(b2)

        // 中点恰好穿过正天顶 (alt=90°)，夹角仅 10°，绝不能甩 180° 大弧
        assertEquals(10.0, q1.angleDegTo(q2), 0.1)
        val qMid = q1.slerp(q2, 0.5)
        val bMid = qMid.toCameraBasis()
        val (altMid, azMid, _) = bMid.toAltAzRoll()
        assertEquals(90.0, altMid, 0.05)
        assertTrue(azMid.isFinite())
    }

    @Test
    fun 三维投影在零滚转时与经典球极投影完全等价且四元数往返精确() {
        val basis = SkyMath.CameraBasis.fromAltAzRoll(38.5, 215.0, 0.0)
        val pClassic = SkyMath.project(52.0, 240.0, 38.5, 215.0)!!
        val p3d = SkyMath.project3D(52.0, 240.0, basis)!!
        assertEquals(pClassic.first, p3d.first, 1e-9)
        assertEquals(pClassic.second, p3d.second, 1e-9)

        // 任意带滚转的相机基 → 四元数 → 还原相机基，误差 < 1e-6
        val tilted = SkyMath.CameraBasis.fromAltAzRoll(48.0, 132.0, -63.0)
        val roundTrip = SkyMath.Quat.fromCameraBasis(tilted).toCameraBasis()
        assertEquals(tilted.right.x, roundTrip.right.x, 1e-6)
        assertEquals(tilted.right.y, roundTrip.right.y, 1e-6)
        assertEquals(tilted.right.z, roundTrip.right.z, 1e-6)
        assertEquals(tilted.up.x, roundTrip.up.x, 1e-6)
        assertEquals(tilted.up.y, roundTrip.up.y, 1e-6)
        assertEquals(tilted.up.z, roundTrip.up.z, 1e-6)
        assertEquals(tilted.forward.x, roundTrip.forward.x, 1e-6)
        assertEquals(tilted.forward.y, roundTrip.forward.y, 1e-6)
        assertEquals(tilted.forward.z, roundTrip.forward.z, 1e-6)
    }
}

package com.beichen.guider.onstep

import org.junit.Assert.assertEquals
import org.junit.Test

/** 回归：手动坐标 GOTO 发给固件的格式必须严格符合 LX200。 */
class MountCmdFormatTest {

    @Test
    fun azimuthHasNoSignAndIsThreeDigits() {
        assertEquals("090*00", MountCmd.azString(90.0))
        assertEquals("000*00", MountCmd.azString(0.0))
        assertEquals("000*00", MountCmd.azString(359.999)) // 进位到 360° 后环绕回 0°
        // 负角与超过 360 都要环绕到 0~360，不能带 '+' / '-' 号
        assertEquals("270*00", MountCmd.azString(-90.0))
        assertEquals("010*30", MountCmd.azString(370.5))
        assertEquals(":Sz123*30", MountCmd.setTargetAz(123.5))
    }

    @Test
    fun equatorialStringsStayStandard() {
        assertEquals("12:30:00", MountCmd.raString(12.5))
        assertEquals("+30*30:00", MountCmd.decString(30.5))
        assertEquals("-30*30:00", MountCmd.decString(-30.5))
    }
}

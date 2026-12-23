package com.beichen.guider.onstep

import com.beichen.guider.ui.LimitAlarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按用户实际固件 OnStepXMAXESP4 校准的 :GU / :MS 状态解析回归测试。
 *
 * 依据：
 *  - Status.command.cpp:37-90 —— :GU 末尾依次是脉冲导星档、导星档、'0'+errorCode
 *  - Limits.cpp:250-275 —— GeneralErrors 枚举
 *  - Goto.command.cpp:328-348 —— :MS 返回 0..9
 */
class StatusLimitCodeTest {

    private fun statusWithErrorCode(code: Int): String {
        // 模拟 OnStep 的 '0' + errorCode；>=10 会变成 ':',';','<','=','>','?' 等非数字字符
        val c = ('0'.code + code).toChar()
        return "npE55${c}" // 未跟踪/无 Goto/未停泊，末尾三位：脉冲档、导星档、错误码
    }

    @Test
    fun guErrorCodeFollowsFirmwareEnum() {
        assertEquals(0, OnStepCmd.parseStatus(statusWithErrorCode(0)).errorCode)
        assertEquals(LimitAlarm.ERR_MOTOR_FAULT, OnStepCmd.parseStatus(statusWithErrorCode(1)).errorCode)
        assertEquals(LimitAlarm.ERR_ALT_MIN, OnStepCmd.parseStatus(statusWithErrorCode(2)).errorCode)
        assertEquals(LimitAlarm.ERR_LIMIT_SENSE, OnStepCmd.parseStatus(statusWithErrorCode(3)).errorCode)
        assertEquals(LimitAlarm.ERR_UNDER_POLE, OnStepCmd.parseStatus(statusWithErrorCode(6)).errorCode)
        assertEquals(LimitAlarm.ERR_ALT_MAX, OnStepCmd.parseStatus(statusWithErrorCode(12)).errorCode)
    }

    @Test
    fun guErrorCodesTenToFifteenAreEncodedAsPunctuation() {
        // 固件写 '0'+15 = '?'，旧实现 digitToInt() 会直接崩溃
        assertEquals(10, OnStepCmd.parseStatus(statusWithErrorCode(10)).errorCode)
        assertEquals(15, OnStepCmd.parseStatus(statusWithErrorCode(15)).errorCode)
    }

    @Test
    fun malformedStatusNeverThrows() {
        val st = OnStepCmd.parseStatus("npP")
        assertNull(st.errorCode)
        assertNull(st.pulseRateSelect)
        assertFalse(st.tracking)
    }

    @Test
    fun onlyMotionAndLimitErrorsLockTheScreen() {
        assertTrue(LimitAlarm.isLockCode(LimitAlarm.ERR_LIMIT_SENSE))
        assertTrue(LimitAlarm.isLockCode(LimitAlarm.ERR_MERIDIAN))
        assertTrue(LimitAlarm.isLockCode(LimitAlarm.ERR_MOTOR_FAULT))
        // 高度角软限位（最低 -10° / 最高 80°）属于目标不可达，不强制锁屏
        assertFalse(LimitAlarm.isLockCode(LimitAlarm.ERR_ALT_MAX))
        assertFalse(LimitAlarm.isLockCode(LimitAlarm.ERR_ALT_MIN))
        assertTrue(LimitAlarm.isAltLimitCode(LimitAlarm.ERR_ALT_MAX))
        assertTrue(LimitAlarm.isAltLimitCode(LimitAlarm.ERR_ALT_MIN))
        assertFalse(LimitAlarm.isLockCode(LimitAlarm.ERR_NONE))
        assertFalse(LimitAlarm.isLockCode(8)) // 同步失败
        assertFalse(LimitAlarm.isLockCode(15)) // NV 初始化
        assertFalse(LimitAlarm.isLockCode(null))
        assertEquals("物理限位开关触发", LimitAlarm.describeCode(3))
    }

    @Test
    fun statusChipLabelMatchesUserFacingErrors() {
        assertEquals("无错误", LimitAlarm.statusLabel(0))
        assertEquals("无错误", LimitAlarm.statusLabel(null))
        assertEquals("低于地平线下", LimitAlarm.statusLabel(LimitAlarm.ERR_ALT_MIN))
        assertEquals("高于高度角", LimitAlarm.statusLabel(LimitAlarm.ERR_ALT_MAX))
        assertEquals("限制触发限位", LimitAlarm.statusLabel(LimitAlarm.ERR_LIMIT_SENSE))
        assertEquals("限制触发限位", LimitAlarm.statusLabel(LimitAlarm.ERR_MERIDIAN))
        assertEquals("电机故障", LimitAlarm.statusLabel(LimitAlarm.ERR_MOTOR_FAULT))
        assertEquals("同步失败", LimitAlarm.statusLabel(8))
    }

    @Test
    fun msCodesMatchGotoCommandFirmware() {
        assertEquals(MountCmd.GotoResult.STARTED, MountCmd.gotoResult("0"))
        assertEquals(MountCmd.GotoResult.BELOW_HORIZON, MountCmd.gotoResult("1"))
        assertEquals(MountCmd.GotoResult.OVERHEAD, MountCmd.gotoResult("2"))
        assertEquals(MountCmd.GotoResult.LIMIT_ERROR, MountCmd.gotoResult("6#"))
        assertEquals(MountCmd.GotoResult.HARDWARE_FAULT, MountCmd.gotoResult("7"))
        assertTrue(MountCmd.gotoResult("6")!!.isLimit)
        assertFalse(MountCmd.gotoResult("3")!!.isLimit) // 待机不是限位
    }
}

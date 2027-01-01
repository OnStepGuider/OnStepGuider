package com.beichen.guider.observing

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import com.beichen.guider.guide.GuideDiagnostics
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 一个进程只注册一次，所有相机和星图共用系统状态。不保留 Activity，也不定时唤醒手机。 */
internal object PhoneThermals {
    private val budget = MutableStateFlow(ThermalBudget())
    val changes = budget.asStateFlow()
    val current get() = budget.value

    fun start(context: Context) {
        setMode(Prefs(context).observing.thermal)
        if (Build.VERSION.SDK_INT < 29) return
        val power = context.getSystemService(PowerManager::class.java) ?: return
        runCatching { monitorStatus(power) }
        if (Build.VERSION.SDK_INT >= 36) runCatching { monitorHeadroom(power) }
    }

    fun setMode(mode: ThermalMode) {
        if (current.mode == mode) return
        budget.update { it.copy(mode = mode) }
        logCurrent()
    }

    @RequiresApi(29)
    private fun monitorStatus(power: PowerManager) {
        fun update(status: Int) {
            val next = status.takeIf { it in 0..6 }
            if (current.status == next) return
            budget.update { it.copy(status = next) }
            logCurrent()
        }
        update(power.currentThermalStatus)
        power.addThermalStatusListener { update(it) }
    }

    @RequiresApi(36)
    private fun monitorHeadroom(power: PowerManager) {
        fun update(value: Float) {
            val before = current.headroom
            val next = value.takeIf { it.isFinite() && it >= 0f }
            budget.update { it.copy(headroom = next) }
            // 只记录跨 10% 档位的变化，避免微小波动挤掉导星日志。
            if (before?.let { (it * 10).toInt() } != next?.let { (it * 10).toInt() }) logCurrent()
        }
        update(power.getThermalHeadroom(0))
        power.addThermalHeadroomListener { headroom, _, _, _ -> update(headroom) }
    }

    fun logCurrent() {
        val value = current
        GuideDiagnostics.emit("thermal") {
            "level=${value.status ?: -1}\theadroom=${value.headroom ?: -1f}" +
                "\tmode=${value.mode}\tskyFps=${value.skyFps}\tpreviewGapMs=${value.previewGapMs}\tdeferAnalysis=${value.severe}"
        }
    }
}

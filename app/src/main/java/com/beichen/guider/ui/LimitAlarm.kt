package com.beichen.guider.ui

import android.content.Context
import android.content.Intent
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.onstep.MountCmd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 全局赤道仪限位告警。
 *
 * 两个触发源：
 *  1. Goto 命令 :MS/:MA 返回码（Goto.command.cpp:328-348：1=低于地平 2=超过天顶 6=超出限位）→ [trigger]；
 *  2. 后台低频轮询 :GU 状态串末尾的通用错误码 → [trigger]。
 *
 * 错误码已按用户实际固件 OnStepXMAXESP4 校准：
 *  Limits.cpp:250-275 的 GeneralErrors 枚举：
 *   0=无 1=电机故障 2=低于地平 3=物理限位开关 4=赤纬软限位
 *   5=方位软限位 6=极轴下侧限位 7=子午线限位 8=同步失败 9=停泊失败
 *   10=Goto 同步失败 11=未指定 12=超过天顶 13=天气 14=站点 15=NV
 *  其中 1/3/4/5/6/7 属于需要锁屏的危险类错误。
 *  2=低于地平 / 12=超过天顶 是「高度角软限位」：GOTO 目标超出高度角范围时固件只是拒绝，
 *  赤道仪并未运动、不会撞坏机械，按用户要求降级为普通提示，不再强制拉起全屏锁屏页。
 *  该固件的限位开关锁定逻辑位于 Limits.h:72-97（LIMIT_MANUAL_HOME_ESCAPE）。
 *
 * 触发后拉起全屏锁定页 [LimitLockoutActivity]（不可返回、长按 5 秒确认才解除）。
 */
object LimitAlarm {

    const val EXTRA_REASON = "limit_reason"

    // 与 OnStepXMAXESP4/src/telescope/mount/limits/Limits.cpp 的 GeneralErrors 一致
    const val ERR_NONE = 0
    const val ERR_MOTOR_FAULT = 1
    const val ERR_ALT_MIN = 2
    const val ERR_LIMIT_SENSE = 3
    const val ERR_DEC_LIMIT = 4
    const val ERR_AZM_LIMIT = 5
    const val ERR_UNDER_POLE = 6
    const val ERR_MERIDIAN = 7
    const val ERR_ALT_MAX = 12

    /**
     * 需要拉起全屏锁定的「危险」错误码。
     * 高度角软限位（ERR_ALT_MIN=低于地平 / ERR_ALT_MAX=超过天顶）不在其中：
     * 用户配置的如「最高 80°、最低 −10°」属于 GOTO 目标可行性限制，
     * 固件会直接拒绝该目标而不运动，不存在撞机风险，故只提示、不锁屏。
     */
    private val LOCK_CODES = setOf(
        ERR_MOTOR_FAULT, ERR_LIMIT_SENSE, ERR_DEC_LIMIT,
        ERR_AZM_LIMIT, ERR_UNDER_POLE, ERR_MERIDIAN,
    )

    /** 高度角软限位码：降级为普通提示，不锁屏 */
    val ALT_LIMIT_CODES = setOf(ERR_ALT_MIN, ERR_ALT_MAX)

    fun isAltLimitCode(code: Int?): Boolean = code != null && code in ALT_LIMIT_CODES

    /** 是否需要拉起全局锁定（其余错误码只记录，不锁屏） */
    fun isLockCode(code: Int?): Boolean = code != null && code in LOCK_CODES

    /**
     * 顶部状态胶囊用的简短错误文字。
     * 无错误（0/null）显示「无错误」；高度角软限位与各类限位按用户口径显示对应原因。
     */
    fun statusLabel(code: Int?): String = when (code ?: ERR_NONE) {
        ERR_NONE -> "无错误"
        ERR_ALT_MIN -> "低于地平线下"
        ERR_ALT_MAX -> "高于高度角"
        ERR_LIMIT_SENSE, ERR_DEC_LIMIT, ERR_AZM_LIMIT, ERR_UNDER_POLE, ERR_MERIDIAN -> "限制触发限位"
        else -> describeCode(code!!)
    }

    fun describeCode(code: Int): String = when (code) {
        ERR_MOTOR_FAULT -> "电机故障"
        ERR_ALT_MIN -> "低于地平限位"
        ERR_LIMIT_SENSE -> "物理限位开关触发"
        ERR_DEC_LIMIT -> "赤纬软限位"
        ERR_AZM_LIMIT -> "方位软限位"
        ERR_UNDER_POLE -> "极轴下侧限位"
        ERR_MERIDIAN -> "子午线限位"
        ERR_ALT_MAX -> "超过天顶限位"
        8 -> "同步失败"
        9 -> "停泊失败"
        10 -> "Goto 同步失败"
        11 -> "未指定错误"
        13 -> "天气初始化失败"
        14 -> "站点初始化失败"
        15 -> "NV 初始化失败"
        else -> "未知错误"
    }

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var showing = false

    @Volatile
    /** 总开关：关掉后不再弹全屏锁定（默认开） */
    var enabled: Boolean = true

    private var pollJob: Job? = null
    /** 连续命中次数：防止状态串偶发脏字符误锁屏 */
    private var consecutiveHits = 0

    fun init(context: Context) {
        appCtx = context.applicationContext
    }

    /** 启动后台限位轮询；重复调用安全。只在赤道仪已连接时真正发命令。 */
    fun startPolling(client: OnStepClient, scope: CoroutineScope) {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                try {
                    if (enabled && !showing && client.isReady() && !client.demoMode) {
                        val raw = client.quietCmd(OnStepCmd.STATUS, timeoutMs = 1500)
                        val err = OnStepCmd.parseStatus(raw).errorCode
                        if (isLockCode(err)) {
                            consecutiveHits++
                            // 连续 2 次（间隔 2 秒）都报限位才锁定，避免瞬时脏数据误触发
                            if (consecutiveHits >= 2) {
                                val reason = err?.let { "${describeCode(it)}（:GU 错误码 $it）" }
                                    ?: "赤道仪限位触发"
                                withContext(Dispatchers.Main) { trigger(reason) }
                                consecutiveHits = 0
                            }
                        } else {
                            consecutiveHits = 0
                        }
                    }
                } catch (_: Exception) {
                }
                delay(2000)
            }
        }
    }

    /** 触发全局锁定。可从任意线程调用。 */
    fun trigger(reason: String) {
        if (!enabled || showing) return
        val ctx = appCtx ?: return
        showing = true
        try {
            val intent = Intent(ctx, LimitLockoutActivity::class.java).apply {
                putExtra(EXTRA_REASON, reason)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(intent)
        } catch (e: Exception) {
            showing = false
        }
    }

    /** 长按确认后解除 */
    fun acknowledge() {
        showing = false
    }
}

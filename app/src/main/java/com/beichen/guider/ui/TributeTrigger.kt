package com.beichen.guider.ui

import kotlin.random.Random

/** 每个进程只在首次创建主界面时判断一次，恢复现场或设备直达不消耗保底。 */
internal class TributeTrigger(private val draw: () -> Int = { Random.nextInt(100) }) {
    private companion object {
        const val CHANCE_PERCENT = 5
        const val GUARANTEE_AFTER_MISSES = 20
    }

    private var firstLaunch = true

    /** null 表示不参与，0 表示播放，正数是需要跨启动保存的连续未命中次数。 */
    fun nextMissCount(eligible: Boolean, misses: Int): Int? {
        if (!firstLaunch) return null
        firstLaunch = false
        if (!eligible) return null
        if (misses >= GUARANTEE_AFTER_MISSES || draw() < CHANCE_PERCENT) return 0
        return misses.coerceAtLeast(0) + 1
    }
}

package com.beichen.guider.guide

/** 一行星点监测数据（PHD2「星点侦测」那张表里的每一行） */
data class StarRow(
    val index: Int,
    val primary: Boolean,
    val x: Double,
    val y: Double,
    val snr: Double,
    val hfd: Double,
    val mass: Double,
    val status: String,
)

/** 某一帧的星点监测快照 */
data class StarMonitor(
    val timeMs: Long,
    val frameSeq: Long,
    val detected: Int,
    val primarySnr: Double,
    val primaryHfd: Double,
    val primaryMass: Double,
    val starsUsed: Int,
    val starsTotal: Int,
    val secondariesLost: Int,
    val lost: Boolean,
    val refined: Boolean,
    val rows: List<StarRow>,
    /** 主星是否接近饱和（PHD2 状态栏会在 SNR 左边用红字标 Saturated） */
    val primarySaturated: Boolean = false,
    val primaryPeak: StarPeak? = null,
) {
    /** 「3/9」这样的用星数（PHD2 GetStarCount 的格式，guider_multistar.cpp:706-711） */
    val countText: String get() = "$starsUsed/$starsTotal"

    fun brief(): String = if (lost) {
        "星点丢失　检出 $detected 颗"
    } else {
        "主星 SNR %.1f  HFD %.1f  Mass %.0f　用星 %s".format(
            primarySnr, primaryHfd, primaryMass, countText
        )
    }
}

/** 星点历史（给 HFD / SNR 曲线用） */
data class StarPoint(
    val tMs: Long,
    val snr: Double,
    val hfd: Double,
    val mass: Double,
    val used: Int,
    val total: Int,
    val lost: Boolean,
)

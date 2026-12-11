package com.beichen.guider.sky

/**
 * 星图里的一个目标。
 *
 * 赤经 ra 按「度」存（0~360），赤纬 dec 按「度」存（−90~+90），
 * 与 OnStep 的 :GR/:GD 和 :Sr/:Sd 之间的换算都在 SkyMath 里做。
 */
data class SkyObj(
    val name: String,      // 显示名：M31 / NGC 7000 / Sirius
    val sub: String,       // 附注：星座中文名或类型
    val ra: Double,        // 赤经（度）
    val dec: Double,       // 赤纬（度）
    val mag: Double,       // 星等，数字越小越亮
    val isStar: Boolean,   // 恒星 / 深空天体
    val dangerous: Boolean = false,  // 太阳：可选中查看信息，但 GOTO 必须强警告（防烧相机）
    /** 搜索别名：太阳系天体用中文/英文/拼音，静态星表一般为空 */
    val aliases: List<String> = emptyList(),
)

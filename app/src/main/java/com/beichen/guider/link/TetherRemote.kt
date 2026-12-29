package com.beichen.guider.link

import com.beichen.guider.link.PtpCameraLink.Response

/** 相机按厂商协议完成测光参数、快门和照片绑定。一次会话只使用一种协议。 */
internal interface TetherRemote {
    val description: String
    val diagnostic: String
    val error: String
    val sequence: Long
    val previewSupported: Boolean
    val inBulb: Boolean
    val seconds: Double?
    val timedShutters: List<Double>
    val shutterRange: PtpCameraLink.ShutterRange
    val iso: Int?
    val isoAuto: Boolean
    val isoValues: List<Int>
    val battery: Int

    fun open(): String?
    fun refresh(): Boolean
    fun close()
    fun setIso(value: Int): Boolean
    fun setShutter(value: Double, bulb: Boolean): Boolean
    fun startView(): Response
    fun endView(): Response
    fun liveFrame(): Response

    /** jpeg 为 true 时请求本次曝光的 JPEG。存储卡策略由机身协议决定。 */
    fun capture(
        seconds: Double, bulb: Boolean, jpeg: Boolean,
        progress: (Double, Double) -> Unit, closing: () -> Unit, cancelled: () -> Boolean,
    ): Response
    fun jpeg(active: () -> Boolean): ByteArray?
    fun thumbnail(): ByteArray?
}

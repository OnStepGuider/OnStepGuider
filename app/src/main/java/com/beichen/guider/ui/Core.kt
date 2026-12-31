package com.beichen.guider.ui

import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import com.beichen.guider.guide.GuideEngine
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.link.OnStepLink
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 进程内共享的赤道仪会话：连接页建立链路，主页面拿同一个客户端发指令。
 */
object Core {
    val client = OnStepClient()
    var engine: GuideEngine? = null

    /** 天文相机控制器（MainActivity 创建时登记），三点对准页据此下发真实硬件曝光 */
    @Volatile
    var astroCam: com.beichen.guider.camera.astro.AstroCameraController? = null

    /** 每次 USB 连接对应一个新会话，断开后旧的采样任务不能读取新机身。 */
    internal val polarDslr = MutableStateFlow<PolarDslrSession?>(null)

    val frelitActive get() = polarDslr.value?.directRaw == true

    @Volatile
    var activeLinkName: String = ""

    fun connect(link: OnStepLink) {
        activeLinkName = link.displayName
        client.attach(link)
        client.recordMountUsage(link, Stage.OPEN)
        try {
            link.open()
        } catch (e: Exception) {
            client.recordMountUsage(link, Stage.FAILED)
            throw e
        }
    }

    fun disconnect() {
        client.detach()
        activeLinkName = ""
    }
}

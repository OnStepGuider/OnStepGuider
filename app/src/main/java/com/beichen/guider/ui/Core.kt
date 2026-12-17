package com.beichen.guider.ui

import com.beichen.guider.guide.GuideEngine
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.link.OnStepLink
import com.beichen.guider.link.PtpCameraLink

/**
 * 进程内共享的赤道仪会话：连接页建立链路，主页面拿同一个客户端发指令。
 */
object Core {
    val client = OnStepClient()
    var engine: GuideEngine? = null

    /** 天文相机控制器（MainActivity 创建时登记），三点对准页据此下发真实硬件曝光 */
    @Volatile
    var astroCam: com.beichen.guider.camera.astro.AstroCameraController? = null

    /** 主相机 PTP 链路（DslrControlFragment 建立连接时登记），三点极轴页据此调用主相机拍摄 */
    @Volatile
    var sharedPtp: PtpCameraLink? = null

    @Volatile
    var activeLinkName: String = ""

    fun connect(link: OnStepLink) {
        activeLinkName = link.displayName
        client.attach(link)
        link.open()
    }

    fun disconnect() {
        client.detach()
        activeLinkName = ""
    }
}

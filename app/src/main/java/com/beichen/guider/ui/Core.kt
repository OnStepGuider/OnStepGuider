package com.beichen.guider.ui

import com.beichen.guider.guide.GuideEngine
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.link.OnStepLink

/**
 * 进程内共享的赤道仪会话：连接页建立链路，主页面拿同一个客户端发指令。
 */
object Core {
    val client = OnStepClient()
    var engine: GuideEngine? = null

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

package com.beichen.guider.ui

import com.beichen.guider.guide.GuideState

/** 仅主线程使用。服务启动是异步的，旧请求的失败不能取消后来重开的导星任务。 */
internal class UsbGuideSession {
    enum class Source(val label: String) { UVC("UVC"), ASTRO("天文相机") }

    class Request(val source: Source, val onLost: () -> Unit) {
        val notificationKey = java.util.UUID.randomUUID().toString()
    }

    var current: Request? = null
        private set
    private var failed = false

    fun foreground() {
        failed = false
    }

    /** 锁屏时可以延续已有任务，不能新开服务或自动换相机。失败后等重新回到前台或重新起导。 */
    fun sync(
        source: Source?,
        state: GuideState,
        visible: Boolean,
        start: (Request) -> Boolean,
        stop: () -> Unit,
        unavailable: () -> Unit,
    ) {
        val needed = source.takeUnless { state == GuideState.IDLE || state == GuideState.ERROR }
        if (needed == null) failed = false
        if (current?.source == needed) return
        if (current != null) {
            current = null
            stop()
        }
        if (needed == null || !visible || failed) return
        lateinit var request: Request
        request = Request(needed) {
            if (current === request) {
                current = null
                failed = true
                unavailable()
            }
        }
        current = request
        if (!start(request)) request.onLost()
    }
}

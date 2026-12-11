package com.beichen.guider.link

/**
 * 赤道仪命令通道的抽象。上层只认「一串字节进、一串字节出」，
 * 具体是 WiFi 的 TCP、USB 串口，还是经典蓝牙 SPP / BLE 透传，由实现类决定。
 *
 * 协议本身是 OnStep 的 ASCII 命令集：命令以 '#' 结尾，应答也以 '#' 结尾
 * （见固件 src/libApp/commands/ProcessCmds.cpp:128-136 的收尾逻辑）。
 */
interface OnStepLink {

    /** 界面上显示的名字，例如 "WiFi 192.168.0.1:9999" */
    val displayName: String

    var callback: Callback?

    fun open()

    fun close()

    fun write(data: ByteArray)

    interface Callback {
        fun onData(data: ByteArray)
        fun onState(connected: Boolean, message: String?)
    }
}

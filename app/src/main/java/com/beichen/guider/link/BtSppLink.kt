package com.beichen.guider.link

import android.annotation.SuppressLint
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * 经典蓝牙 SPP 链路（HC-05 / HC-06 / ESP32 内置 SPP 都走这套）。
 *
 * 固件侧蓝牙命令通道固定按 9600 起（见 ProcessCmds.cpp:77-79 的 CommandProcessor(9600,'T')），
 * 但那是模组与主控之间的串口速率，手机这端通过 SPP 收发不需要关心波特率。
 */
class BtSppLink(
    private val address: String,
    private val deviceName: String = address,
) : OnStepLink {

    companion object {
        /** 蓝牙串口（SPP）的标准服务 UUID */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    override val displayName: String get() = "蓝牙SPP $deviceName"
    override var callback: OnStepLink.Callback? = null

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var reader: Thread? = null

    @Volatile
    private var running = false

    @SuppressLint("MissingPermission")
    override fun open() = ConnectionDiagnostics.opening(this) {
        val adapter = BluetoothAdapter.getDefaultAdapter()
            ?: throw IllegalIOException("本机没有蓝牙适配器")
        if (!adapter.isEnabled) throw IllegalIOException("蓝牙未开启")

        val device = adapter.getRemoteDevice(address)
        // 连之前一定要取消搜索，否则 SPP 建链容易被扫描打断
        adapter.cancelDiscovery()

        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        s.connect()
        socket = s
        input = s.inputStream
        output = s.outputStream
        running = true
        callback?.onState(true, "蓝牙 SPP 已连接")

        reader = thread(name = "spp-reader", isDaemon = true) {
            val buf = ByteArray(512)
            try {
                while (running) {
                    val n = input!!.read(buf)
                    if (n <= 0) break
                    callback?.onData(buf.copyOf(n))
                }
            } catch (e: Exception) {
                // 断开
            } finally {
                if (running) {
                    running = false
                    callback?.onState(false, "蓝牙连接断开")
                }
            }
        }
    }

    override fun write(data: ByteArray) {
        try {
            output?.write(data)
            output?.flush()
        } catch (e: Exception) {
            callback?.onState(false, "蓝牙写入失败：${e.message}")
        }
    }

    override fun close() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        input = null
        output = null
        callback?.onState(false, null)
    }

    class IllegalIOException(message: String) : Exception(message)
}

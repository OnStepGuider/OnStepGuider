package com.beichen.guider.link

import android.annotation.SuppressLint
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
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

    override val displayName: String get() = "蓝牙 $deviceName"
    @Volatile override var callback: OnStepLink.Callback? = null

    private val socket = AtomicReference<BluetoothSocket?>()
    @Volatile private var closed = false

    @SuppressLint("MissingPermission")
    override fun open() = ConnectionDiagnostics.opening(this) {
        val adapter = BluetoothAdapter.getDefaultAdapter()
            ?: throw IllegalIOException("本机没有蓝牙适配器")
        if (!adapter.isEnabled) throw IllegalIOException("蓝牙未开启")

        val device = adapter.getRemoteDevice(address)
        // 连之前一定要取消搜索，否则 SPP 建链容易被扫描打断
        adapter.cancelDiscovery()

        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        // connect() 是阻塞调用。先登记 socket，取消连接时 close() 才能立即中断配对等待。
        socket.set(s)
        val input = try {
            if (closed) throw IOException("已取消蓝牙连接")
            s.connect()
            if (closed || socket.get() !== s) throw IOException("已取消蓝牙连接")
            s.inputStream
        } catch (e: Exception) {
            socket.compareAndSet(s, null)
            runCatching { s.close() }
            throw e
        }
        callback?.onState(true, "蓝牙 SPP 已连接")

        thread(name = "spp-reader", isDaemon = true) {
            val buf = ByteArray(512)
            try {
                while (socket.get() === s) {
                    val n = input.read(buf)
                    if (n <= 0 || socket.get() !== s) break
                    callback?.onData(buf.copyOf(n))
                }
            } catch (_: Exception) {
                // 主动断开和权限撤销均可能使 read 抛出，统一释放本次连接。
            } finally {
                disconnect(s, "蓝牙连接断开")
            }
        }
    }

    override fun write(data: ByteArray) {
        val s = socket.get() ?: throw IOException("蓝牙 SPP 未连接")
        try {
            val stream = s.outputStream
            stream.write(data)
            stream.flush()
            if (socket.get() !== s) throw IOException("蓝牙连接已变更")
        } catch (e: Exception) {
            disconnect(s, "蓝牙写入失败：${e.message}")
            throw e
        }
    }

    private fun disconnect(s: BluetoothSocket, message: String?) {
        if (!socket.compareAndSet(s, null)) return
        runCatching { s.close() }
        callback?.onState(false, message)
    }

    override fun close() {
        closed = true
        socket.get()?.let { disconnect(it, null) }
    }

    class IllegalIOException(message: String) : Exception(message)
}

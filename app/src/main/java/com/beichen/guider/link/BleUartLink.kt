package com.beichen.guider.link

import android.annotation.SuppressLint
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BLE 透传链路（HM-10、nRF 系列、ESP32 BLE 串口服务等）。
 *
 * 优先按 Nordic UART Service 的 UUID 找收发特征值，找不到就退化到
 * 「带 WRITE 的特征当发、带 NOTIFY 的特征当收」的通用匹配。
 * BLE 单包有效载荷通常只有 20 字节，所以命令按 20 字节切片顺序发。
 */
class BleUartLink(
    private val context: Context,
    private val address: String,
    private val deviceName: String = address,
) : OnStepLink {

    companion object {
        val NUS_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_TX: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_RX: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
        private const val CHUNK = 20
    }

    override val displayName: String get() = "蓝牙 $deviceName"
    @Volatile override var callback: OnStepLink.Callback? = null

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var failure: String? = null
    @Volatile private var txChar: BluetoothGattCharacteristic? = null
    @Volatile private var rxChar: BluetoothGattCharacteristic? = null

    private val serviceLatch = CountDownLatch(1)
    private val outQueue = ArrayDeque<ByteArray>()
    private var writing = false
    // 一条命令写入状态未知时不能把旧队列当成新指令重发。
    private var writePendingAt = 0L

    @Volatile
    private var running = false

    @SuppressLint("MissingPermission")
    override fun open() = ConnectionDiagnostics.opening(this) {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: throw IllegalIOException("本机没有蓝牙服务")
        val adapter = manager.adapter ?: throw IllegalIOException("本机没有蓝牙适配器")
        if (!adapter.isEnabled) throw IllegalIOException("蓝牙未开启")

        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        adapter.cancelDiscovery()

        synchronized(this) {
            if (serviceLatch.count == 0L) throw IllegalIOException("已取消蓝牙连接")
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                ?: throw IllegalIOException("无法创建 BLE 连接")
        }
        if (!serviceLatch.await(12, TimeUnit.SECONDS)) {
            close()
            throw IllegalIOException("BLE 连接超时（确认设备在广播范围内）")
        }
        synchronized(this) {
            if (!running) throw IllegalIOException(failure ?: "BLE 连接失败")
            callback?.onState(true, "BLE 已连接")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!current(g)) return
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnect(g, "BLE 已断开（$status）")
            } else if (newState == BluetoothProfile.STATE_CONNECTED && !runCatching { g.discoverServices() }.getOrDefault(false)) {
                disconnect(g, "无法发现 BLE 服务，请检查附近设备权限")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!current(g)) return
            if (status != BluetoothGatt.GATT_SUCCESS) return disconnect(g, "BLE 服务发现失败（$status）")
            try {
                val chars = g.services.flatMap { it.characteristics }
                val tx = chars.firstOrNull { it.uuid == NUS_TX && bleWriteMode(it.properties) != null }
                    ?: chars.firstOrNull { bleWriteMode(it.properties) != null &&
                        it.service?.characteristics?.any { c -> bleIndications(c.properties) != null } == true }
                    ?: chars.firstOrNull { bleWriteMode(it.properties) != null }
                val rx = chars.firstOrNull { it.uuid == NUS_RX && bleIndications(it.properties) != null }
                    ?: tx?.service?.characteristics?.firstOrNull { bleIndications(it.properties) != null }
                    ?: chars.firstOrNull { bleIndications(it.properties) != null }
                if (tx == null || rx == null) return disconnect(g, "未找到 BLE 串口收发通道")
                txChar = tx
                rxChar = rx
                if (!subscribe(g, rx)) disconnect(g, "BLE 接收通道订阅失败")
            } catch (e: RuntimeException) {
                disconnect(g, "BLE 服务不可用（${e.javaClass.simpleName}）")
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        private fun subscribe(g: BluetoothGatt, rx: BluetoothGattCharacteristic): Boolean {
            if (!g.setCharacteristicNotification(rx, true)) return false
            val descriptor = rx.getDescriptor(CCCD)
            // 少数旧串口模块没有 CCCD，沿用本地订阅，由连接页的 :GU# 探测确认实际通信。
            if (descriptor == null) {
                ready(g)
                return true
            }
            val value = if (bleIndications(rx.properties) == true) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            return if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(descriptor, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = value
                g.writeDescriptor(descriptor)
            }
        }

        // 写入 CCCD 是异步操作，提前放行 :GU# 会与订阅抢占同一 GATT 操作。
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid != CCCD || d.characteristic !== rxChar) return
            if (status == BluetoothGatt.GATT_SUCCESS) ready(g)
            else disconnect(g, "BLE 通知订阅失败（$status）")
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (running && current(g) && characteristic === rxChar) callback?.onData(value)
        }

        @Deprecated("兼容 Android 12 及以下")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val v = characteristic.value ?: return
            if (running && current(g) && characteristic === rxChar) callback?.onData(v)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (!current(g) || characteristic !== txChar) return
            if (status != BluetoothGatt.GATT_SUCCESS) return disconnect(g, "BLE 指令写入失败（$status）")
            synchronized(outQueue) {
                writing = false
                writePendingAt = 0L
            }
            pump()
        }
    }

    override fun write(data: ByteArray) {
        var i = 0
        synchronized(outQueue) {
            if (!running) throw IllegalIOException("BLE 未连接")
            while (i < data.size) {
                val end = minOf(i + CHUNK, data.size)
                outQueue.add(data.copyOfRange(i, end))
                i = end
            }
        }
        pump()
        if (!running) throw IllegalIOException(failure ?: "BLE 已断开")
    }

    @SuppressLint("MissingPermission")
    private fun pump() {
        val g = gatt ?: return
        val ch = txChar ?: return
        val chunk = synchronized(outQueue) {
            if (writing) {
                if (SystemClock.elapsedRealtime() - writePendingAt <= 5000L) return
                null
            } else {
                val next = outQueue.poll() ?: return
                writing = true
                writePendingAt = SystemClock.elapsedRealtime()
                next
            }
        } ?: return disconnect(g, "BLE 写入超时，请重新连接")
        val mode = bleWriteMode(ch.properties) ?: return disconnect(g, "BLE 串口不可写")
        @Suppress("DEPRECATION")
        val submitted = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, chunk, mode) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                ch.value = chunk
                ch.writeType = mode
                g.writeCharacteristic(ch)
            }
        }.getOrDefault(false)
        if (!submitted) disconnect(g, "BLE 指令未发出，请检查权限和连接")
    }

    @Synchronized
    private fun current(g: BluetoothGatt) = gatt === g

    @Synchronized
    private fun ready(g: BluetoothGatt) {
        if (gatt !== g) return
        running = true
        serviceLatch.countDown()
    }

    @SuppressLint("MissingPermission")
    private fun disconnect(g: BluetoothGatt, reason: String?) {
        val notify: Boolean
        synchronized(this) {
            if (gatt !== g) return
            gatt = null
            notify = running
            running = false
            failure = reason
            txChar = null
            rxChar = null
            serviceLatch.countDown()
        }
        synchronized(outQueue) {
            outQueue.clear()
            writing = false
            writePendingAt = 0L
        }
        runCatching { g.disconnect() }
        runCatching { g.close() }
        if (notify) callback?.onState(false, reason)
    }

    override fun close() {
        synchronized(this) {
            serviceLatch.countDown()
            gatt
        }?.let { disconnect(it, null) }
    }

    class IllegalIOException(message: String) : Exception(message)
}

internal fun bleWriteMode(properties: Int): Int? = when {
    properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
    else -> null
}

/** false 表示 Notify，true 表示 Indicate，null 表示不能订阅。 */
internal fun bleIndications(properties: Int): Boolean? = when {
    properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> false
    properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 -> true
    else -> null
}

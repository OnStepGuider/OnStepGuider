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

    override val displayName: String get() = "蓝牙BLE $deviceName"
    override var callback: OnStepLink.Callback? = null

    private var gatt: BluetoothGatt? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var rxChar: BluetoothGattCharacteristic? = null

    private val serviceLatch = CountDownLatch(1)
    private val outQueue = ArrayDeque<ByteArray>()
    private var writing = false
    /** 最近一次 writeCharacteristic 的时间：某些 BLE 栈在断连时不会回调 onCharacteristicWrite，
     *  没有这个时间戳 writing 会永远卡在 true，之后所有命令都发不出去。 */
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

        val g = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, gattCallback)
        }
        gatt = g

        if (!serviceLatch.await(12, TimeUnit.SECONDS)) {
            close()
            throw IllegalIOException("BLE 连接超时（确认设备在广播范围内）")
        }
        if (!running) throw IllegalIOException("BLE 连接失败")
        callback?.onState(true, "BLE 已连接")
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                running = false
                serviceLatch.countDown()
                callback?.onState(false, "BLE 已断开")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                serviceLatch.countDown()
                return
            }
            val chars = g.services.flatMap { it.characteristics }
            val tx = chars.firstOrNull { it.uuid == NUS_TX }
                ?: chars.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                }
            val rx = chars.firstOrNull { it.uuid == NUS_RX }
                ?: chars.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                        BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                }

            if (tx == null || rx == null) {
                serviceLatch.countDown()
                return
            }
            txChar = tx
            rxChar = rx
            g.setCharacteristicNotification(rx, true)

            val descriptor = rx.getDescriptor(CCCD)
            if (descriptor != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(descriptor)
                }
            }
            running = true
            serviceLatch.countDown()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            // 通知通道就绪，可以把积压的命令放出去了
            pump()
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            callback?.onData(value)
        }

        @Deprecated("兼容 Android 12 及以下")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val v = characteristic.value ?: return
            callback?.onData(v)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            synchronized(outQueue) {
                writing = false
                writePendingAt = 0L
            }
            pump()
        }
    }

    @SuppressLint("MissingPermission")
    override fun write(data: ByteArray) {
        if (!running) return
        var i = 0
        synchronized(outQueue) {
            while (i < data.size) {
                val end = minOf(i + CHUNK, data.size)
                outQueue.add(data.copyOfRange(i, end))
                i = end
            }
        }
        pump()
    }

    @SuppressLint("MissingPermission")
    private fun pump() {
        val g = gatt ?: return
        val ch = txChar ?: return
        val chunk: ByteArray
        synchronized(outQueue) {
            // 超时兜底：5s 没等到写回调就认定这一包丢失，解锁继续发下一包。
            // 正常 20 字节包几毫秒内就回调，5s 只可能是链路异常。
            if (writing) {
                if (writePendingAt > 0L && System.currentTimeMillis() - writePendingAt > 5000L) {
                    writing = false
                } else return
            }
            if (outQueue.isEmpty()) return
            chunk = outQueue.poll() ?: return
            writing = true
            writePendingAt = System.currentTimeMillis()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            @Suppress("DEPRECATION")
            ch.value = chunk
            @Suppress("DEPRECATION")
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
    }

    @SuppressLint("MissingPermission")
    override fun close() {
        running = false
        synchronized(outQueue) {
            outQueue.clear()
            writing = false
            writePendingAt = 0L
        }
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        txChar = null
        rxChar = null
        callback?.onState(false, null)
    }

    class IllegalIOException(message: String) : Exception(message)
}

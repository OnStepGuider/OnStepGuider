package com.beichen.guider.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 一次搜索只用一个实例。主线程调用，结束后丢弃迟到的广播、结果和定时回调。 */
@SuppressLint("MissingPermission")
internal class BluetoothMountScanner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val found: (BluetoothMount) -> Unit,
    private val finished: (String?) -> Unit,
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mounts = BluetoothMounts()
    private var closed = false
    private var bleStarted = false
    private var registered = false
    private var discovering = false
    private var timer: Job? = null
    private var incomplete = false

    fun start() {
        val bt = adapter ?: return finish("本机没有蓝牙模块")
        try {
            if (!bt.isEnabled) return finish("请先打开手机系统蓝牙")
            bt.bondedDevices?.forEach {
                add(it)
                if (closed) return
            }
            // 经典发现和 LE 扫描不能同时运行。任一阶段不可用时仍保留其他阶段的结果。
            val scanner = bt.bluetoothLeScanner
            if (scanner == null) return startClassic()
            if (bt.isDiscovering) bt.cancelDiscovery()
            bleStarted = true
            scanner.startScan(leCallback)
            timer = scope.launch {
                delay(5_000)
                if (bleStarted) startClassic()
            }
        } catch (_: SecurityException) {
            finish(PERMISSION_ERROR)
        } catch (_: RuntimeException) {
            incomplete = true
            startClassic()
        }
    }

    private fun add(device: BluetoothDevice, result: ScanResult? = null) {
        try {
            val record = result?.scanRecord
            val services = device.uuids.orEmpty().map { it.uuid }
            found(mounts.found(
                address = device.address,
                name = record?.deviceName ?: device.name,
                type = device.type,
                paired = device.bondState == BluetoothDevice.BOND_BONDED,
                leScan = result != null,
                sppService = BtSppLink.SPP_UUID in services,
                uartService = BleUartLink.NUS_SERVICE in services ||
                    record?.serviceUuids?.any { it.uuid == BleUartLink.NUS_SERVICE } == true,
            ))
        } catch (_: SecurityException) {
            finish(PERMISSION_ERROR)
        }
    }

    private val leCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (bleStarted && !closed) add(result.device, result)
        }

        override fun onScanFailed(errorCode: Int) {
            if (!bleStarted || closed) return
            incomplete = true
            startClassic()
        }
    }

    private fun stopLe() {
        if (!bleStarted) return
        bleStarted = false
        timer?.cancel()
        runCatching { adapter?.bluetoothLeScanner?.stopScan(leCallback) }
    }

    private fun startClassic() {
        if (closed || registered) return
        stopLe()
        try {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            // 两个受保护的广播由系统蓝牙进程发出，不与应用自己的 USB 回调共用接收器。
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            registered = true
            discovering = adapter?.startDiscovery() == true
            if (!discovering) return finish(PARTIAL_SEARCH)
            timer = scope.launch {
                delay(18_000)
                finish(PARTIAL_SEARCH)
            }
        } catch (_: SecurityException) {
            finish(PERMISSION_ERROR)
        } catch (_: RuntimeException) {
            finish(PARTIAL_SEARCH)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (closed || !discovering) return
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    }
                    if (device != null) add(device)
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    discovering = false
                    finish(if (incomplete) PARTIAL_SEARCH else null)
                }
            }
        }
    }

    private fun finish(error: String?) {
        if (closed) return
        stop()
        finished(error)
    }

    fun stop() {
        closed = true
        timer?.cancel()
        stopLe()
        if (registered) {
            registered = false
            runCatching { context.unregisterReceiver(receiver) }
        }
        if (discovering) {
            discovering = false
            runCatching { adapter?.cancelDiscovery() }
        }
    }

    private companion object {
        const val PERMISSION_ERROR = "蓝牙权限已失效，请重新搜索并允许访问"
        const val PARTIAL_SEARCH = "部分蓝牙设备可能未搜到，请检查蓝牙开关或重新搜索"
    }
}

package com.beichen.guider.link

import android.bluetooth.BluetoothDevice
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.onstep.OnStepCmd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext

internal enum class BluetoothProtocol { SPP, BLE }

/** 同名设备可能属于不同的赤道仪。只合并 Android 报告为同一地址的发现结果。 */
internal data class BluetoothMount(
    val address: String,
    val name: String?,
    val paired: Boolean,
    val classic: Boolean,
    val le: Boolean,
    val sppService: Boolean,
    val uartService: Boolean,
) {
    val title get() = name ?: "未命名设备"

    fun protocols(last: BluetoothProtocol?): List<BluetoothProtocol> {
        val spp = BluetoothProtocol.SPP
        val ble = BluetoothProtocol.BLE
        if (!classic) return listOf(ble)
        if (!le) return listOf(spp)
        val first = last ?: when {
            sppService != uartService -> if (sppService) spp else ble
            paired -> spp
            else -> ble
        }
        return if (first == spp) listOf(spp, ble) else listOf(ble, spp)
    }
}

internal class BluetoothMounts {
    private val devices = mutableMapOf<String, BluetoothMount>()

    fun found(
        address: String,
        name: String?,
        type: Int,
        paired: Boolean,
        leScan: Boolean = false,
        sppService: Boolean = false,
        uartService: Boolean = false,
    ): BluetoothMount {
        val key = address.uppercase()
        val prev = devices[key]
        // ACTION_FOUND 在部分系统也能报告 LE 设备，不能直接视作经典串口。
        val classic = type == BluetoothDevice.DEVICE_TYPE_CLASSIC || type == BluetoothDevice.DEVICE_TYPE_DUAL ||
            (type == BluetoothDevice.DEVICE_TYPE_UNKNOWN && !leScan && !uartService)
        val le = leScan || type == BluetoothDevice.DEVICE_TYPE_LE || type == BluetoothDevice.DEVICE_TYPE_DUAL
        return BluetoothMount(
            key, name?.trim()?.takeIf { it.isNotEmpty() } ?: prev?.name,
            paired || prev?.paired == true,
            classic || sppService || prev?.classic == true,
            le || uartService || prev?.le == true,
            sppService || prev?.sppService == true,
            uartService || prev?.uartService == true,
        ).also { devices[key] = it }
    }
}

/**
 * 探测期间只发一次只读 :GU#，不把未确认的链路交给全局轮询、导星或站点同步。
 * open() 只接管已经验证的连接，成功后的掉线由正常的断连流程处理，绝不重放指令。
 */
internal class BluetoothMountLink(
    val protocol: BluetoothProtocol,
    private val physical: OnStepLink,
) : OnStepLink, OnStepLink.Callback {
    override val displayName get() = physical.displayName
    @Volatile override var callback: OnStepLink.Callback? = null
    private val reply = CompletableDeferred<Unit>()
    private val buffer = StringBuilder()
    private enum class Stage { OPENING, ONLINE, PROBING, VERIFIED, ACTIVE, LOST, CLOSED }
    private var stage = Stage.OPENING

    suspend fun verify(): Boolean = withTimeoutOrNull(18_000) {
        coroutineScope {
            physical.callback = this@BluetoothMountLink
            val opening = async(Dispatchers.IO) {
                physical.open()
                synchronized(this@BluetoothMountLink) {
                    if (stage != Stage.ONLINE) throw IOException("蓝牙连接已断开")
                    stage = Stage.PROBING
                }
                physical.write((OnStepCmd.STATUS + "#").toByteArray(Charsets.US_ASCII))
            }
            try {
                opening.await()
                withTimeoutOrNull(3_000) { reply.await() } != null
            } finally {
                // 取消时主动关掉阻塞的 RFCOMM connect 或 GATT 订阅等待。
                if (!opening.isCompleted) close()
            }
        }
    } == true

    @Synchronized
    override fun onState(connected: Boolean, message: String?) {
        if (stage == Stage.CLOSED || stage == Stage.LOST) return
        if (connected) {
            if (stage == Stage.OPENING) stage = Stage.ONLINE
        } else {
            val active = stage == Stage.ACTIVE
            stage = Stage.LOST
            reply.completeExceptionally(IOException(message ?: "蓝牙连接已断开"))
            if (active) callback?.onState(false, message)
        }
    }

    @Synchronized
    override fun onData(data: ByteArray) {
        if (stage == Stage.ACTIVE) {
            callback?.onData(data)
            return
        }
        if (stage != Stage.PROBING || reply.isCompleted) return
        for (b in data) {
            val c = b.toInt().toChar()
            if (c == '#') {
                val status = buffer.toString().trim()
                buffer.setLength(0)
                // 串口回显、空帧、OK 或 ERROR 都不是架台状态。
                if (isMountStatus(status)) {
                    stage = Stage.VERIFIED
                    reply.complete(Unit)
                    return
                }
            } else if (buffer.length >= 128) {
                reply.completeExceptionally(IOException("赤道仪状态应答过长"))
                return
            } else buffer.append(c)
        }
    }

    private fun isMountStatus(raw: String): Boolean {
        if (raw.isEmpty() || raw.first() !in "nNpIPF") return false
        val status = OnStepCmd.parseStatus(raw)
        // OnStepX 自定义速率可能为 ':'，错误码还可能大于 9。
        if (status.mountType != null && status.pulseRateSelect in 0..9 &&
            status.guideRateSelect in 0..10 && status.errorCode != null) return true
        // 旧版固件可仅返回状态标志或短数字尾缀。
        return SHORT_STATUS.matches(raw)
    }

    private companion object {
        val SHORT_STATUS = Regex("""[nNpIPF][nNpIPFReHhBSGgrst(Okwvuza/,~;^EKALTWo]*[0-9]{0,3}""")
    }

    @Synchronized
    override fun open() {
        if (stage != Stage.VERIFIED) throw IOException("蓝牙连接已断开")
        stage = Stage.ACTIVE
        callback?.onState(true, "蓝牙已连接")
    }

    override fun write(data: ByteArray) {
        synchronized(this) {
            if (stage != Stage.ACTIVE) throw IOException("蓝牙连接未就绪")
        }
        physical.write(data)
    }

    override fun close() {
        synchronized(this) {
            if (stage == Stage.CLOSED) return
            stage = Stage.CLOSED
            physical.callback = null
        }
        physical.close()
    }
}

/** 仅在握手期间尝试同一台设备明确支持的其他方式。取消或权限失效直接终止。 */
internal suspend fun connectBluetoothMount(
    device: BluetoothMount,
    last: BluetoothProtocol?,
    create: (BluetoothProtocol) -> OnStepLink,
    accept: (BluetoothMountLink) -> Unit,
): BluetoothProtocol {
    val order = device.protocols(last)
    for (protocol in order) {
        coroutineContext.ensureActive()
        val link = BluetoothMountLink(protocol, create(protocol))
        var accepted = false
        try {
            try {
                val started = System.nanoTime()
                if (!link.verify()) {
                    val timeout = SocketTimeoutException("赤道仪未应答")
                    ConnectionDiagnostics.mountLink(link, ConnectionDiagnostics.MountState.OPEN_FAILED, started, timeout)
                    throw timeout
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is SecurityException || protocol == order.last()) throw e
                continue
            }
            coroutineContext.ensureActive()
            accept(link)
            accepted = true
            return protocol
        } finally {
            if (!accepted) link.close()
        }
    }
    error("无可用的蓝牙连接方式")
}

package com.beichen.guider.link

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * WiFi 链路：直连 OnStep 的 TCP 命令通道。
 * OnStep 的 WiFi / Ethernet 命令口默认监听 9999（另一路持久连接常用 9998），
 * 收到的就是和串口一模一样的 ASCII 命令流。
 *
 * 关键点：赤道仪的 WiFi 是个「不能上网」的局域网 AP，Android 会把默认网络留在移动数据上，
 * 这样 new Socket().connect() 有可能根本不走 WiFi（表现为一直超时/不可达）。
 * 所以这里在 connect 之前把 socket 显式绑到 WiFi 网络上（Network.bindSocket）。
 */
class TcpLink(
    private val host: String,
    private val port: Int = 9999,
    private val context: Context? = null,
) : OnStepLink {

    override val displayName: String get() = "WiFi $host:$port"
    override var callback: OnStepLink.Callback? = null

    private val socket = AtomicReference<Socket?>()

    override fun open() = ConnectionDiagnostics.opening(this) {
        val s = Socket()
        val cm = context?.getSystemService(ConnectivityManager::class.java)
        val wifi = if (isLoopback(host)) null else cm?.let(::wifiNetwork)
        val input = try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.connect(mountAddress(s, cm, wifi), 6000)
            s.getInputStream()
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
        android.util.Log.i("OnStep", "TCP 已连上 $host:$port")
        val previous = socket.getAndSet(s)
        runCatching { previous?.close() }
        val lease = if (cm != null && wifi != null) retainWifi(cm, wifi, s) else null
        callback?.onState(true, "TCP 已连接")

        thread(name = "tcp-reader", isDaemon = true) {
            val buf = ByteArray(512)
            try {
                while (socket.get() === s) {
                    val n = input.read(buf)
                    if (n <= 0 || socket.get() !== s) break
                    android.util.Log.i("OnStep", "TCP 收到 $n 字节：${String(buf, 0, n, Charsets.US_ASCII)}")
                    callback?.onData(buf.copyOf(n))
                }
            } catch (e: Exception) {
                // 对端关闭或网络中断，统一走断开流程
            } finally {
                if (lease != null) runCatching { cm?.unregisterNetworkCallback(lease) }
                disconnect(s, "连接已断开")
            }
        }
    }

    /** 解析主机名也走赤道仪所在网络。只绑定这个 socket，不改变更新、反馈等其他请求的出口。 */
    private fun mountAddress(s: Socket, cm: ConnectivityManager?, wifi: Network?): InetSocketAddress {
        if (cm == null || isLoopback(host)) return InetSocketAddress(host, port)
        if (wifi == null) {
            // USB 网卡、以太网、VPN 仍可直连。手机只有蜂窝数据时不往运营商内网发本地指令。
            val active = cm.activeNetwork?.let(cm::getNetworkCapabilities)
            if (active?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
                !active.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && isLocalMount(host)) {
                throw IOException("请先连接赤道仪 Wi-Fi，并在系统提示时保留无互联网连接")
            }
            return InetSocketAddress(host, port)
        }
        return try {
            wifi.bindSocket(s)
            InetSocketAddress(wifi.getByName(host), port)
        } catch (e: IOException) {
            throw IOException("无法通过当前 Wi-Fi 访问赤道仪，请检查热点与地址（${e.javaClass.simpleName}）", e)
        }
    }

    /** 只为已经连通的赤道仪保留 Wi-Fi。丢网时关闭原 socket，绝不向替代网络重放指令。 */
    private fun retainWifi(cm: ConnectivityManager, bound: Network, s: Socket): ConnectivityManager.NetworkCallback? {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (network == bound) runCatching { s.close() }
            }
        }
        return try {
            cm.requestNetwork(request, listener)
            listener
        } catch (e: RuntimeException) {
            // 部分 ROM 限制后台网络申请，仍保留已绑定的连接。
            android.util.Log.w("OnStep", "无法保留赤道仪 Wi-Fi（${e.javaClass.simpleName}）")
            null
        }
    }

    companion object {
        internal fun isLoopback(host: String) = host.equals("localhost", true) || host == "::1" ||
            host == "[::1]" || host.startsWith("127.") && host.all { it.isDigit() || it == '.' }

        internal fun isLocalMount(host: String): Boolean {
            if (host.endsWith(".local", true)) return true
            if (host.split('.').size != 4 || host.any { it !in '0'..'9' && it != '.' }) return false
            val bytes = host.split('.').map { part ->
                part.toIntOrNull()?.takeIf { it in 0..255 }?.toByte() ?: return false
            }.toByteArray()
            val addr = InetAddress.getByAddress(bytes)
            return addr.isSiteLocalAddress || addr.isLinkLocalAddress
        }

        /** 取当前连接中的 WiFi 网络（不要求有互联网出口，赤道仪 AP 就是没有外网的） */
        fun wifiNetwork(cm: ConnectivityManager): Network? {
            fun isWifi(network: Network): Boolean {
                val caps = cm.getNetworkCapabilities(network) ?: return false
                return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
            // 多条链路共存时优先系统选中的 Wi-Fi，移动数据为默认时仍查找无互联网的热点。
            return cm.activeNetwork?.takeIf(::isWifi) ?: cm.allNetworks.firstOrNull(::isWifi)
        }

        /** 给连接失败提示用：当前手机是不是在 WiFi 上、链路地址是多少 */
        fun wifiDiag(context: Context): String {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return "无法读取网络状态"
            val n = wifiNetwork(cm) ?: return "手机当前没有连接 WiFi（赤道仪 WiFi 未连上）"
            val caps = cm.getNetworkCapabilities(n)
            val link = cm.getLinkProperties(n)
            val ip = link?.linkAddresses?.firstOrNull { it.address is java.net.Inet4Address }?.address?.hostAddress
            val gw = link?.routes?.firstOrNull { it.isDefaultRoute }?.gateway?.hostAddress
            val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            return "WiFi 本机 IP ${ip ?: "—"}，网关 ${gw ?: "—"}，可上网=${if (hasInternet) "是" else "否"}"
        }
    }

    override fun write(data: ByteArray) {
        val s = socket.get() ?: throw IOException("TCP 未连接")
        try {
            val out = s.getOutputStream()
            android.util.Log.i("OnStep", "TCP 发送：${String(data, Charsets.US_ASCII)}")
            out.write(data)
            out.flush()
            if (socket.get() !== s) throw IOException("TCP 连接已变更")
        } catch (e: Exception) {
            android.util.Log.i("OnStep", "TCP 写失败：${e.javaClass.name} ${e.message}", e)
            disconnect(s, "写入失败：${e.message ?: e.javaClass.simpleName}")
            throw e
        }
    }

    // 读到 EOF、写入失败和主动断开可能同时发生。仅当前连接的首次断开通知上层。
    private fun disconnect(s: Socket, message: String?) {
        if (!socket.compareAndSet(s, null)) return
        runCatching { s.close() }
        callback?.onState(false, message)
    }

    override fun close() {
        socket.get()?.let { disconnect(it, null) }
    }
}

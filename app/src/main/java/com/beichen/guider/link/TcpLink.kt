package com.beichen.guider.link

import android.content.Context
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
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

    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var input: InputStream? = null
    @Volatile
    private var output: OutputStream? = null
    private var reader: Thread? = null

    @Volatile
    private var running = false

    override fun open() = ConnectionDiagnostics.opening(this) {
        val s = Socket()
        s.tcpNoDelay = true
        bindToWifi(s)
        s.connect(InetSocketAddress(host, port), 6000)
        android.util.Log.i("OnStep", "TCP 已连上 $host:$port")
        socket = s
        input = s.getInputStream()
        output = s.getOutputStream()
        running = true
        callback?.onState(true, "TCP 已连接")

        reader = thread(name = "tcp-reader", isDaemon = true) {
            val buf = ByteArray(512)
            try {
                while (running) {
                    val n = input!!.read(buf)
                    if (n <= 0) break
                    android.util.Log.i("OnStep", "TCP 收到 $n 字节：${String(buf, 0, n, Charsets.US_ASCII)}")
                    callback?.onData(buf.copyOf(n))
                }
            } catch (e: Exception) {
                // 对端关闭或网络中断，统一走断开流程
            } finally {
                if (running) {
                    running = false
                    callback?.onState(false, "连接已断开")
                }
            }
        }
    }

    /** 把 socket 绑到当前已连的 WiFi 网络上，避免流量被默认网络（移动数据）抢走 */
    private fun bindToWifi(s: Socket) {
        val ctx = context ?: return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val wifi: Network? = wifiNetwork(cm)
            if (wifi == null) {
                android.util.Log.i("OnStep", "TCP：当前没有已连的 WiFi 网络，按默认网络直连")
                return
            }
            wifi.bindSocket(s)
            android.util.Log.i("OnStep", "TCP：socket 已绑定到 WiFi 网络")
        } catch (e: Exception) {
            android.util.Log.i("OnStep", "TCP：绑定 WiFi 失败（${e.javaClass.simpleName} ${e.message}），按默认网络直连")
        }
    }

    companion object {
        /** 取当前连接中的 WiFi 网络（不要求有互联网出口，赤道仪 AP 就是没有外网的） */
        fun wifiNetwork(cm: ConnectivityManager): Network? {
            val nets = try {
                cm.allNetworks
            } catch (e: Exception) {
                return null
            }
            // 先找有 WiFi 传输的网络
            nets.firstOrNull { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }?.let { return it }
            // 兜底：默认网络本身是 WiFi
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            return if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) active else null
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
        val out = output
        if (out == null) {
            android.util.Log.i("OnStep", "TCP 写失败：输出流还没就绪")
            return
        }
        try {
            android.util.Log.i("OnStep", "TCP 发送：${String(data, Charsets.US_ASCII)}")
            out.write(data)
            out.flush()
        } catch (e: Exception) {
            android.util.Log.i("OnStep", "TCP 写失败：${e.javaClass.name} ${e.message}", e)
            callback?.onState(false, "写入失败：${e.message ?: e.javaClass.simpleName}")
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
}

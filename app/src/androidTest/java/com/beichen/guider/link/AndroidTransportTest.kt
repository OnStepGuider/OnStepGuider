package com.beichen.guider.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.beichen.guider.camera.UsbPermissionTarget
import com.beichen.guider.camera.UsbScan
import com.beichen.guider.camera.createUvcMonitor
import com.beichen.guider.onstep.OnStepClient
import com.beichen.guider.onstep.OnStepCmd
import com.beichen.guider.util.Prefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Inet4Address
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 使用系统框架、实际 AAR 和本机回环测试，无需授权或操作任何真实硬件。 */
class AndroidTransportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun bluetoothHandoffUsesVerifiedLinkAndRemembersOnlySuccessfulTransport() = runBlocking {
        val prefs = Prefs(context)
        val client = OnStepClient()
        val id = "TEST-" + java.util.UUID.randomUUID().toString().uppercase()
        val device = BluetoothMounts().found(id, "OnStep", android.bluetooth.BluetoothDevice.DEVICE_TYPE_DUAL, true)
        val writes = mutableListOf<String>()
        try {
            val protocol = connectBluetoothMount(device, prefs.bluetoothProtocol(id), { mode ->
                object : OnStepLink {
                    override val displayName = "蓝牙 OnStep"
                    override var callback: OnStepLink.Callback? = null
                    override fun open() {
                        assertFalse(client.isReady())
                        if (mode == BluetoothProtocol.SPP) throw java.io.IOException("no serial service")
                        callback!!.onState(true, null)
                    }
                    override fun write(data: ByteArray) {
                        writes.add(String(data))
                        callback!!.onData("NpEW180#".toByteArray())
                    }
                    override fun close() = Unit
                }
            }) { link ->
                assertNull(prefs.bluetoothProtocol(id))
                client.attach(link)
                link.open()
            }
            assertTrue(client.isReady())
            assertEquals("BLE", client.diagnosticTransport)
            assertEquals("NpEW180", client.cmd(OnStepCmd.STATUS))
            assertEquals(listOf(":GU#", ":GU#"), writes)
            prefs.rememberBluetoothProtocol(id, protocol)
            val next = Prefs(context)
            assertEquals(BluetoothProtocol.BLE, device.protocols(next.bluetoothProtocol(id.lowercase())).first())
            assertNull(next.bluetoothProtocol("$id-OTHER"))
        } finally {
            client.detach()
            context.getSharedPreferences("guider_prefs", Context.MODE_PRIVATE).edit().remove("mount_bt_$id").apply()
        }
    }

    @Test fun createAndDestroyUvcHandlesWithoutLegacyReceiver() {
        assertTrue(context.applicationInfo.targetSdkVersion >= 36)
        repeat(3) {
            val monitor = createUvcMonitor(context) { _, _ -> fail("不应打开相机") }
            try {
                assertFalse(monitor.isRegistered)
                assertNotNull(monitor.deviceList)
            } finally {
                monitor.destroy()
            }
        }
    }

    @Test fun immutableUsbPermissionCallbackCannotGrantOrChangeDevice() {
        val action = context.packageName + ".test.USB_PERMISSION"
        val selected = UsbPermissionTarget(-123, 7, 42)
        val signal = CountDownLatch(1)
        lateinit var received: Intent
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                received = intent
                signal.countDown()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val token = UsbScan.permissionBroadcast(context, selected, action)
            if (Build.VERSION.SDK_INT >= 31) assertTrue(token.isImmutable)
            val fillIn = selected.copy(id = 42).fill(Intent()).putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, true)
            token.send(context, 0, fillIn)
            assertTrue(signal.await(5, TimeUnit.SECONDS))
            assertEquals(context.packageName, received.`package`)
            assertEquals(selected, UsbPermissionTarget.read(received))
            assertFalse(received.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            assertNull(UsbScan.permissionDevice(context, received))
            assertThrows(PendingIntent.CanceledException::class.java) { token.send() }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    @Test fun loopbackOnStepProbeAndRemoteClose() = checkLocalLink("127.0.0.1")

    @Test fun emulatorWifiOnStepProbe() {
        // 只连接 Android 模拟器自己的虚拟网卡，不向局域网内的其他设备发送指令。
        org.junit.Assume.assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val cm = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        val ip = TcpLink.wifiNetwork(cm)?.let(cm::getLinkProperties)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
        org.junit.Assume.assumeNotNull(ip)
        checkLocalLink(checkNotNull(ip))
    }

    private fun checkLocalLink(host: String) {
        ServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
            server.soTimeout = 3000
            val link = TcpLink(host, server.localPort, context)
            val reply = StringBuffer()
            val finished = CountDownLatch(1)
            val states = mutableListOf<Boolean>()
            link.callback = object : OnStepLink.Callback {
                override fun onData(data: ByteArray) { reply.append(data.toString(Charsets.US_ASCII)) }
                override fun onState(connected: Boolean, message: String?) {
                    states.add(connected)
                    if (!connected) finished.countDown()
                }
            }
            try {
                link.open()
                server.accept().use { peer ->
                    assertEquals(host, peer.inetAddress.hostAddress)
                    peer.soTimeout = 3000
                    link.write(":GU#".toByteArray())
                    val cmd = ByteArray(4)
                    java.io.DataInputStream(peer.getInputStream()).readFully(cmd)
                    assertEquals(":GU#", cmd.toString(Charsets.US_ASCII))
                    peer.getOutputStream().write("NpEW180#".toByteArray())
                }
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                assertEquals("NpEW180#", reply.toString())
                link.close()
                assertEquals(listOf(true, false), states)
            } finally {
                link.close()
            }
        }
    }
}

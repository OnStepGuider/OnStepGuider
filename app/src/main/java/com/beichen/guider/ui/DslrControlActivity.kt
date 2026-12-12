package com.beichen.guider.ui

import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.beichen.guider.ui.theme.BeichenThemeState
import com.beichen.guider.ui.theme.applyOrientationPreference
import com.beichen.guider.ui.theme.configureAstroWindow

/**
 * 单反相机控制轻量外壳 Activity（保留外部调用兼容；主流程已嵌入 MainActivity 单窗口横向切换舞台）。
 */
class DslrControlActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeichenThemeState.init(this)
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, DslrControlFragment.newInstance(embedded = false), TAG_FRAGMENT)
                .commitNow()
        }
        forwardUsbIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        applyOrientationPreference()
        configureAstroWindow(keepScreenOn = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        forwardUsbIntent(intent)
    }

    private fun forwardUsbIntent(incoming: Intent?) {
        if (incoming == null) return
        val dev = extractUsbDevice(incoming) ?: return
        val frag = supportFragmentManager.findFragmentByTag(TAG_FRAGMENT) as? DslrControlFragment
        frag?.onUsbDeviceAttached(dev)
    }

    private fun extractUsbDevice(incoming: Intent): UsbDevice? {
        val fromExtra = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            incoming.getParcelableExtra(EXTRA_USB_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            incoming.getParcelableExtra(EXTRA_USB_DEVICE)
        }
        if (fromExtra != null) return fromExtra
        if (incoming.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            incoming.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            incoming.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    companion object {
        const val EXTRA_USB_DEVICE = "ptp_usb_device"
        private const val TAG_FRAGMENT = "dslr_standalone"
    }
}

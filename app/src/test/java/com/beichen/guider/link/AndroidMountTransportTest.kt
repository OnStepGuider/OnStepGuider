package com.beichen.guider.link

import android.Manifest
import android.bluetooth.BluetoothGattCharacteristic as Gatt
import com.beichen.guider.camera.UsbPermissionTarget
import com.beichen.guider.ui.bluetoothScanPermissions
import org.junit.Assert.*
import org.junit.Test

class AndroidMountTransportTest {
    @Test fun bluetoothUsesNearbyDevicesFromAndroid12AndLocationOnlyOnOlderPhones() {
        for (sdk in 24..30) assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), bluetoothScanPermissions(sdk))
        for (sdk in 31..36) {
            assertEquals(listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT),
                bluetoothScanPermissions(sdk))
        }
    }

    @Test fun uartMustRespectTheActualGattWriteProperties() {
        assertEquals(Gatt.WRITE_TYPE_NO_RESPONSE, bleWriteMode(Gatt.PROPERTY_WRITE_NO_RESPONSE))
        assertEquals(Gatt.WRITE_TYPE_DEFAULT, bleWriteMode(Gatt.PROPERTY_WRITE))
        assertEquals(Gatt.WRITE_TYPE_DEFAULT, bleWriteMode(Gatt.PROPERTY_WRITE or Gatt.PROPERTY_WRITE_NO_RESPONSE))
        assertNull(bleWriteMode(Gatt.PROPERTY_READ or Gatt.PROPERTY_NOTIFY))
    }

    @Test fun useIndicationsForModulesWithoutNotify() {
        assertEquals(true, bleIndications(Gatt.PROPERTY_INDICATE))
        assertEquals(false, bleIndications(Gatt.PROPERTY_NOTIFY))
        assertEquals(false, bleIndications(Gatt.PROPERTY_NOTIFY or Gatt.PROPERTY_INDICATE))
        assertNull(bleIndications(Gatt.PROPERTY_READ or Gatt.PROPERTY_WRITE))
    }

    @Test fun avoidSendingLocalMountTrafficToCellularButPreserveRemoteAndSimulatorHosts() {
        for (host in listOf("192.168.0.1", "10.0.0.15", "172.16.0.1", "172.31.255.255", "169.254.3.6", "OnStep.local")) {
            assertTrue(host, TcpLink.isLocalMount(host))
        }
        for (host in listOf("172.15.1.1", "172.32.0.1", "192.168.999.1", "mount.example", "203.0.113.2", "127.0.0.1")) {
            assertFalse(host, TcpLink.isLocalMount(host))
        }
        for (host in listOf("127.0.0.1", "localhost", "::1", "[::1]")) assertTrue(host, TcpLink.isLoopback(host))
        assertFalse(TcpLink.isLoopback("127.example"))
    }

    @Test fun grantMatchesOneSpecificAttachmentEvenOnDualCameraHubs() {
        val selected = UsbPermissionTarget(id = 42, vid = 0x1234, pid = 0x5678)
        assertEquals(selected, selected.copy())
        assertNotEquals(selected, selected.copy(id = 43))
        assertNotEquals(selected, selected.copy(vid = 1))
        assertNotEquals(selected, selected.copy(pid = 1))
    }
}

package com.kiran.nixdeck

import com.kiran.nixdeck.data.Device
import org.junit.Assert.*
import org.junit.Test

class DeviceTest {
    @Test fun ipv6EndpointsAreBracketed() {
        val device = Device("desktop", "desktop", "fe80::abcd", port = 5832)
        assertEquals("[fe80::abcd]:5832", device.endpoint)
    }

    @Test fun deviceIdentitySurvivesAddressChanges() {
        val original = Device("desktop", "desktop", "192.168.1.10", macAddress = "AA:BB:CC:DD:EE:FF")
        assertEquals(original.key, original.copy(address = "192.168.1.90").key)
        assertTrue(original.canWake)
        assertFalse(original.copy(macAddress = "unknown").canWake)
    }

    @Test fun macIdentityIsCaseInsensitive() {
        val device = Device("desktop", "desktop", "192.168.1.10", macAddress = "AA:BB:CC:DD:EE:FF")
        assertEquals(device.key, device.copy(macAddress = "aa:bb:cc:dd:ee:ff").key)
    }

    @Test fun differentMachinesWithSameHostnameDoNotMatch() {
        val device = Device("desktop", "desktop", "192.168.1.10", macAddress = "AA:BB:CC:DD:EE:FF")
        assertFalse(device.matches(device.copy(address = "192.168.1.11", macAddress = "11:22:33:44:55:66")))
    }

    @Test fun stableIdentitySurvivesNetworkInterfaceAndHostnameChanges() {
        val original = Device("desktop", "desktop", "192.168.1.10",
            macAddress = "AA:BB:CC:DD:EE:FF", deviceId = "installation-one")
        val moved = original.copy(hostname = "renamed", address = "10.0.0.20",
            macAddress = "11:22:33:44:55:66")
        assertEquals(original.key, moved.key)
        assertTrue(original.matches(moved))
    }

    @Test fun differentStableIdsNeverMatchEvenAtReusedAddress() {
        val original = Device("desktop", "desktop", "192.168.1.10", deviceId = "installation-one")
        assertFalse(original.matches(original.copy(deviceId = "installation-two")))
    }
}

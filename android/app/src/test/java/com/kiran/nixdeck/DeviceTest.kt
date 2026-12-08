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
}

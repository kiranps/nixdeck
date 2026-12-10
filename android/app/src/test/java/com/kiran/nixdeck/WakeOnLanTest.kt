package com.kiran.nixdeck

import com.kiran.nixdeck.data.WakeOnLan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeOnLanTest {
    @Test fun packetMatchesWakeOnLanWireFormat() {
        val packet = WakeOnLan.packet("aa:bb:cc:dd:ee:ff")
        assertEquals(102, packet.size)
        assertArrayEquals(ByteArray(6) { 0xff.toByte() }, packet.copyOfRange(0, 6))
        val mac = byteArrayOf(0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte())
        for (offset in 6 until 102 step 6) assertArrayEquals(mac, packet.copyOfRange(offset, offset + 6))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingMacInsteadOfSendingInvalidPacket() {
        WakeOnLan.packet("unknown")
    }
}

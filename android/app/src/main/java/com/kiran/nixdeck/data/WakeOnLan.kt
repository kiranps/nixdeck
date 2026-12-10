package com.kiran.nixdeck.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException

internal object WakeOnLan {
    fun packet(macAddress: String): ByteArray {
        require(macAddress.matches(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$"))) {
            "This device has no valid MAC address for Wake-on-LAN."
        }
        val mac = macAddress.split(':').map { it.toInt(16).toByte() }
        return ByteArray(102) { index -> if (index < 6) 0xff.toByte() else mac[(index - 6) % 6] }
    }

    suspend fun send(macAddress: String, bindSocket: (DatagramSocket) -> Unit = {}) {
        val bytes = packet(macAddress)
        // Bind directed broadcasts to each LAN interface so Wi-Fi is used even when another
        // network is the default route. Keep the limited broadcast as a fallback.
        val destinations = mutableListOf<Pair<InetAddress?, InetAddress>>(null to InetAddress.getByName("255.255.255.255"))
        try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.filter { it.isUp && !it.isLoopback }?.forEach { network ->
                network.interfaceAddresses.forEach { address ->
                    if (address.address is Inet4Address && address.broadcast != null) {
                        destinations.add(address.address to address.broadcast)
                    }
                }
            }
        } catch (_: SocketException) { /* Limited broadcast still works if enumeration is unavailable. */ }
        var sent = false
        var failure: IOException? = null
        repeat(3) { attempt ->
            currentCoroutineContext().ensureActive()
            destinations.distinct().forEach { (local, broadcast) ->
                try {
                    DatagramSocket(null).use { socket ->
                        socket.broadcast = true
                        socket.bind(InetSocketAddress(local, 0))
                        bindSocket(socket)
                        for (port in listOf(9, 7)) {
                            socket.send(DatagramPacket(bytes, bytes.size, broadcast, port))
                            sent = true
                        }
                    }
                } catch (error: IOException) { failure = error }
            }
            if (attempt < 2) delay(200)
        }
        if (!sent) throw failure ?: IOException("Could not send Wake-on-LAN on this network.")
    }
}

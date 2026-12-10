package com.kiran.nixdeck.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.DatagramSocket

/** A source IP alone does not select an Android Network when cellular or a VPN is active. */
internal fun bindWakeSocketToLan(context: Context, socket: DatagramSocket) {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION") // A fresh snapshot for this one-shot operation; no callback to keep alive.
    val lan = connectivity.allNetworks.firstOrNull { network ->
        val capabilities = connectivity.getNetworkCapabilities(network)
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    } ?: throw IOException("Connect to the TV’s Wi-Fi network before waking it.")
    lan.bindSocket(socket)
}

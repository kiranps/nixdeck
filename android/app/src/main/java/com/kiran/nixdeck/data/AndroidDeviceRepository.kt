package com.kiran.nixdeck.data

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL

private const val DISCOVERY_PORT = 5831
private const val DISCOVERY_WINDOW_MS = 5_000L

/** Keeps the existing preferences and wire protocol compatible with installed clients. */
class AndroidDeviceRepository(private val preferences: SharedPreferences) : DeviceRepository {
    override suspend fun load(): SavedDevices = withContext(Dispatchers.IO) {
        val saved = runCatching {
            JSONObject(preferences.getString("known_devices", "{}").orEmpty())
        }.getOrDefault(JSONObject())
        val devices = saved.keys().asSequence().mapNotNull { key ->
            runCatching {
                val item = saved.getJSONObject(key)
                val hostname = item.optString("hostname", "linux")
                Device(
                    name = item.optString("name", hostname),
                    hostname = hostname,
                    address = item.getString("address"),
                    port = item.optInt("port", 5832),
                    macAddress = item.optString("mac_address", "unknown"),
                    deviceId = item.optString("device_id", ""),
                )
            }.getOrNull()
        }.toList()
        val tokens = preferences.all.mapNotNull { (key, value) ->
            if (key != "known_devices" && value is String) key to value else null
        }.toMap()
        SavedDevices(devices, tokens)
    }

    override suspend fun save(saved: SavedDevices) = withContext(Dispatchers.IO) {
        val json = JSONObject()
        saved.devices.forEach { device ->
            json.put(device.key, JSONObject()
                .put("name", device.name)
                .put("hostname", device.hostname)
                .put("address", device.address)
                .put("port", device.port)
                .put("mac_address", device.macAddress)
                .put("device_id", device.deviceId))
        }
        preferences.edit {
            preferences.all.keys.filter { it != "known_devices" && it !in saved.tokens }
                .forEach { remove(it) }
            saved.tokens.forEach { (address, token) -> putString(address, token) }
            putString("known_devices", json.toString())
        }
    }

    override suspend fun discover(): List<Device> = withContext(Dispatchers.IO) { discoverMachines() }
    override suspend fun check(device: Device, token: String?): DeviceCheck =
        withContext(Dispatchers.IO) { refreshMachine(device, token) }
    override suspend fun pair(device: Device, code: String): String =
        withContext(Dispatchers.IO) { pairWithMachine(device, code) }
    override suspend fun run(device: Device, token: String, command: String) =
        withContext(Dispatchers.IO) { runRemoteCommand(device, token, command) }
    override suspend fun revoke(device: Device, token: String) =
        withContext(Dispatchers.IO) { unpairFromMachine(device, token) }
    override suspend fun wake(device: Device) =
        withContext(Dispatchers.IO) { sendWakeOnLan(device.macAddress) }
}

private fun pairWithMachine(machine: Device, code: String): String {
    val response = sendJsonRequest(machine, "/pair", JSONObject().put("code", code).toString())
    return JSONObject(response).getString("token")
}

private fun String.isValidMacAddress(): Boolean =
    matches(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$"))

private fun sendWakeOnLan(macAddress: String) {
    require(macAddress.isValidMacAddress()) { "This device has no valid MAC address for Wake-on-LAN." }
    val macBytes = macAddress.split(":").map { it.toInt(16).toByte() }
    val packet = ByteArray(6 + 16 * macBytes.size)
    packet.fill(0xFF.toByte(), 0, 6)
    repeat(16) { repetition ->
        macBytes.forEachIndexed { index, byte -> packet[6 + repetition * macBytes.size + index] = byte }
    }
    DatagramSocket().use { socket ->
        socket.broadcast = true
        socket.send(
            DatagramPacket(
                packet,
                packet.size,
                InetAddress.getByName("255.255.255.255"),
                9,
            ),
        )
    }
}

private fun refreshMachine(machine: Device, token: String?): DeviceCheck {
    val connection = openConnection(machine, "/commands")
    connection.readTimeout = 5_000
    token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
    return try {
        // An HTTP response confirms the service is reachable, even if pairing is required.
        val status = connection.responseCode
        if (token == null && status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            DeviceCheck(status = DeviceStatus.Online)
        } else {
            try {
                val array = JSONObject(readResponse(connection)).getJSONArray("commands")
                DeviceCheck(
                    status = DeviceStatus.Online,
                    commands = List(array.length()) { array.getString(it) },
                )
            } catch (error: Exception) {
                DeviceCheck(status = DeviceStatus.Online, error = error.message ?: "Could not load commands.")
            }
        }
    } catch (_: IOException) {
        DeviceCheck(status = DeviceStatus.Offline)
    } finally {
        connection.disconnect()
    }
}

private fun runRemoteCommand(
    machine: Device,
    token: String,
    commandName: String,
) {
    val connection = openConnection(machine, "/run")
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Authorization", "Bearer $token")
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    try {
        val body = JSONObject().put("name", commandName).toString()
        connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        if (connection.responseCode !in 200..299) readResponse(connection)
    } finally {
        connection.disconnect()
    }
}

private fun unpairFromMachine(machine: Device, token: String) {
    val connection = openConnection(machine, "/pairing")
    connection.requestMethod = "DELETE"
    connection.setRequestProperty("Authorization", "Bearer $token")
    try {
        if (connection.responseCode !in 200..299) readResponse(connection)
    } finally {
        connection.disconnect()
    }
}

private fun sendJsonRequest(machine: Device, path: String, body: String): String {
    val connection = openConnection(machine, path)
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    return try {
        connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        readResponse(connection)
    } finally {
        connection.disconnect()
    }
}

private fun openConnection(machine: Device, path: String): HttpURLConnection {
    return (URL("http://${machine.endpoint}$path").openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000
        readTimeout = 35_000
    }
}

private fun readResponse(connection: HttpURLConnection): String {
    val status = connection.responseCode
    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    if (status !in 200..299) {
        val message = runCatching { JSONObject(body).optString("error") }.getOrNull()
        throw IOException(message?.takeIf { it.isNotBlank() } ?: "Server returned HTTP $status")
    }
    return body
}

private suspend fun discoverMachines(): List<Device> {
    val found = linkedMapOf<String, Device>()
    DatagramSocket(null).use { socket ->
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(DISCOVERY_PORT))
        socket.soTimeout = 500
        val deadline = System.currentTimeMillis() + DISCOVERY_WINDOW_MS
        val buffer = ByteArray(2048)

        while (System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                // Recheck the scan deadline.
                continue
            }
            try {
                val json = JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                if (json.optString("protocol") != "nixdeck-discovery-v1") continue
                val address = packet.address.hostAddress ?: continue
                val hostname = json.optString("hostname", "linux")
                val machine = Device(
                    name = hostname,
                    hostname = hostname,
                    address = address,
                    port = json.optInt("port", 5832),
                    macAddress = json.optString("mac_address", "unknown"),
                    deviceId = json.optString("device_id", ""),
                )
                found[machine.key] = machine
            } catch (_: Exception) {
                // Ignore unrelated or malformed packets on the discovery port.
            }
        }
    }
    return found.values.toList()
}

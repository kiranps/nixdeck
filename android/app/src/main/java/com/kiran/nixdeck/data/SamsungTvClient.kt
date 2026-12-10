package com.kiran.nixdeck.data

import android.annotation.SuppressLint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

internal const val TV_POWER_TOGGLE = "Power"
internal val TV_REMOTE_KEYS = setOf(
    "KEY_UP", "KEY_DOWN", "KEY_LEFT", "KEY_RIGHT", "KEY_ENTER", "KEY_RETURN",
    "KEY_VOLUP", "KEY_VOLDOWN", "KEY_MUTE",
)

/** Samsung Tizen's local v2 API. No Python process or intermediary server is needed. */
internal class SamsungTvClient(
    private val http: OkHttpClient = samsungRemoteClient().newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).build(),
    private val remote: OkHttpClient = samsungRemoteClient(),
) {
    fun describe(address: String): Device {
        val url = HttpUrl.Builder().scheme("https").host(address).port(8002)
            .addPathSegments("api/v2/").build()
        val json = http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("TV returned HTTP ${response.code}.")
            JSONObject(response.body?.string().orEmpty())
        }
        return SamsungTvProtocol.device(address, json)
    }

    fun check(device: Device, token: String?): DeviceCheck {
        val url = HttpUrl.Builder().scheme("https").host(device.address).port(8002)
            .addPathSegments("api/v2/").build()
        return try {
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("TV returned HTTP ${response.code}.")
                val json = JSONObject(response.body?.string().orEmpty())
                val actual = SamsungTvProtocol.device(device.address, json)
                if (device.deviceId.isNotBlank() && actual.deviceId != device.deviceId) {
                    return DeviceCheck(DeviceStatus.Offline, error = "A different TV is using this address. Scan again.")
                }
                val powerState = when (json.getJSONObject("device").optString("PowerState").trim().lowercase()) {
                    "on" -> DevicePowerState.On
                    "standby", "off" -> DevicePowerState.Standby
                    else -> DevicePowerState.Unknown
                }
                DeviceCheck(
                    status = when (powerState) {
                        DevicePowerState.On -> DeviceStatus.Online
                        DevicePowerState.Standby -> DeviceStatus.Standby
                        DevicePowerState.Unknown -> DeviceStatus.Unknown
                    },
                    commands = if (token != null) listOf(TV_POWER_TOGGLE) + TV_REMOTE_KEYS else emptyList(),
                    powerState = powerState,
                )
            }
        } catch (_: IOException) {
            DeviceCheck(DeviceStatus.Offline)
        }
    }

    suspend fun pair(device: Device): String {
        val status = withContext(Dispatchers.IO) { check(device, null) }
        if (status.status != DeviceStatus.Online) throw IOException(status.error ?: "Turn on the TV before pairing.")
        return connect(device, null)
    }

    suspend fun sendKey(device: Device, token: String, command: String) {
        require(command == TV_POWER_TOGGLE || command in TV_REMOTE_KEYS) { "Unsupported Samsung TV command." }
        // A standby TV may still accept the remote channel. Check identity without blocking standby.
        val status = withContext(Dispatchers.IO) { check(device, token) }
        status.error?.let { throw IOException(it) }
        if (command != TV_POWER_TOGGLE && status.status != DeviceStatus.Online) {
            throw IOException("Turn on the TV before using its remote controls.")
        }
        connect(device, token, SamsungTvProtocol.remoteKey(command))
    }

    private suspend fun connect(device: Device, token: String?, command: String? = null): String {
        val authorized = CompletableDeferred<String>()
        val url = HttpUrl.Builder().scheme("https").host(device.address).port(device.port)
            .addPathSegments("api/v2/channels/samsung.remote.control")
            .addQueryParameter("name", "Tml4ZGVjaw==") // Base64 UTF-8 "Nixdeck"
            .apply { token?.let { addQueryParameter("token", it) } }.build()
        val socket = remote.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("event")) {
                        "ms.channel.connect" -> {
                            val saved = json.optJSONObject("data")?.optString("token")?.takeIf { it.isNotBlank() }
                                ?: token
                            if (saved == null) authorized.completeExceptionally(IOException("TV did not return a pairing token."))
                            else authorized.complete(saved)
                        }
                        "ms.channel.unauthorized", "ms.channel.timeOut" -> authorized.completeExceptionally(
                            IOException("Connection was denied by the TV. Pair again and choose Allow on the TV."),
                        )
                        "ms.error" -> authorized.completeExceptionally(IOException("TV rejected the remote connection."))
                        // Some models send touch/input events before the authorization event.
                    }
                } catch (_: Exception) {
                    authorized.completeExceptionally(IOException("Invalid response from the TV."))
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                authorized.completeExceptionally(IOException("Could not connect to the TV remote.", t))
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
                authorized.completeExceptionally(IOException("TV closed the connection before pairing finished."))
            }
        })
        try {
            val saved = try {
                withTimeout(if (token == null) 60_000L else 10_000L) { authorized.await() }
            } catch (_: TimeoutCancellationException) {
                throw IOException("TV connection timed out. Turn on the TV and choose Allow when asked.")
            }
            if (command != null) {
                if (!socket.send(command)) throw IOException("TV connection closed before the command was sent.")
                // Samsung sends no key acknowledgement. Let the queued frame leave before closing.
                delay(1_000)
            }
            socket.close(1000, null)
            return saved
        } finally {
            socket.cancel()
        }
    }

    suspend fun discover(): List<Device> = withContext(Dispatchers.IO) {
        val addresses = linkedSetOf<String>()
        DatagramSocket().use { socket ->
            socket.soTimeout = 400
            val target = InetAddress.getByName("239.255.255.250")
            listOf("urn:samsung.com:device:RemoteControlReceiver:1", "urn:schemas-upnp-org:device:MediaRenderer:1", "ssdp:all").forEach { type ->
                val query = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $type\r\n\r\n").toByteArray(Charsets.US_ASCII)
                socket.send(DatagramPacket(query, query.size, target, 1900))
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (System.nanoTime() < deadline && addresses.size < 32) {
                currentCoroutineContext().ensureActive()
                val packet = DatagramPacket(ByteArray(8192), 8192)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.US_ASCII)
                    if (SamsungTvProtocol.isDiscoveryResponse(text)) {
                        packet.address.hostAddress?.let(addresses::add)
                    }
                } catch (_: SocketTimeoutException) { /* Recheck cancellation and deadline. */ }
            }
        }
        coroutineScope {
            addresses.map { address -> async {
                currentCoroutineContext().ensureActive()
                try { describe(address) } catch (_: IOException) { null }
                catch (_: IllegalArgumentException) { null }
                catch (_: org.json.JSONException) { null }
            } }.awaitAll().filterNotNull().distinctBy { it.key }
        }
    }
}

internal object SamsungTvProtocol {
    fun cleanName(raw: String): String {
        var decoded = raw
        repeat(2) {
            decoded = decoded.replace("&quot;", "\"", ignoreCase = true)
                .replace("&#34;", "\"").replace("&#x22;", "\"", ignoreCase = true)
                .replace("&apos;", "'", ignoreCase = true).replace("&amp;", "&", ignoreCase = true)
        }
        return decoded.trim().ifBlank { "Samsung TV" }
    }

    fun isDiscoveryResponse(response: String): Boolean =
        response.startsWith("HTTP/1.1 200", ignoreCase = true) &&
            (response.contains("samsung", ignoreCase = true) ||
                response.contains("urn:schemas-upnp-org:device:MediaRenderer:1", ignoreCase = true))


    fun device(address: String, json: JSONObject): Device {
        val info = json.getJSONObject("device")
        require(info.optString("type").contains("Samsung", ignoreCase = true)) { "This is not a supported Samsung Tizen TV." }
        val id = info.optString("id").ifBlank { json.optString("id") }
        require(id.isNotBlank()) { "TV did not provide a stable device ID." }
        val mac = info.optString("wifiMac").replace('-', ':').uppercase()
        val name = cleanName(info.optString("name").ifBlank { json.optString("name", "Samsung TV") })
        return Device(name, name, address, port = 8002, macAddress = mac.ifBlank { "unknown" },
            deviceId = id.lowercase(), kind = DeviceKind.SamsungTv)
    }

    fun remoteKey(command: String): String {
        require(command == TV_POWER_TOGGLE || command in TV_REMOTE_KEYS) { "Unsupported Samsung TV command." }
        val key = if (command == TV_POWER_TOGGLE) "KEY_POWER" else command
        return JSONObject().put("method", "ms.remote.control").put("params", JSONObject()
            .put("Cmd", "Click").put("DataOfCmd", key).put("Option", "false").put("TypeOfRemote", "SendRemoteKey")).toString()
    }
}

@SuppressLint("CustomX509TrustManager") // Samsung’s local API requires accepting its self-signed certificate.
private fun samsungRemoteClient(): OkHttpClient {
    // Samsung TVs use self-signed certificates. This client is used only for their local metadata and remote endpoints;
    // regular HTTP clients and Android's global TLS configuration keep their default trust settings.
    val trust = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
    return OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).hostnameVerifier { _, _ -> true }
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
}

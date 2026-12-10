package com.kiran.nixdeck

import com.kiran.nixdeck.data.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class SamsungTvClientTest {
    private val server = MockWebServer()
    private lateinit var client: SamsungTvClient
    private lateinit var tv: Device
    private var info = fixture()
    private var unavailable = false
    private var metadataUrl: HttpUrl? = null
    private val messages = LinkedBlockingQueue<String>()

    @Before fun setUp() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val remote = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            metadataUrl = chain.request().url
            if (unavailable) throw IOException("TV unreachable")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(info.toString().toResponseBody()).build()
        }.build()
        client = SamsungTvClient(http, remote)
        tv = SamsungTvProtocol.device("localhost", info).copy(port = server.port)
    }

    @After fun tearDown() { server.shutdown() }

    private fun remoteReply(event: String = "ms.channel.connect", token: String? = "saved-token") {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"event":"ms.remote.touchEnable"}""")
                val data = JSONObject().apply { token?.let { put("token", it) } }
                webSocket.send(JSONObject().put("event", event).put("data", data).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) { messages.add(text) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
        }))
    }

    @Test fun metadataProvidesStableIdentityAndMacFromScan() {
        val original = SamsungTvProtocol.device("192.168.1.50", info)
        val moved = SamsungTvProtocol.device("10.0.0.3", info)
        assertEquals(DeviceKind.SamsungTv, original.kind)
        assertTrue(original.matches(moved))
        assertEquals(original.tokenKey, moved.tokenKey)
        assertEquals("AA:BB:CC:DD:EE:FF", original.macAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", moved.macAddress)
        assertFalse(original.matches(original.copy(kind = DeviceKind.Computer)))
        assertFalse(original.matches(original.copy(deviceId = "uuid:another-tv")))
    }

    @Test fun tvNamesDecodeQuotesAndPreserveScreenSize() {
        assertEquals("55\" Samsung TV", SamsungTvProtocol.cleanName("55&quot; Samsung TV"))
        assertEquals("55\" Samsung TV", SamsungTvProtocol.cleanName("55\" Samsung TV"))
        assertEquals("55\" Samsung TV", SamsungTvProtocol.cleanName("55&#34; Samsung TV"))
        assertEquals("55\" Crystal UHD", SamsungTvProtocol.cleanName("55&quot; Crystal UHD"))
        assertEquals("Living room & TV", SamsungTvProtocol.cleanName("Living room &amp; TV"))
        assertEquals("Samsung 55 TV", SamsungTvProtocol.cleanName("Samsung 55 TV"))
        info.getJSONObject("device").put("name", "55&quot; Samsung TV")
        assertEquals("55\" Samsung TV", SamsungTvProtocol.device("localhost", info).name)
    }

    @Test fun discoveryAcceptsSamsungAndRendererRepliesAndIgnoresOtherDevices() {
        assertTrue(SamsungTvProtocol.isDiscoveryResponse("HTTP/1.1 200 OK\r\nSERVER: Samsung TV\r\nST: urn:dial-multiscreen-org:service:dial:1\r\n"))
        assertTrue(SamsungTvProtocol.isDiscoveryResponse("HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"))
        assertFalse(SamsungTvProtocol.isDiscoveryResponse("HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n"))
        assertFalse(SamsungTvProtocol.isDiscoveryResponse("NOTIFY * HTTP/1.1\r\nSERVER: Samsung TV\r\n"))
    }

    @Test fun pairingSkipsStartupEventsAndReturnsTokenWithoutSendingPower() = runBlocking {
        remoteReply()
        assertEquals("saved-token", client.pair(tv))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("Tml4ZGVjaw==", request.requestUrl!!.queryParameter("name"))
        assertNull(request.requestUrl!!.queryParameter("token"))
        assertTrue(messages.isEmpty())
    }

    @Test fun cancellingPairingClosesPendingConnection() = runBlocking {
        val opened = CompletableDeferred<Unit>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
        }))
        val pairing = async { client.pair(tv) }
        withTimeout(5_000) { opened.await() }
        pairing.cancelAndJoin()
        assertTrue(pairing.isCancelled)
    }

    @Test fun deniedPairingReportsActionableError() = runBlocking {
        remoteReply("ms.channel.unauthorized", null)
        try { client.pair(tv); fail("Expected denied pairing") }
        catch (error: IOException) { assertTrue(error.message!!.contains("Allow")) }
    }

    @Test fun pairingRequiresTokenRatherThanSavingEmptyGrant() = runBlocking {
        remoteReply(token = null)
        try { client.pair(tv); fail("Expected missing token") }
        catch (error: IOException) { assertTrue(error.message!!.contains("token")) }
    }

    @Test fun powerUsesSavedTokenAndSendsPythonCompatibleRemoteKey() = runBlocking {
        remoteReply(token = null) // The TV need not reissue a token on subsequent connections.
        client.sendKey(tv, "existing-token", TV_POWER_TOGGLE)
        assertEquals("existing-token", server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("token"))
        val command = JSONObject(messages.poll(2, TimeUnit.SECONDS)!!)
        assertEquals("ms.remote.control", command.getString("method"))
        assertEquals("KEY_POWER", command.getJSONObject("params").getString("DataOfCmd"))
        assertEquals("Click", command.getJSONObject("params").getString("Cmd"))
    }

    @Test fun standbyTvReceivesWebSocketPowerToggle() = runBlocking {
        info.getJSONObject("device").put("PowerState", "standby")
        assertEquals(DeviceStatus.Standby, client.check(tv, "token").status)
        remoteReply(token = null)
        client.sendKey(tv, "token", TV_POWER_TOGGLE)
        assertEquals("token", server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("token"))
        val command = JSONObject(messages.poll(2, TimeUnit.SECONDS)!!)
        val params = command.getJSONObject("params")
        assertEquals("ms.remote.control", command.getString("method"))
        assertEquals("KEY_POWER", params.getString("DataOfCmd"))
        assertEquals("Click", params.getString("Cmd"))
        assertEquals("false", params.getString("Option"))
        assertEquals("SendRemoteKey", params.getString("TypeOfRemote"))
    }

    @Test fun differentIdentityCannotReceivePowerToggle() = runBlocking {
        info.getJSONObject("device").put("id", "uuid:another-tv")
        try { client.sendKey(tv, "token", TV_POWER_TOGGLE); fail("Expected identity mismatch") }
        catch (error: IOException) { assertTrue(error.message!!.contains("different TV")) }
        assertEquals(0, server.requestCount)
    }

    @Test fun statusFollowsHttpsPowerState() {
        for (value in listOf("standby", "off", "on", "")) {
            info.getJSONObject("device").put("PowerState", value)
            val check = client.check(tv, "token")
            assertEquals(when (value) {
                "on" -> DeviceStatus.Online
                "standby", "off" -> DeviceStatus.Standby
                else -> DeviceStatus.Unknown
            }, check.status)
            assertEquals("https", metadataUrl!!.scheme)
            assertEquals(8002, metadataUrl!!.port)
            assertEquals("/api/v2/", metadataUrl!!.encodedPath)
            assertEquals(when (value) {
                "standby", "off" -> DevicePowerState.Standby
                "on" -> DevicePowerState.On
                else -> DevicePowerState.Unknown
            }, check.powerState)
        }
        unavailable = true
        val check = client.check(tv, "token")
        assertEquals(DeviceStatus.Offline, check.status)
        assertEquals(DevicePowerState.Unknown, check.powerState)
    }

    @Test fun navigationAndVolumeSendRequestedKeysOverPairedWebSocket() = runBlocking {
        for (key in listOf("KEY_UP", "KEY_DOWN", "KEY_LEFT", "KEY_RIGHT", "KEY_ENTER", "KEY_RETURN", "KEY_VOLUP", "KEY_VOLDOWN", "KEY_MUTE")) {
            remoteReply(token = null)
            client.sendKey(tv, "remote-token", key)
            assertEquals("remote-token", server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("token"))
            val command = JSONObject(messages.poll(2, TimeUnit.SECONDS)!!)
            assertEquals("ms.remote.control", command.getString("method"))
            assertEquals(key, command.getJSONObject("params").getString("DataOfCmd"))
            assertEquals("Click", command.getJSONObject("params").getString("Cmd"))
        }
    }

    @Test fun standbyRejectsNavigationWithoutSendingOrTogglingPower() = runBlocking {
        info.getJSONObject("device").put("PowerState", "standby")
        try { client.sendKey(tv, "token", "KEY_UP"); fail("Expected standby failure") }
        catch (error: IOException) { assertTrue(error.message!!.contains("Turn on")) }
        assertEquals(0, server.requestCount)
        try { client.sendKey(tv, "token", "KEY_UNSUPPORTED"); fail("Expected unsupported key") }
        catch (_: IllegalArgumentException) { }
        assertEquals(0, server.requestCount)
    }

    @Test fun refreshExposesPowerCommandOnlyWithToken() {
        assertTrue(client.check(tv, null).commands.isEmpty())
        assertEquals(listOf(TV_POWER_TOGGLE) + TV_REMOTE_KEYS, client.check(tv, "token").commands)
    }

    private fun fixture() = JSONObject("""{"device":{"type":"Samsung SmartTV","id":"uuid:TV-123","name":"Living room","wifiMac":"aa:bb:cc:dd:ee:ff","PowerState":"on"}}""")
}

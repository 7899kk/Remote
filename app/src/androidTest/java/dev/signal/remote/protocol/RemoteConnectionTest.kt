package dev.signal.remote.protocol

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.signal.remote.protocol.firetv.FireTvRemoteClient
import dev.signal.remote.protocol.samsung.SamsungTvRemoteClient
import java.net.InetAddress
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteConnectionTest {
    private val local = InetAddress.getLoopbackAddress()
    private val ca = HeldCertificate.Builder().certificateAuthority(1).commonName("Fixture CA").build()
    private val leaf = HeldCertificate.Builder().commonName("Fixture TV").signedBy(ca).build()

    @Test
    fun samsungPairsWithoutTokenAndReconnectsWithItsSavedKey() = runBlocking {
        val newCommands = java.util.concurrent.LinkedBlockingQueue<String>()
        val remotePath = "/api/v2/channels/samsung.remote.control"
        server(object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl?.encodedPath != remotePath) return MockResponse().setResponseCode(404)
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                        webSocket.send("""{"event":"ms.channel.connect","data":{"id":"phone","clients":[{"id":"phone"}]}}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val event = JSONObject(text).optJSONObject("params")?.optString("event")
                        if (event == "ed.installedApp.get") {
                            webSocket.send("""{"event":"ed.installedApp.get","data":{"data":[{"appId":"fixture.app","name":"Fixture App"}]}}""")
                        } else newCommands.add(text)
                    }
                })
            }
        }).use { tv ->
            val device = TvDevice("Fixture TV", local.hostAddress!!, TvPlatform.Samsung)
            val client = SamsungTvRemoteClient(device, SocketFactory.getDefault(), securePort = tv.port)
            val pairing = try {
                withTimeout(10_000) { client.pair({}, { error("The modern remote should never ask for a PIN") }) }
                    .also { checkSamsungSession(client, it, newCommands) }
            } finally {
                client.close()
            }
            assertEquals("", pairing.token)
            assertEquals(fingerprint(leaf.certificate), pairing.fingerprint)
            val reopened = SamsungTvRemoteClient(device, SocketFactory.getDefault(), securePort = tv.port)
            try {
                checkSamsungSession(reopened, pairing, newCommands)
            } finally {
                reopened.close()
            }
        }
    }

    @Test
    fun fireTvDisplaysPinVerifiesItAndAcceptsCommandsWithTheSavedKey() = runBlocking {
        val command = CompletableDeferred<RecordedRequest>()
        server(object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/v1/FireTV/pin/display" -> MockResponse().setBody("{}")
                "/v1/FireTV/pin/verify" ->
                    if (JSONObject(request.body.readUtf8()).optString("pin") == "4321") {
                        MockResponse().setBody("""{"description":"fixture-fire-token"}""")
                    } else MockResponse().setResponseCode(401)
                "/v1/FireTV/status" ->
                    if (request.getHeader("X-Client-Token") == "fixture-fire-token") MockResponse().setBody("{}")
                    else MockResponse().setResponseCode(401)
                "/v1/FireTV/keyboard" -> {
                    command.complete(request)
                    MockResponse().setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }).use { tv ->
            val client = FireTvRemoteClient(local.hostAddress!!, SocketFactory.getDefault(), securePort = tv.port)
            try {
                val credentials = withTimeout(10_000) {
                    client.pair({ assertEquals(PairingPrompt.FireTvPin, it) }, { "4321" })
                }
                assertEquals(fingerprint(leaf.certificate), credentials.fingerprint)
                val ready = CompletableDeferred<Unit>()
                val session = launch { client.connect(credentials) { ready.complete(Unit) } }
                try {
                    withTimeout(10_000) { ready.await() }
                    assertTrue(client.sendText("Hello"))
                    val received = withTimeout(10_000) { command.await() }
                    assertEquals("fixture-fire-token", received.getHeader("X-Client-Token"))
                    assertTrue(received.requestLine.endsWith("HTTP/1.1"))
                } finally {
                    session.cancelAndJoin()
                }
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun savedAndFirstUsePinsRejectChangedLeafKeys() {
        val chain = arrayOf(leaf.certificate, ca.certificate)
        val firstUse = TvTrust("").apply { checkServerTrusted(chain, "RSA") }
        val saved = TvTrust(firstUse.peerKey).apply { checkServerTrusted(chain, "RSA") }
        for (trust in listOf(firstUse, saved)) {
            val failure = assertThrows(CertificateException::class.java) {
                trust.checkServerTrusted(arrayOf(ca.certificate), "RSA")
            }
            assertTrue(failure.causedByTrustChange())
        }
    }

    @Test
    fun credentialFreeDiscoveryCanProbeDifferentTvKeys() {
        val discovery = TvTrust("", pinOnFirstUse = false)
        discovery.checkServerTrusted(arrayOf(leaf.certificate, ca.certificate), "RSA")
        discovery.checkServerTrusted(arrayOf(ca.certificate), "RSA")
        assertEquals(fingerprint(ca.certificate), discovery.peerKey)
    }

    @Test
    fun discoveryAndAppLaunchAcceptOnlyExpectedIdentifiers() {
        assertTrue("192.168.0.8".isLocalNetworkAddress())
        assertTrue("fd00::8".isLocalNetworkAddress())
        for (address in listOf("127.0.0.1", "203.0.113.8", "example.test", "ab.cd.ef.cafe", "999.10.10.10")) {
            assertTrue(!address.isLocalNetworkAddress())
        }
        assertEquals("Fixture", tvInstalledApp("fixture.app", "Fixture")?.label)
        for (id in listOf("..", "fixture/app", "%2e%2e", "fixture?token=other")) {
            assertEquals(null, tvInstalledApp(id, "Fixture"))
        }
    }

    private suspend fun checkSamsungSession(
        client: SamsungTvRemoteClient,
        credentials: Credentials,
        commands: java.util.concurrent.BlockingQueue<String>
    ) = kotlinx.coroutines.coroutineScope {
        val ready = CompletableDeferred<Unit>()
        val session = launch { client.connect(credentials) { ready.complete(Unit) } }
        try {
            withTimeout(10_000) { ready.await() }
            assertTrue(client.sendKey(RemoteKey.Home))
            val message = commands.poll(5, TimeUnit.SECONDS) ?: error("Samsung did not receive the Home key")
            assertEquals("KEY_HOME", JSONObject(message).getJSONObject("params").getString("DataOfCmd"))
            val apps = withTimeout(5_000) { client.installedApps.first { it.isNotEmpty() } }
            assertEquals(listOf("fixture.app"), apps.map(TvInstalledApp::id))
            assertTrue(client.launchApp(apps.single().id))
            val launchFrame = commands.poll(5, TimeUnit.SECONDS) ?: error("Samsung did not receive the app launch")
            val params = JSONObject(launchFrame).getJSONObject("params")
            assertEquals("ed.apps.launch", params.getString("event"))
            assertEquals("fixture.app", params.getJSONObject("data").getString("appId"))
        } finally {
            session.cancelAndJoin()
        }
    }

    private fun server(routes: Dispatcher) = MockWebServer().apply {
        val tls = HandshakeCertificates.Builder().heldCertificate(leaf, ca.certificate).build()
        useHttps(tls.sslSocketFactory(), false)
        dispatcher = routes
        start(local, 0)
    }
}

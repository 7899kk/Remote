package dev.signal.remote.protocol.samsung

import java.util.Base64
import javax.net.SocketFactory
import android.net.Network
import dev.signal.remote.protocol.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class SamsungTvRemoteClient internal constructor(
    private val device: TvDevice,
    private val socketFactory: SocketFactory,
    private val securePort: Int = 8002,
    private val plainPort: Int = 8001,
    /** The user asked for the code the TV shows, so skip the Allow box request. */
    private val pinOnly: Boolean = false,
    private val expectedFingerprint: String = ""
) : TvRemoteController {
    constructor(device: TvDevice, network: Network, pinOnly: Boolean = false, expectedFingerprint: String = "") :
        this(device, network.socketFactory, pinOnly = pinOnly, expectedFingerprint = expectedFingerprint)

    private val lock = Any()
    private var closed = false
    @Volatile private var active: Session? = null
    private var playNext = true
    private var keyboardStarted = false
    private val client = baseClient.newBuilder().socketFactory(socketFactory).build()
    // The local app API must answer or fail fast, so a tile tap never looks ignored.
    private val localClient = client.newBuilder()
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val feedback = MutableSharedFlow<String>(extraBufferCapacity = 1)
    override val commandFeedback = feedback.asSharedFlow()
    // The TV's own app list, filled once the control channel is authorized.
    private val appsState = MutableStateFlow<List<TvInstalledApp>>(emptyList())
    override val installedApps: Flow<List<TvInstalledApp>> = appsState
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var liveToken = ""
    private val appsLoadedState = MutableStateFlow(false)
    override val appsLoaded: Flow<Boolean> = appsLoadedState
    private var appsPoll: kotlinx.coroutines.Job? = null
    /** The TV certificate the pairing accepted, needed for the TLS app list. */
    @Volatile private var peerKey = ""
    private val pinClient = SamsungPinClient(device.address, client)
    @Volatile private var usePin = false

    override suspend fun pair(
        onPrompt: suspend (PairingPrompt) -> Unit,
        requestCode: suspend () -> String
    ): Credentials {
        if (pinOnly) return pairWithPin(onPrompt, requestCode)
        var rejected = false
        val transports = if (expectedFingerprint.isEmpty()) listOf(true, false) else listOf(true)
        for (name in listOf(REMOTE_APP_NAME, newClientName())) {
            for (secure in transports) {
                val session = start(secure, Credentials(fingerprint = expectedFingerprint, clientName = name), pairing = true)
                try {
                    // The TV initiates the Allow exchange. Keep the approved socket for connect().
                    return awaitApproval(session, onPrompt)
                } catch (error: Exception) {
                    session.socket.cancel()
                    when (error) {
                        is PairingRejected -> {
                            rejected = true
                            break
                        }
                        is EndpointUnavailable -> continue
                        else -> throw error
                    }
                }
            }
        }
        if (rejected) throw PairingRejected()
        if (expectedFingerprint.isNotEmpty()) throw TvUnreachable()
        return pairWithPin(onPrompt, requestCode)
    }

    private suspend fun pairWithPin(
        onPrompt: suspend (PairingPrompt) -> Unit,
        requestCode: suspend () -> String
    ): Credentials = pinClient.pair(onPrompt, requestCode).also { usePin = true }

    private suspend fun awaitApproval(session: Session, onPrompt: suspend (PairingPrompt) -> Unit): Credentials {
        try {
            withTimeout(15_000) { session.opened.await() }
        } catch (error: TimeoutCancellationException) {
            throw EndpointUnavailable(error)
        }
        // Show the allow instruction at once, so the phone never looks idle.
        if (!session.authorized.isCompleted) onPrompt(PairingPrompt.TvApproval)
        return try {
            // The TV keeps its box up for about 30 s. Wait longer, so a slow answer still counts.
            awaitAuthorized(session, 60_000)
        } catch (_: TimeoutCancellationException) {
            throw CodeExpired()
        }
    }

    /**
     * Waits for the TV to allow this phone. Tizen sends the token in its own
     * ms.channel.connect message after the Allow box, so the phone sends nothing.
     */
    private suspend fun awaitAuthorized(session: Session, timeoutMs: Long): Credentials =
        withTimeout(timeoutMs) { session.authorized.await() }

    override suspend fun connect(credentials: Credentials, onReady: suspend (Credentials) -> Unit) {
        if (credentials.token.startsWith(SamsungPinClient.PREFIX)) {
            usePin = true
            return pinClient.connect(credentials, onReady)
        }
        val secure = credentials.fingerprint.isNotEmpty()
        if (!secure && credentials.token.isNotEmpty()) throw PairingRejected()
        // Reuse the pairing socket. Saved TLS credentials always reconnect over TLS.
        var session = active?.takeIf { !it.finished.isCompleted } ?: start(secure, credentials)
        val authorization = try {
            authorize(session)
        } catch (error: EndpointUnavailable) {
            if (secure) throw error
            session.socket.cancel()
            session = start(!secure, credentials)
            authorize(session)
        }
        peerKey = authorization.fingerprint.ifBlank { peerKey }
        onReady(authorization)
        liveToken = authorization.token
        // Load the installed apps in the background so the Apps tab fills without a tap,
        // then keep the list fresh while the connection lives.
        refreshApps()
        startAppsPoll()
        session.finished.await()
    }

    /**
     * Reads the app list the TV publishes on its local API, then repeats once a minute
     * while the connection lives, so an app installed on the TV shows up here too.
     */
    override fun refreshApps() {
        val token = liveToken
        send(JSONObject().put("event", "ed.installedApp.get").put("to", "host")
            .put("data", JSONObject()), "ms.channel.emit")
        appScope.launch {
            val list = fetchAppsWithRetry(token)
            // An empty answer still counts as loaded, so the phone stops saying "waiting".
            if (list.isNotEmpty()) appsState.value = list
            appsLoadedState.value = true
        }
    }

    /** The TV needs a moment after pairing before it serves its app list, so ask a few times. */
    private suspend fun fetchAppsWithRetry(token: String): List<TvInstalledApp> {
        repeat(3) { attempt ->
            val list = runCatching { fetchInstalledApps(device.address, token) }.getOrDefault(emptyList())
            if (list.isNotEmpty()) return list
            if (attempt < 2) delay(1_500L shl attempt)
        }
        return emptyList()
    }

    /** Repeats the app list once a minute, so an app installed later still shows up. */
    private fun startAppsPoll() {
        if (appsPoll?.isActive == true) return
        appsPoll = appScope.launch {
            while (true) {
                delay(60_000)
                val list = runCatching { fetchAppsWithRetry(liveToken) }.getOrDefault(emptyList())
                if (list.isNotEmpty()) appsState.value = list
                appsLoadedState.value = true
            }
        }
    }

    /** Starts an app by its own id. The control channel is tried first, then the local API. */
    override fun launchApp(id: String): Boolean {
        if (usePin || !id.isTvAppId()) return false
        if (launchOverChannel(id)) return true
        val host = device.address
        appLauncher.execute {
            val started = runCatching { postApp(host, id) }.getOrDefault(false)
            if (!started) feedback.tryEmit("The TV did not open that app. Check that it is installed.")
        }
        return true
    }

    private suspend fun authorize(session: Session): Credentials = try {
        awaitAuthorized(session, 15_000)
    } catch (_: TimeoutCancellationException) {
        throw TvUnreachable()
    }

    private fun start(tls: Boolean, credentials: Credentials, pairing: Boolean = false): Session {
        val trust = TvTrust(credentials.fingerprint)
        val builder = client.newBuilder()
        // Older Samsung firmware associates an approved token with the original app name.
        val clientName = credentials.clientName.ifBlank { "Signal Remote" }
        val url = HttpUrl.Builder()
            .scheme(if (tls) "https" else "http").host(device.address).port(if (tls) securePort else plainPort)
            .addPathSegments("api/v2/channels/samsung.remote.control")
            .addQueryParameter("name", Base64.getEncoder().encodeToString(clientName.encodeToByteArray()))
            .apply { if (tls && credentials.token.isNotEmpty()) addQueryParameter("token", credentials.token) }
            .build()
        // The URL carries the name and the token. The TV does the rest and answers with
        // its own ms.channel.connect message, exactly as it does for other remote apps.
        val session = Session(pairing)
        if (tls) {
            builder.sslSocketFactory(trust.context().socketFactory, trust)
                .hostnameVerifier { host, _ -> host == url.host }
        }
        synchronized(lock) {
            if (closed) throw CancellationException()
            active = session
            session.socket = builder.build().newWebSocket(
                Request.Builder().url(url).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        session.opened.complete(Unit)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.length > MaxAppListBytes) return
                        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                        session.heard = true
                        when (message.optString("event")) {
                            "ms.channel.connect" -> {
                                val data = message.optJSONObject("data")
                                if (data != null && !matchesChannelClient(data)) return
                                val token = data?.optString("token").orEmpty()
                                    .takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
                                session.authorized.complete(Credentials(
                                    fingerprint = trust.peerKey,
                                    token = if (tls) token.ifBlank { credentials.token } else "",
                                    clientName = clientName
                                ))
                            }
                            "ed.installedApp.get" -> {
                                if (!session.authorized.isCompleted || session.finished.isCompleted) return
                                val data = message.optJSONObject("data")
                                val items = data?.optJSONArray("data") ?: data?.optJSONArray("apps")
                                    ?: message.optJSONArray("data") ?: return
                                val apps = parseApps(items)
                                if (apps.isNotEmpty()) appsState.value = apps
                                appsLoadedState.value = true
                            }
                            // The TV said no. While pairing, a new device name asks again.
                            "ms.channel.unauthorized" -> session.fail(PairingRejected())
                            // "No Authorized" is the normal answer before Allow on newer firmware,
                            // so keep waiting. The text is kept for the test screen and logs.
                            "ms.error" -> session.tvError = message.optJSONObject("data")
                                ?.optString("message").orEmpty()
                            "ms.channel.timeOut" -> session.fail(
                                if (session.authorized.isCompleted) IOException("TV connection timed out") else CodeExpired()
                            )
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        session.closedByTv(code)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        session.closedByTv(code)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val error = when {
                            t.causedByTrustChange() -> TrustChanged()
                            response?.code in listOf(401, 403) -> PairingRejected()
                            t is IOException && !session.authorized.isCompleted &&
                                (!session.opened.isCompleted || session.pairing) &&
                                (t !is SSLException || credentials.fingerprint.isEmpty()) -> EndpointUnavailable(t)
                            else -> t
                        }
                        session.fail(error)
                    }
                }
            )
        }
        return session
    }

    private fun matchesChannelClient(data: JSONObject): Boolean {
        val id = data.optString("id")
        val clients = data.optJSONArray("clients") ?: return true
        if (id.isBlank() || id == "null" || clients.length() == 0) return true
        return (0 until clients.length()).any { clients.optJSONObject(it)?.optString("id") == id }
    }

    override fun sendKey(key: RemoteKey): Boolean {
        if (usePin) return pinClient.sendKey(key)
        val command = if (key.samsungAlternate != null && !playNext) key.samsungAlternate else key.samsung
        val sent = send(JSONObject().put("Cmd", "Click").put("DataOfCmd", command)
            .put("Option", "false").put("TypeOfRemote", "SendRemoteKey"))
        if (sent && key == RemoteKey.PlayPause) playNext = !playNext
        return sent
    }

    override val supportsText: Boolean get() = !usePin

    // SendInputString takes the complete field value. The TV replaces the whole text,
    // so the app must send the full string, not only the new letters.
    override val replacesText: Boolean get() = true

    override val supportsApps: Boolean get() = !usePin

    /**
     * Opens a streaming app on the TV. The request goes over the open control channel first
     * (ed.apps.launch), then through the TV's local REST API. When no known ID matches, the
     * installed app list is searched by name, which is how Disney+ Hotstar is found.
     */
    override fun launchApp(app: TvApp): Boolean {
        if (usePin) return false
        val host = device.address
        // The open control channel starts the app without any extra pairing.
        var started = app.samsungIds.any { launchOverChannel(it) }
        appLauncher.execute {
            try {
                if (!started) {
                    for (id in app.samsungIds) {
                        if (runCatching { postApp(host, id) }.getOrDefault(false)) {
                            started = true
                            break
                        }
                    }
                }
                if (!started) {
                    // Region builds ship different app IDs, so the installed list is the last source.
                    val installed = runCatching { fetchInstalledApps(host, liveToken) }.getOrDefault(emptyList())
                    val found = installed.firstOrNull { name ->
                        name.label.contains(app.match, ignoreCase = true)
                    }?.id
                    if (found != null) {
                        started = launchOverChannel(found) ||
                            runCatching { postApp(host, found) }.getOrDefault(false)
                    }
                }
                if (started) feedback.tryEmit("Opening ${app.label} on your TV…")
                else feedback.tryEmit("${app.label} did not open. Check that it is installed on your TV.")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
        return true
    }

    /** ed.apps.launch asks a Tizen TV to start an app without any extra pairing. */
    private fun launchOverChannel(appId: String): Boolean =
        send(JSONObject().put("event", "ed.apps.launch").put("to", "host")
            .put("data", JSONObject().put("appId", appId).put("action_type", "NATIVE_LAUNCH")), "ms.channel.emit")

    private fun postApp(host: String, id: String): Boolean =
        postApp(host, id, tls = peerKey.isNotBlank())

    private fun postApp(host: String, id: String, tls: Boolean): Boolean = runCatching {
        val url = HttpUrl.Builder().scheme(if (tls) "https" else "http").host(host)
            .port(if (tls) securePort else plainPort)
            .addPathSegments("api/v2/applications").addPathSegment(id).build()
        val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody()).apply {
            if (tls && liveToken.isNotBlank()) header("Authorization", "Bearer $liveToken")
        }.build()
        appsClient(tls).newCall(request).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    /** Newer firmware serves the app list over TLS only. Older firmware answers on plain 8001. */
    private fun appsClient(tls: Boolean): OkHttpClient {
        if (!tls || peerKey.isBlank()) return localClient
        val trust = TvTrust(peerKey)
        return client.newBuilder()
            .sslSocketFactory(trust.context().socketFactory, trust)
            .hostnameVerifier { host, _ -> host == device.address }
            .callTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun installedAppsRequest(host: String, token: String, tls: Boolean): Request.Builder {
        val url = HttpUrl.Builder().scheme(if (tls) "https" else "http").host(host)
            .port(if (tls) securePort else plainPort)
            .addPathSegments("api/v2/applications")
            .addQueryParameter("visible", "true")
            .build()
        return Request.Builder().url(url).apply {
            // Newer Tizen firmware wants the pairing token on its local API as well.
            header("Accept", "application/json")
            if (tls && token.isNotEmpty()) header("Authorization", "Bearer $token")
        }
    }

    /**
     * Every app the TV shows in its own launcher, newest firmware first. A TV that
     * refuses the list simply returns nothing, and the known shortcuts stay in place.
     */
    private fun fetchInstalledApps(host: String, token: String): List<TvInstalledApp> =
        fetchInstalledApps(host, token, tls = peerKey.isNotBlank())

    private fun fetchInstalledApps(host: String, token: String, tls: Boolean): List<TvInstalledApp> {
        if (tls && peerKey.isBlank()) return emptyList()
        val text = runCatching {
            appsClient(tls).newCall(installedAppsRequest(host, token, tls).build()).execute()
                .use { response ->
                    if (!response.isSuccessful) return@use ""
                    val bytes = response.peekBody(MaxAppListBytes + 1L).bytes()
                    if (bytes.size <= MaxAppListBytes) bytes.decodeToString() else ""
                }
        }.getOrDefault("")
        if (text.isBlank()) return emptyList()
        val array = runCatching {
            if (text.trimStart().startsWith("[")) JSONArray(text)
            else JSONObject(text).let { it.optJSONArray("data") ?: it.optJSONArray("apps") }
        }.getOrNull() ?: return emptyList()
        return parseApps(array)
    }

    private fun parseApps(array: JSONArray): List<TvInstalledApp> =
        (0 until array.length()).asSequence()
            .mapNotNull(array::optJSONObject)
            .mapNotNull { item ->
                val id = item.optString("appId", item.optString("id"))
                tvInstalledApp(id, item.optString("name", item.optString("appName")))
            }
            .distinctBy(TvInstalledApp::id)
            .toList()

    private val TvApp.samsungIds: List<String>
        get() = when (this) {
            TvApp.Netflix -> listOf("3201907018807", "11101200001")
            TvApp.PrimeVideo -> listOf("3201910019365", "3201512006785")
            TvApp.YouTube -> listOf("111299001912")
            // Hotstar IDs differ by region, so the installed list is the only safe source.
            TvApp.Hotstar -> emptyList()
        }

    override fun sendText(text: String): Boolean {
        // An empty string is a valid request: it clears the focused TV field.
        val clean = remoteText(text) ?: return false
        if (!supportsText) return false
        // The keyboard-open event is best effort. Some firmware ignores it but still takes the text.
        if (!keyboardStarted) {
            send(
                JSONObject().put("event", "custom.remote.textReceived").put("to", "broadcast"),
                "ms.channel.emit"
            )
            keyboardStarted = true
        }
        val sent = send(JSONObject()
            .put("Cmd", Base64.getEncoder().encodeToString(clean.encodeToByteArray()))
            .put("DataOfCmd", "base64").put("TypeOfRemote", "SendInputString"))
        // A failed send opens the keyboard again on the next character.
        if (!sent) keyboardStarted = false
        return sent
    }

    override fun finishText() {
        if (!keyboardStarted) return
        send(JSONObject().put("TypeOfRemote", "SendInputEnd"))
        keyboardStarted = false
    }

    private fun send(params: JSONObject, method: String = "ms.remote.control"): Boolean {
        val session = active ?: return false
        if (!session.authorized.isCompleted || session.finished.isCompleted) return false
        return session.socket.send(JSONObject().put("method", method).put("params", params).toString())
    }

    override fun close() = synchronized(lock) {
        closed = true
        pinClient.close()
        appScope.cancel()
        active?.socket?.cancel()
        active = null
    }

    private class Session(val pairing: Boolean) {
        lateinit var socket: WebSocket
        @Volatile var heard = false
        /** The last error text the TV sent, if any. */
        @Volatile var tvError = ""
        val opened = CompletableDeferred<Unit>()
        val authorized = CompletableDeferred<Credentials>()
        val finished = CompletableDeferred<Unit>()
        fun closedByTv(code: Int) {
            val error = IOException("TV closed the connection")
            fail(when {
                code == 1008 -> PairingRejected()
                pairing && !authorized.isCompleted -> EndpointUnavailable(error)
                else -> error
            })
        }
        fun fail(error: Throwable) {
            opened.completeExceptionally(error)
            authorized.completeExceptionally(error)
            finished.completeExceptionally(error)
        }
    }

    private class EndpointUnavailable(cause: Throwable) : IOException("TV unreachable", cause)

    private val appLauncher = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "samsung-app-launch").apply { isDaemon = true }
    }

    companion object {
        /**
         * A quick request to the TV's local API makes its network stack answer even in standby.
         * The connection screen calls this before it gives up on a sleeping TV.
         */
        suspend fun wake(address: String, socketFactory: SocketFactory, port: Int = 8001) =
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val client = baseClient.newBuilder().socketFactory(socketFactory)
                        .callTimeout(2, TimeUnit.SECONDS).build()
                    val url = HttpUrl.Builder().scheme("http").host(address).port(port)
                        .addPathSegment("api").addPathSegment("v2").addPathSegment("").build()
                    client.newCall(Request.Builder().url(url).get().build()).execute().close()
                }
                Unit
            }

        /** A name the TV has not seen, used after a refused request. */
        fun newClientName(): String =
            "$REMOTE_APP_NAME ${1000 + kotlin.random.Random.nextInt(9000)}"

        private const val MaxAppListBytes = 512 * 1024

        private val baseClient = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5, TimeUnit.SECONDS)
            .pingInterval(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

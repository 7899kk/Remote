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
    /** A random id made once per app install. The TV keeps this phone known across IP changes. */
    private val installId: String = ""
) : TvRemoteController {
    constructor(device: TvDevice, network: Network, pinOnly: Boolean = false, installId: String = "") :
        this(device, network.socketFactory, pinOnly = pinOnly, installId = installId)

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
        // A TV in standby ignores the request until its network stack wakes up.
        wake()
        // Some TVs never show the Allow box. The chosen path then asks for the code on screen.
        if (pinOnly) {
            try {
                return pairWithPin(onPrompt, requestCode)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // No PIN page on this TV, so fall through to the Allow box request.
            }
        }
        // Samsung saves the answer for each device name. A name the TV saw you deny never
        // shows the Allow box again, so the app then asks once with a new name. The TV sees
        // a new device and shows the request again.
        for (name in listOf(REMOTE_APP_NAME, newClientName())) {
            // New TVs answer on the secure port, older ones only on the plain port. Each port
            // gets its own try, so a TV that ignores the first request still shows Allow.
            for (secure in listOf(true, false)) {
                val session = try {
                    start(secure, Credentials(clientName = name), pairing = true)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    continue
                }
                try {
                    // Keep the authorized socket open so Samsung never needs two prompts.
                    return awaitApproval(session, onPrompt)
                } catch (error: Exception) {
                    session.socket.cancel()
                    if (error is CancellationException) throw error
                    // The channel opened but the TV stayed silent, and a refuse is final for
                    // this name. Either way the other port will not help; try the next name.
                    if (error is CodeExpired || error is PairingRejected) break
                }
            }
        }
        // No name was allowed. The TV then shows a four-digit PIN that the user types here.
        return pairWithPin(onPrompt, requestCode)
    }

    /** Opens the TV's PIN page, which shows a four-digit code on the TV screen. */
    private suspend fun pairWithPin(
        onPrompt: suspend (PairingPrompt) -> Unit,
        requestCode: suspend () -> String
    ): Credentials {
        usePin = true
        return pinClient.pair(onPrompt, requestCode)
    }

    private suspend fun awaitApproval(session: Session, onPrompt: suspend (PairingPrompt) -> Unit): Credentials {
        try {
            withTimeout(10_000) { session.opened.await() }
        } catch (error: TimeoutCancellationException) {
            throw EndpointUnavailable(error)
        }
        // Show the allow instruction at once, so the phone never looks idle.
        if (!session.authorized.isCompleted) onPrompt(PairingPrompt.TvApproval)
        return try {
            awaitAuthorized(session, 25_000)
        } catch (_: TimeoutCancellationException) {
            throw CodeExpired()
        }
    }

    /** A plain local API call wakes a Samsung TV that is in standby. Failure is harmless. */
    private suspend fun wake() = wake(device.address, socketFactory, plainPort)

    /**
     * Waits for the TV's allow answer and sends the client connect frame once.
     * Newer Tizen firmware (2024 and later) keeps the control channel silent until the
     * client asks to connect, which is why the TV showed no allow request before.
     * The frame must go out one time only. A repeated request makes Tizen dismiss the
     * Allow box, so the phone then never gets an answer.
     */
    private suspend fun awaitAuthorized(session: Session, timeoutMs: Long): Credentials {
        val frame = session.register
        if (frame != null && !session.authorized.isCompleted) {
            // The socket must be open before the frame can go out.
            try {
                withTimeout(minOf(10_000L, timeoutMs)) { session.opened.await() }
            } catch (error: TimeoutCancellationException) {
                throw EndpointUnavailable(error)
            }
            if (!session.authorized.isCompleted) session.socket.send(frame)
        }
        return withTimeout(timeoutMs) { session.authorized.await() }
    }

    override suspend fun connect(credentials: Credentials, onReady: suspend (Credentials) -> Unit) {
        if (credentials.token.startsWith(SamsungPinClient.PREFIX)) {
            usePin = true
            return pinClient.connect(credentials, onReady)
        }
        val secure = credentials.fingerprint.isNotEmpty() || credentials.token.isNotEmpty()
        // A socket that the TV already closed is useless, so open a fresh one with the token.
        var session = active?.takeIf { !it.finished.isCompleted } ?: start(secure, credentials)
        val authorization = try {
            authorize(session)
        } catch (error: EndpointUnavailable) {
            // Firmware can serve the control channel on either port; a token is only ever sent over TLS.
            if (credentials.token.isNotEmpty()) throw error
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
        if (usePin || id.isBlank()) return false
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
        // Send the connect frame on both ports. Newer firmware keeps the channel silent until
        // the client asks to connect, and that is what makes the TV show the Allow box.
        val id = clientIdFor(clientName)
        val params = JSONObject()
            .put("deviceName", clientName)
            .put("deviceId", id)
            .put("id", id)
            .put("name", clientName)
            .put("type", "native")
        // An empty token string is rejected by some firmware. Send the field only when set.
        if (credentials.token.isNotEmpty()) params.put("token", credentials.token)
        val register = JSONObject()
            .put("method", "ms.channel.connect")
            .put("params", params)
            .toString()
        val session = Session(pairing, register)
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
                        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                        session.heard = true
                        when (message.optString("event")) {
                            "ms.channel.connect" -> {
                                val token = message.optJSONObject("data")?.optString("token")
                                    ?.takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
                                session.authorized.complete(Credentials(
                                    fingerprint = trust.peerKey,
                                    token = if (tls) token.ifBlank { credentials.token } else "",
                                    clientName = clientName
                                ))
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
                                (!session.opened.isCompleted || session.allowFallback) &&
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
            .put("data", JSONObject().put("appId", appId)), "ms.channel.emit")

    private fun postApp(host: String, id: String): Boolean =
        postApp(host, id, tls = false) || postApp(host, id, tls = true)

    private fun postApp(host: String, id: String, tls: Boolean): Boolean = runCatching {
        val url = HttpUrl.Builder().scheme(if (tls) "https" else "http").host(host)
            .port(if (tls) securePort else plainPort)
            .addPathSegments("api/v2/applications").addPathSegment(id).build()
        val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()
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
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }
    }

    /**
     * Every app the TV shows in its own launcher, newest firmware first. A TV that
     * refuses the list simply returns nothing, and the known shortcuts stay in place.
     */
    private fun fetchInstalledApps(host: String, token: String): List<TvInstalledApp> =
        fetchInstalledApps(host, token, tls = false).ifEmpty { fetchInstalledApps(host, token, tls = true) }

    private fun fetchInstalledApps(host: String, token: String, tls: Boolean): List<TvInstalledApp> {
        if (tls && peerKey.isBlank()) return emptyList()
        val text = runCatching {
            appsClient(tls).newCall(installedAppsRequest(host, token, tls).build()).execute()
                .use { response -> if (response.isSuccessful) response.body?.string().orEmpty() else "" }
        }.getOrDefault("")
        if (text.isBlank()) return emptyList()
        val array = runCatching { JSONObject(text).optJSONArray("data") }.getOrNull()
            ?: runCatching { org.json.JSONArray(text) }.getOrNull()
            ?: return emptyList()
        val seen = mutableSetOf<String>()
        return List(array.length()) { index -> array.optJSONObject(index) }.filterNotNull()
            .map { item ->
                val id = item.optString("appId", item.optString("id"))
                TvInstalledApp(id, item.optString("name", item.optString("appName")))
            }
            // System entries have an id but no name, and duplicates come from the firmware.
            .filter { it.id.isNotEmpty() && it.label.isNotEmpty() && seen.add(it.id) }
            .take(80)
    }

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

    private class Session(val allowFallback: Boolean, val register: String?) {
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
                allowFallback && !authorized.isCompleted -> EndpointUnavailable(error)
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

    /**
     * Stable per phone and name, so the TV can tell this remote apart from others.
     * The id never uses the TV address, so a new DHCP address keeps the saved pairing.
     * A new name still gets a new id, which clears a remembered Deny for the old name.
     */
    private fun clientIdFor(name: String): String {
        val base = installId.ifBlank { device.address }
        val key = if (name == REMOTE_APP_NAME) "AK Remote:$base" else "AK Remote:$base:$name"
        return java.util.UUID.nameUUIDFromBytes(key.encodeToByteArray()).toString()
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

        private val baseClient = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(5, TimeUnit.SECONDS)
            .pingInterval(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

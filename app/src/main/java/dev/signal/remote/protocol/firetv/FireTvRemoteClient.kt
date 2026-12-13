package dev.signal.remote.protocol.firetv

import android.net.Network
import dev.signal.remote.protocol.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Fire TV's local Lightning control API, using the PIN displayed on the TV to obtain its token. */
class FireTvRemoteClient internal constructor(
    private val address: String,
    socketFactory: SocketFactory,
    private val securePort: Int = 8080,
    private val dialPort: Int = 8009
) : TvRemoteController {
    constructor(device: TvDevice, network: Network) : this(device.address, network.socketFactory)

    private val http = OkHttpClient.Builder().socketFactory(socketFactory).proxy(Proxy.NO_PROXY)
        .connectTimeout(4, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS)
        .protocols(listOf(Protocol.HTTP_1_1))
        // Fire OS drops idle Lightning connections quickly, so reuse only briefly and retry a stale socket.
        .connectionPool(ConnectionPool(1, 4, TimeUnit.SECONDS))
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true).build()
    private val commands = Channel<Command>(64)
    private val feedback = MutableSharedFlow<String>(extraBufferCapacity = 1)
    override val commandFeedback = feedback.asSharedFlow()
    private val appsState = MutableStateFlow<List<TvInstalledApp>>(emptyList())
    override val installedApps: Flow<List<TvInstalledApp>> = appsState
    private val appsLoadedState = MutableStateFlow(false)
    override val appsLoaded: Flow<Boolean> = appsLoadedState
    private var appsPoll: kotlinx.coroutines.Job? = null
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transportLock = Any()
    private var inFlight: Call? = null
    private var closed = false
    @Volatile private var ready = false
    @Volatile private var clientToken = ""
    @Volatile private var peerKey = ""

    override val supportsText = true
    override val replacesText = true
    override fun supportsKey(key: RemoteKey): Boolean = keyCommand(key) != null

    override suspend fun pair(onPrompt: suspend (PairingPrompt) -> Unit, requestCode: suspend () -> String): Credentials {
        val trust = TvTrust("")
        val api = secureClient(trust)
        withWakeRetry {
            val response = request(api, endpoint("FireTV/pin/display"), JSONObject().put("friendlyName", REMOTE_APP_NAME))
            if (!response.success) throw IOException("Fire TV could not display a PIN (HTTP ${response.code})")
        }
        val peerKey = trust.peerKey.takeIf { it.isNotBlank() } ?: throw IOException("Fire TV did not present a certificate")
        val verifiedApi = secureClient(TvTrust(peerKey))
        onPrompt(PairingPrompt.FireTvPin)
        val token = withTimeoutOrNull(80_000) {
            var accepted: String? = null
            while (accepted == null) {
                val pin = requestCode()
                if (pin.matches(Regex("[0-9]{4}"))) {
                    val result = request(verifiedApi, endpoint("FireTV/pin/verify"), JSONObject().put("pin", pin))
                    if (result.code == 410) throw CodeExpired()
                    if (!result.success && result.code !in setOf(400, 401, 403, 422)) throw IOException("Fire TV could not verify the PIN")
                    if (result.success) {
                        accepted = runCatching { JSONObject(result.text).optString("description") }.getOrNull()
                            ?.takeIf { it.isNotBlank() && it.lowercase() !in setOf("null", "ok", "failed") &&
                                it.length <= 512 && it.all { ch -> ch in '!'..'~' } }
                    }
                }
                if (accepted == null) onPrompt(PairingPrompt.FireTvPin)
            }
            accepted
        } ?: throw CodeExpired()
        return Credentials(fingerprint = peerKey, token = token)
    }

    override suspend fun connect(credentials: Credentials, onReady: suspend (Credentials) -> Unit) {
        if (credentials.token.isBlank() || credentials.fingerprint.isBlank()) throw PairingRejected()
        val api = secureClient(TvTrust(credentials.fingerprint))
        peerKey = credentials.fingerprint
        clientToken = credentials.token
        // Background reconnects must not undo a Sleep or TV power command.
        awaitService(api, credentials.token)
        ready = true
        refreshApps()
        startAppsPoll()
        try {
            onReady(credentials)
            while (true) {
                val job = withTimeoutOrNull(12_000) { commands.receive() }
                if (job == null) {
                    checkStatus(api, credentials.token)
                    continue
                }
                var reply = try {
                    request(api, endpoint(job.path, job.action), job.payload, credentials.token)
                } catch (error: IOException) {
                    // Fire OS drops idle sockets without a close frame. One retry on a fresh socket
                    // keeps the remote working instead of tearing the whole session down.
                    currentCoroutineContext().ensureActive()
                    if (error is PairingRejected) throw error
                    delay(250)
                    runCatching { checkStatus(api, credentials.token) }
                    request(api, endpoint(job.path, job.action), job.payload, credentials.token)
                }
                if (reply.code in setOf(400, 415, 422)) {
                    // Some Fire OS builds only act on an explicit keyDownUp; others reject that body and
                    // want none, so retry the opposite form before reporting the key as unavailable.
                    val alternate = if (job.keyAction) JSONObject() else JSONObject().put("keyActionType", "keyDownUp")
                    reply = request(api, endpoint(job.path, job.action), alternate, credentials.token)
                }
                // Older Fire OS builds answer the keyboard call with an error but accept the
                // plain text call, so try that before the text is reported as not sent.
                if (job.path == "FireTV/keyboard" && !reply.success) {
                    reply = request(api, endpoint("FireTV/text"), job.payload, credentials.token)
                }
                if (reply.code == 401 || reply.code == 403 || reply.code >= 500) checkStatus(api, credentials.token)
                if (!reply.success) {
                    feedback.tryEmit(if (job.audio) {
                        "Choose your TV in Volume device if your Fire TV can’t control its speakers."
                    } else {
                        if (job.path == "FireTV/keyboard") "Focus the search field on your Fire TV and try again."
                        else "This command isn’t available on your Fire TV."
                    })
                }
            }
        } finally {
            ready = false
        }
    }

    /**
     * Fire TV sits in a standby that refuses Lightning connections until something wakes it, which is
     * why a saved stick often reports "Could not reach the TV" until the phone asks again. Wake it and
     * retry before surfacing the failure.
     */
    private suspend fun awaitService(api: OkHttpClient, token: String) {
        var failure: Exception? = null
        for (attempt in 0..2) {
            try {
                checkStatus(api, token)
                return
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (error is PairingRejected || error is CodeExpired || error.causedByTrustChange()) throw error
                failure = error
                if (attempt == 2) break
                if (attempt == 0) feedback.tryEmit("Waking your Fire TV…")
                wake()
                delay(1_000L shl attempt)
            }
        }
        throw failure ?: TvUnreachable()
    }

    /** Launches the TV's own remote receiver over DIAL, which also brings the stick out of standby. */
    private suspend fun wake() {
        val url = HttpUrl.Builder().scheme("http").host(address).port(dialPort)
            .addPathSegments("apps/FireTVRemote").build()
        try {
            request(http, url, sendApiKey = false, postEmpty = true)
        } catch (_: IOException) {
            // Some firmware does not expose the DIAL launch endpoint.
        }
        delay(600)
    }

    private suspend fun checkStatus(api: OkHttpClient, token: String) {
        val status = request(api, endpoint("FireTV/status"), token = token)
        if (status.code == 401 || status.code == 403) throw PairingRejected()
        val verified = if (status.code in setOf(404, 405)) {
            request(api, endpoint("media", "state"), token = token)
        } else status
        if (verified.code == 401 || verified.code == 403) throw PairingRejected()
        if (!verified.success) throw IOException("Fire TV remote service returned HTTP ${verified.code}")
    }

    private suspend fun withWakeRetry(action: suspend () -> Unit) {
        try {
            action()
        } catch (error: IOException) {
            if (error is PairingRejected || error is CodeExpired || error.causedByTrustChange()) throw error
            wake()
            delay(600)
            action()
        }
    }

    override val supportsApps: Boolean get() = ready

    /** Reads the apps that are installed on the stick, so each one gets a real shortcut. */
    override fun refreshApps() {
        val token = clientToken
        val key = peerKey
        if (token.isEmpty() || key.isEmpty()) return
        appScope.launch {
            val list = fetchAppsWithRetry(key, token)
            // An empty answer still counts as loaded, so the phone stops saying "waiting".
            if (list.isNotEmpty()) {
                appsState.value = list.map { (id, name) -> TvInstalledApp(id, name) }
            }
            appsLoadedState.value = true
        }
    }

    /** The stick needs a moment after pairing, so ask a few times before giving up. */
    private suspend fun fetchAppsWithRetry(key: String, token: String): List<Pair<String, String>> {
        repeat(3) { attempt ->
            val list = runCatching { installedApps(secureClient(TvTrust(key)), token) }
                .getOrDefault(emptyList())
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
                val token = clientToken
                val key = peerKey
                if (!ready || token.isEmpty() || key.isEmpty()) continue
                val list = runCatching { fetchAppsWithRetry(key, token) }.getOrDefault(emptyList())
                if (list.isNotEmpty()) {
                    appsState.value = list.map { (id, name) -> TvInstalledApp(id, name) }
                }
            }
        }
    }

    override fun launchApp(id: String): Boolean {
        val token = clientToken
        if (!ready || token.isEmpty() || peerKey.isEmpty() || !id.isTvAppId()) return false
        appLauncher.execute {
            runBlocking {
                if (!runCatching { launchPackage(secureClient(TvTrust(peerKey)), token, id) }.getOrDefault(false)) {
                    feedback.tryEmit("The Fire TV did not open that app. Check that it is installed.")
                }
            }
        }
        return true
    }

    /**
     * Opens a streaming app on the Fire TV over its own Lightning endpoint, which uses the
     * token from pairing. When that fails, the installed app list is searched by name and
     * DIAL is tried, so firmware that lacks the endpoint can still start the app.
     */
    override fun launchApp(app: TvApp): Boolean {
        val token = clientToken
        if (!ready || token.isEmpty() || peerKey.isEmpty()) return false
        appLauncher.execute {
            val api = secureClient(TvTrust(peerKey))
            runBlocking {
                for (pkg in app.fireTvPackages) {
                    if (runCatching { launchPackage(api, token, pkg) }.getOrDefault(false)) {
                        feedback.tryEmit("Opening ${app.label} on your Fire TV…")
                        return@runBlocking
                    }
                }
                val found = runCatching { installedApps(api, token) }.getOrDefault(emptyList())
                    .firstOrNull { (pkg, name) ->
                        pkg.contains(app.match, ignoreCase = true) || name.contains(app.match, ignoreCase = true)
                    }?.first
                if (found != null &&
                    runCatching { launchPackage(api, token, found) }.getOrDefault(false)
                ) {
                    feedback.tryEmit("Opening ${app.label} on your Fire TV…")
                    return@runBlocking
                }
                if (!runCatching { dialLaunch(app) }.getOrDefault(false)) {
                    feedback.tryEmit("${app.label} did not open. Check that it is installed on your Fire TV.")
                }
            }
        }
        return true
    }

    private fun appUrl(pkg: String): HttpUrl = HttpUrl.Builder().scheme("https").host(address).port(securePort)
        .addPathSegments("v1/FireTV/app").addPathSegment(pkg).build()

    private suspend fun launchPackage(api: OkHttpClient, token: String, pkg: String): Boolean =
        request(api, appUrl(pkg), token = token).success

    private suspend fun installedApps(api: OkHttpClient, token: String): List<Pair<String, String>> {
        val reply = request(api, endpoint("FireTV/appsV2"), token = token, limit = 512 * 1024)
        if (!reply.success) return emptyList()
        // Firmware answers either with a bare array or with an object that wraps one.
        val items = runCatching {
            val text = reply.text.trim()
            val array = if (text.startsWith("[")) JSONArray(text)
            else JSONObject(text).let { it.optJSONArray("apps") ?: it.optJSONArray("data") ?: JSONArray() }
            List(array.length()) { index -> array.optJSONObject(index) }
        }.getOrDefault(emptyList())
        return items.filterNotNull().mapNotNull { item ->
            if (!item.optBoolean("isInstalled", true)) return@mapNotNull null
            val pkg = item.optString("appId", item.optString("packageName", item.optString("package")))
            tvInstalledApp(pkg, item.optString("name", item.optString("title", item.optString("label"))))
                ?.let { it.id to it.label }
        }.distinctBy { it.first }
    }

    /** DIAL needs no token, and it is the last way to start an app on older Fire OS builds. */
    private suspend fun dialLaunch(app: TvApp): Boolean {
        for (name in app.dialNames) {
            val url = HttpUrl.Builder().scheme("http").host(address).port(dialPort)
                .addPathSegments("apps/$name").build()
            val reply = runCatching { request(http, url, sendApiKey = false, postEmpty = true) }.getOrNull()
            if (reply != null && reply.success) return true
        }
        return false
    }

    override fun sendKey(key: RemoteKey): Boolean =
        ready && keyCommand(key)?.let { commands.trySend(it).isSuccess } == true

    override fun sendText(text: String): Boolean {
        val clean = remoteText(text) ?: return false
        return ready && commands.trySend(
            Command("FireTV/keyboard", payload = JSONObject().put("text", clean))
        ).isSuccess
    }

    private fun keyCommand(key: RemoteKey): Command? {
        val action = when (key) {
            RemoteKey.Up -> "dpad_up"
            RemoteKey.Down -> "dpad_down"
            RemoteKey.Left -> "dpad_left"
            RemoteKey.Right -> "dpad_right"
            RemoteKey.Select -> "select"
            RemoteKey.Back -> "back"
            RemoteKey.Home -> "home"
            RemoteKey.Menu -> "menu"
            RemoteKey.Power, RemoteKey.TvPower -> "power"
            RemoteKey.Sleep -> "sleep"
            RemoteKey.VolumeUp -> "volume_up"
            RemoteKey.VolumeDown -> "volume_down"
            RemoteKey.Mute -> "mute"
            RemoteKey.Delete -> "backspace"
            RemoteKey.PlayPause -> return Command("media", "play")
            RemoteKey.Rewind, RemoteKey.FastForward -> return Command("media", "scan", JSONObject()
                .put("direction", if (key == RemoteKey.FastForward) "forward" else "backward")
                .put("durationInSeconds", "10").put("speed", "1"))
            else -> return null
        }
        val explicitAction = key.isAudio || key == RemoteKey.Menu
        val payload = if (explicitAction) JSONObject().put("keyActionType", "keyDownUp") else JSONObject()
        return Command("FireTV", action, payload, audio = key.isAudio, keyAction = explicitAction)
    }

    private fun secureClient(trust: TvTrust): OkHttpClient = http.newBuilder()
        .sslSocketFactory(trust.context().socketFactory, trust)
        .hostnameVerifier { host, _ -> host == endpoint("FireTV/status").host }.build()

    private fun endpoint(path: String, action: String? = null): HttpUrl =
        HttpUrl.Builder().scheme("https").host(address).port(securePort)
            .addPathSegments("v1/$path").apply { if (action != null) addQueryParameter("action", action) }.build()

    private suspend fun request(
        client: OkHttpClient,
        url: HttpUrl,
        payload: JSONObject? = null,
        token: String = "",
        sendApiKey: Boolean = true,
        postEmpty: Boolean = false,
        limit: Int = 65_536
    ): Reply = suspendCancellableCoroutine { result ->
        val request = Request.Builder().url(url).apply {
            // Fixed Lightning protocol identifier. The device-issued X-Client-Token is private.
            if (sendApiKey) header("X-Api-Key", "0987654321")
            if (token.isNotEmpty()) header("X-Client-Token", token)
            else header("Connection", "close")
            if (postEmpty) post("".toRequestBody("text/plain; charset=utf-8".toMediaType()))
            else if (payload != null) post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        }.build()
        val call = client.newCall(request)
        synchronized(transportLock) {
            if (closed) {
                result.resumeWith(Result.failure(TvUnreachable()))
                return@suspendCancellableCoroutine
            }
            inFlight = call
        }
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = complete(Result.failure(e))

            override fun onResponse(call: Call, response: Response) = complete(runCatching {
                response.use {
                    val source = it.body?.source()
                    val buffer = Buffer()
                    if (source != null) {
                        while (buffer.size <= limit && source.read(buffer, 8192) != -1L) Unit
                        if (buffer.size > limit) throw IOException("Fire TV returned an oversized response")
                    }
                    Reply(it.code, buffer.readUtf8())
                }
            })

            private fun complete(reply: Result<Reply>) {
                synchronized(transportLock) { if (inFlight === call) inFlight = null }
                result.resumeWith(reply)
            }
        })
    }

    private val appLauncher = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "firetv-app-launch").apply { isDaemon = true }
    }

    override fun close() {
        ready = false
        clientToken = ""
        appScope.cancel()
        commands.close()
        synchronized(transportLock) {
            closed = true
            inFlight?.cancel()
        }
    }

    private data class Reply(val code: Int, val text: String) { val success get() = code in 200..299 }
    private data class Command(
        val path: String,
        val action: String? = null,
        val payload: JSONObject = JSONObject(),
        val audio: Boolean = false,
        val keyAction: Boolean = false
    )
}

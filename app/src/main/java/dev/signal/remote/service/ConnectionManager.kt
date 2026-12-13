package dev.signal.remote.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import dev.signal.remote.discovery.localNetworks
import dev.signal.remote.discovery.localNetworkRequest
import dev.signal.remote.discovery.preferredNetwork
import dev.signal.remote.protocol.*
import dev.signal.remote.protocol.androidtv.AndroidTvRemoteClient
import dev.signal.remote.protocol.androidtv.Identity
import dev.signal.remote.protocol.samsung.SamsungTvRemoteClient
import dev.signal.remote.protocol.firetv.FireTvRemoteClient
import dev.signal.remote.storage.DeviceStore
import dev.signal.remote.storage.SavedTv
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

data class RemoteSession(
    val device: TvDevice? = null,
    val connection: ConnectionState = ConnectionState.Disconnected,
    val prompt: PairingPrompt? = null,
    val error: String? = null,
    val canResend: Boolean = false,
    val codeFeedbackRevision: Int = 0,
    val supportsText: Boolean = false,
    val replacesText: Boolean = false,
    val supportsApps: Boolean = false,
    val installedApps: List<TvInstalledApp> = emptyList(),
    /** True once the TV answered with its app list, even an empty one. */
    val appsLoaded: Boolean = false,
    val supportedKeys: Set<RemoteKey> = RemoteKey.entries.toSet(),
    val canRepair: Boolean = false,
    val detail: String? = null
)

data class TvAudioRoute(val device: TvDevice? = null, val ready: Boolean = false, val needsPairing: Boolean = false)

/** One line of the connection test. The label is plain words; no address is shown. */
data class ConnectionCheck(val label: String, val ok: Boolean, val hint: String = "")

class ConnectionManager(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store by lazy { DeviceStore(context) }
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networks = MutableStateFlow<Set<Network>>(emptySet())
    private val state = MutableStateFlow(RemoteSession())
    val session = state.asStateFlow()
    private val volumeState = MutableStateFlow<TvVolume?>(null)
    val volume = volumeState.asStateFlow()
    private val feedback = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val commandFeedback = feedback.asSharedFlow()
    private val profiles = MutableStateFlow<List<TvDevice>>(emptyList())
    val saved = profiles.asStateFlow()
    private val audio = MutableStateFlow(TvAudioRoute())
    val audioRoute = audio.asStateFlow()
    private var audioJob: Job? = null
    private var audioController: TvRemoteController? = null
    private var audioNetwork: Network? = null
    private var pendingAudioChange: Job? = null
    private var job: Job? = null
    private var retiring: Job? = null
    private var pendingForget: Job? = null
    private var pendingDisconnect: Job? = null
    private var controller: TvRemoteController? = null
    private var input: Channel<String>? = null
    private var connectionNetwork: Network? = null
    private var monitoring = false
    /** The port that last answered. A reconnect then checks one port instead of three. */
    private val openPorts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** The user tapped "Show a code on the TV", so the next Samsung request asks for a PIN. */
    private var pinRequested = false
    /** Result lines of the last connection test. Null means no test has run. */
    private val checks = MutableStateFlow<List<ConnectionCheck>?>(null)
    val connectionChecks = checks.asStateFlow()
    private var checkJob: Job? = null
    private var lastNudge = 0L
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch { refreshNetworks() } }
        override fun onLost(network: Network) { scope.launch { refreshNetworks(network) } }
        override fun onUnavailable() { scope.launch { refreshNetworks() } }
    }

    init {
        scope.launch {
            try {
                refreshProfiles()
                val storedAudio = withContext(Dispatchers.IO) { store.audioTarget() }
                if (pendingAudioChange == null) {
                    audio.value = TvAudioRoute(storedAudio)
                    startAudio()
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                state.update { it.copy(error = "Could not open saved TV settings") }
            }
        }
    }

    fun startMonitoring() {
        if (monitoring) return
        connectivity.registerNetworkCallback(localNetworkRequest, networkCallback)
        monitoring = true
        refreshNetworks()
    }

    fun stopMonitoring() {
        if (!monitoring) return
        monitoring = false
        connectivity.unregisterNetworkCallback(networkCallback)
    }

    private fun refreshNetworks(excluded: Network? = null) {
        networks.value = connectivity.localNetworks(excluded)
        if (connectionNetwork?.let { it !in networks.value } == true) {
            controller?.close()
            input?.close(TvUnreachable())
        }
        if (audioNetwork?.let { it !in networks.value } == true) stopAudio()
        startAudio()
    }

    fun select(device: TvDevice, restart: Boolean = false, repair: Boolean = false) {
        // Tapping the TV that is already retrying should try again at once, not wait for the pause.
        val retrying = state.value.connection is ConnectionState.Reconnecting
        if (!restart && !repair && !retrying && state.value.device?.id == device.id && job?.isActive == true) return
        // Commands only ever go to a TV on this Wi-Fi, never to a host on the internet.
        if (!device.address.isLocalNetworkAddress()) {
            stopCurrent()
            state.value = RemoteSession(
                device, ConnectionState.Disconnected,
                error = "This address is not on your Wi-Fi. Only a TV on your own network can be controlled."
            )
            return
        }
        stopCurrent()
        val cleanup = retiring
        val storageChange = pendingForget
        val disconnect = pendingDisconnect
        state.value = RemoteSession(device, ConnectionState.Connecting)
        job = scope.launch {
            cleanup?.join()
            storageChange?.join()
            disconnect?.join()
            // Remember the chosen TV at once, so the next launch reconnects even if this one fails.
            if (!repair) rememberTarget(device.id)
            supervise(device, repair)
        }
    }

    suspend fun restoreTarget(): TvDevice? {
        pendingDisconnect?.join()
        pendingForget?.join()
        return withContext(Dispatchers.IO) { store.restoreTarget() }
    }

    fun disconnect(explicit: Boolean = true) {
        stopCurrent()
        state.value = RemoteSession()
        if (explicit) {
            val cleanup = retiring
            val previous = pendingDisconnect
            pendingDisconnect = scope.launch {
                cleanup?.join()
                previous?.join()
                rememberTarget(null)
            }
        }
    }

    private fun stopCurrent() {
        stopAudio()
        val previous = job
        previous?.cancel()
        job = null
        controller?.close()
        controller = null
        input?.close()
        input = null
        connectionNetwork = null
        volumeState.value = null
        if (previous != null) {
            val cleanup = retiring
            retiring = scope.launch {
                cleanup?.join()
                previous.join()
            }
        }
    }

    /**
     * A button press while the app is retrying asks for a fresh try at once, so a TV that
     * just woke up answers without waiting for the pause.
     */
    fun nudge() {
        val current = state.value
        val device = current.device ?: return
        if (current.connection !is ConnectionState.Reconnecting) return
        val now = System.nanoTime() / 1_000_000
        if (now - lastNudge < 400) return
        lastNudge = now
        select(device, restart = true)
    }

    /**
     * Asks a Samsung TV for the code it shows on screen, as Fire TV does.
     * The TV then opens its PIN page and the user types the four digits here.
     */
    fun requestTvCode() {
        val device = state.value.device ?: return
        if (device.platform != TvPlatform.Samsung) return
        pinRequested = true
        select(device, restart = true, repair = true)
    }

    /** Runs a short test of the phone to TV path and shows each result on screen. */
    fun runConnectionTest() {
        val device = state.value.device ?: return
        if (checkJob?.isActive == true) return
        checks.value = null
        checkJob = scope.launch {
            val result = withContext(Dispatchers.IO) { probeTv(device) }
            checks.value = result
        }
    }

    fun clearConnectionTest() {
        checks.value = null
    }

    fun submitCode(code: String) {
        if (input?.trySend(code)?.isSuccess == true) {
            state.update { it.copy(error = null) }
        }
    }

    fun forget(device: TvDevice) {
        if (state.value.device?.id == device.id) disconnect()
        val cleanup = retiring
        val previous = pendingForget
        pendingForget = scope.launch {
            cleanup?.join()
            previous?.join()
            try {
                removeCredentials(device)
                if (audio.value.device?.id == device.id) setAudioTarget(null)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                state.update { it.copy(error = "Could not forget the TV") }
            }
        }
    }

    fun setAudioTarget(device: TvDevice?) {
        stopAudio()
        audio.value = TvAudioRoute(device)
        val previous = pendingAudioChange
        pendingAudioChange = scope.launch {
            previous?.join()
            try {
                withContext(Dispatchers.IO) { store.setAudioTarget(device?.id) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                state.update { it.copy(error = "Could not save the volume device") }
            }
        }
        startAudio()
    }

    fun separateAudioTarget(): TvAudioRoute? =
        audio.value.takeIf { it.device != null && it.device.id != state.value.device?.id }

    private fun stopAudio() {
        audioJob?.cancel()
        audioJob = null
        audioController?.close()
        audioController = null
        audioNetwork = null
        audio.update { it.copy(ready = false) }
    }

    private fun startAudio() {
        val device = separateAudioTarget()?.device ?: return
        if (state.value.connection != ConnectionState.Connected || audioJob?.isActive == true ||
            audio.value.needsPairing || networks.value.isEmpty()) return
        audioJob = scope.launch {
            var pairing = try {
                withContext(Dispatchers.IO) { store.list().firstOrNull { it.device.id == device.id }?.credentials }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                null
            }
            if (pairing == null) {
                audio.update { it.copy(needsPairing = true) }
                return@launch
            }
            while (isActive && state.value.connection == ConnectionState.Connected) {
                val network = connectivity.preferredNetwork(networks.value, device.address) ?: break
                val client = createClient(device, network)
                audioNetwork = network
                audioController = client
                try {
                    val current = checkNotNull(pairing)
                    connectBounded(client, current) { updated ->
                        withContext(Dispatchers.Main.immediate) {
                            if (updated != current) saveCredentials(device, updated)
                            pairing = updated
                            audio.update { it.copy(ready = true) }
                        }
                    }
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (error is PairingRejected || error is TrustChanged || error.causedByTrustChange()) {
                        audio.update { it.copy(needsPairing = true) }
                        break
                    }
                } finally {
                    client.close()
                    if (audioController === client) {
                        audioController = null
                        audioNetwork = null
                        audio.update { it.copy(ready = false) }
                    }
                }
                delay(8_000)
            }
        }
    }

    fun supportsKey(key: RemoteKey): Boolean {
        val sender = if (key.routesToDisplay && separateAudioTarget() != null) audioController else controller
        if (sender?.supportsKey(key) != false) return true
        // Fire TV has no number keys. A digit can still reach the TV as keyboard text.
        return key in RemoteKey.digits && sender?.supportsText == true
    }

    fun sendKey(key: RemoteKey): Boolean {
        if (state.value.connection != ConnectionState.Connected) {
            nudge()
            return false
        }
        if (key.routesToDisplay && separateAudioTarget() != null) return audioController?.sendKey(key) == true
        val target = controller ?: return false
        val digit = RemoteKey.digits.indexOf(key)
        if (digit >= 0 && !target.supportsKey(key) && target.supportsText) {
            return target.sendText(digit.toString())
        }
        return target.sendKey(key)
    }

    private val RemoteKey.routesToDisplay get() = this == RemoteKey.TvPower || isAudio

    fun editText(deleteCount: Int, insert: String): Boolean? =
        if (state.value.connection == ConnectionState.Connected) controller?.editText(deleteCount, insert) else false

    fun finishText() { controller?.finishText() }

    fun sendText(text: String): Boolean =
        if (state.value.connection == ConnectionState.Connected) controller?.sendText(text) == true
        else { nudge(); false }

    fun supportsApps(): Boolean = controller?.supportsApps == true

    fun launchApp(app: TvApp): Boolean =
        if (state.value.connection == ConnectionState.Connected) controller?.launchApp(app) == true
        else { nudge(); false }

    /** Opens an app that is installed on the TV, using the TV's own app id. */
    fun launchApp(id: String, name: String): Boolean {
        if (state.value.connection != ConnectionState.Connected) { nudge(); return false }
        val started = controller?.launchApp(id) == true
        if (started) feedback.tryEmit("Opening $name on your TV…")
        else feedback.tryEmit("$name did not open. Try again in a moment.")
        return started
    }

    fun refreshApps() { controller?.refreshApps() }

    private suspend fun supervise(device: TvDevice, repair: Boolean) {
        val previousCredentials = try {
            withContext(Dispatchers.IO) { store.list().firstOrNull { it.device.id == device.id }?.credentials }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            state.value = RemoteSession(device, error = "Could not open saved TV settings")
            return
        }
        var credentials = previousCredentials.takeUnless { repair }
        var attempt = 0
        var pairingTries = 0
        // A TV firmware update can cancel a saved token. One fresh pairing is tried by itself.
        var autoRepair = false
        var repairFingerprint = ""
        while (currentCoroutineContext().isActive) {
            if (networks.value.isEmpty()) {
                if (credentials == null) {
                    failPairing(device, state.value.prompt, TvUnreachable())
                    return
                }
                state.value = RemoteSession(device, ConnectionState.Reconnecting(attempt, "Waiting for Wi-Fi"))
                networks.first { it.isNotEmpty() }
            }
            val activeNetworks = networks.value
            val network = connectivity.preferredNetwork(activeNetworks, device.address)
            if (network == null) {
                // No Wi-Fi route to the TV yet. Wait a moment instead of spinning.
                delay(400)
                continue
            }
            connectionNetwork = network
            // A pairing request never waits on a port check. A TV that wakes from standby can
            // take more than a second to open its port, and pairing wakes the TV by itself.
            val forcePair = credentials == null &&
                (device.platform == TvPlatform.Samsung || repair || pinRequested || pairingTries > 0)
            // A quick port check answers "is the TV awake" in about two seconds. Without it the
            // app waits for the full connect deadline before it says anything.
            if (!forcePair && !reachable(device, network)) {
                if (credentials == null) {
                    // A TV in standby keeps its network quiet. Wake it and try again, so a
                    // sleeping TV is not reported as a wrong network.
                    pairingTries++
                    if (pairingTries > 3) {
                        failPairing(device, null, TvUnreachable())
                        return
                    }
                    state.value = RemoteSession(
                        device, ConnectionState.Connecting,
                        detail = "Waking the TV… try $pairingTries of 3"
                    )
                    if (device.platform == TvPlatform.Samsung) {
                        SamsungTvRemoteClient.wake(device.address, network.socketFactory)
                    }
                    delay(1_500L * pairingTries)
                    continue
                }
                attempt = (attempt + 1).coerceAtMost(999)
                state.value = RemoteSession(
                    device, ConnectionState.Reconnecting(attempt, "The TV is off, asleep, or on another network")
                )
                if (networks.value == activeNetworks) {
                    withTimeoutOrNull(retryPause(attempt)) { networks.first { it != activeNetworks } }
                }
                continue
            }
            val client = createClient(device, network, repairFingerprint)
            controller = client
            val codes = Channel<String>(1)
            input = codes
            val volumeJob = scope.launch {
                client.volume.collect { volumeState.value = it }
            }
            // The TV's own app list fills the Apps tab, so a card can start that exact app.
            val appsJob = scope.launch {
                client.installedApps.collect { apps ->
                    state.update { it.copy(installedApps = apps) }
                }
            }
            val appsLoadedJob = scope.launch {
                client.appsLoaded.collect { loaded ->
                    state.update { it.copy(appsLoaded = loaded) }
                }
            }
            var prompt: PairingPrompt? = null
            var feedbackRevision = 0
            try {
                if (credentials == null) {
                    state.value = RemoteSession(device, ConnectionState.Connecting, detail = "Requesting pairing on the TV…")
                    suspend fun requestPairing(): Credentials = client.pair(
                        onPrompt = { requested ->
                            withContext(Dispatchers.Main.immediate) {
                                val error = if (prompt == requested && requested != PairingPrompt.TvApproval) {
                                    "Incorrect code"
                                } else null
                                prompt = requested
                                state.value = RemoteSession(
                                    device, ConnectionState.AwaitingPairingCode, requested, error,
                                    codeFeedbackRevision = ++feedbackRevision
                                )
                            }
                        },
                        requestCode = { codes.receive() }
                    )
                    // The client asks again with a new name and then with a PIN by itself,
                    // so one call is enough here.
                    val paired = requestPairing()
                    try {
                        saveCredentials(device, paired, restore = true)
                    } catch (error: Exception) {
                        if (error !is CancellationException) withContext(Dispatchers.IO) {
                            runCatching { Identity.delete(paired.identity) }
                        }
                        throw error
                    }
                    credentials = paired
                    if (previousCredentials != null && paired.identity != previousCredentials.identity) {
                        withContext(Dispatchers.IO) { runCatching { Identity.delete(previousCredentials.identity) } }
                    }
                    state.value = RemoteSession(device, ConnectionState.Connecting, detail = "Pairing accepted. Starting the remote…")
                }
                val savedCredentials = checkNotNull(credentials)
                if (attempt == 0 && state.value.detail == null) {
                    state.value = RemoteSession(device, ConnectionState.Connecting, detail = "Using your saved pairing…")
                }
                connectBounded(client, savedCredentials) { updated ->
                    withContext(Dispatchers.Main.immediate) {
                        if (updated != savedCredentials) saveCredentials(device, updated)
                        credentials = updated
                        attempt = 0
                        val savedPreference = rememberTarget(device.id)
                        // Keep a list that already arrived before this point; do not reset it.
                        val loadedApps = state.value.appsLoaded
                        state.value = RemoteSession(
                            device, ConnectionState.Connected,
                            error = if (savedPreference) null else "Could not save automatic connection settings",
                            supportsText = client.supportsText, replacesText = client.replacesText,
                            supportsApps = client.supportsApps, appsLoaded = loadedApps,
                            supportedKeys = RemoteKey.entries.filterTo(mutableSetOf()) {
                                client.supportsKey(it) || (it in RemoteKey.digits && client.supportsText)
                            }
                        )
                        if (audio.value.device?.id == device.id) audio.update { it.copy(needsPairing = false) }
                        startAudio()
                    }
                }
                throw java.io.EOFException("TV closed the connection")
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                when {
                    error.causedByTrustChange() || error is TrustChanged -> {
                        state.value = RemoteSession(
                            device, error = "The TV’s saved identity changed. Confirm this is your TV before pairing again.",
                            canRepair = credentials != null || previousCredentials != null || repairFingerprint.isNotEmpty()
                        )
                        return
                    }
                    error is PairingRejected && credentials != null -> {
                        if (!autoRepair) {
                            // Newer Tizen firmware drops a token after an update. Ask for
                            // a new pairing at once instead of making the user find Fix.
                            autoRepair = true
                            if (device.platform == TvPlatform.Samsung) repairFingerprint = credentials.fingerprint
                            credentials = null
                            attempt = 0
                            state.value = RemoteSession(
                                device, ConnectionState.Connecting,
                                detail = "The TV asked for a new pairing. Sending the request…"
                            )
                            delay(1_200)
                            continue
                        }
                        // Keep the saved entry. A new pairing replaces it only when it works,
                        // so a short TV glitch never loses a good pairing.
                        state.value = RemoteSession(
                            device,
                            error = "The TV did not accept the saved pairing. On the TV, open Settings > " +
                                "General > External Device Manager > Device Connection Manager > Access " +
                                "Notification and set it to On. Then tap Fix.",
                            canRepair = true
                        )
                        return
                    }
                    credentials == null -> {
                        failPairing(device, prompt, error)
                        return
                    }
                    else -> {
                        attempt = (attempt + 1).coerceAtMost(999)
                        val reason = when {
                            networks.value.isEmpty() -> "Waiting for Wi-Fi"
                            error is java.net.SocketTimeoutException || error is ConnectionDeadline -> "The TV did not respond in time"
                            else -> "Could not reach the TV"
                        }
                        state.value = RemoteSession(device, ConnectionState.Reconnecting(attempt, reason))
                    }
                }
            } finally {
                volumeJob.cancel()
                appsJob.cancel()
                appsLoadedJob.cancel()
                volumeState.value = null
                client.close()
                codes.close()
                if (controller === client) {
                    stopAudio()
                    controller = null
                    input = null
                    connectionNetwork = null
                }
            }

            val backoff = retryPause(attempt)
            if (networks.value == activeNetworks) {
                withTimeoutOrNull(backoff) { networks.first { it != activeNetworks } }
            }
        }
    }

    /** Short pause before the next try, so a TV that comes back is picked up quickly. */
    private fun retryPause(attempt: Int): Long = minOf(8_000L, 500L shl (attempt - 1).coerceIn(0, 4))

    /** True when one of the ports this TV listens on accepts a TCP connection. */
    private suspend fun reachable(device: TvDevice, network: Network): Boolean = withContext(Dispatchers.IO) {
        val ports = when (device.platform) {
            TvPlatform.AndroidTv -> listOf(6466, 6467)
            TvPlatform.Samsung -> listOf(8001, 8002, 8080)
            TvPlatform.FireTv -> listOf(8080, 8009)
        }
        // Check the port that worked last time first, so a wake-up takes one probe, not three.
        val remembered = openPorts[device.id]
        val ordered = if (remembered != null && remembered in ports) listOf(remembered) + ports.filter { it != remembered }
        else ports
        // Ask every port at the same time, so a slow or waking TV still gets a real answer.
        val open = openPorts(network, device.address, ordered).firstOrNull()
        if (open != null) openPorts[device.id] = open
        open != null
    }

    /** The ports of this list that accept a TCP connection, asked in parallel. */
    private suspend fun openPorts(network: Network, host: String, ports: List<Int>): List<Int> = coroutineScope {
        ports.map { port -> async(Dispatchers.IO) { port.takeIf { portOpen(network, host, port) } } }
            .awaitAll().filterNotNull()
    }

    private fun createClient(
        device: TvDevice,
        network: Network,
        expectedFingerprint: String = ""
    ): TvRemoteController = when {
        !device.address.isLocalNetworkAddress() -> throw TvUnreachable()
        else -> when (device.platform) {
        TvPlatform.AndroidTv -> AndroidTvRemoteClient(device, network)
            TvPlatform.Samsung -> SamsungTvRemoteClient(device, network, pinRequested, expectedFingerprint)
                .also { pinRequested = false }
            TvPlatform.FireTv -> FireTvRemoteClient(device, network)
        }
    }

    private suspend fun connectBounded(
        client: TvRemoteController,
        credentials: Credentials,
        onReady: suspend (Credentials) -> Unit
    ) = coroutineScope {
        val ready = CompletableDeferred<Boolean>()
        val messages = launch { client.commandFeedback.collect { feedback.emit(it) } }
        val deadline = launch {
            // The TV keeps its Allow box up for about 30 s, so the whole window is longer.
            if (withTimeoutOrNull(50_000) { ready.await() } == null && ready.complete(false)) {
                client.close()
            }
        }
        try {
            client.connect(credentials) {
                if (!ready.complete(true) && !ready.await()) throw ConnectionDeadline()
                onReady(it)
            }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (ready.isCompleted && !ready.await()) throw ConnectionDeadline()
            throw error
        } finally {
            deadline.cancel()
            messages.cancel()
        }
    }

    private class ConnectionDeadline : java.io.IOException()

    private fun failPairing(device: TvDevice, prompt: PairingPrompt?, error: Exception) {
        val display = when (error) {
            is IncorrectCode, is CodeExpired -> error.message
            is PairingRejected -> if (device.platform == TvPlatform.Samsung) {
                "The TV refused this phone. On the TV, open Settings > General > External Device Manager > " +
                    "Device Connection Manager. Set Access Notification to On, remove this phone, then tap " +
                    "Resend. You can also tap Show a code on the TV instead."
            } else {
                "The TV did not allow this phone. Tap Resend and choose Allow on the TV."
            }
            else -> if (device.platform == TvPlatform.Samsung) {
                "No answer from ${device.displayName}. The phone and the TV can be on the same Wi-Fi and " +
                    "still not talk: the router may block device-to-device traffic. Turn off client isolation " +
                    "or AP isolation, do not use a guest network, and wake the TV. Then tap Resend, or tap " +
                    "Show a code on the TV instead."
            } else {
                "Couldn’t reach ${device.displayName}. Make sure it is awake and on this Wi-Fi."
            }
        }
        val fallback = when (device.platform) {
            TvPlatform.Samsung -> PairingPrompt.TvApproval
            TvPlatform.AndroidTv -> PairingPrompt.HexCode
            TvPlatform.FireTv -> PairingPrompt.FireTvPin
        }
        state.value = RemoteSession(device, ConnectionState.AwaitingPairingCode, prompt ?: fallback, display, canResend = true)
    }

    /**
     * Tells the user where the connection stops: Wi-Fi, the TV itself, its local API,
     * or its code page. The address is never part of a line.
     */
    private suspend fun probeTv(device: TvDevice): List<ConnectionCheck> {
        val out = mutableListOf<ConnectionCheck>()
        val network = connectivity.preferredNetwork(networks.value, device.address)
        out += ConnectionCheck("Phone is on Wi-Fi", network != null)
        if (network == null) return out
        val ports = when (device.platform) {
            TvPlatform.AndroidTv -> listOf(6466, 6467)
            TvPlatform.Samsung -> listOf(8001, 8002, 8080)
            TvPlatform.FireTv -> listOf(8080, 8009)
        }
        var open = openPorts(network, device.address, ports)
        // A sleeping TV answers nothing. Wake it once and look again.
        if (open.isEmpty() && device.platform == TvPlatform.Samsung) {
            SamsungTvRemoteClient.wake(device.address, network.socketFactory)
            delay(1_200)
            open = openPorts(network, device.address, ports)
        }
        out += ConnectionCheck(
            "TV answers on this network", open.isNotEmpty(),
            if (open.isEmpty())
                "No answer at all. Check that the TV is on, that this phone is not on a guest Wi-Fi, " +
                    "and that the router does not block device-to-device traffic."
            else ""
        )
        if (device.platform == TvPlatform.Samsung) {
            val api = 8001 in open && httpAnswers(network, device.address, 8001, "api/v2/")
            out += ConnectionCheck(
                "TV remote API answered", api,
                if (api) "" else "The TV did not answer its remote API. Tap Resend when the TV is awake."
            )
            val pin = 8080 in open && httpAnswers(network, device.address, 8080, "ws/apps/CloudPINPage")
            out += ConnectionCheck(
                "TV can show a code", pin,
                if (pin) "" else "This TV has no code page. The Allow box on the TV is the only way in."
            )
        }
        return out
    }

    /**
     * A TV in standby, or a busy Wi-Fi link, can need more than a second to answer.
     * 2.5 s stops a good TV from being called "off" too early.
     */
    private fun portOpen(network: Network, host: String, port: Int): Boolean = runCatching {
        java.net.Socket().use { socket ->
            network.bindSocket(socket)
            socket.connect(java.net.InetSocketAddress(host, port), 2_500)
        }
        true
    }.getOrDefault(false)

    /** Reads only the first line of the answer, so a slow body cannot hold the test. */
    private fun httpAnswers(network: Network, host: String, port: Int, path: String): Boolean = runCatching {
        java.net.Socket().use { socket ->
            network.bindSocket(socket)
            socket.connect(java.net.InetSocketAddress(host, port), 1_200)
            socket.soTimeout = 1_500
            val request = "GET /$path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray())
            val buffer = ByteArray(64)
            val read = socket.getInputStream().read(buffer)
            val line = if (read > 0) String(buffer, 0, read) else ""
            line.startsWith("HTTP/1.") && !line.contains(" 401") && !line.contains(" 403")
        }
    }.getOrDefault(false)

    private suspend fun rememberTarget(id: String?): Boolean = try {
        withContext(Dispatchers.IO) { store.setRestoreTarget(id) }
        true
    } catch (error: java.io.IOException) {
        false
    } catch (error: java.security.GeneralSecurityException) {
        false
    }

    private suspend fun refreshProfiles() {
        profiles.value = withContext(Dispatchers.IO) { store.list().map { it.device } }
    }

    private suspend fun saveCredentials(device: TvDevice, credentials: Credentials, restore: Boolean = false) {
        withContext(Dispatchers.IO) { store.save(SavedTv(device, credentials), restore) }
        refreshProfiles()
    }

    private suspend fun removeCredentials(device: TvDevice) {
        withContext(Dispatchers.IO) {
            val old = store.list().firstOrNull { it.device.id == device.id }
            store.forget(device.id)
            old?.credentials?.identity?.let(Identity::delete)
        }
        refreshProfiles()
    }
}

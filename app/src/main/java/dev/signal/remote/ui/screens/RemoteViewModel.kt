package dev.signal.remote.ui.screens

import android.app.Application
import android.net.InetAddresses
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.signal.remote.RemoteApplication
import dev.signal.remote.discovery.TvDiscoveryManager
import dev.signal.remote.protocol.ConnectionState
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.protocol.TvApp
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvPlatform
import dev.signal.remote.service.RemoteConnectionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

data class RemoteUi(
    val nearby: List<TvDevice> = emptyList(),
    val scanning: Boolean = false,
    val restoring: Boolean = false,
    val message: String? = null
)

class RemoteViewModel(application: Application) : AndroidViewModel(application) {
    private val manager = (application as RemoteApplication).connections
    private val discovery by lazy { TvDiscoveryManager(application) }
    private val mutableUi = MutableStateFlow(RemoteUi())
    val ui = mutableUi.asStateFlow()
    val session = combine(manager.session, ui) { session, discovery ->
        if (session.device == null && discovery.scanning) session.copy(connection = ConnectionState.Discovering)
        else session
    }.stateIn(viewModelScope, SharingStarted.Eagerly, manager.session.value)
    val saved = manager.saved
    val audioRoute = manager.audioRoute
    val volume = manager.volume
    fun setAudioTarget(device: TvDevice?) = manager.setAudioTarget(device)
    private var scan: Job? = null
    private var scanGeneration = 0
    private var foreground: Job? = null
    private var restore: Job? = null

    init {
        viewModelScope.launch { manager.commandFeedback.collect { message(it) } }
    }

    fun activate() {
        if (foreground?.isActive == true) return
        if (manager.session.value.device == null) {
            restore = viewModelScope.launch {
                try {
                    val target = manager.restoreTarget() ?: return@launch
                    if (manager.session.value.device != null) return@launch
                    mutableUi.update { it.copy(restoring = true) }
                    connect(target)
                    withTimeoutOrNull(20_000) { manager.session.first { it.device != null } }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    message("Could not restore the last TV connection")
                } finally {
                    mutableUi.update { it.copy(restoring = false) }
                }
            }
        }
        foreground = viewModelScope.launch {
            discovery.networks().collect { network ->
                stopScan()
                mutableUi.update { it.copy(nearby = emptyList()) }
                if (network != null && manager.session.value.device == null) scan()
            }
        }
    }

    fun deactivate() {
        restore?.cancel()
        foreground?.cancel()
        stopScan()
    }

    fun scan() {
        if (scan?.isActive == true) return
        val generation = ++scanGeneration
        scan = viewModelScope.launch {
            mutableUi.update { it.copy(scanning = true, nearby = emptyList()) }
            try {
                discovery.scan().collect { result ->
                    mutableUi.update { current ->
                        val known = current.nearby.firstOrNull { it.id == result.id }
                        if (known != null && result.name in setOf("Android TV", "Samsung TV", "Fire TV")) current
                        else current.copy(nearby = current.nearby.filterNot { it.id == result.id } + result)
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message("Could not scan this network")
            } finally {
                if (generation == scanGeneration) mutableUi.update { it.copy(scanning = false) }
            }
        }
    }

    fun stopScan() {
        scanGeneration++
        scan?.cancel()
        scan = null
        mutableUi.update { it.copy(scanning = false) }
    }

    fun select(device: TvDevice) {
        restore?.cancel()
        connect(device)
    }

    private fun connect(device: TvDevice, restart: Boolean = false, repair: Boolean = false) {
        stopScan()
        try {
            RemoteConnectionService.start(getApplication(), device, restart, repair)
        } catch (_: IllegalStateException) {
            message("Open the remote to connect to the TV")
        } catch (_: SecurityException) {
            message("Android blocked the TV connection service")
        }
    }

    fun manual(platform: TvPlatform, input: String): TvDevice? {
        val address = input.trim().removeSurrounding("[", "]")
        val parsed = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                InetAddresses.parseNumericAddress(address)
            } else {
                if (':' !in address && !address.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return null
                if (':' in address && !address.matches(Regex("[0-9A-Fa-f:.]+(?:%[A-Za-z0-9_-]+)?"))) return null
                InetAddress.getByName(address)
            }
        }.getOrNull() ?: return null
        if (parsed.isAnyLocalAddress || parsed.isLoopbackAddress || parsed.isMulticastAddress) return null
        if (platform != TvPlatform.AndroidTv && ':' in address && '%' in address) return null
        val canonical = parsed.hostAddress ?: return null
        return (saved.value + ui.value.nearby).firstOrNull {
            val known = if (Build.VERSION.SDK_INT >= 29) {
                runCatching { InetAddresses.parseNumericAddress(it.address) }.getOrNull()
            } else {
                dev.signal.remote.discovery.numericAddress(it.address)
            }
            it.platform == platform && (it.address == canonical || known == parsed)
        } ?: TvDevice(platform.label, canonical, platform)
    }

    fun forget(device: TvDevice) = manager.forget(device)
    fun disconnect() {
        restore?.cancel()
        manager.disconnect()
        scan()
    }
    fun retry(repair: Boolean = false) {
        manager.session.value.device?.let { connect(it, restart = true, repair = repair) }
    }
    fun resend() = retry(repair = true)
    fun submitCode(code: String) = manager.submitCode(code)
    fun requestTvCode() = manager.requestTvCode()
    val connectionChecks = manager.connectionChecks
    fun runConnectionTest() = manager.runConnectionTest()
    fun clearConnectionTest() = manager.clearConnectionTest()
    fun key(key: RemoteKey) {
        if (!manager.supportsKey(key)) {
            val fireTv = manager.session.value.device?.platform == TvPlatform.FireTv
            message(
                if (fireTv && key in RemoteKey.digits)
                    "Fire TV has no number keys. Open a search or text field on the TV first."
                else "This button isn\u2019t available for the selected TV"
            )
        } else if (!manager.sendKey(key)) {
            val audio = manager.separateAudioTarget()?.takeIf { key.isAudio || key == RemoteKey.TvPower }
            val device = audio?.device
            message(when {
                device == null -> "Waiting for the TV connection"
                audio.needsPairing -> "Reconnect ${device.displayName} from the TV list to restore volume control"
                else -> "Waiting for ${device.displayName} to connect"
            })
        }
    }
    fun editText(deleted: Int, insert: String) = manager.editText(deleted, insert)
    fun finishText() = manager.finishText()
    fun type(text: String): Boolean = manager.sendText(text)
    fun launchApp(app: TvApp) {
        when {
            manager.session.value.connection != ConnectionState.Connected -> message("Connect to a TV first")
            !manager.supportsApps() -> message("This TV cannot open apps from the remote")
            !manager.launchApp(app) -> message("Waiting for the TV connection")
            else -> message("Opening ${app.label} on your TV…")
        }
    }
    fun launchApp(id: String, name: String) = manager.launchApp(id, name)
    fun refreshApps() = manager.refreshApps()
    fun delete(): Boolean = manager.sendKey(RemoteKey.Delete)
    fun message(text: String) = mutableUi.update { it.copy(message = text) }
    fun clearMessage() = mutableUi.update { it.copy(message = null) }
}

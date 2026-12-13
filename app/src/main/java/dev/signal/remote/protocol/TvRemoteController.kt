package dev.signal.remote.protocol

import dev.signal.remote.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** The name this app shows on the TV pairing screen. Each app flavor sets its own. */
internal val REMOTE_APP_NAME: String get() = BuildConfig.REMOTE_APP_NAME

enum class TvPlatform(val label: String) {
    AndroidTv("Android TV"), Samsung("Samsung"), FireTv("Fire TV")
}

data class TvDevice(val name: String, val address: String, val platform: TvPlatform) {
    val id: String get() = "${platform.name}:$address"
    /** Name safe to show on screen. The TV address is always removed. */
    val displayName: String
        get() {
            val hidden = address.trim()
            var clean = name.filterNot(Char::isISOControl).trim().removePrefix("[TV]").trim()
            if (hidden.isNotEmpty()) clean = clean.replace(hidden, " ")
            clean = clean.replace(rawDeviceName, " ").replace(spaceRun, " ")
            clean = clean.trim { it in edgeChars }
            return clean.takeIf { it.isNotEmpty() }?.take(72) ?: platform.label
        }

    private companion object {
        val rawDeviceName = Regex(
            "(?i)(?:[a-f0-9]{12,}|[a-f0-9]{2}(?::[a-f0-9]{2}){5}|" +
                "(?:[0-9]{1,3}\\.){3}[0-9]{1,3}|(?:[0-9a-f]{0,4}:){3,7}[0-9a-f]{0,4})"
        )
        val spaceRun = Regex("\\s{2,}")
        val edgeChars = charArrayOf(' ', '-', '\u00b7', '|', '/', '(', ')', ':', ',', '_')
    }
}

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Discovering : ConnectionState
    data object AwaitingPairingCode : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data class Reconnecting(val attempt: Int, val reason: String) : ConnectionState
}

enum class PairingPrompt { HexCode, TvApproval, SamsungPin, FireTvPin }

/** The apps the shortcut row can open. */
enum class TvApp(
    val label: String,
    val short: String,
    /** Text used to find the app in the TV's installed app list. */
    val match: String,
    /** Package names used by Fire TV. The first match wins. */
    val fireTvPackages: List<String>,
    /** DIAL names used by Fire TV and Samsung as a fallback. */
    val dialNames: List<String>
) {
    Netflix(
        "Netflix", "Netflix", "netflix",
        listOf("com.netflix.ninja"), listOf("Netflix")
    ),
    PrimeVideo(
        "Prime Video", "Prime Video", "prime",
        listOf("com.amazon.cloud9", "com.amazon.firebat", "com.amazon.avod"),
        listOf("PrimeVideo", "AmazonInstantVideo")
    ),
    YouTube(
        "YouTube", "YouTube", "youtube",
        listOf("com.amazon.firetv.youtube", "com.google.android.youtube.tv"),
        listOf("YouTube")
    ),
    Hotstar(
        "Disney+ Hotstar", "Hotstar", "hotstar",
        listOf("in.startv.hotstar", "com.hotstar.android", "com.hotstar.android.tv"),
        listOf("Hotstar")
    )
}

/**
 * An app that is already installed on the TV. [id] is the TV's own app id
 * (a Tizen app id, or an Android package name), so a tap starts that exact app.
 */
data class TvInstalledApp(val id: String, val name: String) {
    val label: String get() = name.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
        .trim().take(40)
}

private val TvAppId = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,191}")

internal fun String.isTvAppId(): Boolean = matches(TvAppId)

internal fun tvInstalledApp(id: String, label: String): TvInstalledApp? {
    if (!id.isTvAppId()) return null
    return TvInstalledApp(id, label.take(256)).takeIf { it.label.isNotEmpty() }
}

data class TvVolume(val level: Int, val max: Int, val muted: Boolean) {
    /** 0 to 100, or null when the TV did not send a usable level. */
    val percent: Int? get() = if (max > 0) (level.coerceIn(0, max) * 100) / max else null
}

data class Credentials(
    val identity: String = "",
    val fingerprint: String = "",
    val token: String = "",
    val clientName: String = ""
)

/**
 * Cleans text before it goes to a TV: no control characters, and a bounded UTF-8 size.
 * Returns null when the text cannot be sent safely.
 */
internal fun remoteText(text: String): String? {
    val clean = text.filterNot(Char::isISOControl)
    if (clean.length > 512) return null
    if (clean.encodeToByteArray().size > 1500) return null
    return clean
}

class PairingRejected : java.io.IOException("The TV rejected the saved pairing")
class IncorrectCode : java.io.IOException("Incorrect code")
class CodeExpired : java.io.IOException("Code expired — tap to resend")
class TvUnreachable : java.io.IOException("TV unreachable")
class TrustChanged : java.security.GeneralSecurityException("The TV certificate changed. Verify the TV before pairing again.")

enum class RemoteKey(val android: Int, val samsung: String, val samsungAlternate: String? = null) {
    Up(19, "KEY_UP"), Down(20, "KEY_DOWN"), Left(21, "KEY_LEFT"), Right(22, "KEY_RIGHT"),
    Select(23, "KEY_ENTER"), Back(4, "KEY_RETURN"), Home(3, "KEY_HOME"),
    Source(178, "KEY_SOURCE"), Menu(82, "KEY_MENU"), Settings(176, "KEY_TOOLS"),
    Power(26, "KEY_POWER"), TvPower(177, "KEY_POWER"), Sleep(223, "KEY_POWER"),
    VolumeUp(24, "KEY_VOLUP"), VolumeDown(25, "KEY_VOLDOWN"), Mute(164, "KEY_MUTE"),
    ChannelUp(166, "KEY_CHUP"), ChannelDown(167, "KEY_CHDOWN"),
    Rewind(89, "KEY_REWIND"), PlayPause(85, "KEY_PLAY", "KEY_PAUSE"), FastForward(90, "KEY_FF"),
    Previous(88, "KEY_PREVIOUS"), Next(87, "KEY_NEXT"),
    Zero(7, "KEY_0"), One(8, "KEY_1"), Two(9, "KEY_2"), Three(10, "KEY_3"),
    Four(11, "KEY_4"), Five(12, "KEY_5"), Six(13, "KEY_6"), Seven(14, "KEY_7"),
    Eight(15, "KEY_8"), Nine(16, "KEY_9"), Delete(67, "KEY_DEL");

    val isAudio: Boolean get() = this == VolumeUp || this == VolumeDown || this == Mute

    companion object {
        val digits = listOf(Zero, One, Two, Three, Four, Five, Six, Seven, Eight, Nine)
    }
}

interface TvRemoteController : AutoCloseable {
    /** Completes once the TV authorizes this device. [requestCode] waits for UI input if needed. */
    suspend fun pair(
        onPrompt: suspend (PairingPrompt) -> Unit,
        requestCode: suspend () -> String
    ): Credentials

    /** Owns the live connection until cancellation, transport failure, or rejection. */
    suspend fun connect(credentials: Credentials, onReady: suspend (Credentials) -> Unit)
    val commandFeedback: Flow<String> get() = emptyFlow()
    val supportsText: Boolean
    val replacesText: Boolean get() = false
    fun supportsKey(key: RemoteKey): Boolean = true
    /** Volume updates the TV sends by itself. Empty when the TV has no volume report. */
    val volume: Flow<TvVolume> get() = emptyFlow()
    val supportsApps: Boolean get() = false
    /** Apps installed on the TV. Empty until the TV publishes its list. */
    val installedApps: Flow<List<TvInstalledApp>> get() = emptyFlow()
    /** True once the TV answered with its app list, even when that list is empty. */
    val appsLoaded: Flow<Boolean> get() = emptyFlow()
    fun launchApp(app: TvApp): Boolean = false
    /** Starts an app by the TV's own id, which is how a non-standard app is opened. */
    fun launchApp(id: String): Boolean = false
    /** Asks the TV for a fresh app list. */
    fun refreshApps() = Unit
    fun sendKey(key: RemoteKey): Boolean
    fun sendText(text: String): Boolean
    fun editText(deleteCount: Int, insert: String): Boolean? = null
    fun finishText() = Unit
    override fun close()
}

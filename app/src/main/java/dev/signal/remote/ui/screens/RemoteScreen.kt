package dev.signal.remote.ui.screens

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import dev.signal.remote.protocol.TvPlatform
import dev.signal.remote.R
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.signal.remote.protocol.ConnectionState
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.service.RemoteSession
import dev.signal.remote.ui.components.*
import dev.signal.remote.ui.theme.*

private enum class Panel { Devices, Manual, Numpad, Keyboard, Audio, Privacy, Playback, More }

@Composable
fun RemoteScreen(model: RemoteViewModel, onConnect: () -> Unit) {
    val session by model.session.collectAsStateWithLifecycle()
    val ui by model.ui.collectAsStateWithLifecycle()
    val saved by model.saved.collectAsStateWithLifecycle()
    val audio by model.audioRoute.collectAsStateWithLifecycle()
    val activeAudio = audio.device?.takeIf { it.id != session.device?.id }
    val snackbar = remember { SnackbarHostState() }
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var trackpad by rememberSaveable { mutableStateOf(false) }
    var power by rememberSaveable { mutableStateOf(false) }
    var forgotten by remember { mutableStateOf<TvDevice?>(null) }

    LaunchedEffect(panel) {
        if (panel == Panel.Devices) model.scan()
    }
    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            model.clearMessage()
        }
    }
    LaunchedEffect(session.prompt) {
        if (session.prompt != null) panel = null
    }
    LaunchedEffect(session.error, session.prompt) {
        if (session.prompt == null && (session.device == null || session.connection == ConnectionState.Connected)) {
            session.error?.let { snackbar.showSnackbar(it) }
        }
    }

    fun openKeyboard() {
        when {
            session.connection != ConnectionState.Connected -> model.message("Connect to a TV first")
            !session.supportsText -> model.message("This TV does not support remote typing")
            else -> panel = Panel.Keyboard
        }
    }

    fun connect(device: TvDevice) {
        panel = null
        model.select(device)
        onConnect()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Base,
        snackbarHost = { SnackbarHost(snackbar) }
    ) { insets ->
        Box(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF161427), Base, Base)))
                .padding(insets),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Image(painterResource(R.drawable.ak_remote_art), null, Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)))
                    Text(stringResource(R.string.app_name), color = Ink, style = MaterialTheme.typography.headlineMedium)
                }
                Header(
                    session = session,
                    modifier = Modifier.fillMaxWidth(),
                    onDevices = { panel = Panel.Devices },
                    onPower = { if (session.connection == ConnectionState.Connected) power = true else model.message("Connect to a TV first") }
                )
                if (session.device == null) {
                    val available = (saved + ui.nearby).distinctBy { it.id }
                    Surface(shape = RoundedCornerShape(24.dp), color = Deck, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                if (available.isEmpty()) "Connect a TV" else "Choose a TV",
                                style = MaterialTheme.typography.titleMedium
                            )
                            available.take(3).forEach { tv ->
                                DeviceRow(tv, selected = false, onSelect = { connect(tv) })
                            }
                            if (ui.scanning) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("Looking for TVs on this Wi-Fi…", color = Subtle)
                            } else if (available.isEmpty()) {
                                Text("Turn on your TV and connect it to the same Wi-Fi as this phone.", color = Subtle)
                            }
                            TextButton(onClick = tactile { panel = Panel.Devices }) {
                                Text(if (available.isEmpty() && !ui.scanning) "Find TVs" else "All TVs and options")
                            }
                        }
                    }
                } else if (session.prompt == null && session.connection != ConnectionState.Connected) {
                    ConnectionNotice(session, { model.retry() }, { model.retry(repair = true) },
                        { panel = Panel.Devices }, model::disconnect)
                }
                Surface(shape = RoundedCornerShape(26.dp), color = Deck, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("D-pad" to false, "Touchpad" to true).forEach { (name, value) ->
                                FilterChip(
                                    selected = trackpad == value,
                                    onClick = tactile { trackpad = value },
                                    label = { Text(name) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Color(0xFF38304E), selectedLabelColor = Lilac
                                    ),
                                    border = null
                                )
                            }
                        }
                        NavigationPad(trackpad, model::key)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KeySurface("Back", Icons.AutoMirrored.Rounded.ArrowBack,
                                Modifier.weight(1f).height(51.dp), caption = true) { model.key(RemoteKey.Back) }
                            KeySurface("Home", Icons.Rounded.Home,
                                Modifier.weight(1f).height(51.dp), caption = true) { model.key(RemoteKey.Home) }
                        }
                    }
                }
                val volumeShape = RoundedCornerShape(22.dp)
                Row(
                    Modifier.fillMaxWidth().clip(volumeShape).background(Deck)
                        .border(1.dp, Edge, volumeShape).padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KeySurface("Volume down", Icons.Rounded.Remove, Modifier.weight(1f).height(52.dp),
                        tint = Lilac, framed = false, repeatable = true) { model.key(RemoteKey.VolumeDown) }
                    KeySurface("Mute", Icons.AutoMirrored.Rounded.VolumeOff, Modifier.weight(1.15f).height(52.dp),
                        caption = true, framed = false) { model.key(RemoteKey.Mute) }
                    KeySurface("Volume up", Icons.Rounded.Add, Modifier.weight(1f).height(52.dp),
                        tint = Lilac, framed = false, repeatable = true) { model.key(RemoteKey.VolumeUp) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KeySurface("Menu", Icons.Rounded.Menu, Modifier.weight(1f).height(54.dp), caption = true) {
                        model.key(RemoteKey.Menu)
                    }
                    KeySurface("Keyboard", Icons.Rounded.Keyboard, Modifier.weight(1f).height(54.dp),
                        caption = true, action = ::openKeyboard)
                    KeySurface("More", Icons.Rounded.MoreHoriz, Modifier.weight(1f).height(54.dp), caption = true) {
                        panel = Panel.More
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }

    val prompt = session.prompt
    if (prompt != null && panel == null) {
        PairingSheet(session, model::submitCode, model::resend, model::disconnect)
    }

    when (panel) {
        Panel.Devices -> DeviceSheet(
            session, saved, ui.nearby, ui.scanning, onDismiss = { panel = null }, onScan = model::scan,
            onManual = { panel = Panel.Manual }, onSelect = ::connect,
            onForget = { forgotten = it },
            onDisconnect = { model.disconnect(); panel = null }, onPrivacy = { panel = Panel.Privacy }
        )
        Panel.Manual -> ManualSheet(onDismiss = { panel = Panel.Devices }) { platform, address ->
            val device = model.manual(platform, address)
            if (device == null) false else { connect(device); true }
        }
        Panel.Numpad -> NumpadSheet(onDismiss = { panel = null }, send = model::key)
        Panel.Keyboard -> KeyboardSheet(
            enabled = session.connection == ConnectionState.Connected && session.supportsText,
            onDismiss = { model.finishText(); panel = null }, send = model::type, delete = model::delete,
            replacesText = session.replacesText, edit = model::editText
        )
        Panel.Audio -> VolumeDeviceSheet(saved, session.device, audio.device,
            onDismiss = { panel = null }, onSelect = { model.setAudioTarget(it); panel = null },
            onAddTv = { panel = Panel.Devices })
        Panel.Privacy -> PrivacySheet { panel = Panel.Devices }
        Panel.Playback -> PlaybackSheet(session.supportedKeys, model::key) { panel = Panel.More }
        Panel.More -> MoreRemoteSheet(
            session, activeAudio,
            onKey = { model.key(it); panel = null },
            onPlayback = { panel = Panel.Playback },
            onNumbers = { panel = Panel.Numpad },
            onAudio = { panel = Panel.Audio },
            onDismiss = { panel = null }
        )
        null -> Unit
    }

    if (power) {
        val streaming = session.device?.platform != TvPlatform.Samsung
        AlertDialog(
            onDismissRequest = { power = false },
            title = { Text("Power") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TV power targets ${activeAudio?.displayName ?: session.device?.displayName ?: "the selected TV"}.")
                    if (streaming) Text("Sleep puts the selected device in standby. TV power uses the connected TV or HDMI-CEC.")
                }
            },
            confirmButton = {
                TextButton(onClick = tactile { power = false; model.key(RemoteKey.TvPower) }) { Text("TV power") }
            },
            dismissButton = {
                if (streaming) TextButton(onClick = tactile { power = false; model.key(RemoteKey.Sleep) }) { Text("Sleep device") }
                else TextButton(onClick = tactile { power = false }) { Text("Cancel") }
            }
        )
    }
    forgotten?.let { tv ->
        AlertDialog(
            onDismissRequest = { forgotten = null },
            title = { Text("Forget ${tv.displayName}?") },
            text = { Text("You’ll need to pair with this TV again before using it.") },
            confirmButton = { TextButton(onClick = tactile { model.forget(tv); forgotten = null }) { Text("Forget TV") } },
            dismissButton = { TextButton(onClick = tactile { forgotten = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ConnectionNotice(
    session: RemoteSession,
    retry: () -> Unit,
    repair: () -> Unit,
    choose: () -> Unit,
    disconnect: () -> Unit
) {
    val retrying = session.connection as? ConnectionState.Reconnecting
    Surface(shape = RoundedCornerShape(22.dp), color = Deck, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val detail = session.error ?: session.detail ?: retrying?.reason ?: "Connecting to the TV…"
            Text(detail, color = if (session.error != null) Crimson else Ink)
            if (session.connection == ConnectionState.Connecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (retrying != null) {
                Text("The app will retry using your saved pairing.", color = Subtle)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    session.canRepair -> Button(onClick = tactile(repair)) { Text("Pair again") }
                    session.connection == ConnectionState.Connecting ->
                        TextButton(onClick = tactile(disconnect)) { Text("Cancel") }
                    else -> Button(onClick = tactile(retry)) { Text("Retry now") }
                }
                TextButton(onClick = tactile(choose)) { Text("Choose TV") }
            }
        }
    }
}

@Composable
private fun Header(session: RemoteSession, modifier: Modifier, onDevices: () -> Unit, onPower: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    val (status, color) = when (val state = session.connection) {
        ConnectionState.Connected -> "Connected" to Green
        is ConnectionState.Reconnecting -> (if (state.reason == "Waiting for Wi-Fi") state.reason else "Reconnecting…") to Amber
        ConnectionState.AwaitingPairingCode -> "Pairing" to Amber
        ConnectionState.Connecting -> "Connecting…" to Amber
        ConnectionState.Discovering -> "Scanning…" to Amber
        ConnectionState.Disconnected -> "Disconnected" to Subtle
    }
    val opacity = if (color == Amber || color == Green) {
        val transition = rememberInfiniteTransition(label = "Connection status")
        val pulse by transition.animateFloat(1f, if (color == Green) 0.72f else 0.4f,
            infiniteRepeatable(tween(1050), RepeatMode.Reverse), label = "Status pulse")
        pulse
    } else 1f
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(shape).background(Deck).border(1.dp, Edge, shape)
                .clickable(onClick = tactile(onDevices)).padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Box(Modifier.size(37.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF34304A)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Tv, null, Modifier.size(21.dp), tint = Lilac)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(session.device?.displayName ?: "Choose a TV", style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(7.dp).alpha(opacity).clip(CircleShape).background(color))
                    Text(status, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    session.device?.let {
                        Text(it.platform.label, Modifier.clip(RoundedCornerShape(5.dp)).background(KeyTop)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelMedium, color = Subtle, maxLines = 1)
                    }
                }
            }
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp), tint = Subtle)
        }
        KeySurface("Power", Icons.Rounded.PowerSettingsNew, Modifier.size(53.dp), tint = Crimson,
            shape = CircleShape, colors = listOf(Color(0xFF3A2230), Color(0xFF251923)), action = onPower)
    }
}

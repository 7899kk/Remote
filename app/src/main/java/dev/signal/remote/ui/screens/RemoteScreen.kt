package dev.signal.remote.ui.screens

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import dev.signal.remote.protocol.TvPlatform
import dev.signal.remote.BuildConfig
import dev.signal.remote.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.signal.remote.protocol.ConnectionState
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.protocol.TvApp
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvVolume
import dev.signal.remote.service.RemoteSession
import dev.signal.remote.ui.components.*
import dev.signal.remote.ui.theme.*
import kotlinx.coroutines.launch

private enum class Panel { Devices, Manual, Numpad, Text, Audio, Privacy, Playback, More, Apps }
private enum class Tab { Remote, Text, Apps, Settings }

@Composable
private fun MicroLabel(text: String, modifier: Modifier = Modifier, color: Color = Subtle) {
    Text(
        text.uppercase(), modifier = modifier, color = color,
        fontSize = 9.sp, letterSpacing = 1.9.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

/** Soft violet and blue light pools behind the white cards. */
@Composable
private fun Ambience() {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFFF8F9FF), Base, Color(0xFFF0F1FA)))
        )
    ) {
        Box(
            Modifier.size(420.dp).offset(x = (-140).dp, y = (-210).dp)
                .background(Brush.radialGradient(listOf(Lilac.copy(alpha = 0.20f), Color.Transparent)), CircleShape)
        )
        Box(
            Modifier.size(360.dp).offset(x = 190.dp, y = (-70).dp)
                .background(Brush.radialGradient(listOf(Gold.copy(alpha = 0.14f), Color.Transparent)), CircleShape)
        )
    }
}

@Composable
fun RemoteScreen(model: RemoteViewModel, onConnect: () -> Unit) {
    val session by model.session.collectAsStateWithLifecycle()
    val ui by model.ui.collectAsStateWithLifecycle()
    val saved by model.saved.collectAsStateWithLifecycle()
    val audio by model.audioRoute.collectAsStateWithLifecycle()
    val tvVolume by model.volume.collectAsStateWithLifecycle()
    val appsReady = session.connection == ConnectionState.Connected && session.device != null && session.supportsApps
    val activeAudio = audio.device?.takeIf { it.id != session.device?.id }
    val snackbar = remember { SnackbarHostState() }
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var tab by rememberSaveable { mutableStateOf(Tab.Remote) }
    var trackpad by rememberSaveable { mutableStateOf(false) }
    var power by rememberSaveable { mutableStateOf(false) }
    var forgotten by remember { mutableStateOf<TvDevice?>(null) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()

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

    fun closePanel() {
        panel = null
        tab = Tab.Remote
    }

    fun openText() {
        when {
            session.connection != ConnectionState.Connected -> model.message("Connect to a TV first")
            !session.supportsText -> model.message("This TV does not support remote typing")
            else -> {
                tab = Tab.Text
                panel = Panel.Text
            }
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
        bottomBar = {
            BottomBar(
                selected = tab,
                onRemote = {
                    tab = Tab.Remote
                    scope.launch { scroll.animateScrollTo(0) }
                },
                onText = ::openText,
                onApps = {
                    if (session.device == null) model.message("Connect to a TV first")
                    else { tab = Tab.Apps; panel = Panel.Apps }
                },
                onSettings = {
                    tab = Tab.Settings
                    panel = Panel.Devices
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { insets ->
        Box(Modifier.fillMaxSize()) {
            Ambience()
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().align(Alignment.TopCenter)
                    .verticalScroll(scroll)
                    .padding(insets)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                Header(
                    onSettings = {
                        tab = Tab.Settings
                        panel = Panel.Devices
                    },
                    onPower = {
                        if (session.connection == ConnectionState.Connected) power = true
                        else model.message("Connect to a TV first")
                    }
                )
                DeviceCard(session, onDevices = { panel = Panel.Devices })

                if (session.device == null && ui.restoring) {
                    Column(
                        Modifier.fillMaxWidth().card(RoundedCornerShape(24.dp)).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MicroLabel("Saved TV", color = Gold)
                        Text("Reconnecting to your last TV…", style = MaterialTheme.typography.titleMedium, color = Ink)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold, trackColor = KeyTop)
                        Text("No pairing needed. The app uses the saved connection.", color = Subtle)
                    }
                } else if (session.device == null) {
                    val available = (saved + ui.nearby).distinctBy { it.id }
                    Column(
                        Modifier.fillMaxWidth().card(RoundedCornerShape(24.dp)).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MicroLabel(if (available.isEmpty()) "Step 1" else "Ready to pair", color = Gold)
                        Text(
                            if (available.isEmpty()) "Connect a TV" else "Choose a TV",
                            style = MaterialTheme.typography.titleMedium, color = Ink
                        )
                        available.take(3).forEach { tv ->
                            DeviceRow(tv, selected = false, onSelect = { connect(tv) })
                        }
                        if (ui.scanning) {
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold, trackColor = KeyTop)
                            Text("Looking for TVs on this Wi-Fi…", color = Subtle)
                        } else if (available.isEmpty()) {
                            Text("Turn on your TV and connect it to the same Wi-Fi as this phone.", color = Subtle)
                        }
                        TextButton(onClick = tactile { panel = Panel.Devices }) {
                            Text(
                                if (available.isEmpty() && !ui.scanning) "Find TVs" else "All TVs and options",
                                color = Gold, fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                } else if (session.prompt == null && session.connection != ConnectionState.Connected) {
                    ConnectionNotice(session, { model.retry() }, { model.retry(repair = true) },
                        { panel = Panel.Devices }, model::disconnect)
                }

                ControlDeck(
                    trackpad = trackpad,
                    onTrackpad = { trackpad = it },
                    volume = tvVolume,
                    channel = RemoteKey.ChannelUp in session.supportedKeys,
                    onKey = model::key,
                    onText = ::openText
                )

                TextPad(
                    connected = session.connection == ConnectionState.Connected,
                    supportsText = session.supportsText,
                    replacesText = session.replacesText,
                    send = model::type,
                    edit = model::editText,
                    backspace = model::delete,
                    onEnter = { model.key(RemoteKey.Select) },
                    modifier = Modifier.fillMaxWidth()
                )

                Column(
                    Modifier.fillMaxWidth().card(RoundedCornerShape(24.dp)).padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        MicroLabel("Open app", color = Gold)
                        Spacer(Modifier.weight(1f))
                        Text(
                            when {
                                appsReady -> "Tap to launch"
                                session.connection != ConnectionState.Connected -> "Connect first"
                                else -> "Not available"
                            },
                            color = Subtle, fontSize = 9.sp, letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvApp.entries.forEachIndexed { index, app ->
                            AppTile(app, brand[index % brand.size], Modifier.weight(1f), enabled = appsReady) {
                                model.launchApp(app)
                            }
                        }
                    }
                    Text(
                        "Apps open straight on the TV. If one does not open, check that it is installed.",
                        color = Subtle, fontSize = 10.sp, lineHeight = 14.sp
                    )
                }

                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    MicroLabel(
                        (session.device?.platform?.label?.let { "$it · " } ?: "") +
                            "v${BuildConfig.VERSION_NAME} · local network only",
                        color = Subtle.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }

    val prompt = session.prompt
    if (prompt != null && panel == null) {
        PairingSheet(session, model::submitCode, model::resend, model::disconnect)
    }

    when (panel) {
        Panel.Devices -> DeviceSheet(
            session, saved, ui.nearby, ui.scanning, onDismiss = ::closePanel, onScan = model::scan,
            onManual = { panel = Panel.Manual }, onSelect = ::connect,
            onForget = { forgotten = it },
            onDisconnect = { model.disconnect(); closePanel() }, onPrivacy = { panel = Panel.Privacy }
        )
        Panel.Manual -> ManualSheet(onDismiss = { panel = Panel.Devices }) { platform, address ->
            val device = model.manual(platform, address)
            if (device == null) false else { connect(device); true }
        }
        Panel.Numpad -> NumpadSheet(onDismiss = { panel = null }, send = model::key)
        Panel.Text -> TextSheet(
            enabled = session.connection == ConnectionState.Connected && session.supportsText,
            supportsText = session.supportsText,
            replacesText = session.replacesText,
            onDismiss = { model.finishText(); closePanel() },
            send = model::type, edit = model::editText, delete = model::delete,
            onEnter = { model.key(RemoteKey.Select) }
        )
        Panel.Apps -> AppsSheet(
            onDismiss = ::closePanel,
            onLaunch = { model.launchApp(it) }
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
            containerColor = Deck,
            title = { Text("Power") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TV power targets ${activeAudio?.displayName ?: session.device?.displayName ?: "the selected TV"}.")
                    if (streaming) Text("Sleep puts the selected device in standby. TV power uses the connected TV or HDMI-CEC.")
                }
            },
            confirmButton = {
                TextButton(onClick = tactile { power = false; model.key(RemoteKey.TvPower) }) { Text("TV power", color = Gold) }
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
            containerColor = Deck,
            title = { Text("Forget ${tv.displayName}?") },
            text = { Text("You'll need to pair with this TV again before using it.") },
            confirmButton = { TextButton(onClick = tactile { model.forget(tv); forgotten = null }) { Text("Forget TV", color = Crimson) } },
            dismissButton = { TextButton(onClick = tactile { forgotten = null }) { Text("Cancel") } }
        )
    }
}

/** Brand colors for the app shortcut tiles. */
private val brand = listOf(
    Color(0xFFE50914), Color(0xFF00A8E1), Color(0xFFFF0033), Color(0xFF1F80E0)
)

@Composable
private fun Header(onSettings: () -> Unit, onPower: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(13.dp))
                .background(Brush.verticalGradient(listOf(Gold, Lilac))),
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(R.drawable.ic_remote), null, Modifier.size(22.dp), tint = Color.White)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.app_name).uppercase(), color = Ink,
                fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.8.sp
            )
            MicroLabel("Your TV remote")
        }
        KeySurface("Settings", Icons.Rounded.Settings, Modifier.size(46.dp), tint = Subtle,
            shape = CircleShape, action = onSettings)
        KeySurface("Power", Icons.Rounded.PowerSettingsNew, Modifier.size(46.dp), tint = Crimson,
            shape = CircleShape, action = onPower)
    }
}

@Composable
private fun DeviceCard(session: RemoteSession, onDevices: () -> Unit) {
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
    Row(
        Modifier.fillMaxWidth().card(shape).clickable(onClick = tactile(onDevices))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                .background(Lilac.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Tv, null, Modifier.size(22.dp), tint = Lilac)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(session.device?.displayName ?: "Choose a TV", style = MaterialTheme.typography.titleMedium,
                color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(6.dp).alpha(opacity).clip(CircleShape).background(color))
                Text(status, style = MaterialTheme.typography.labelMedium, color = color,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                session.device?.let {
                    Text(
                        it.platform.label.uppercase(),
                        Modifier.clip(RoundedCornerShape(5.dp)).background(KeyTop)
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        fontSize = 8.sp, letterSpacing = 0.9.sp, color = Subtle, maxLines = 1
                    )
                }
            }
        }
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp), tint = Subtle)
    }
}

@Composable
private fun ModeToggle(trackpad: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(KeyTop).padding(4.dp)
    ) {
        listOf("D-PAD" to false, "TOUCHPAD" to true).forEach { (label, value) ->
            val selected = trackpad == value
            Box(
                Modifier.weight(1f).heightIn(min = 38.dp).clip(RoundedCornerShape(12.dp))
                    .then(
                        if (selected) Modifier
                            .background(Deck)
                            .shadow(3.dp, RoundedCornerShape(12.dp),
                                ambientColor = CardShadow.copy(alpha = 0.10f),
                                spotColor = CardShadow.copy(alpha = 0.12f))
                        else Modifier
                    )
                    .clickable(onClick = tactile { if (!selected) onChange(value) }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label, color = if (selected) Gold else Subtle,
                    fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.7.sp
                )
            }
        }
    }
}

@Composable
private fun ControlDeck(
    trackpad: Boolean,
    onTrackpad: (Boolean) -> Unit,
    volume: TvVolume?,
    channel: Boolean,
    onKey: (RemoteKey) -> Unit,
    onText: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().card(RoundedCornerShape(28.dp)).padding(horizontal = 14.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (trackpad) 16.dp else 12.dp)
    ) {
        ModeToggle(trackpad, onTrackpad)
        // The touchpad gets the whole card: no volume or channel rails around it.
        if (trackpad) {
            NavigationPad(true, onKey)
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                VolumeRail(volume, up = { onKey(RemoteKey.VolumeUp) }, mute = { onKey(RemoteKey.Mute) },
                    down = { onKey(RemoteKey.VolumeDown) })
                Box(Modifier.weight(1f)) { NavigationPad(false, onKey) }
                ChannelRail(
                    enabled = channel,
                    up = { onKey(RemoteKey.ChannelUp) },
                    down = { onKey(RemoteKey.ChannelDown) }
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KeySurface("Back", Icons.AutoMirrored.Rounded.ArrowBack,
                Modifier.weight(1f).height(52.dp), caption = true) { onKey(RemoteKey.Back) }
            KeySurface("Home", Icons.Rounded.Home,
                Modifier.weight(1f).height(52.dp), caption = true) { onKey(RemoteKey.Home) }
            KeySurface("Text", Icons.Rounded.Keyboard,
                Modifier.weight(1f).height(52.dp), caption = true, tint = Lilac) { onText() }
        }
    }
}

@Composable
private fun VolumeRail(volume: TvVolume?, up: () -> Unit, mute: () -> Unit, down: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KeySurface("Volume up", Icons.Rounded.Add, Modifier.size(46.dp),
            shape = RoundedCornerShape(15.dp), tint = Ink, repeatable = true, action = up)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            MicroLabel("Vol")
            Text(
                when {
                    volume == null -> "—"
                    volume.muted -> "Mute"
                    else -> "${volume.percent ?: 0}%"
                },
                color = if (volume?.muted == true) Crimson else Ink,
                fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1
            )
        }
        KeySurface("Volume down", Icons.Rounded.Remove, Modifier.size(46.dp),
            shape = RoundedCornerShape(15.dp), tint = Ink, repeatable = true, action = down)
        KeySurface("Mute", Icons.AutoMirrored.Rounded.VolumeOff, Modifier.size(46.dp),
            shape = RoundedCornerShape(15.dp), tint = Gold, action = mute)
    }
}

@Composable
private fun ChannelRail(enabled: Boolean, up: () -> Unit, down: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KeySurface("Channel up", Icons.Rounded.KeyboardArrowUp, Modifier.size(46.dp),
            shape = RoundedCornerShape(15.dp), tint = if (enabled) Ink else Subtle, repeatable = true, action = up)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            MicroLabel("Ch")
            Text(if (enabled) "TV" else "—", color = Subtle, fontSize = 11.sp,
                fontWeight = FontWeight.Bold, maxLines = 1)
        }
        KeySurface("Channel down", Icons.Rounded.KeyboardArrowDown, Modifier.size(46.dp),
            shape = RoundedCornerShape(15.dp), tint = if (enabled) Ink else Subtle, repeatable = true, action = down)
    }
}

@Composable
private fun AppTile(
    app: TvApp,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    action: () -> Unit
) {
    val alpha = if (enabled) 1f else 0.45f
    Box(
        modifier.height(72.dp).alpha(alpha).clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(color, color.copy(alpha = 0.86f))))
            .clickable(onClick = tactile(action))
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                app.short, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp
            )
            Text(
                "OPEN", color = Color.White.copy(alpha = 0.78f), fontSize = 8.sp,
                letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun BottomBar(
    selected: Tab,
    onRemote: () -> Unit,
    onText: () -> Unit,
    onApps: () -> Unit,
    onSettings: () -> Unit
) {
    val items = listOf(
        Triple(Tab.Remote, "Remote", Icons.Rounded.TouchApp) to onRemote,
        Triple(Tab.Text, "Text", Icons.Rounded.Keyboard) to onText,
        Triple(Tab.Apps, "Apps", Icons.Rounded.Apps) to onApps,
        Triple(Tab.Settings, "Settings", Icons.Rounded.Settings) to onSettings
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 10.dp)
            .navigationBarsPadding()
            .shadow(14.dp, RoundedCornerShape(26.dp),
                ambientColor = CardShadow.copy(alpha = 0.16f),
                spotColor = CardShadow.copy(alpha = 0.18f))
            .clip(RoundedCornerShape(26.dp))
            .background(Deck)
            .border(1.dp, Edge, RoundedCornerShape(26.dp))
            .padding(horizontal = 6.dp, vertical = 8.dp)
    ) {
        items.forEach { (entry, action) ->
            val (target, label, icon) = entry
            val active = selected == target
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = tactile(action))
                    .padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    Modifier.size(30.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (active) Gold.copy(alpha = 0.12f) else Color.Transparent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, null, Modifier.size(20.dp), tint = if (active) Gold else Subtle)
                }
                Text(label, color = if (active) Gold else Subtle, fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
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
    Column(
        Modifier.fillMaxWidth().card(RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val detail = session.error ?: session.detail ?: retrying?.reason ?: "Connecting to the TV…"
        Text(detail, color = if (session.error != null) Crimson else Ink)
        if (session.connection == ConnectionState.Connecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold, trackColor = KeyTop)
        } else if (retrying != null) {
            Text("The app keeps retrying with your saved pairing. Press any button or Retry now.", color = Subtle)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                session.canRepair -> Button(
                    onClick = tactile(repair),
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White)
                ) { Text("Pair again") }
                session.connection == ConnectionState.Connecting ->
                    TextButton(onClick = tactile(disconnect)) { Text("Cancel") }
                else -> Button(
                    onClick = tactile(retry),
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.White)
                ) { Text("Retry now") }
            }
            TextButton(onClick = tactile(choose)) { Text("Choose TV", color = Subtle) }
        }
    }
}

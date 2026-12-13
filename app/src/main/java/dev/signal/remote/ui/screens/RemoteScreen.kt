package dev.signal.remote.ui.screens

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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.signal.remote.BuildConfig
import dev.signal.remote.R
import dev.signal.remote.protocol.ConnectionState
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.protocol.TvApp
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvInstalledApp
import dev.signal.remote.protocol.TvPlatform
import dev.signal.remote.service.RemoteSession
import dev.signal.remote.ui.components.*
import dev.signal.remote.ui.theme.*
import kotlinx.coroutines.launch

private enum class Panel { Devices, Manual, Numpad, Text, Audio, Privacy, Playback, More, Apps, Test }
private enum class Tab { Remote, Text, Apps, Settings }

/** Small caption used above groups and under the page title. */
@Composable
private fun MicroLabel(text: String, modifier: Modifier = Modifier, color: Color = Subtle) {
    Text(
        text.uppercase(), modifier = modifier, color = color,
        fontSize = 9.sp, letterSpacing = 1.9.sp, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

/** One faint light pool behind the deck, so the black canvas is not flat. */
@Composable
private fun Ambience() {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF0B0C11), Base, Color(0xFF06070A)))
        )
    ) {
        Box(
            Modifier.size(520.dp).offset(x = (-180).dp, y = (-240).dp)
                .background(Brush.radialGradient(listOf(Color(0xFF1A1C26), Color.Transparent)), CircleShape)
        )
    }
}

@Composable
fun RemoteScreen(model: RemoteViewModel, onConnect: () -> Unit) {
    val session by model.session.collectAsStateWithLifecycle()
    val ui by model.ui.collectAsStateWithLifecycle()
    val saved by model.saved.collectAsStateWithLifecycle()
    val audio by model.audioRoute.collectAsStateWithLifecycle()
    val checks by model.connectionChecks.collectAsStateWithLifecycle()
    val connected = session.connection == ConnectionState.Connected
    val appsReady = connected && session.device != null && session.supportsApps
    val activeAudio = audio.device?.takeIf { it.id != session.device?.id }
    val snackbar = remember { SnackbarHostState() }
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var tab by rememberSaveable { mutableStateOf(Tab.Remote) }
    var power by rememberSaveable { mutableStateOf(false) }
    // Touchpad mode swaps the arrow pad for a drag surface. The choice is kept on the phone.
    var touchpad by rememberSaveable { mutableStateOf(false) }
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
        if (session.prompt == null && (session.device == null || connected)) {
            session.error?.let { snackbar.showSnackbar(it) }
        }
    }
    // The Apps tab asks for a fresh list each time it opens, so a new TV app shows up.
    LaunchedEffect(tab, connected) {
        if (tab == Tab.Apps && connected) model.refreshApps()
    }

    fun closePanel() {
        panel = null
        tab = Tab.Remote
    }

    fun openText() {
        when {
            !connected -> model.message("Connect to a TV first")
            !session.supportsText -> model.message("This TV does not support remote typing")
            else -> tab = Tab.Text
        }
    }

    fun openApps() {
        if (session.device == null) model.message("Connect to a TV first")
        else tab = Tab.Apps
    }

    fun connect(device: TvDevice) {
        panel = null
        model.select(device)
        onConnect()
    }

    val openDevices = tactile { panel = Panel.Devices }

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
                onApps = ::openApps,
                onSettings = { tab = Tab.Settings }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { insets ->
        Box(Modifier.fillMaxSize()) {
            Ambience()
            Column(
                Modifier.widthIn(max = 460.dp).fillMaxWidth().align(Alignment.TopCenter)
                    .verticalScroll(scroll)
                    .padding(insets)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (tab) {
                    Tab.Remote -> RemotePage(
                        session = session, ui = ui, saved = saved, connected = connected, model = model,
                        touchpad = touchpad,
                        onDevices = openDevices,
                        onConnect = ::connect,
                        onScan = model::scan,
                        onDisconnect = { model.disconnect(); tab = Tab.Remote },
                        onRetry = { model.retry() },
                        onRepair = { model.retry(repair = true) },
                        onKey = model::key,
                        onText = ::openText,
                        onApps = ::openApps,
                        onPower = {
                            if (connected) power = true
                            else model.message("Connect to a TV first")
                        }
                    )
                    Tab.Text -> TextPage(
                        session = session, connected = connected,
                        model = model
                    )
                    Tab.Apps -> AppsPage(
                        session = session, appsReady = appsReady, appsLoaded = session.appsLoaded,
                        onRefresh = model::refreshApps,
                        onLaunch = { model.launchApp(it.id, it.label) },
                        onShortcut = model::launchApp,
                        onDevices = openDevices
                    )
                    Tab.Settings -> SettingsPage(
                        session = session, saved = saved, audio = activeAudio,
                        touchpad = touchpad,
                        onTouchpad = { touchpad = !touchpad; tab = Tab.Remote },
                        onNumbers = { panel = Panel.Numpad },
                        onPlayback = { panel = Panel.Playback },
                        onInput = { model.key(RemoteKey.Source) },
                        onTvSettings = { model.key(RemoteKey.Settings) },
                        onDevices = openDevices,
                        onPrivacy = { panel = Panel.Privacy }
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    MicroLabel(
                        (session.device?.platform?.label?.let { "$it · " } ?: "") +
                            "v${BuildConfig.VERSION_NAME} · local network only",
                        color = Subtle.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }

    val prompt = session.prompt
    if (prompt != null && panel == null) {
        PairingSheet(
            session, model::submitCode, model::resend, model::requestTvCode,
            onTest = { panel = Panel.Test; model.runConnectionTest() }
        ) { model.disconnect() }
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
            enabled = connected && session.supportsText,
            supportsText = session.supportsText,
            replacesText = session.replacesText,
            deviceId = session.device?.id,
            onDismiss = { model.finishText(); closePanel() },
            send = model::type, edit = model::editText, delete = model::delete,
            onEnter = { model.key(RemoteKey.Select) }
        )
        Panel.Apps -> AppsSheet(
            installed = session.installedApps,
            onDismiss = ::closePanel,
            onLaunchInstalled = { model.launchApp(it.id, it.label) },
            onLaunch = { model.launchApp(it) }
        )
        Panel.Audio -> VolumeDeviceSheet(saved, session.device, audio.device,
            onDismiss = { panel = null }, onSelect = { model.setAudioTarget(it); panel = null },
            onAddTv = { panel = Panel.Devices })
        Panel.Test -> ConnectionTestSheet(
            device = session.device,
            checks = checks,
            onRun = { model.runConnectionTest() },
            onDismiss = { model.clearConnectionTest(); panel = null }
        )
        Panel.Privacy -> PrivacySheet { panel = null }
        Panel.Playback -> PlaybackSheet(session.supportedKeys, model::key) { panel = null }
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
                TextButton(onClick = tactile { power = false; model.key(RemoteKey.TvPower) }) { Text("TV power", color = Ink) }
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

/** Big page title, the way the reference screens start. */
@Composable
private fun PageTitle(text: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text, color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold,
            letterSpacing = (-0.8).sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (subtitle != null) {
            Text(
                subtitle, color = Subtle, fontSize = 13.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RemotePage(
    session: RemoteSession,
    ui: RemoteUi,
    saved: List<TvDevice>,
    connected: Boolean,
    touchpad: Boolean,
    model: RemoteViewModel,
    onDevices: () -> Unit,
    onConnect: (TvDevice) -> Unit,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
    onRetry: () -> Unit,
    onRepair: () -> Unit,
    onKey: (RemoteKey) -> Unit,
    onText: () -> Unit,
    onApps: () -> Unit,
    onPower: () -> Unit
) {
    val device = session.device
    if (device == null) {
        ConnectPage(ui, saved, session, onConnect, onScan, onDevices)
        return
    }
    // A connected page keeps the reference shape: small back key, TV name, cast key.
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HeaderKey("Back to your TVs", Icons.AutoMirrored.Rounded.ArrowBack, onDisconnect)
        Text(
            device.displayName, modifier = Modifier.weight(1f), color = Ink,
            fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        HeaderKey("Choose a TV", Icons.Rounded.Cast, onDevices)
    }
    if (session.prompt == null && !connected) {
        ConnectionNotice(session, onRetry, onRepair, onDevices, onDisconnect)
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (touchpad) Touchpad(onKey) else NavigationPad(onKey)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(
                Triple("Back", Icons.AutoMirrored.Rounded.ArrowBack, RemoteKey.Back),
                Triple("Menu", Icons.Rounded.Menu, RemoteKey.Menu),
                Triple("Home", Icons.Rounded.Home, RemoteKey.Home)
            ).forEach { (label, icon, key) ->
                KeySurface(
                    label, icon, Modifier.weight(1f).height(58.dp),
                    shape = RoundedCornerShape(20.dp),
                    tint = if (key in session.supportedKeys) Ink else Subtle
                ) { onKey(key) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KeySurface(
                "Volume down", Icons.Rounded.VolumeDown, Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(20.dp), tint = Ink, repeatable = true
            ) { onKey(RemoteKey.VolumeDown) }
            KeySurface(
                "Volume up", Icons.Rounded.VolumeUp, Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(20.dp), tint = Ink, repeatable = true
            ) { onKey(RemoteKey.VolumeUp) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KeySurface(
                "Mute", Icons.AutoMirrored.Rounded.VolumeOff, Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(20.dp), tint = Ink
            ) { onKey(RemoteKey.Mute) }
            KeySurface(
                "TV input", Icons.Rounded.Input, Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(20.dp), tint = Ink
            ) { onKey(RemoteKey.Source) }
            KeySurface(
                "Power", Icons.Rounded.PowerSettingsNew, Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(20.dp), tint = Ink, action = onPower
            )
        }
    }
    // A short live field stays under the keys, so typing is one tap away.
    TextPad(
        connected = connected,
        supportsText = session.supportsText,
        replacesText = session.replacesText,
        deviceId = session.device?.id,
        send = model::type,
        edit = model::editText,
        backspace = model::delete,
        onEnter = { model.key(RemoteKey.Select) },
        modifier = Modifier.fillMaxWidth(),
        showKeys = false
    )
}

/** First screen: the TV list from the reference. */
@Composable
private fun ConnectPage(
    ui: RemoteUi,
    saved: List<TvDevice>,
    session: RemoteSession,
    onConnect: (TvDevice) -> Unit,
    onScan: () -> Unit,
    onDevices: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        PageTitle("Remote", "Connect to your TV")
        Spacer(Modifier.weight(1f))
        HeaderKey("All TVs", Icons.Rounded.Cast, onDevices)
    }
    if (ui.restoring) {
        Column(
            Modifier.fillMaxWidth().card(RoundedCornerShape(22.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Reconnecting to your last TV…", style = MaterialTheme.typography.titleMedium, color = Ink)
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink, trackColor = KeyTop)
            Text("No pairing needed. The app uses the saved connection.", color = Subtle, fontSize = 13.sp)
        }
    }
    val available = (saved + ui.nearby).distinctBy { it.id }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        available.take(4).forEach { tv ->
            TvRow(tv, onConnect)
        }
        if (ui.scanning) {
            Text("Looking for TVs on this Wi-Fi…", color = Subtle, fontSize = 13.sp)
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink, trackColor = KeyTop)
        } else if (available.isEmpty()) {
            Text(
                "Turn on your TV and put it on the same Wi-Fi as this phone, then add it by IP.",
                color = Subtle, fontSize = 13.sp, lineHeight = 19.sp
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                .background(KeyTop)
                .border(1.dp, Edge, RoundedCornerShape(50))
                .clickable(onClick = tactile(onScan))
                .padding(vertical = 17.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(19.dp), tint = Ink)
                Text("Rescan", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        session.error?.let { Text(it, color = Crimson, fontSize = 13.sp) }
    }
}

/** A large rounded row with a TV mark, name, platform and a chevron. */
@Composable
private fun TvRow(tv: TvDevice, onSelect: (TvDevice) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(KeyTop)
            .clickable(onClick = tactile { onSelect(tv) })
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(Icons.Rounded.Tv, null, Modifier.size(26.dp), tint = Ink)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                tv.displayName, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(tv.platform.label, color = Subtle, fontSize = 12.sp, maxLines = 1)
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(22.dp), tint = Subtle)
    }
}

@Composable
private fun HeaderKey(label: String, icon: ImageVector, action: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .clickable(onClick = tactile(action))
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = Ink)
    }
}

@Composable
private fun TextPage(session: RemoteSession, connected: Boolean, model: RemoteViewModel) {
    PageTitle("Text", "Type on your TV")
    if (!connected) Text("Connect to a TV to type.", color = Subtle, fontSize = 13.sp)
    else if (!session.supportsText) Text("This TV does not accept typed text.", color = Subtle, fontSize = 13.sp)
    TextPad(
        connected = connected,
        supportsText = session.supportsText,
        replacesText = session.replacesText,
        deviceId = session.device?.id,
        send = model::type,
        edit = model::editText,
        backspace = model::delete,
        onEnter = { model.key(RemoteKey.Select) },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun AppsPage(
    session: RemoteSession,
    appsReady: Boolean,
    appsLoaded: Boolean,
    onRefresh: () -> Unit,
    onLaunch: (TvInstalledApp) -> Unit,
    onShortcut: (TvApp) -> Unit,
    onDevices: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        PageTitle("Apps", "Installed on your TV")
        Spacer(Modifier.weight(1f))
        HeaderKey("Refresh apps", Icons.Rounded.Refresh, onRefresh)
    }
    if (session.device == null) {
        Text("Connect to a TV to see its apps.", color = Subtle, fontSize = 13.sp)
    } else if (!appsReady) {
        Text("The TV is not ready yet. The list appears after it connects.", color = Subtle, fontSize = 13.sp)
    } else if (!appsLoaded && session.installedApps.isEmpty()) {
        // The TV is asked as soon as the connection is up, so this shows for a moment only.
        Text("Reading the app list from your TV…", color = Subtle, fontSize = 13.sp)
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink, trackColor = KeyTop)
    }
    val installed = session.installedApps
    if (installed.isNotEmpty()) {
        installed.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { app ->
                    AppCard(app.label, Modifier.weight(1f)) { onLaunch(app) }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Text(
            "These apps come from your TV. A tap starts that app on the TV.",
            color = Subtle, fontSize = 11.sp, lineHeight = 15.sp
        )
    } else if (appsReady && appsLoaded) {
        Text(
            "Your TV does not publish its app list. Use the shortcuts below, or open the TV menu with Home.",
            color = Subtle, fontSize = 13.sp, lineHeight = 19.sp
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvApp.entries.forEach { app ->
                AppCard(app.short, Modifier.weight(1f)) { onShortcut(app) }
            }
        }
    }
    TextButton(onClick = tactile(onDevices)) { Text("Choose another TV", color = Subtle) }
}

@Composable
private fun AppCard(label: String, modifier: Modifier = Modifier, action: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp))
            .background(KeyTop)
            .clickable(onClick = tactile(action))
            .padding(vertical = 12.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(13.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF33343D), Color(0xFF23242B)))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label.take(1).uppercase(), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
        }
        Text(
            label, color = Subtle, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

/** The list from the reference Settings screen, plus the TV and privacy routes. */
@Composable
private fun SettingsPage(
    session: RemoteSession,
    saved: List<TvDevice>,
    audio: TvDevice?,
    touchpad: Boolean,
    onTouchpad: () -> Unit,
    onNumbers: () -> Unit,
    onPlayback: () -> Unit,
    onInput: () -> Unit,
    onTvSettings: () -> Unit,
    onDevices: () -> Unit,
    onPrivacy: () -> Unit
) {
    PageTitle("Settings", session.device?.displayName ?: "No TV connected")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsRow(
            "Touchpad",
            if (touchpad) "On — drag to move, tap to select" else "Off — tap to use a drag pad",
            Icons.Rounded.TouchApp, onTouchpad
        )
        SettingsRow("Number Pad", "Channel numbers and code entry", Icons.Rounded.Dialpad, onNumbers)
        SettingsRow("Playback Controls", "Play, pause and skip", Icons.Rounded.PlayArrow, onPlayback)
        SettingsRow("TV Input", "Switch the TV source", Icons.Rounded.Input, onInput)
        SettingsRow("TV Settings", "Open the TV menu", Icons.Rounded.Settings, onTvSettings)
        SettingsRow(
            "Your TVs", "${saved.size} saved${audio?.let { " · volume to ${it.displayName}" } ?: ""}",
            Icons.Rounded.Tv, onDevices
        )
        SettingsRow("Privacy", "Saved on this phone only", Icons.Rounded.Lock, onPrivacy)
    }
}

@Composable
private fun SettingsRow(label: String, hint: String, icon: ImageVector, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(KeyTop)
            .clickable(onClick = tactile(action))
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Ink)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(hint, color = Subtle, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp), tint = Subtle)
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
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp)
            .navigationBarsPadding()
            .shadow(18.dp, RoundedCornerShape(30.dp),
                ambientColor = CardShadow.copy(alpha = 0.5f),
                spotColor = CardShadow.copy(alpha = 0.6f))
            .clip(RoundedCornerShape(30.dp))
            .background(Deck)
            .border(1.dp, Edge, RoundedCornerShape(30.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        items.forEach { (entry, action) ->
            val (target, label, icon) = entry
            val active = selected == target
            Box(
                Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(22.dp))
                    .background(if (active) KeyTop else Color.Transparent)
                    .clickable(onClick = tactile(action))
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(23.dp), tint = if (active) Ink else Subtle)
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
        Text(detail, color = if (session.error != null) Crimson else Ink, fontSize = 14.sp)
        if (session.connection == ConnectionState.Connecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink, trackColor = KeyTop)
        } else if (retrying != null) {
            Text("The app keeps retrying with your saved pairing. Press any button or Retry now.", color = Subtle, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                session.canRepair -> Button(
                    onClick = tactile(repair),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Base)
                ) { Text("Pair again") }
                retrying != null -> Button(
                    onClick = tactile(retry),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Base)
                ) { Text("Retry now") }
                session.connection == ConnectionState.Connecting ->
                    TextButton(onClick = tactile(disconnect)) { Text("Cancel", color = Subtle) }
                else -> Button(
                    onClick = tactile(retry),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Base)
                ) { Text("Retry now") }
            }
            TextButton(onClick = tactile(choose)) { Text("Choose TV", color = Subtle) }
        }
    }
}

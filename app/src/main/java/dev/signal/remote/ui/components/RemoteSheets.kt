package dev.signal.remote.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.signal.remote.R
import dev.signal.remote.protocol.ConnectionState
import dev.signal.remote.protocol.PairingPrompt
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.protocol.TvApp
import dev.signal.remote.protocol.TvInstalledApp
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvPlatform
import dev.signal.remote.service.ConnectionCheck
import dev.signal.remote.service.RemoteSession
import dev.signal.remote.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Deck,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Edge) }
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
                .navigationBarsPadding().padding(start = 22.dp, end = 22.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineMedium)
            content()
        }
    }
}

@Composable
fun DeviceSheet(
    session: RemoteSession, saved: List<TvDevice>, nearby: List<TvDevice>, scanning: Boolean,
    onDismiss: () -> Unit, onScan: () -> Unit, onManual: () -> Unit, onSelect: (TvDevice) -> Unit,
    onForget: (TvDevice) -> Unit, onDisconnect: () -> Unit, onPrivacy: () -> Unit
) {
    Sheet("TVs on your network", onDismiss) {
        if (saved.isNotEmpty()) {
            Text("Paired", style = MaterialTheme.typography.titleMedium, color = Lilac)
            saved.forEach { device ->
                DeviceRow(device, session.device?.id == device.id, { onSelect(device) }) { onForget(device) }
            }
        }
        val unpaired = nearby.filter { tv -> saved.none { it.id == tv.id } }
        if (unpaired.isNotEmpty()) {
            Text("Nearby", style = MaterialTheme.typography.titleMedium, color = Lilac)
            unpaired.forEach { DeviceRow(it, false, { onSelect(it) }) }
        }
        if (scanning) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Scanning for TVs…", color = Subtle)
        } else if (unpaired.isEmpty() && nearby.isEmpty() && saved.isEmpty()) {
            Surface(color = KeyTop, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No TVs found", style = MaterialTheme.typography.titleMedium)
                    Text("1. Put your phone and TV on the same Wi-Fi.", color = Subtle)
                    Text("2. Turn on the TV and check its network settings.", color = Subtle)
                    Text("3. Enter the IP address listed in the TV’s settings.", color = Subtle)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = tactile(onScan), enabled = !scanning, modifier = Modifier.weight(1f)) { Text("Rescan") }
            Button(onClick = tactile(onManual), modifier = Modifier.weight(1.35f)) { Text("Enter IP manually") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (session.device != null && session.connection != ConnectionState.Disconnected) {
                TextButton(onClick = tactile(onDisconnect)) { Text("Disconnect", color = Crimson) }
            }
            TextButton(onClick = tactile(onPrivacy)) { Text("Privacy") }
        }
    }
}

@Composable
fun PrivacySheet(onDismiss: () -> Unit) {
    val appName = stringResource(R.string.app_name)
    Sheet("Privacy", onDismiss) {
        Text("$appName uses your local network to find and control the devices you choose.", color = Subtle)
        Text("TV names, addresses, and pairing credentials are stored on this phone. Commands and text go to your selected device. $appName has no account, ads, or analytics.", color = Subtle)
        Text("The TV address stays private. $appName never shows it on screen.", color = Subtle)
        Text("Use Forget TV to remove its saved pairing, or clear app storage in Android settings to remove all saved devices.", color = Subtle)
    }
}

@Composable
fun VolumeDeviceSheet(
    devices: List<TvDevice>, current: TvDevice?, selected: TvDevice?,
    onDismiss: () -> Unit, onSelect: (TvDevice?) -> Unit, onAddTv: () -> Unit
) {
    Sheet("Volume device", onDismiss) {
        Text("Send volume and mute directly to your television while controlling a streaming stick.", color = Subtle)
        if (current?.platform == TvPlatform.FireTv) {
            Text("When using the streaming stick for volume, turn on HDMI-CEC on your TV.", color = Subtle)
        }
        RadioChoice("Current device", selected == null || selected.id == current?.id) { onSelect(null) }
        devices.filter { it.id != current?.id && it.platform != TvPlatform.FireTv }.forEach { tv ->
            RadioChoice(tv.displayName, selected?.id == tv.id) { onSelect(tv) }
        }
        TextButton(onClick = tactile(onAddTv)) { Text("Manage paired TVs") }
    }
}

@Composable
private fun RadioChoice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = tactile(onSelect)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(start = 8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun DeviceRow(device: TvDevice, selected: Boolean, onSelect: () -> Unit, onForget: (() -> Unit)? = null) {
    Surface(shape = RoundedCornerShape(16.dp), color = KeyTop) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(onClick = tactile(onSelect)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Rounded.Tv, null, tint = if (selected) Green else Lilac)
                Column(Modifier.weight(1f)) {
                    Text(device.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(device.platform.label, color = Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!selected) Text("Connect", color = Lilac, style = MaterialTheme.typography.labelMedium)
            }
            if (onForget != null) IconButton(onClick = tactile(onForget)) {
                Icon(Icons.Rounded.LinkOff, "Forget ${device.displayName}", tint = Subtle)
            }
        }
    }
}

@Composable
fun ManualSheet(onDismiss: () -> Unit, onAdd: (TvPlatform, String) -> Boolean) {
    var platform by rememberSaveable { mutableStateOf(TvPlatform.AndroidTv) }
    var address by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val submit = tactile { invalid = !onAdd(platform, address) }
    Sheet("Add TV by IP", onDismiss) {
        Text("Find the IP address in your TV’s network settings.", color = Subtle)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TvPlatform.entries.forEach { type ->
                FilterChip(platform == type, tactile { platform = type }, label = { Text(type.label) },
                    modifier = Modifier.heightIn(min = 44.dp))
            }
        }
        OutlinedTextField(
            value = address, onValueChange = { address = it; invalid = false },
            label = { Text("TV IP address") },
            modifier = Modifier.fillMaxWidth(), isError = invalid,
            supportingText = if (invalid) ({ Text("Enter a valid TV IP address") }) else null,
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() })
        )
        Button(onClick = submit, modifier = Modifier.fillMaxWidth(), enabled = address.isNotBlank()) { Text("Connect") }
    }
}

@Composable
fun PairingSheet(
    session: RemoteSession,
    onSubmit: (String) -> Unit,
    onResend: () -> Unit,
    onUseCode: () -> Unit,
    onTest: () -> Unit,
    onDismiss: () -> Unit
) {
    val prompt = session.prompt ?: return
    val tv = session.device ?: return
    val approval = prompt == PairingPrompt.TvApproval
    val hex = prompt == PairingPrompt.HexCode
    val codeLength = if (hex) 6 else 4
    var code by rememberSaveable(tv.id, prompt) { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(session.error, session.codeFeedbackRevision) {
        if (session.error != null) submitting = false
        if (session.error == "Incorrect code") code = ""
    }
    val submit = tactile {
        if (!submitting && code.length == codeLength) {
            submitting = true
            onSubmit(code)
        }
    }
    LaunchedEffect(code, session.canResend) {
        if (!approval && !session.canResend && code.length == codeLength) submit()
    }
    val title = when {
        session.canResend -> "Pairing needs attention"
        approval -> "Approve on your TV"
        else -> "Enter TV pairing code"
    }
    Sheet(title, onDismiss) {
        Text(
            when {
                session.canResend -> tv.displayName
                approval -> "On ${tv.displayName}, look for the remote access request and select Allow."
                hex -> "Enter the six characters displayed on ${tv.displayName}."
                else -> "Enter the four-digit PIN displayed on ${tv.displayName}."
            },
            color = Subtle
        )
        if (!approval && !session.canResend) {
            BasicTextField(
                value = code,
                onValueChange = { value ->
                    code = value.uppercase().filter { it in '0'..'9' || (hex && it in 'A'..'F') }.take(codeLength)
                    submitting = false
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "TV pairing code" },
                readOnly = submitting, singleLine = true, textStyle = TextStyle(color = Color.Transparent),
                cursorBrush = SolidColor(Color.Transparent),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    keyboardType = if (hex) KeyboardType.Ascii else KeyboardType.Number,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                decorationBox = { inner ->
                    Box {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(codeLength) { index ->
                                val shape = RoundedCornerShape(9.dp)
                                Box(
                                    Modifier.weight(1f).height(52.dp).background(KeyTop, shape)
                                        .border(1.dp, if (index == code.length) Lilac else Edge, shape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(code.getOrNull(index)?.toString() ?: "", color = Ink, fontSize = 21.sp)
                                }
                            }
                        }
                        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) { inner() }
                    }
                }
            )
            LaunchedEffect(tv.id) {
                withFrameNanos { }
                focus.requestFocus()
                keyboard?.show()
            }
        }
        session.error?.let { Text(it, color = Crimson, style = MaterialTheme.typography.bodyMedium) }
        if (approval && !session.canResend) {
            Text(
                "No request on the TV? Open Settings > General > External Device Manager > " +
                    "Device Connection Manager, turn on Access Notification, remove this phone from " +
                    "the device list, then cancel and connect again.",
                color = Subtle
            )
        }
        // A Samsung TV may never show the Allow box. The user can then ask for the code it shows.
        if (approval && !session.canResend && tv.platform == TvPlatform.Samsung && code.isEmpty()) {
            TextButton(onClick = tactile(onUseCode), modifier = Modifier.fillMaxWidth()) {
                Text("Show a code on the TV instead")
            }
        }
        if (session.canResend) {
            val appName = stringResource(R.string.app_name)
            val hint = when (tv.platform) {
                TvPlatform.Samsung -> "On the TV, check Device Connect Manager and allow access for $appName."
                TvPlatform.FireTv -> "Wake the Fire TV, switch to its HDMI input, then request a new PIN."
                TvPlatform.AndroidTv -> "Keep the TV awake and check for an Android TV Remote Service update."
            }
            Text(hint, color = Subtle)
            TextButton(onClick = tactile(onTest), modifier = Modifier.fillMaxWidth()) {
                Text("Test the connection")
            }
        }
        when {
            session.canResend -> Button(onClick = tactile { code = ""; onResend() }, Modifier.fillMaxWidth()) { Text("Resend pairing request") }
            approval -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> Button(onClick = submit, modifier = Modifier.fillMaxWidth(), enabled = code.length == codeLength && !submitting) {
                Text(if (submitting) "Verifying…" else "Verify code")
            }
        }
        TextButton(onClick = tactile(onDismiss), modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Cancel") }
    }
}

@Composable
fun ConnectionTestSheet(
    device: TvDevice?,
    checks: List<ConnectionCheck>?,
    onRun: () -> Unit,
    onDismiss: () -> Unit
) {
    Sheet("Connection test", onDismiss) {
        Text(
            "This test checks the path from this phone to ${device?.displayName ?: "the TV"}. " +
                "It does not change any TV setting.",
            color = Subtle
        )
        if (checks == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Testing…", color = Subtle)
        } else {
            checks.forEach { line ->
                Surface(color = KeyTop, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            (if (line.ok) "OK · " else "STOP · ") + line.label,
                            color = if (line.ok) Lilac else Crimson,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (!line.ok && line.hint.isNotEmpty()) Text(line.hint, color = Subtle)
                    }
                }
            }
            if (checks.isNotEmpty() && checks.all { it.ok }) {
                Text("The path is open. Go back and tap Resend pairing request.", color = Subtle)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = tactile(onRun), modifier = Modifier.weight(1f)) { Text("Run again") }
            Button(onClick = tactile(onDismiss), modifier = Modifier.weight(1f)) { Text("Close") }
        }
    }
}

@Composable
fun MoreRemoteSheet(
    session: RemoteSession, audioDevice: TvDevice?, onKey: (RemoteKey) -> Unit,
    onPlayback: () -> Unit, onNumbers: () -> Unit, onAudio: () -> Unit, onDismiss: () -> Unit
) {
    Sheet("More controls", onDismiss) {
        TextButton(onClick = tactile(onPlayback), modifier = Modifier.fillMaxWidth()) { Text("Playback controls") }
        if (RemoteKey.Source in session.supportedKeys) {
            TextButton(onClick = tactile { onKey(RemoteKey.Source) }, modifier = Modifier.fillMaxWidth()) { Text("TV input") }
        }
        if (RemoteKey.Settings in session.supportedKeys) {
            TextButton(onClick = tactile { onKey(RemoteKey.Settings) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (session.device?.platform == TvPlatform.Samsung) "TV tools" else "TV settings")
            }
        }
        if (RemoteKey.Zero in session.supportedKeys) {
            TextButton(onClick = tactile(onNumbers), modifier = Modifier.fillMaxWidth()) { Text("Number pad") }
        }
        if (RemoteKey.ChannelUp in session.supportedKeys) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = tactile { onKey(RemoteKey.ChannelDown) }, modifier = Modifier.weight(1f)) {
                    Text("Channel down")
                }
                TextButton(onClick = tactile { onKey(RemoteKey.ChannelUp) }, modifier = Modifier.weight(1f)) {
                    Text("Channel up")
                }
            }
        }
        TextButton(onClick = tactile(onAudio), modifier = Modifier.fillMaxWidth()) {
            Text(audioDevice?.let { "Volume device · ${it.displayName}" } ?: "Volume device")
        }
    }
}

@Composable
fun PlaybackSheet(supported: Set<RemoteKey>, onKey: (RemoteKey) -> Unit, onDismiss: () -> Unit) {
    Sheet("Playback", onDismiss) {
        Text("Use these controls while a video is playing on your TV.", color = Subtle)
        val options = listOf(
            Triple("Previous", Icons.Rounded.SkipPrevious, RemoteKey.Previous),
            Triple("Rewind", Icons.Rounded.FastRewind, RemoteKey.Rewind),
            Triple("Play or pause", Icons.Rounded.PlayArrow, RemoteKey.PlayPause),
            Triple("Fast forward", Icons.Rounded.FastForward, RemoteKey.FastForward),
            Triple("Next", Icons.Rounded.SkipNext, RemoteKey.Next)
        ).filter { it.third in supported }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            options.forEach { (label, icon, key) ->
                KeySurface(label, icon, Modifier.weight(1f).height(52.dp), tint = Lilac) { onKey(key) }
            }
        }
    }
}

@Composable
fun TextSheet(
    enabled: Boolean, supportsText: Boolean, replacesText: Boolean, deviceId: String?, onDismiss: () -> Unit,
    send: (String) -> Boolean, edit: (Int, String) -> Boolean?, delete: () -> Boolean, onEnter: () -> Unit
) {
    Sheet("Type on TV", onDismiss) {
        Text("Open a text field on the TV, then type with the phone keyboard or the keys below.", color = Subtle)
        TextPad(
            connected = enabled, supportsText = supportsText, replacesText = replacesText, deviceId = deviceId,
            send = send, edit = edit, backspace = delete, onEnter = onEnter,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun AppsSheet(
    installed: List<TvInstalledApp>, onDismiss: () -> Unit,
    onLaunchInstalled: (TvInstalledApp) -> Unit, onLaunch: (TvApp) -> Unit
) {
    Sheet("Apps", onDismiss) {
        if (installed.isNotEmpty()) {
            installed.forEach { app ->
                TextButton(onClick = { onLaunchInstalled(app); onDismiss() }) { Text(app.label) }
            }
            return@Sheet
        }
        TvApp.entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { index, app ->
                    val color = appBrand[(TvApp.entries.indexOf(app)) % appBrand.size]
                    Box(
                        Modifier.weight(1f).height(84.dp).clip(RoundedCornerShape(18.dp))
                            .background(color)
                            .clickable(onClick = tactile { onLaunch(app); onDismiss() }),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(app.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private val appBrand = listOf(
    Color(0xFFE50914), Color(0xFF00A8E1), Color(0xFFFF0033), Color(0xFF1F80E0)
)

@Composable
fun NumpadSheet(onDismiss: () -> Unit, send: (RemoteKey) -> Unit) {
    Sheet("Numpad", onDismiss) {
        (1..9).chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { digit ->
                    KeySurface(digit.toString(), null, Modifier.weight(1f).height(56.dp)) { send(RemoteKey.digits[digit]) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Spacer(Modifier.weight(1f))
            KeySurface("0", null, Modifier.weight(1f).height(56.dp)) { send(RemoteKey.Zero) }
            KeySurface("OK", null, Modifier.weight(1f).height(56.dp), tint = Lilac) { send(RemoteKey.Select) }
        }
    }
}

@Composable
fun KeyboardSheet(
    enabled: Boolean, onDismiss: () -> Unit, send: (String) -> Boolean, delete: () -> Boolean,
    replacesText: Boolean, edit: (Int, String) -> Boolean?
) {
    var field by remember { mutableStateOf(TextFieldValue()) }
    var committed by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val softwareKeyboard = LocalSoftwareKeyboardController.current
    Sheet("TV keyboard", onDismiss) {
        Text("Open a text field on the TV, then type here.", color = Subtle)
        OutlinedTextField(
            value = field,
            onValueChange = { next ->
                if (next.text.length <= 1024) {
                    field = next
                    if (next.text != committed && replacesText) {
                        error = !send(next.text)
                        if (error) field = TextFieldValue(committed) else committed = next.text
                    } else if (!replacesText) {
                        val common = committed.commonPrefixWith(next.text).length
                        if (next.text != committed) {
                            val insert = next.text.substring(common)
                            val atomic = edit(committed.length - common, insert)
                            if (atomic != null) {
                                if (atomic) committed = next.text
                                error = !atomic
                            } else {
                                var remaining = committed
                                var sent = true
                                while (remaining.length > common && sent) {
                                    sent = delete()
                                    if (sent) remaining = remaining.dropLast(
                                        Character.charCount(remaining.codePointBefore(remaining.length))
                                    )
                                }
                                if (sent && insert.isNotEmpty()) sent = send(insert)
                                committed = if (sent) next.text else remaining
                                error = !sent
                            }
                            if (error) field = TextFieldValue(committed)
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            enabled = enabled,
            label = { Text("Type on TV") }, singleLine = true, isError = error,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { onDismiss() }),
            supportingText = when {
                !enabled -> ({ Text("Waiting for TV connection") })
                error -> ({ Text("The TV could not receive this edit") })
                else -> null
            }
        )
        TextButton(onClick = tactile(onDismiss), modifier = Modifier.align(Alignment.End)) { Text("Done") }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            focus.requestFocus()
            softwareKeyboard?.show()
        }
    }
}

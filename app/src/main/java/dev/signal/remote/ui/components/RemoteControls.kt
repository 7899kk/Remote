package dev.signal.remote.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.ui.theme.*

private const val HOLD_DELAY = 420L
private const val REPEAT_DELAY = 110L

/** Hairline highlight that gives a surface a polished, glass-like top edge. */
internal val GlassEdge = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.02f))
)

@Composable
fun tactile(action: () -> Unit): () -> Unit {
    val haptics = LocalHapticFeedback.current
    return {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }
}

@Composable
fun KeySurface(
    label: String,
    icon: ImageVector?,
    modifier: Modifier = Modifier,
    caption: Boolean = false,
    shape: Shape = RoundedCornerShape(18.dp),
    tint: Color = Ink,
    colors: List<Color> = listOf(KeyTop, Deck),
    framed: Boolean = true,
    repeatable: Boolean = false,
    action: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val latestAction by rememberUpdatedState(action)
    var activation by remember { mutableIntStateOf(0) }
    var flash by remember { mutableStateOf(false) }
    LaunchedEffect(activation) {
        if (activation == 0) return@LaunchedEffect
        flash = true
        delay(180)
        flash = false
    }
    // Holding a direction or volume key repeats it, the way a physical remote does.
    LaunchedEffect(interaction, repeatable) {
        if (!repeatable) return@LaunchedEffect
        interaction.interactions.collectLatest { event ->
            if (event !is PressInteraction.Press) return@collectLatest
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            activation++
            latestAction()
            delay(HOLD_DELAY)
            while (true) {
                activation++
                latestAction()
                delay(REPEAT_DELAY)
            }
        }
    }
    val highlighted = pressed || flash
    val scale by animateFloatAsState(if (highlighted) 0.94f else 1f, tween(if (highlighted) 75 else 155), label = "Key press")
    val glow by animateFloatAsState(if (highlighted) 0.20f else 0f, tween(if (highlighted) 75 else 160), label = "Key highlight")
    Box(
        modifier.scale(scale)
            .clip(shape)
            .then(
                if (framed) Modifier.background(Brush.verticalGradient(colors)).border(1.dp, GlassEdge, shape)
                else Modifier
            )
            .background(Gold.copy(alpha = glow))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = {
                if (repeatable) return@clickable
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                activation++
                action()
            })
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        if (icon == null) {
            Text(label, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, letterSpacing = 0.6.sp)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(icon, null, Modifier.size(22.dp), tint = tint)
                if (caption) Text(
                    label.uppercase(), color = Subtle, style = MaterialTheme.typography.labelMedium,
                    fontSize = 9.sp, letterSpacing = 1.1.sp
                )
            }
        }
    }
}

@Composable
fun NavigationPad(trackpad: Boolean, send: (RemoteKey) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val size = maxWidth.coerceAtMost(258.dp)
        if (trackpad) {
            val onSend by rememberUpdatedState(send)
            val haptic = LocalHapticFeedback.current
            val threshold = with(LocalDensity.current) { 28.dp.toPx() }
            var last by remember { mutableStateOf<RemoteKey?>(null) }
            var activation by remember { mutableIntStateOf(0) }
            LaunchedEffect(activation) {
                delay(185)
                last = null
            }
            fun activate(key: RemoteKey) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                last = key
                activation++
                onSend(key)
            }
            val onActivate by rememberUpdatedState(::activate)
            // Swiping and keeping the finger down repeats the direction, like a physical remote.
            var hold by remember { mutableStateOf<RemoteKey?>(null) }
            var repeated by remember { mutableStateOf(false) }
            LaunchedEffect(hold) {
                val key = hold ?: return@LaunchedEffect
                delay(HOLD_DELAY)
                repeated = true
                while (true) {
                    activation++
                    onSend(key)
                    delay(REPEAT_DELAY)
                }
            }
            val pulse by animateFloatAsState(if (last == null) 0f else .18f, tween(95), label = "Gesture highlight")
            val padShape = RoundedCornerShape(30.dp)
            Box(
                Modifier.fillMaxWidth().height(size).clip(padShape)
                    .background(Brush.radialGradient(listOf(Color(0xFF20253280), Color(0xFF0A0C12))))
                    .background(Gold.copy(alpha = pulse))
                    .border(1.dp, Brush.verticalGradient(listOf(Gold.copy(alpha = .45f), Color.White.copy(alpha = .04f))), padShape)
                    .semantics {
                        contentDescription = "Touchpad"
                        onClick("Select") { onActivate(RemoteKey.Select); true }
                    }
                    .pointerInput(threshold) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            var dragged = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val active = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (active.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                    val motion = active.position - down.position
                                    val distance = motion.getDistance()
                                    if (distance > viewConfiguration.touchSlop) dragged = true
                                    if (dragged) active.consume()
                                    if (!active.pressed) {
                                        val direction = touchpadCommand(motion.x, motion.y, dragged, threshold)
                                        // A hold has already repeated the direction, so don't add one on lift.
                                        if (direction != null && !repeated) {
                                            active.consume()
                                            onActivate(direction)
                                        }
                                        break
                                    }
                                    hold = if (dragged) touchpadCommand(motion.x, motion.y, true, threshold) else null
                                }
                            } finally {
                                hold = null
                                repeated = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val symbol = when (last) {
                    RemoteKey.Up -> Icons.Rounded.KeyboardArrowUp
                    RemoteKey.Down -> Icons.Rounded.KeyboardArrowDown
                    RemoteKey.Left -> Icons.Rounded.KeyboardArrowLeft
                    RemoteKey.Right -> Icons.Rounded.KeyboardArrowRight
                    RemoteKey.Select -> Icons.Rounded.Check
                    else -> Icons.Rounded.TouchApp
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(74.dp).clip(CircleShape)
                            .background(Brush.radialGradient(listOf(Color(0xFF272C3C), Color(0xFF12151D))))
                            .border(1.dp, Gold.copy(alpha = .35f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(symbol, null, Modifier.size(32.dp), tint = if (last == null) Subtle else Gold)
                    }
                    Text("SWIPE TO MOVE", color = Subtle, fontSize = 9.sp, letterSpacing = 1.8.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("Tap anywhere to select", color = Subtle.copy(alpha = .7f), fontSize = 11.sp)
                }
            }
        } else {
            Box(
                Modifier.size(size).clip(CircleShape)
                    .background(Brush.radialGradient(listOf(Color(0xFF242A3A), Color(0xFF0F121A), Color(0xFF070910))))
                    .border(1.5.dp, Brush.linearGradient(listOf(
                        Gold.copy(alpha = .62f), Color.White.copy(alpha = .05f), Lilac.copy(alpha = .38f)
                    )), CircleShape)
                    .padding(9.dp)
            ) {
                // Inner disc: the machined face the ring surrounds.
                Box(
                    Modifier.fillMaxSize().clip(CircleShape)
                        .background(Brush.radialGradient(listOf(Color(0xFF181C26), Color(0xFF0A0C12))))
                        .border(1.dp, Color.White.copy(alpha = .05f), CircleShape)
                        .padding(10.dp)
                ) {
                    val segment = (size / 3).coerceAtLeast(46.dp)
                    KeySurface("Up", Icons.Rounded.KeyboardArrowUp, Modifier.align(Alignment.TopCenter).size(segment, 58.dp),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Up) }
                    KeySurface("Down", Icons.Rounded.KeyboardArrowDown, Modifier.align(Alignment.BottomCenter).size(segment, 58.dp),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Down) }
                    KeySurface("Left", Icons.Rounded.KeyboardArrowLeft, Modifier.align(AbsoluteAlignment.CenterLeft).size(58.dp, segment),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Left) }
                    KeySurface("Right", Icons.Rounded.KeyboardArrowRight, Modifier.align(AbsoluteAlignment.CenterRight).size(58.dp, segment),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Right) }
                    Box(
                        Modifier.align(Alignment.Center).size(size / 3).clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(Color(0xFF3A3226), Color(0xFF1D1912))))
                            .border(1.dp, Gold.copy(alpha = .55f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        KeySurface("OK", null, Modifier.fillMaxSize(), shape = CircleShape, framed = false,
                            tint = Gold, colors = listOf(Color.Transparent, Color.Transparent)) {
                            send(RemoteKey.Select)
                        }
                    }
                }
            }
        }
    }
}

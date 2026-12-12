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
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.ui.theme.*

private const val HOLD_DELAY = 420L
private const val REPEAT_DELAY = 110L

/** Hairline edge used on every light card and key. */
internal val GlassEdge = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFEFF1F9)))

/** White floating card with a soft violet-tinted shadow. */
internal fun Modifier.card(
    shape: Shape = RoundedCornerShape(24.dp),
    elevation: Dp = 10.dp
): Modifier = this
    .shadow(elevation, shape, ambientColor = CardShadow.copy(alpha = 0.10f), spotColor = CardShadow.copy(alpha = 0.14f))
    .background(Deck, shape)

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
    colors: List<Color> = listOf(Deck, KeyTop),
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
    val glow by animateFloatAsState(if (highlighted) 0.14f else 0f, tween(if (highlighted) 75 else 160), label = "Key highlight")
    Box(
        modifier.scale(scale)
            .then(
                if (framed) Modifier
                    .shadow(5.dp, shape, ambientColor = CardShadow.copy(alpha = 0.10f), spotColor = CardShadow.copy(alpha = 0.12f))
                    .clip(shape)
                    .background(Brush.verticalGradient(colors))
                    .border(1.dp, Edge, shape)
                else Modifier
            )
            .background(Gold.copy(alpha = glow), shape)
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
            Text(label, color = tint, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, letterSpacing = 0.4.sp)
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
        val size = maxWidth.coerceAtMost(236.dp)
        val padHeight = maxWidth.coerceIn(240.dp, 340.dp)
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
            val pulse by animateFloatAsState(if (last == null) 0f else .10f, tween(95), label = "Gesture highlight")
            val padShape = RoundedCornerShape(34.dp)
            Box(
                Modifier.fillMaxWidth().height(padHeight)
                    .shadow(10.dp, padShape, ambientColor = CardShadow.copy(alpha = 0.10f),
                        spotColor = CardShadow.copy(alpha = 0.14f))
                    .clip(padShape)
                    .background(Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFF8F6FF))))
                    .background(Brush.radialGradient(
                        listOf(Gold.copy(alpha = 0.10f), Color.Transparent),
                        radius = 520f
                    ))
                    .background(Gold.copy(alpha = pulse))
                    .border(1.5.dp, Gold.copy(alpha = 0.22f), padShape)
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
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(
                        Modifier.size(96.dp).clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(Deck, Color(0xFFF4F1FF))))
                            .border(1.5.dp, Gold.copy(alpha = .38f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(symbol, null, Modifier.size(40.dp), tint = if (last == null) Gold else GoldDeep)
                    }
                    Text("SWIPE TO MOVE", color = Gold, fontSize = 10.sp, letterSpacing = 2.2.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("Tap anywhere to select", color = Subtle, fontSize = 12.sp)
                }
            }
        } else {
            Box(
                Modifier.size(size).card(CircleShape, 12.dp)
                    .border(1.dp, Edge, CircleShape)
                    .padding(8.dp)
            ) {
                // Inner disc: the light face the ring surrounds.
                Box(
                    Modifier.fillMaxSize().clip(CircleShape)
                        .background(Color(0xFFFBFCFF))
                        .border(1.dp, Color(0xFFEEF0F8), CircleShape)
                        .padding(8.dp)
                ) {
                    val segment = (size / 3).coerceAtLeast(44.dp)
                    KeySurface("Up", Icons.Rounded.KeyboardArrowUp, Modifier.align(Alignment.TopCenter).size(segment, 54.dp),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Up) }
                    KeySurface("Down", Icons.Rounded.KeyboardArrowDown, Modifier.align(Alignment.BottomCenter).size(segment, 54.dp),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Down) }
                    KeySurface("Left", Icons.Rounded.KeyboardArrowLeft, Modifier.align(AbsoluteAlignment.CenterLeft).size(54.dp, segment),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Left) }
                    KeySurface("Right", Icons.Rounded.KeyboardArrowRight, Modifier.align(AbsoluteAlignment.CenterRight).size(54.dp, segment),
                        shape = CircleShape, framed = false, repeatable = true) { send(RemoteKey.Right) }
                    Box(
                        Modifier.align(Alignment.Center).size(size / 3).clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(Color(0xFF232838), Color(0xFF12151F))))
                            .border(1.dp, Color(0xFF12151F), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        KeySurface("OK", null, Modifier.fillMaxSize(), shape = CircleShape, framed = false,
                            tint = Color.White, colors = listOf(Color.Transparent, Color.Transparent)) {
                            send(RemoteKey.Select)
                        }
                    }
                }
            }
        }
    }
}

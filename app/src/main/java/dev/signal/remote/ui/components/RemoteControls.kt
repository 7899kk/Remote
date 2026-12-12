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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.signal.remote.protocol.RemoteKey
import dev.signal.remote.ui.theme.*
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private const val HOLD_DELAY = 420L
private const val REPEAT_DELAY = 110L

/** Hairline edge used on every dark card and key. */
internal val GlassEdge = Brush.verticalGradient(listOf(Color(0xFF2E2F37), Color(0xFF1B1C22)))

/** Dark floating card with a soft black shadow. */
internal fun Modifier.card(
    shape: Shape = RoundedCornerShape(24.dp),
    elevation: Dp = 12.dp
): Modifier = this
    .shadow(elevation, shape, ambientColor = CardShadow.copy(alpha = 0.5f), spotColor = CardShadow.copy(alpha = 0.6f))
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
    colors: List<Color> = listOf(Color(0xFF26272E), Color(0xFF1A1B21)),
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
    val glow by animateFloatAsState(if (highlighted) 0.16f else 0f, tween(if (highlighted) 75 else 160), label = "Key highlight")
    Box(
        modifier.scale(scale)
            .then(
                if (framed) Modifier
                    .shadow(6.dp, shape, ambientColor = CardShadow.copy(alpha = 0.45f), spotColor = CardShadow.copy(alpha = 0.55f))
                    .clip(shape)
                    .background(Brush.verticalGradient(colors))
                    .border(1.dp, Edge, shape)
                else Modifier
            )
            .background(Ink.copy(alpha = glow), shape)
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
                Icon(icon, null, Modifier.size(23.dp), tint = tint)
                if (caption) Text(
                    label.uppercase(), color = Subtle, style = MaterialTheme.typography.labelMedium,
                    fontSize = 9.sp, letterSpacing = 1.1.sp
                )
            }
        }
    }
}

/**
 * The pad from the reference remote: a large soft square with four arrow marks
 * and a round OK in the middle. Tap an arrow to step, or swipe across the pad.
 * Tap the middle to select. Holding an arrow repeats it.
 */
@Composable
fun NavigationPad(send: (RemoteKey) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val size = minOf(maxWidth, 300.dp)
        val sizePx = with(LocalDensity.current) { size.toPx() }
        val onSend by rememberUpdatedState(send)
        val haptic = LocalHapticFeedback.current
        var last by remember { mutableStateOf<RemoteKey?>(null) }
        var activation by remember { mutableIntStateOf(0) }
        LaunchedEffect(activation) {
            delay(170)
            last = null
        }
        fun activate(key: RemoteKey) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            last = key
            activation++
            onSend(key)
        }
        val onActivate by rememberUpdatedState(::activate)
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
        val pulse by animateFloatAsState(if (last == null) 0f else .10f, tween(95), label = "Pad highlight")
        val mark = if (last == null) PadMark else Ink
        val shape = RoundedCornerShape(size * 0.20f)
        Box(
            Modifier.size(size).clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xFF2A2B31), Color(0xFF1C1D23))))
                .background(Ink.copy(alpha = pulse), shape)
                .border(1.dp, Color(0xFF3A3B44), shape)
                .semantics {
                    contentDescription = "Direction pad"
                    onClick("OK") { onActivate(RemoteKey.Select); true }
                }
                .pointerInput(sizePx) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var dragged = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val active = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (active.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                val motion = active.position - down.position
                                if (motion.getDistance() > viewConfiguration.touchSlop) dragged = true
                                if (dragged) active.consume()
                                if (!active.pressed) {
                                    if (!repeated) {
                                        val key = if (dragged) padDirection(active.position.x, active.position.y, sizePx)
                                        else padDirection(down.position.x, down.position.y, sizePx) ?: RemoteKey.Select
                                        if (key != null) {
                                            active.consume()
                                            onActivate(key)
                                        }
                                    }
                                    break
                                }
                                hold = if (dragged) padDirection(active.position.x, active.position.y, sizePx) else null
                            }
                        } finally {
                            hold = null
                            repeated = false
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.KeyboardArrowUp, null, Modifier.align(Alignment.TopCenter).padding(top = 14.dp).size(26.dp), tint = mark)
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp).size(26.dp), tint = mark)
            Icon(Icons.Rounded.KeyboardArrowLeft, null, Modifier.align(AbsoluteAlignment.CenterLeft).padding(start = 14.dp).size(26.dp), tint = mark)
            Icon(Icons.Rounded.KeyboardArrowRight, null, Modifier.align(AbsoluteAlignment.CenterRight).padding(end = 14.dp).size(26.dp), tint = mark)
            // The OK key sits on the face, lit a touch brighter than the pad.
            Box(
                Modifier.size(size * 0.38f).clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(Color(0xFF34353D), Color(0xFF25262C))))
                    .border(1.dp, Color(0xFF43444E), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("OK", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
            }
        }
    }
}

/**
 * Touchpad: drag a finger to step the TV focus, and tap to select. Every short drag
 * sends one arrow, so a slow drag does not flood the TV with keys.
 */
@Composable
fun Touchpad(send: (RemoteKey) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, 300.dp)
        val shape = RoundedCornerShape(side * 0.20f)
        val onSend by rememberUpdatedState(send)
        val haptic = LocalHapticFeedback.current
        var pulse by remember { mutableIntStateOf(0) }
        var last by remember { mutableStateOf<RemoteKey?>(null) }
        LaunchedEffect(pulse) {
            if (pulse == 0) return@LaunchedEffect
            delay(160)
            last = null
        }
        fun fire(key: RemoteKey) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            last = key
            pulse++
            onSend(key)
        }
        val onFire by rememberUpdatedState(::fire)
        Box(
            Modifier.size(side).clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xFF2A2B31), Color(0xFF1C1D23))))
                .background(Ink.copy(alpha = if (last == null) 0f else .08f), shape)
                .border(1.dp, Color(0xFF3A3B44), shape)
                .semantics { contentDescription = "Touchpad"; onClick("OK") { onFire(RemoteKey.Select); true } }
                .pointerInput(side) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val step = size.width * 0.12f
                        var accX = 0f
                        var accY = 0f
                        var moved = false
                        var from = down.position
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val delta = change.position - from
                            from = change.position
                            accX += delta.x
                            accY += delta.y
                            if (abs(accX) >= step || abs(accY) >= step) {
                                val key = if (abs(accX) > abs(accY)) {
                                    if (accX > 0) RemoteKey.Right else RemoteKey.Left
                                } else {
                                    if (accY > 0) RemoteKey.Down else RemoteKey.Up
                                }
                                accX = 0f
                                accY = 0f
                                moved = true
                                change.consume()
                                onFire(key)
                            }
                            if (!change.pressed) {
                                // A tap without a drag is the middle key.
                                if (!moved) onFire(RemoteKey.Select)
                                change.consume()
                                break
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.TouchApp, null, Modifier.size(28.dp), tint = if (last == null) PadMark else Ink)
                Text("TOUCHPAD", color = Subtle, fontSize = 10.sp, letterSpacing = 2.2.sp, fontWeight = FontWeight.SemiBold)
                Text("Drag to move · tap to select", color = Subtle.copy(alpha = 0.75f), fontSize = 10.sp)
            }
        }
    }
}

/** A point on the pad maps to the nearest direction, or null in the middle. */
private fun padDirection(x: Float, y: Float, padPx: Float): RemoteKey? {
    val center = padPx / 2f
    val dx = x - center
    val dy = y - center
    if (maxOf(abs(dx), abs(dy)) < padPx * 0.14f) return null
    return if (abs(dx) > abs(dy)) {
        if (dx > 0) RemoteKey.Right else RemoteKey.Left
    } else {
        if (dy > 0) RemoteKey.Down else RemoteKey.Up
    }
}

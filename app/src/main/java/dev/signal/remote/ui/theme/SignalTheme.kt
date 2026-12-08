package dev.signal.remote.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Base = Color(0xFF0B0E14)
val Deck = Color(0xFF151923)
val KeyTop = Color(0xFF232837)
val Edge = Color(0xFF303648)
val Ink = Color(0xFFF2F0FA)
val Subtle = Color(0xFFA4ABBD)
val Lilac = Color(0xFFBCA8FF)
val Green = Color(0xFF83DEB2)
val Amber = Color(0xFFF6BF7C)
val Crimson = Color(0xFFFF8D9E)

private val colors = darkColorScheme(
    primary = Lilac, onPrimary = Color(0xFF221838),
    background = Base, onBackground = Ink, surface = Deck, onSurface = Ink,
    surfaceVariant = KeyTop, onSurfaceVariant = Subtle, outline = Edge,
    error = Crimson, onError = Color(0xFF360A14)
)

private val typography = Typography(
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 27.sp, lineHeight = 32.sp, letterSpacing = (-0.6).sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
)

@Composable
fun SignalTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}

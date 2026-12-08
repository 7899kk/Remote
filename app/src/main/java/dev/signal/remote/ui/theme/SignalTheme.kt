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

// Obsidian deck with a champagne accent: the surfaces stay near-black so the
// gold ring and lilac glow carry the hierarchy.
val Base = Color(0xFF07080C)
val Deck = Color(0xFF101319)
val KeyTop = Color(0xFF1A1E27)
val Edge = Color(0xFF2B303C)
val Ink = Color(0xFFF7F4EE)
val Subtle = Color(0xFF9AA1B0)
val Lilac = Color(0xFFB9A7FF)
val Gold = Color(0xFFE9C9A1)
val GoldDeep = Color(0xFFB98F5B)
val Green = Color(0xFF7FE3B4)
val Amber = Color(0xFFF2C078)
val Crimson = Color(0xFFFF8A94)

/** Gradient used for premium borders, rings and selection fills. */
val GoldEdge = Color(0x8CE9C9A1)

private val colors = darkColorScheme(
    primary = Gold, onPrimary = Color(0xFF241A0D),
    background = Base, onBackground = Ink, surface = Deck, onSurface = Ink,
    surfaceVariant = KeyTop, onSurfaceVariant = Subtle, outline = Edge,
    secondary = Lilac, onSecondary = Color(0xFF1B1430),
    error = Crimson, onError = Color(0xFF360A14)
)

private val typography = Typography(
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 21.sp, letterSpacing = (-0.1).sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp,
        letterSpacing = 0.3.sp)
)

@Composable
fun SignalTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}

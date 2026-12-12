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

// Deep night deck with a violet accent: dark cards float on a near-black wash,
// the violet carries the controls, and warm yellow marks the brand.
val Base = Color(0xFF05070F)
val Deck = Color(0xFF0C0F1C)
val KeyTop = Color(0xFF131830)
val Edge = Color(0xFF232A45)
val Ink = Color(0xFFF4F6FF)
val Subtle = Color(0xFF8A92B2)
val Lilac = Color(0xFFA78BFA)
val Gold = Color(0xFF7C5CFF)
val GoldDeep = Color(0xFF6447CE)
val Yellow = Color(0xFFFFED4C)
val Green = Color(0xFF33BF7F)
val Amber = Color(0xFFF2A03D)
val Crimson = Color(0xFFFF6B7A)

/** Shadow tint that keeps dark cards floating without a grey halo. */
val CardShadow = Color(0xFF000000)

/** Gradient used for premium borders, rings and selection fills. */
val GoldEdge = Color(0x407C5CFF)

private val colors = darkColorScheme(
    primary = Gold, onPrimary = Color.White,
    background = Base, onBackground = Ink, surface = Deck, onSurface = Ink,
    surfaceVariant = KeyTop, onSurfaceVariant = Subtle, outline = Edge,
    secondary = Lilac, onSecondary = Base,
    tertiary = Yellow, onTertiary = Base,
    error = Crimson, onError = Base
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

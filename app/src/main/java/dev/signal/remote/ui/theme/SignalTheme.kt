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

// Night deck: a near-black canvas, cool grey cards that float on it, and a
// light grey pad in the middle. White type carries the screen, so nothing
// competes with the TV picture.
val Base = Color(0xFF07080B)
val Deck = Color(0xFF131418)
val KeyTop = Color(0xFF1D1E24)
val Edge = Color(0xFF2C2D35)
val Ink = Color(0xFFF4F5F8)
val Subtle = Color(0xFF9A9BA6)
val Lilac = Color(0xFFB9BAC6)
val Gold = Color(0xFFEDEEF3)
val GoldDeep = Color(0xFFC6C7D1)
val Yellow = Color(0xFFFFE45C)
val Green = Color(0xFF46C98A)
val Amber = Color(0xFFF0AE55)
val Crimson = Color(0xFFFF7583)

/** The lit pad face in the reference remote. */
val PadFace = Color(0xFF232429)
val PadMark = Color(0xFFC9CAD4)

/** Shadow tint that keeps dark cards floating without a grey halo. */
val CardShadow = Color(0xFF000000)

/** Soft edge used on rings and selection fills. */
val GoldEdge = Color(0x33EDEEF3)

private val colors = darkColorScheme(
    primary = Gold, onPrimary = Base,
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

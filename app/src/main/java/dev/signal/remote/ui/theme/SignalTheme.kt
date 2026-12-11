package dev.signal.remote.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Soft white deck with a violet-blue accent: the screens stay light, the cards
// float on a faint lavender wash, and the accent carries the hierarchy.
val Base = Color(0xFFF4F5FB)
val Deck = Color(0xFFFFFFFF)
val KeyTop = Color(0xFFF3F4FB)
val Edge = Color(0xFFE6E8F3)
val Ink = Color(0xFF141826)
val Subtle = Color(0xFF8B90A6)
val Lilac = Color(0xFF7B6CFF)
val Gold = Color(0xFF4C5BF5)
val GoldDeep = Color(0xFF3746D8)
val Green = Color(0xFF1FB981)
val Amber = Color(0xFFF2A03D)
val Crimson = Color(0xFFF25C6B)

/** Shadow tint that keeps white cards floating without a grey halo. */
val CardShadow = Color(0xFF2B2E6B)

/** Gradient used for premium borders, rings and selection fills. */
val GoldEdge = Color(0x4D4C5BF5)

private val colors = lightColorScheme(
    primary = Gold, onPrimary = Color.White,
    background = Base, onBackground = Ink, surface = Deck, onSurface = Ink,
    surfaceVariant = KeyTop, onSurfaceVariant = Subtle, outline = Edge,
    secondary = Lilac, onSecondary = Color.White,
    error = Crimson, onError = Color.White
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

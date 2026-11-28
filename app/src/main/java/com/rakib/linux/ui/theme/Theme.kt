package com.rakib.linux.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Rakib Linux — dark liquid-glass palette (always dark; the Linux desktop
// itself is dark XFCE too).
val RlBackground = Color(0xFF0B1020)
val RlSurface = Color(0xFF141B33)
val RlSurface2 = Color(0xFF1B2444)
val RlGlass = Color(0x33141B33) // translucent glass card fill
val RlGlassBorder = Color(0x44FFFFFF)
val RlAccent = Color(0xFF38BDF8)
val RlAccent2 = Color(0xFFA78BFA)
val RlGreen = Color(0xFF34D399)
val RlAmber = Color(0xFFFBBF24)
val RlRed = Color(0xFFF87171)
val RlText = Color(0xFFF1F5F9)
val RlMuted = Color(0xFF94A3B8)

private val DarkScheme = darkColorScheme(
    primary = RlAccent,
    secondary = RlAccent2,
    tertiary = RlGreen,
    background = RlBackground,
    surface = RlSurface,
    surfaceVariant = RlSurface2,
    onPrimary = Color(0xFF06202E),
    onSecondary = Color(0xFF1E1033),
    onBackground = RlText,
    onSurface = RlText,
    onSurfaceVariant = RlMuted,
    error = RlRed
)

@Composable
fun RakibLinuxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = Typography(),
        content = content
    )
}

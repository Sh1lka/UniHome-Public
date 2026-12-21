package com.antigravity.unihome.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgObsidian = Color(0xFF0A0E17)
val SurfaceCard = Color(0xFF131B2A)
val SurfaceCardActive = Color(0xFF18263C)
val SurfaceElevated = Color(0xFF1B2538)
val BorderSubtle = Color(0xFF233047)
val AccentCyan = Color(0xFF38BDF8)
val AccentEmerald = Color(0xFF10B981)
val AccentAmber = Color(0xFFF59E0B)
val AccentViolet = Color(0xFF8B5CF6)
val AccentCoral = Color(0xFFEF4444)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val UniHomeDarkColorScheme = darkColorScheme(
    primary = AccentCyan,
    onPrimary = Color(0xFF04131E),
    primaryContainer = Color(0xFF13314A),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = AccentEmerald,
    onSecondary = Color(0xFF041C13),
    secondaryContainer = Color(0xFF0D3528),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = AccentViolet,
    background = BgObsidian,
    onBackground = TextPrimary,
    surface = SurfaceCard,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    error = AccentCoral,
    onError = Color.White
)

@Composable
fun UniHomeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = UniHomeDarkColorScheme,
        content = content
    )
}

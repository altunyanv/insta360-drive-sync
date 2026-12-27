package com.insta360sync.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF0D1117)
val ObsidianSurface = Color(0xFF161B22)
val ObsidianSurfaceVariant = Color(0xFF21262D)
val InstaAmber = Color(0xFFFFC107)
val InstaAmberDark = Color(0xFF332600)
val SyncedGreen = Color(0xFF3FB950)
val CloudBlue = Color(0xFF58A6FF)
val ErrorRed = Color(0xFFF85149)
val TextPrimary = Color(0xFFF0F6FC)
val TextSecondary = Color(0xFF8B949E)

private val DarkPalette = darkColorScheme(
    primary = InstaAmber,
    onPrimary = Color(0xFF1A1400),
    primaryContainer = InstaAmberDark,
    onPrimaryContainer = InstaAmber,
    secondary = CloudBlue,
    onSecondary = Color(0xFF001C3A),
    tertiary = SyncedGreen,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    error = ErrorRed,
    onError = Color.White
)

@Composable
fun Insta360SyncTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkPalette,
        content = content
    )
}

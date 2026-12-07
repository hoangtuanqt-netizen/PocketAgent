package com.pocketagent.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PocketDarkColors = darkColorScheme(
    primary = Color(0xFF58A6FF),
    onPrimary = Color(0xFF061626),
    primaryContainer = Color(0xFF1A365D),
    onPrimaryContainer = Color(0xFFD2E8FF),
    secondary = Color(0xFF3FB950),
    onSecondary = Color(0xFF04210B),
    secondaryContainer = Color(0xFF163322),
    onSecondaryContainer = Color(0xFFC4F5CE),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFF8B949E),
    outline = Color(0xFF30363D),
    error = Color(0xFFF85149),
    onError = Color(0xFF2B0705)
)

@Composable
fun PocketAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PocketDarkColors,
        content = content
    )
}

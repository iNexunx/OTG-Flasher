package com.inexunx.otgflasher.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val OtgColors = darkColorScheme(
    primary = Color(0xFF5BE7F2),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF004F59),
    onPrimaryContainer = Color(0xFFA9F0F8),
    secondary = Color(0xFF7DD8A9),
    onSecondary = Color(0xFF00391F),
    secondaryContainer = Color(0xFF00522F),
    onSecondaryContainer = Color(0xFF9BF5C6),
    tertiary = Color(0xFFFFB86B),
    onTertiary = Color(0xFF4B2800),
    tertiaryContainer = Color(0xFF6B3C00),
    onTertiaryContainer = Color(0xFFFFDCB8),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF071214),
    onBackground = Color(0xFFD9E4E6),
    surface = Color(0xFF0B171A),
    onSurface = Color(0xFFD9E4E6),
    surfaceVariant = Color(0xFF163034),
    onSurfaceVariant = Color(0xFFB7C9CC),
    outline = Color(0xFF7A9295),
    outlineVariant = Color(0xFF2C474B)
)

@Composable
fun OtgFlasherTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OtgColors,
        content = content
    )
}

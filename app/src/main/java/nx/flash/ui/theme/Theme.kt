package nx.flash.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val NexColors = darkColorScheme(
    primary = Color(0xFF6FD0BE),
    onPrimary = Color(0xFF06231E),
    primaryContainer = Color(0xFF123A33),
    onPrimaryContainer = Color(0xFFB9EBE0),
    secondary = Color(0xFFA6CDB2),
    onSecondary = Color(0xFF10261A),
    secondaryContainer = Color(0xFF21402F),
    onSecondaryContainer = Color(0xFFC1E8CD),
    tertiary = Color(0xFFDDB978),
    onTertiary = Color(0xFF2C210D),
    tertiaryContainer = Color(0xFF4A3820),
    onTertiaryContainer = Color(0xFFF3DDB3),
    error = Color(0xFFE9A09A),
    onError = Color(0xFF3A0907),
    errorContainer = Color(0xFF5E1A16),
    onErrorContainer = Color(0xFFF6D2CE),
    background = Color(0xFF061012),
    onBackground = Color(0xFFDCE8E6),
    surface = Color(0xFF0A1719),
    onSurface = Color(0xFFDCE8E6),
    surfaceVariant = Color(0xFF13282C),
    onSurfaceVariant = Color(0xFFB3C7C5),
    outline = Color(0xFF6E8A8C),
    outlineVariant = Color(0xFF263F43)
)

@Composable
fun NexFlasherTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NexColors,
        content = content
    )
}

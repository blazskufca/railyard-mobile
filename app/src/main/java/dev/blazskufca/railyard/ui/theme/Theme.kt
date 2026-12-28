package dev.blazskufca.railyard.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/** The console is dark in both themes, as the guest's programs expect. */
object TerminalColors {
    val Background = Color(0xFF0D1117)
    val Foreground = Color(0xFFE6EDF3)

    /** The sixteen colors that programs pick by number: eight, and their bright versions. */
    val Ansi = intArrayOf(
        0xFF484F58.toInt(), 0xFFFF7B72.toInt(), 0xFF3FB950.toInt(), 0xFFD29922.toInt(),
        0xFF58A6FF.toInt(), 0xFFBC8CFF.toInt(), 0xFF39C5CF.toInt(), 0xFFB1BAC4.toInt(),
        0xFF6E7681.toInt(), 0xFFFFA198.toInt(), 0xFF56D364.toInt(), 0xFFE3B341.toInt(),
        0xFF79C0FF.toInt(), 0xFFD2A8FF.toInt(), 0xFF56D4DD.toInt(), 0xFFF0F6FC.toInt(),
    )
}

// The colors of the app's icon: a dark blue ground, blue tracks and a green cursor. In both themes
// green (secondary) means running, amber (tertiary) on its way, and red (error) that something is wrong.
private val DarkColors = darkColorScheme(
    primary = Color(0xFF58A6FF),
    onPrimary = Color(0xFF002447),
    primaryContainer = Color(0xFF1B3A5E),
    onPrimaryContainer = Color(0xFFD6E7FF),
    inversePrimary = Color(0xFF0969DA),
    secondary = Color(0xFF3FB950),
    onSecondary = Color(0xFF002E0E),
    secondaryContainer = Color(0xFF1B3A5E),
    onSecondaryContainer = Color(0xFFD6E7FF),
    tertiary = Color(0xFFD29922),
    error = Color(0xFFF85149),
    onError = Color(0xFF2D0403),
    errorContainer = Color(0xFF4A1A1C),
    onErrorContainer = Color(0xFFFFDCD7),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFF9DA7B3),
    inverseSurface = Color(0xFFE6EDF3),
    inverseOnSurface = Color(0xFF1F2328),
    surfaceContainerLowest = Color(0xFF010409),
    surfaceContainerLow = Color(0xFF12171E),
    surfaceContainer = Color(0xFF161B22),
    surfaceContainerHigh = Color(0xFF1C222A),
    surfaceContainerHighest = Color(0xFF262C36),
    outline = Color(0xFF6E7681),
    outlineVariant = Color(0xFF30363D),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0969DA),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E6FC),
    onPrimaryContainer = Color(0xFF0A3069),
    inversePrimary = Color(0xFF58A6FF),
    secondary = Color(0xFF1A7F37),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E6FC),
    onSecondaryContainer = Color(0xFF0A3069),
    tertiary = Color(0xFF9A6700),
    error = Color(0xFFCF222E),
    onError = Color.White,
    errorContainer = Color(0xFFFFE2DF),
    onErrorContainer = Color(0xFF82071E),
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF1F2328),
    surface = Color(0xFFF6F8FA),
    onSurface = Color(0xFF1F2328),
    surfaceVariant = Color(0xFFEFF2F5),
    onSurfaceVariant = Color(0xFF57606A),
    inverseSurface = Color(0xFF1F2A3A),
    inverseOnSurface = Color(0xFFE6EDF3),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF1F4F7),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFEBEEF2),
    outline = Color(0xFF818B98),
    outlineVariant = Color(0xFFD0D7DE),
)

private val AppTypography = with(Typography()) {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** For what Linux gets to see too, such as names, paths and numbers. */
fun TextStyle.monospace(): TextStyle = copy(fontFamily = FontFamily.Monospace)

@Composable
fun RailyardTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(if (darkTheme) DarkColors else LightColors, typography = AppTypography, content = content)
}

/** The dark theme with its background, for the console and the display, whatever the app's theme is. */
@Composable
fun ConsoleTheme(content: @Composable () -> Unit) {
    MaterialTheme(DarkColors) { Surface(content = content) }
}

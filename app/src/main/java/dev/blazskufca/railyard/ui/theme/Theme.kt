package dev.blazskufca.railyard.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** The console is dark in both themes, as the guest's programs expect. */
object TerminalColors {
    val Background = Color(0xFF0D1117)
    val Foreground = Color(0xFFE6EDF3)
    val KeyBar = Color(0xFF161B22)
    val Key = Color(0xFF262C36)

    /** The sixteen colors that programs pick by number: eight, and their bright versions. */
    val Ansi = intArrayOf(
        0xFF484F58.toInt(), 0xFFFF7B72.toInt(), 0xFF3FB950.toInt(), 0xFFD29922.toInt(),
        0xFF58A6FF.toInt(), 0xFFBC8CFF.toInt(), 0xFF39C5CF.toInt(), 0xFFB1BAC4.toInt(),
        0xFF6E7681.toInt(), 0xFFFFA198.toInt(), 0xFF56D364.toInt(), 0xFFE3B341.toInt(),
        0xFF79C0FF.toInt(), 0xFFD2A8FF.toInt(), 0xFF56D4DD.toInt(), 0xFFF0F6FC.toInt(),
    )
}

object StateColors {
    val Good = Color(0xFF3FB950)
    val Busy = Color(0xFFD29922)
    val Bad = Color(0xFFF85149)
}

// For Android 11 and older. Newer versions make the colors from the wallpaper.
private val DarkColors = darkColorScheme(
    primary = Color(0xFF58A6FF),
    onPrimary = Color(0xFF002447),
    primaryContainer = Color(0xFF153860),
    onPrimaryContainer = Color(0xFFD6E7FF),
    secondary = Color(0xFF3FB950),
    onSecondary = Color(0xFF002E0E),
    secondaryContainer = Color(0xFF21303F),
    onSecondaryContainer = Color(0xFFD6E7FF),
    tertiary = Color(0xFFD29922),
    error = Color(0xFFF85149),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF161B22),
    onSurfaceVariant = Color(0xFF9DA7B3),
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
    primaryContainer = Color(0xFFDDF4FF),
    onPrimaryContainer = Color(0xFF002447),
    secondary = Color(0xFF1A7F37),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDEBF9),
    onSecondaryContainer = Color(0xFF0A3069),
    tertiary = Color(0xFF9A6700),
    error = Color(0xFFCF222E),
    background = Color.White,
    onBackground = Color(0xFF1F2328),
    surface = Color.White,
    onSurface = Color(0xFF1F2328),
    surfaceVariant = Color(0xFFEFF2F5),
    onSurfaceVariant = Color(0xFF57606A),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF6F8FA),
    surfaceContainer = Color(0xFFF1F4F7),
    surfaceContainerHigh = Color(0xFFEBEEF2),
    surfaceContainerHighest = Color(0xFFE4E8ED),
    outline = Color(0xFF818B98),
    outlineVariant = Color(0xFFD0D7DE),
)

@Composable
fun RailyardTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme, content = content)
}

package dev.blazskufca.railyard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.ui.theme.TerminalColors

/** The dark bar with rows of keys at the bottom of the console and the display. */
@Composable
fun KeyBarColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(TerminalColors.KeyBar)
            .navigationBarsPadding()
            .padding(4.dp),
        content = content,
    )
}

@Composable
fun RowScope.TextKey(label: String, isOn: Boolean = false, onClick: () -> Unit) {
    KeyButton(isOn, onClick) {
        // The keys share the width of a phone, so their text does not grow with the system's font.
        val fontSize = with(LocalDensity.current) { 12.dp.toSp() }
        Text(
            text = label,
            color = LocalContentColor.current,
            fontSize = fontSize,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun RowScope.IconKey(icon: Int, description: String, isOn: Boolean = false, onClick: () -> Unit) {
    KeyButton(isOn, onClick) {
        Icon(painterResource(icon), contentDescription = description, Modifier.size(20.dp))
    }
}

@Composable
private fun RowScope.KeyButton(isOn: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val background = if (isOn) MaterialTheme.colorScheme.primary else TerminalColors.Key
    val foreground = if (isOn) MaterialTheme.colorScheme.onPrimary else TerminalColors.Foreground
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .weight(1f)
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(onClick = onClick),
    ) {
        CompositionLocalProvider(LocalContentColor provides foreground, content = content)
    }
}

/** How far the keyboard reaches above the navigation bar, in pixels, and whether it is sliding. */
data class KeyboardInset(val height: Int, val isMoving: Boolean)

@Composable
fun rememberKeyboardInset(): State<KeyboardInset> {
    val density = LocalDensity.current
    val current = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val navigationBars = WindowInsets.navigationBars
    return remember(density, current, target, navigationBars) {
        derivedStateOf {
            val height = current.getBottom(density)
            KeyboardInset(
                height = (height - navigationBars.getBottom(density)).coerceAtLeast(0),
                isMoving = height != target.getBottom(density),
            )
        }
    }
}

/**
 * The keyboard's height once it stands still. What is above it takes its new size then, as one that
 * changes with every frame would have the guest's programs draw their screen each time.
 */
@Composable
fun rememberSettledHeight(keyboard: State<KeyboardInset>, isVisible: Boolean): State<Int> {
    val height = remember { mutableIntStateOf(0) }
    LaunchedEffect(isVisible, keyboard) {
        if (isVisible) snapshotFlow { keyboard.value }.collect { if (!it.isMoving) height.intValue = it.height }
    }
    return height
}

package dev.blazskufca.railyard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The bar with rows of keys at the bottom of the console and the display. */
@Composable
fun KeyBar(keysPerRow: Int, modifier: Modifier = Modifier, keys: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        maxItemsInEachRow = keysPerRow,
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .navigationBarsPadding()
            .padding(4.dp),
        content = keys,
    )
}

@Composable
fun RowScope.TextKey(label: String, isOn: Boolean = false, onClick: () -> Unit) {
    KeyButton(isOn, onClick) {
        // The keys share the width of a phone, so their text does not grow with the system's font.
        val isSymbol = label.length == 1
        val fontSize = with(LocalDensity.current) { (if (isSymbol) 18.dp else 12.dp).toSp() }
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
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides if (isOn) colors.onPrimary else colors.onSurface) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .clip(MaterialTheme.shapes.small)
                .background(if (isOn) colors.primary else colors.surfaceContainerHighest)
                .clickable(onClick = onClick),
        ) {
            content()
        }
    }
}

/** Whether the window is as low as that of a phone on its side. */
@Composable
fun isWindowLow(): Boolean = LocalWindowInfo.current.containerDpSize.height < 480.dp

/** Whether a low window is wide too, so that things can share a row. In split screen it may not be. */
@Composable
fun isOnItsSide(): Boolean = isWindowLow() && LocalWindowInfo.current.containerDpSize.width >= 600.dp

/** Whether the keyboard leaves so little of a low window that only what the user types into gets it. */
@Composable
fun isCramped(): Boolean = isWindowLow() && WindowInsets.isImeVisible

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

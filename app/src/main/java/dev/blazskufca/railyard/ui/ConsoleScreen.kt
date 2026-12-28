package dev.blazskufca.railyard.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.service.TerminalSession
import dev.blazskufca.railyard.ui.theme.TerminalColors
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey

/**
 * A kernel's terminal above a bar with the keys that a phone's keyboard lacks.
 *
 * @param isVisible false while the screen stays ready beside another one
 */
@Composable
fun ConsoleScreen(
    session: TerminalSession,
    state: KernelState,
    isVisible: Boolean,
    isFullscreen: Boolean,
    canStart: Boolean,
    onToggleFullscreen: () -> Unit,
    onStart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val emulator = session.emulator
    val modifierKeys = remember(session) { StickyModifierKeys() }
    var showKeyboard by remember(isVisible) { mutableStateOf(false) }
    val keyboard = rememberKeyboardInset()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(isVisible) {
        if (!isVisible) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    val settledKeyboard by rememberSettledHeight(keyboard, isVisible)
    val isKeyboardMoving by remember(keyboard) { derivedStateOf { keyboard.value.isMoving } }
    var keyBarHeight by remember { mutableIntStateOf(0) }

    Box(modifier.fillMaxSize().backGoesToSystem().background(TerminalColors.Background)) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = with(LocalDensity.current) { (keyBarHeight + settledKeyboard).toDp() })
                .tuiScroll(session),
        ) {
            Terminal(
                terminalEmulator = emulator,
                modifier = Modifier.fillMaxSize(),
                initialFontSize = 13.sp,
                minFontSize = 7.sp,
                maxFontSize = 28.sp,
                backgroundColor = TerminalColors.Background,
                foregroundColor = TerminalColors.Foreground,
                keyboardEnabled = isVisible,
                showSoftKeyboard = showKeyboard,
                onTerminalTap = { showKeyboard = true },
                onImeVisibilityChanged = { if (!it) showKeyboard = false },
                modifierManager = modifierKeys,
                onHyperlinkClick = { url ->
                    try {
                        uriHandler.openUri(url)
                    } catch (_: RuntimeException) {
                        // The guest printed a link that no app opens, or that Android forbids (file:).
                    }
                },
                onPasteRequest = { emulator.pasteFromClipboard(context) },
                resizeSuspended = isKeyboardMoving || !isVisible,
            )
            if (!state.isActive) {
                StoppedNotice(state, canStart, onStart, Modifier.align(Alignment.BottomEnd).padding(12.dp))
            }
        }

        KeyBar(
            emulator = emulator,
            modifierKeys = modifierKeys,
            isKeyboardShown = showKeyboard,
            onToggleKeyboard = { showKeyboard = !showKeyboard },
            isFullscreen = isFullscreen,
            onToggleFullscreen = onToggleFullscreen,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { keyBarHeight = it.height }
                // Follows the keyboard by placement alone, without recomposition or measuring.
                .offset { IntOffset(0, -keyboard.value.height) },
        )
    }
}

/** Keeps the Back key from the terminal, which would swallow it. */
@Composable
private fun Modifier.backGoesToSystem(): Modifier {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    return onPreviewKeyEvent { event ->
        if (event.key != Key.Back || dispatcher == null) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyUp) dispatcher.onBackPressed()
        true
    }
}

@Composable
private fun StoppedNotice(state: KernelState, canStart: Boolean, onStart: () -> Unit, modifier: Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
        ) {
            Text(
                text = when (state) {
                    KernelState.Failed -> "Kernel failed"
                    KernelState.Broken -> "Kernel damaged"
                    else -> "Kernel stopped"
                },
                style = MaterialTheme.typography.labelLarge,
            )
            FilledTonalButton(
                onClick = onStart,
                enabled = canStart,
                contentPadding = PaddingValues(start = 12.dp, end = 16.dp),
            ) {
                Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null, Modifier.size(18.dp))
                Text("Start", Modifier.padding(start = 4.dp))
            }
        }
    }
}

@Composable
private fun KeyBar(
    emulator: TerminalEmulator,
    modifierKeys: StickyModifierKeys,
    isKeyboardShown: Boolean,
    onToggleKeyboard: () -> Unit,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    fun press(key: Int, modifiers: Int = 0) {
        emulator.dispatchKey(modifierKeys.mask or modifiers, key)
        modifierKeys.clearTransients()
    }

    fun pressCtrl(letter: Char) {
        emulator.dispatchCharacter(VTERM_MOD_CTRL, letter.code)
        modifierKeys.clearTransients()
    }

    KeyBarColumn(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextKey("Esc") { press(VTermKey.ESCAPE) }
            TextKey("Tab") { press(VTermKey.TAB) }
            TextKey("⇧Tab") { press(VTermKey.TAB, VTERM_MOD_SHIFT) }
            TextKey("Ctrl", isOn = modifierKeys.ctrl) { modifierKeys.ctrl = !modifierKeys.ctrl }
            TextKey("Alt", isOn = modifierKeys.alt) { modifierKeys.alt = !modifierKeys.alt }
            TextKey("←") { press(VTermKey.LEFT) }
            TextKey("↓") { press(VTermKey.DOWN) }
            TextKey("↑") { press(VTermKey.UP) }
            TextKey("→") { press(VTermKey.RIGHT) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextKey("^C") { pressCtrl('c') }
            TextKey("^D") { pressCtrl('d') }
            TextKey("Home") { press(VTermKey.HOME) }
            TextKey("End") { press(VTermKey.END) }
            TextKey("PgUp") { press(VTermKey.PAGEUP) }
            TextKey("PgDn") { press(VTermKey.PAGEDOWN) }
            IconKey(R.drawable.ic_content_paste, "Paste") { emulator.pasteFromClipboard(context) }
            IconKey(
                icon = R.drawable.ic_keyboard,
                description = if (isKeyboardShown) "Hide keyboard" else "Show keyboard",
                isOn = isKeyboardShown,
                onClick = onToggleKeyboard,
            )
            IconKey(
                icon = if (isFullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen,
                description = if (isFullscreen) "Leave fullscreen" else "Fullscreen",
                isOn = isFullscreen,
                onClick = onToggleFullscreen,
            )
        }
    }
}

// libvterm's names for the keys that are held down.
private const val VTERM_MOD_SHIFT = 1
private const val VTERM_MOD_ALT = 2
private const val VTERM_MOD_CTRL = 4

/** Ctrl and Alt from the key bar, which hold until the next key. */
private class StickyModifierKeys : ModifierManager {
    var ctrl by mutableStateOf(false)
    var alt by mutableStateOf(false)

    val mask: Int get() = (if (ctrl) VTERM_MOD_CTRL else 0) or (if (alt) VTERM_MOD_ALT else 0)

    override fun isCtrlActive() = ctrl
    override fun isAltActive() = alt
    override fun isShiftActive() = false

    override fun clearTransients() {
        ctrl = false
        alt = false
    }
}

private fun TerminalEmulator.pasteFromClipboard(context: Context) {
    val clip = context.getSystemService<ClipboardManager>()?.primaryClip ?: return
    val text = clip.getItemAt(0)?.coerceToText(context)
    if (!text.isNullOrEmpty()) pasteText(text.toString())
}

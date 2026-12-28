package dev.blazskufca.railyard.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.getSystemService
import dev.blazskufca.railyard.bridge.NativeBridge
import dev.blazskufca.railyard.ui.theme.TerminalColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory

/** One kernel's terminal. It lives as long as the kernel does, whatever happens to the UI. */
class TerminalSession(val kernelId: String, context: Context) {
    data class Size(val columns: Int, val rows: Int)

    /** One thread at a time, which keeps the keys in order. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val modeTracker = TerminalModeTracker()
    private val measuredSize = MutableStateFlow<Size?>(null)

    val modes: TerminalModes get() = modeTracker.modes
    val size: Size get() = measuredSize.value ?: Size(columns = 80, rows = 24)

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        initialRows = size.rows,
        initialCols = size.columns,
        defaultForeground = TerminalColors.Foreground,
        defaultBackground = TerminalColors.Background,
        onKeyboardInput = ::send,
        onResize = { measuredSize.value = Size(it.columns, it.rows) },
        onClipboardCopy = { text ->
            context.getSystemService<ClipboardManager>()
                ?.setPrimaryClip(ClipData.newPlainText("Railyard terminal", text))
        },
        autoDetectUrls = true,
        maxScrollbackLines = 5000,
    )

    init {
        // The colors given to create() do not reach the text's own background.
        emulator.applyColorScheme(
            TerminalColors.Ansi,
            TerminalColors.Foreground.toArgb(),
            TerminalColors.Background.toArgb(),
        )
        // Take the new colors into use (SGR 0) and keep them as what a program such as vi goes back
        // to at its end (DECSC). Otherwise that would be black.
        receive("\u001b[m\u001b7".encodeToByteArray())
        scope.launch {
            measuredSize.filterNotNull().collectLatest { size ->
                delay(60) // a pinch or a rotation passes through many sizes
                NativeBridge.resize(kernelId, size.columns, size.rows)
            }
        }
    }

    /** Sends keys to the guest. */
    fun send(bytes: ByteArray) {
        scope.launch { NativeBridge.type(kernelId, bytes) }
    }

    /** Shows what the guest printed. Called on a thread of Go's. */
    fun receive(data: ByteArray) {
        modeTracker.feed(data)
        emulator.writeInput(data, 0, data.size)
    }

    fun close() {
        scope.cancel()
        emulator.close()
    }
}

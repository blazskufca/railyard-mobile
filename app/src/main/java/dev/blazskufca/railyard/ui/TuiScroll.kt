package dev.blazskufca.railyard.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.service.TerminalModes
import dev.blazskufca.railyard.service.TerminalSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.connectbot.terminal.VTermKey
import kotlin.math.abs
import kotlin.math.roundToInt

/** A second finger that comes this soon makes a pinch. */
private const val PINCH_GRACE_MILLIS = 40L

/** A finger that rests this long selects text. */
private const val SELECTION_MILLIS = 350L

/** Slower than this, a drag ends without a fling. */
private const val MIN_FLING_VELOCITY = 180f

/**
 * Turns vertical swipes into the scrolling of a full-screen program such as vim, tmux, htop or
 * less. Taps, long presses and pinches go on to the terminal, and so does everything while no such
 * program runs.
 */
@Composable
fun Modifier.tuiScroll(session: TerminalSession): Modifier {
    val scope = rememberCoroutineScope()
    return pointerInput(session) {
        var fling: Job? = null
        awaitEachGesture {
            // In the initial pass, which comes before the terminal gets to see the touch.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fling?.cancel()
            if (!session.modes.wantsScroll) return@awaitEachGesture

            val wheel = ScrollWheel(session, down.position, size, rowHeights = 8.dp.toPx()..32.dp.toPx())
            val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var lastY = down.position.y
            var isDragging = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) break
                val change = event.changes.find { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (isDragging) {
                        change.consume()
                        val speed = velocity.calculateVelocity().y
                        if (abs(speed) > MIN_FLING_VELOCITY) fling = scope.launch { wheel.fling(speed) }
                    }
                    break
                }
                velocity.addPosition(change.uptimeMillis, change.position)
                if (!isDragging) {
                    val elapsed = change.uptimeMillis - down.uptimeMillis
                    val moved = change.position - down.position
                    if (elapsed > SELECTION_MILLIS) break
                    if (elapsed <= PINCH_GRACE_MILLIS) continue
                    if (abs(moved.y) > viewConfiguration.touchSlop && abs(moved.y) > abs(moved.x)) {
                        isDragging = true
                    } else if (abs(moved.x) > viewConfiguration.touchSlop) {
                        break
                    } else {
                        continue
                    }
                }
                change.consume()
                wheel.scrollBy(change.position.y - lastY)
                lastY = change.position.y
            }
        }
    }
}

/** A mouse wheel at one place of the terminal, which clicks once for each row of movement. */
private class ScrollWheel(
    private val session: TerminalSession,
    private val position: Offset,
    private val area: IntSize,
    rowHeights: ClosedFloatingPointRange<Float>,
) {
    private val step = (area.height.toFloat() / session.size.rows).coerceIn(rowHeights)
    private var rest = 0f

    fun scrollBy(distance: Float) {
        rest += distance
        while (abs(rest) >= step) {
            val isUp = rest > 0 // the finger pulls the text down
            rest += if (isUp) -step else step
            click(isUp)
        }
    }

    suspend fun fling(velocity: Float) {
        var last = 0f
        AnimationState(initialValue = 0f, initialVelocity = velocity)
            .animateDecay(exponentialDecay(absVelocityThreshold = 60f)) {
                if (!session.modes.wantsScroll) cancelAnimation() // the program ended
                scrollBy(value - last)
                last = value
            }
    }

    private fun click(isUp: Boolean) {
        val modes = session.modes
        if (modes.reportsMouse) {
            session.send(wheelReport(modes, isUp, position, area, session.size))
        } else if (modes.altScreen) {
            session.emulator.dispatchKey(0, if (isUp) VTermKey.UP else VTermKey.DOWN)
        }
    }
}

/** What a terminal sends for a click of the mouse wheel, in the encoding that the program chose. */
internal fun wheelReport(
    modes: TerminalModes,
    isUp: Boolean,
    position: Offset,
    area: IntSize,
    size: TerminalSession.Size,
): ByteArray {
    val button = if (isUp) 64 else 65
    // Counted from 1.
    fun cell(offset: Float, length: Int, cells: Int): Int =
        (offset / length.coerceAtLeast(1) * cells).toInt().coerceIn(0, cells - 1) + 1

    val column = cell(position.x, area.width, size.columns)
    val row = cell(position.y, area.height, size.rows)
    return when {
        modes.sgrPixelMouse -> "\u001b[<$button;${position.x.roundToInt()};${position.y.roundToInt()}M".encodeToByteArray()
        modes.sgrMouse -> "\u001b[<$button;$column;${row}M".encodeToByteArray()
        // The old encoding: one byte each, which ends at 255.
        else -> "\u001b[M".encodeToByteArray() +
            byteArrayOf((32 + button).toByte(), (32 + column.coerceAtMost(223)).toByte(), (32 + row.coerceAtMost(223)).toByte())
    }
}

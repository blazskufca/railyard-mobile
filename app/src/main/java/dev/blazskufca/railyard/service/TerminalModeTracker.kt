package dev.blazskufca.railyard.service

/** The terminal modes that decide what a vertical swipe means to the program in the guest. */
data class TerminalModes(
    val altScreen: Boolean = false,
    /** The mouse modes that are on: a program may turn on several and turn them off one by one. */
    val mouse: Set<Int> = emptySet(),
    val sgrMouse: Boolean = false,
    val sgrPixelMouse: Boolean = false,
) {
    val reportsMouse: Boolean get() = mouse.isNotEmpty()

    /** Whether swipes go to the program (vim, tmux, htop, less…) and not to the scrollback. */
    val wantsScroll: Boolean get() = reportsMouse || altScreen
}

/**
 * Follows the guest's output to know its [TerminalModes], which termlib keeps to itself.
 *
 * It understands `CSI ? a;b;c h|l` (set and reset modes), `CSI ! p` (soft reset) and `ESC c`
 * (full reset). A sequence may be split anywhere between two calls of [feed].
 */
class TerminalModeTracker {
    @Volatile
    var modes = TerminalModes()
        private set

    /** The escape sequence so far, without its ESC. */
    private val sequence = StringBuilder()
    private var inSequence = false

    fun feed(data: ByteArray) {
        for (byte in data) {
            val char = byte.toInt().toChar()
            if (char == ESC) {
                sequence.clear()
                inSequence = true
            } else if (inSequence) {
                sequence.append(char)
                if (isComplete(sequence)) {
                    apply(sequence)
                    inSequence = false
                }
            }
        }
    }

    /** `ESC [` goes on up to a letter; anything else after ESC is one character. */
    private fun isComplete(seq: CharSequence): Boolean =
        seq[0] != '[' || (seq.length > 1 && seq.last() !in ' '..'?') || seq.length >= MAX_SEQUENCE

    private fun apply(seq: CharSequence) {
        when {
            seq.contentEquals("c") || seq.contentEquals("[!p") -> modes = TerminalModes()
            seq.startsWith("[?") && seq.last() in "hl" ->
                modes = seq.substring(2, seq.length - 1)
                    .split(';')
                    .mapNotNull(String::toIntOrNull)
                    .fold(modes) { modes, code -> modes.with(code, on = seq.last() == 'h') }
        }
    }

    private fun TerminalModes.with(code: Int, on: Boolean): TerminalModes = when (code) {
        47, 1047, 1049 -> copy(altScreen = on)
        9, 1000, 1002, 1003 -> copy(mouse = if (on) mouse + code else mouse - code)
        1006 -> copy(sgrMouse = on)
        1016 -> copy(sgrPixelMouse = on)
        else -> this
    }

    private companion object {
        const val ESC = '\u001b'
        const val MAX_SEQUENCE = 64
    }
}

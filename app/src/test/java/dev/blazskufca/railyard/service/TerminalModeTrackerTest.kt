package dev.blazskufca.railyard.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalModeTrackerTest {
    private val tracker = TerminalModeTracker()

    private fun feed(text: String) = tracker.feed(text.toByteArray())

    @Test
    fun `follows a full-screen program`() {
        feed("\u001b[?1049h\u001b[1;31mhtop\u001b[?1000;1006h")
        assertEquals(TerminalModes(altScreen = true, mouse = setOf(1000), sgrMouse = true), tracker.modes)
        feed("\u001b[?1000;1006l\u001b[?1049l")
        assertEquals(TerminalModes(), tracker.modes)
    }

    @Test
    fun `a sequence may come in pieces`() {
        "\u001b[?1002h".forEach { feed(it.toString()) }
        assertEquals(TerminalModes(mouse = setOf(1002)), tracker.modes)
        assertTrue(tracker.modes.wantsScroll)
    }

    @Test
    fun `mouse modes end one by one`() {
        feed("\u001b[?1000h\u001b[?1002h\u001b[?1002l")
        assertTrue(tracker.modes.reportsMouse)
        feed("\u001b[?1000l")
        assertFalse(tracker.modes.reportsMouse)
    }

    @Test
    fun `resets end every mode`() {
        for (reset in listOf("\u001bc", "\u001b[!p", "\u001b[?1047l\u001b[!p\r\n\u001b[J")) {
            feed("\u001b[?1049;1003;1016h")
            assertEquals(TerminalModes(altScreen = true, mouse = setOf(1003), sgrPixelMouse = true), tracker.modes)
            feed(reset)
            assertEquals(TerminalModes(), tracker.modes)
        }
    }

    @Test
    fun `leaving the alternate screen returns swipes to scrollback`() {
        feed("\u001b[?1049h")
        assertTrue(tracker.modes.wantsScroll)
        feed("\u001b[?1049l")
        assertFalse(tracker.modes.wantsScroll)
    }

    @Test
    fun `text and other sequences change nothing`() {
        feed("[?1049h ?1000h \u001b[1049h \u001b[?25h \u001b[?h \u001b]0;title\u0007 č€\u001b\u001b[?2004h")
        assertEquals(TerminalModes(), tracker.modes)
    }
}

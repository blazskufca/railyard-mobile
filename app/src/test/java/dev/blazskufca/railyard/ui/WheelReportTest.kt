package dev.blazskufca.railyard.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.blazskufca.railyard.service.TerminalModes
import dev.blazskufca.railyard.service.TerminalSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WheelReportTest {
    private val size = TerminalSession.Size(columns = 80, rows = 24)

    private fun report(modes: TerminalModes, isUp: Boolean, position: Offset) =
        wheelReport(modes, isUp, position, IntSize(800, 480), size)

    @Test
    fun `each encoding has its form`() {
        val middle = Offset(400f, 240f)
        assertEquals("\u001b[<64;41;13M", report(TerminalModes(sgrMouse = true), true, middle).decodeToString())
        assertEquals("\u001b[<65;400;240M", report(TerminalModes(sgrPixelMouse = true), false, middle).decodeToString())
        assertArrayEquals(
            byteArrayOf(0x1b, '['.code.toByte(), 'M'.code.toByte(), 97, 73, 45),
            report(TerminalModes(), false, middle),
        )
    }

    @Test
    fun `a touch at the edge stays inside`() {
        val corner = Offset(800f, 480f)
        assertEquals("\u001b[<64;80;24M", report(TerminalModes(sgrMouse = true), true, corner).decodeToString())
    }
}

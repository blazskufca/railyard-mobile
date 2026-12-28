package dev.blazskufca.railyard.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FormattingTest {
    @Test
    fun `ports survive a round trip`() {
        val ports = parsePorts("8080:80, LAN:5353:53/UDP\n22")
        assertEquals(
            listOf(PortSpec("tcp", 8080, 80), PortSpec("udp", 5353, 53, lan = true), PortSpec("tcp", 22, 22)),
            ports,
        )
        assertEquals("8080:80, lan:5353:53/udp, 22:22", formatPorts(ports))
        assertEquals(ports, parsePorts(formatPorts(ports)))
        assertEquals(emptyList<PortSpec>(), parsePorts(" , "))
    }

    @Test
    fun `bad ports are refused`() {
        for (bad in listOf("a", "80:", ":80", "1:2:3", "80/icmp", "80/tcp/udp", "lan:", "wan:80", "0", "65536", "80:99999999999")) {
            assertThrows(bad, IllegalArgumentException::class.java) { parsePorts(bad) }
        }
    }

    @Test
    fun `bytes have binary units`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1.0 KiB", formatBytes(1024))
        assertEquals("38.7 MiB", formatBytes(40_542_477))
        assertEquals("2048.0 TiB", formatBytes(1L shl 51))
    }

    @Test
    fun `mount points are plain and free`() {
        assertEquals("/mnt/Work", suggestMountPoint("Documents/Work", emptyList()))
        assertEquals("/mnt/My-Photos", suggestMountPoint("1234-5678:My Photos", emptyList()))
        assertEquals("/mnt/folder", suggestMountPoint("…", emptyList()))
        assertEquals("/mnt/a-3", suggestMountPoint("a", listOf("/mnt/a", "/mnt/a-2")))
    }
}

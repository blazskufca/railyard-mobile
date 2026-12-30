package dev.blazskufca.railyard.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ModelsTest {
    @Test
    fun `reads what the engine sends`() {
        val kernel = BridgeJson.decodeFromString<KernelInfo>(
            """
            {"spec":{"id":"0123456789abcdef","name":"dev-1","guest":"debian","memory_mib":1024,"cpus":2,
             "disk_gib":4,"network":"host","ports":[{"proto":"udp","host":5353,"guest":53}],
             "shares":[{"host":"content://x","guest":"/mnt/x"}],"created":"2026-12-28T09:00:00Z"},
             "state":"running","reason":"","memory":{"total":100,"available":75},"disk_bytes":4096}
            """,
        )
        assertEquals("dev-1", kernel.name)
        assertEquals(GuestType.Debian, kernel.spec.guest)
        assertEquals(KernelState.Running, kernel.state)
        assertEquals(listOf(PortSpec("udp", 5353, 53)), kernel.spec.ports)
        assertFalse("Go leaves false out", kernel.spec.shares.single().writable)
        assertFalse("as in a kernel from before there was the setting", kernel.spec.localhost)
        assertEquals(0.25f, kernel.memory!!.usedFraction)
    }

    @Test
    fun `active kernels include both transitions`() {
        assertEquals(
            setOf(KernelState.Booting, KernelState.Running, KernelState.Stopping),
            KernelState.entries.filter { it.isActive }.toSet(),
        )
    }

    @Test
    fun `reads a kernel whose settings are damaged`() {
        val kernel = BridgeJson.decodeFromString<KernelInfo>(
            """
            {"spec":{"id":"0123456789abcdef","name":"damaged-01234567","guest":"busybox","memory_mib":256,"cpus":1,
             "disk_gib":4,"network":"internet","created":"0001-01-01T00:00:00Z"},
             "state":"broken","reason":"Its settings cannot be read","memory":null,"disk_bytes":4096}
            """,
        )
        assertEquals(KernelState.Broken, kernel.state)
        assertFalse(kernel.state.isActive)
    }

    @Test
    fun `writes every setting, also those with a default`() {
        val spec = KernelSpec(
            id = "", name = "a", guest = GuestType.BusyBox, memoryMiB = 256, cpus = 1, diskGiB = 4,
        )
        assertEquals(
            """{"id":"","name":"a","guest":"busybox","memory_mib":256,"cpus":1,"disk_gib":4,"network":"host","localhost":false,""" +
                """"ports":[],"shares":[],"user":"","scripts":{}}""",
            BridgeJson.encodeToString(spec),
        )
    }

    @Test
    fun `only changed scripts are part of the settings`() {
        val script = Script(name = "agent", debian = false, about = "", text = "the app's")
        val spec = KernelSpec(
            id = "", name = "a", guest = GuestType.BusyBox, memoryMiB = 256, cpus = 1, diskGiB = 4,
            scripts = mapOf("of-an-older-app" to ""),
        )
        val changed = spec.withScript(script, "its own")
        assertEquals(mapOf("of-an-older-app" to "", "agent" to "its own"), changed.scripts)
        assertEquals(spec, changed.withScript(script, "the app's"))
    }
}

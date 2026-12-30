package dev.blazskufca.railyard

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ParcelFileDescriptor.MODE_CREATE
import android.os.ParcelFileDescriptor.MODE_READ_ONLY
import android.os.ParcelFileDescriptor.MODE_READ_WRITE
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dev.blazskufca.railyard.bridge.BridgeException
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.bridge.NativeBridge
import dev.blazskufca.railyard.bridge.NeedsImageException
import dev.blazskufca.railyard.bridge.PortSpec
import dev.blazskufca.railyard.bridge.ShareSpec
import dev.blazskufca.railyard.service.RailyardEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/**
 * The engine in the app: Kotlin, JNI, C, Go and a real kernel. What the kernels do is tested in Go,
 * on a computer. This is about the way there and back, which only a device has.
 */
class EngineTest {
    @get:Rule
    val linux = Linux()

    @get:Rule
    val files = TemporaryFolder()

    @get:Rule
    val permissions: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(POST_NOTIFICATIONS) else GrantPermissionRule.grant()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aKernelBootsTakesKeysAndStops() {
        val id = linux.create("boots").id
        NativeBridge.resize(id, columns = 100, rows = 30)
        linux.start(id)
        assertEquals("boots", linux.must(id, "hostname"))
        // The app sends the size once the kernel runs.
        linux.must(id, "until [ \"\$(stty size)\" = '30 100' ]; do sleep 0.1; done")
        assertEquals("text of any kind", "č€😀", linux.must(id, "echo 'č€😀'"))
        linux.must(id, "echo kept > /data/file")
        linux.stop(id)

        linux.start(id)
        assertEquals("the disk after a restart", "kept", linux.must(id, "cat /data/file"))
        runBlocking { RailyardEngine.kill(id) }
        linux.awaitState(id, KernelState.Stopped)
    }

    @Test
    fun settingsComeBackAsTheyWere() {
        val spec = linux.create("settings").spec
        val changed = spec.copy(
            name = "changed",
            cpus = 2,
            network = linux.defaults.getValue(GuestType.BusyBox).network,
            ports = listOf(PortSpec("tcp", 18080, 80), PortSpec("udp", 15353, 53, lan = true)),
            shares = listOf(ShareSpec("content://x/tree/%F0%9F%93%81", "/mnt/x", label = "Slike š 📁", writable = true)),
            scripts = mapOf("agent" to "#!/bin/sh\n# \"č€😀\"\\\n\ttab\n"),
        )
        runBlocking { RailyardEngine.update(changed) }
        assertEquals(changed, RailyardEngine.kernels.value.single().spec)
    }

    @Test
    fun clonesHaveAFreeName() {
        val kernel = linux.create("original")
        val clones = List(2) { runBlocking { RailyardEngine.clone(kernel) } }
        assertEquals(listOf("original-2", "original-3"), clones.map { it.name })
        runBlocking { RailyardEngine.delete(kernel) }
        assertEquals(clones.map { it.id }, RailyardEngine.kernels.value.map { it.id })
    }

    @Test
    fun refusalsAreForTheUser() {
        val badName = assertThrows(BridgeException::class.java) { linux.create("Bad Name") }
        assertTrue(badName.message, badName.message.startsWith("The name must be"))
        assertThrows(BridgeException::class.java) { NativeBridge.start("0123456789abcdef") }

        val debian = linux.create("trixie") { it.copy(guest = GuestType.Debian, memoryMiB = 256) }
        assertThrows(NeedsImageException::class.java) { NativeBridge.start(debian.id) }
    }

    @Test
    fun aDownloadCanBeCancelled() {
        NativeBridge.fetchImage()
        NativeBridge.cancelFetch()
        assertEquals(Linux.DownloadEnd(cancelled = true, error = null), linux.downloadEnds.next())
    }

    @Test
    fun anExportCanBeImported() {
        val original = linux.create("original")
        linux.start(original.id)
        linux.must(original.id, "echo kept > /data/file")
        linux.stop(original.id)

        val archive = files.newFile("original.tar.zst")
        archive.open(MODE_READ_WRITE or MODE_CREATE) { NativeBridge.exportKernel(original.id, it) }
        assertEquals("progress at the end", 1.0, linux.transferProgress.last(), 0.02)
        val copy = archive.open(MODE_READ_ONLY, NativeBridge::importKernel)
        NativeBridge.cancelTransfer() // does nothing any more
        assertEquals("original-2", copy.name)
        assertEquals(original.spec.memoryMiB, copy.spec.memoryMiB)
        linux.start(copy.id)
        assertEquals("kept", linux.must(copy.id, "cat /data/file"))

        RandomAccessFile(archive, "rw").use { it.setLength(it.length() / 2) }
        assertThrows("half a file", BridgeException::class.java) {
            archive.open(MODE_READ_ONLY, NativeBridge::importKernel)
        }
        assertEquals(setOf(original.id, copy.id), NativeBridge.list().map { it.id }.toSet())
    }

    /** Another app has the file, and what it throws must not end this one with its kernels. */
    @Test
    fun aFileThatAnotherAppRefusesIsAnError() {
        val kernel = linux.create("refused")
        val file = "content://dev.blazskufca.railyard.test.refusing/file".toUri()
        for (refusal in listOf(
            assertThrows(BridgeException::class.java) { runBlocking { RailyardEngine.export(kernel, file) } },
            assertThrows(BridgeException::class.java) { runBlocking { RailyardEngine.import(file) } },
        )) {
            assertEquals("Android could not open the file", refusal.message)
        }
    }

    @Test
    fun linuxCanShowANotification() {
        val id = linux.create("notifies").id
        linux.start(id)
        linux.must(id, "notify 'č€😀 \"done\"'")
        assertEquals(Linux.Request(id, isLink = false, text = "č€😀 \"done\""), linux.requests.next())
        val notifications = checkNotNull(context.getSystemService<NotificationManager>())
        // Android shows it a moment after the app has asked for it.
        val shown = await("notification") {
            flow {
                while (true) {
                    emit(notifications.activeNotifications.find { it.tag == id })
                    delay(50)
                }
            }.filterNotNull().first()
        }.notification.extras
        assertEquals("notifies", shown.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("č€😀 \"done\"", shown.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    private fun <T> File.open(mode: Int, block: (fileDescriptor: Int) -> T): T =
        ParcelFileDescriptor.open(this, mode).use { block(it.fd) }
}

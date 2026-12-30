package dev.blazskufca.railyard

import android.net.Uri
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import dev.blazskufca.railyard.bridge.FolderAccess
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.bridge.ShareSpec
import dev.blazskufca.railyard.service.RailyardEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue

/**
 * A folder of the phone in Linux, picked in Android's own dialog. The way of each file is Linux,
 * virtiofs, Go (saf_fs.go), JNI, SafBridge and Android's provider for its storage.
 */
class SharedFolderTest {
    @get:Rule
    val linux = Linux()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var tree: Uri

    @Before
    fun pickFolder() {
        phone("rm -rf $FOLDER")
        phone("mkdir -p $FOLDER")
        val picked = LinkedBlockingQueue<Uri>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.activityResultRegistry.register("folder", OpenDocumentTree()) { uri -> uri?.let(picked::add) }
                    .launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", DOCUMENT))
            }
            find("android:id/button1").click() // Use this folder
            find("android:id/message") // Allow Railyard to access files in …?
            find("android:id/button1").click() // Allow
            tree = picked.next()
            FolderAccess.keep(tree) // while the activity is there, as Android gave the access to it
        }
        assertEquals("Pictures/railyard-e2e", FolderAccess.label(tree))
        assertEquals(true, FolderAccess.grants()[tree.toString()])
    }

    @After
    fun tidyUp() {
        FolderAccess.release(tree.toString())
        phone("rm -rf $FOLDER")
    }

    @Test
    fun linuxAndThePhoneSeeTheSameFiles() {
        val id = startWithFolder(writable = true)
        linux.must(id, "cd /mnt/share")

        linux.must(id, "echo one > a.txt; echo two >> a.txt")
        assertEquals("one\ntwo", phone("cat $FOLDER/a.txt"))
        phone("cp $FOLDER/a.txt $FOLDER/b.txt")
        assertEquals("one\ntwo", linux.must(id, "cat b.txt"))
        linux.must(id, "echo 3 > a.txt")
        assertEquals("a shorter file", "3", phone("cat $FOLDER/a.txt"))

        // More than fits into one request.
        linux.must(id, "head -c 5000000 /dev/urandom > /data/big && cp /data/big big")
        assertEquals(linux.must(id, "sha256sum < /data/big"), phone("sha256sum $FOLDER/big").replace("$FOLDER/big", "-"))
        linux.must(id, "rm big")

        linux.must(id, "mkdir -p č📁/deep && mv a.txt č📁/deep/new.txt")
        assertEquals("b.txt\nč📁", linux.must(id, "ls | cat"))
        assertEquals("a file that moved", "3", phone("cat $FOLDER/č📁/deep/new.txt"))
        linux.must(id, "mv b.txt č📁/deep/new.txt")
        assertEquals("a file that was replaced", "one\ntwo", phone("cat $FOLDER/č📁/deep/new.txt"))
        assertEquals("nothing of the old one is left", "new.txt", linux.must(id, "ls -A č📁/deep | cat"))

        assertFails(id, "rmdir č📁", "not empty")
        assertFails(id, "cat missing", "No such file")
        assertFails(id, "mkdir č📁", "File exists")
        assertFails(id, "echo x > 'a:b'", "Invalid argument") // Android has no such names, and would change it
        linux.must(id, "rm -r č📁; echo x > 'with a space'")
        assertEquals("with a space", phone("ls -A $FOLDER"))
        linux.must(id, "rm 'with a space'")
        assertEquals("", phone("ls -A $FOLDER"))
    }

    @Test
    fun aReadOnlyFolderStaysAsItIs() {
        phone("mkdir $FOLDER/sub")
        val id = startWithFolder(writable = false)
        linux.must(id, "cd /mnt/share")
        assertEquals("sub", linux.must(id, "ls -A | cat"))
        for (command in listOf("touch new", "rmdir sub", "mv sub other", "mount -o remount,rw . && touch new")) {
            assertNotEquals(command, 0, linux.run(id, command).second)
        }
        assertEquals("sub", phone("ls -A $FOLDER"))
    }

    @Test
    fun withoutThePermissionTheKernelSaysSo() {
        val id = createWithFolder(writable = true)
        FolderAccess.release(tree.toString())
        runBlocking { RailyardEngine.start(id) }
        val reason = linux.awaitState(id, KernelState.Failed).reason
        assertTrue(reason, "folder permission is missing or revoked" in reason)
    }

    private fun createWithFolder(writable: Boolean): String {
        val share = ShareSpec(tree.toString(), "/mnt/share", FolderAccess.label(tree), writable)
        return linux.create("shares") { it.copy(shares = listOf(share)) }.id
    }

    private fun startWithFolder(writable: Boolean): String = createWithFolder(writable).also(linux::start)

    private fun assertFails(id: String, command: String, message: String) {
        val (printed, status) = linux.run(id, command)
        assertNotEquals("$command: $printed", 0, status)
        assertTrue("$command: $printed", message in printed)
    }

    private fun find(id: String): UiObject2 {
        val device = UiDevice.getInstance(instrumentation)
        return checkNotNull(device.wait(Until.findObject(By.res(id).enabled(true)), TIMEOUT)) { "Android's dialog has no $id" }
    }

    /** What a command prints that runs on the phone, outside of the app. It has no quotes: each space ends a word. */
    private fun phone(command: String): String =
        AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
            .decodeToString().trim()

    private companion object {
        const val DOCUMENT = "primary:Pictures/railyard-e2e"
        const val FOLDER = "/sdcard/Pictures/railyard-e2e"
    }
}

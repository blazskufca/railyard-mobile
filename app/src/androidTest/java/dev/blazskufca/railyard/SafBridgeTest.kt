package dev.blazskufca.railyard

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.system.OsConstants.EEXIST
import android.system.OsConstants.EIO
import androidx.test.platform.app.InstrumentationRegistry
import dev.blazskufca.railyard.bridge.FolderAccess
import dev.blazskufca.railyard.bridge.SafBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException

/** Shared folders of a provider that is not Android's own: it tells "a" from "A", and it can fail. */
class SafBridgeTest {
    @get:Rule
    val files = TemporaryFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT)
    private lateinit var provider: FolderProvider

    @Before
    fun useProvider() {
        provider = FolderProvider(files.root)
        provider.attachInfo(
            context,
            ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
            },
        )
        val resolver = ContentResolver.wrap(provider)
        val withProvider = object : ContextWrapper(context) {
            override fun getContentResolver() = resolver
        }
        use(withProvider)
    }

    @After
    fun useAndroid() = use(context)

    private fun use(context: Context) {
        SafBridge.init(context)
        FolderAccess.init(context)
    }

    @Test
    fun aFileIsMadeOnlyIfItIsNotThere() {
        val made = SafBridge.openFd(tree.toString(), "new.txt", "rw", create = true)
        assertTrue("$made", made >= 0)
        ParcelFileDescriptor.adoptFd(made).close()
        File(files.root, "lock").writeText("the phone's")
        assertEquals(-EEXIST, SafBridge.openFd(tree.toString(), "lock", "rwt", create = true))
        assertEquals(mapOf("lock" to "the phone's", "new.txt" to ""), contents())
    }

    @Test
    fun namesThatDifferInCaseAreTwoFiles() {
        write("a" to "one", "A" to "two")
        assertOk(rename("a", "A"))
        assertEquals(mapOf("A" to "one"), contents())
    }

    @Test
    fun aFileMovesToATakenName() {
        write("from/a" to "one", "to/a" to "in the way", "to/b" to "old")
        assertOk(rename("from/a", "to/b"))
        assertEquals(mapOf("to/a" to "in the way", "to/b" to "one"), contents())
    }

    /** Whichever step fails, the files are where they were. */
    @Test
    fun aRenameThatFailsLeavesNothingBehind() {
        val before = mapOf("from/a" to "one", "to/a" to "in the way", "to/b" to "old")
        for (step in 1..4) { // b steps aside, a gets a name that is free, moves, and gets its new name
            files.root.listFiles()?.forEach(File::deleteRecursively)
            write(*before.toList().toTypedArray())
            provider.failAt = step
            assertEquals("step $step", """"errno":$EIO""", ERRNO.find(rename("from/a", "to/b"))?.value)
            assertEquals("step $step", before, contents())
        }
        write("c" to "three")
        provider.failAt = 2
        rename("from/a", "c") // without a file in the way of its own name
        assertEquals(before + ("c" to "three"), contents())
    }

    @Test
    fun aRenameHasWorkedEvenIfTheOldFileStays() {
        write("a" to "one", "b" to "old")
        provider.canDelete = false
        assertOk(rename("a", "b"))
        val left = contents()
        assertEquals("one", left["b"])
        assertEquals(left.toString(), setOf("b"), left.keys.filter { !it.startsWith(".railyard-") }.toSet())
    }

    @Test
    fun aFolderHasTheNameThatItsProviderTells() {
        assertEquals("My files", FolderAccess.label(tree))
        provider.canQuery = false
        assertEquals("no name is no reason to end the app", ROOT, FolderAccess.label(tree))
    }

    private fun rename(from: String, to: String) = SafBridge.call("rename", tree.toString(), from, to, 0)

    private fun assertOk(reply: String) = assertTrue(reply, "\"ok\":true" in reply)

    private fun write(vararg contents: Pair<String, String>) = contents.forEach { (path, text) ->
        File(files.root, path).apply { parentFile?.mkdirs() }.writeText(text)
    }

    private fun contents(): Map<String, String> = files.root.walk().filter { it.isFile }
        .associate { it.relativeTo(files.root).path to it.readText() }.toSortedMap()

    private companion object {
        const val AUTHORITY = "dev.blazskufca.railyard.test.folder"
        const val ROOT = "raw:root"
        val ERRNO = Regex(""""errno":\d+""")
    }

    /** An ID is "raw:root" and a path. */
    private class FolderProvider(private val root: File) : DocumentsProvider() {
        /** Which rename or move from now on fails, counted from 1. */
        var failAt = 0
        var canDelete = true
        var canQuery = true

        private fun file(id: String) = File(root, id.removePrefix(ROOT))
        private fun id(file: File) = if (file == root) ROOT else "$ROOT/${file.relativeTo(root).path}"

        private fun step() {
            if (failAt > 0 && --failAt == 0) throw IllegalStateException("as the test wants it")
        }

        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf())
        override fun isChildDocument(parentDocumentId: String, documentId: String) = documentId.startsWith(parentDocumentId)

        private fun cursor(files: List<File>, columns: Array<out String>?) = MatrixCursor(columns ?: COLUMNS).apply {
            for (it in files) {
                newRow().add(Document.COLUMN_DOCUMENT_ID, id(it))
                    .add(Document.COLUMN_DISPLAY_NAME, if (it == root) "My files" else it.name)
                    .add(Document.COLUMN_MIME_TYPE, if (it.isDirectory) Document.MIME_TYPE_DIR else "text/plain")
                    .add(Document.COLUMN_SIZE, it.length())
                    .add(Document.COLUMN_LAST_MODIFIED, it.lastModified())
                    .add(Document.COLUMN_FLAGS, 0)
            }
        }

        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
            if (!canQuery) throw IllegalArgumentException("as the test wants it")
            return cursor(listOf(file(documentId)).filter { it.exists() }, projection)
        }

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            cursor(file(parentDocumentId).listFiles().orEmpty().toList(), projection)

        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String =
            id(File(file(parentDocumentId), displayName).also { check(it.createNewFile()) })

        override fun renameDocument(documentId: String, displayName: String): String {
            step()
            return moveTo(file(documentId), File(file(documentId).parentFile, displayName))
        }

        override fun moveDocument(sourceDocumentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String {
            step()
            return moveTo(file(sourceDocumentId), File(file(targetParentDocumentId), file(sourceDocumentId).name))
        }

        private fun moveTo(from: File, to: File): String {
            check(!to.exists() && from.renameTo(to)) { "$from to $to" }
            return id(to)
        }

        override fun deleteDocument(documentId: String) {
            check(canDelete && file(documentId).deleteRecursively())
        }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            if (!file(documentId).exists()) throw FileNotFoundException(documentId)
            return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
        }

        private companion object {
            val COLUMNS = arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_FLAGS,
            )
        }
    }
}

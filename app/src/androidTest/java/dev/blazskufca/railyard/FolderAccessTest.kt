package dev.blazskufca.railyard

import android.provider.DocumentsContract
import dev.blazskufca.railyard.bridge.FolderAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderAccessTest {
    @Test
    fun foldersHaveTheNamesThatTheUserKnows() {
        for ((id, label) in mapOf(
            "primary:Documents/Work" to "Documents/Work",
            "primary:" to "Internal storage",
            "home:Work" to "Documents/Work",
            "home:" to "Documents",
            "1234-5678:Photos" to "1234-5678/Photos",
            "1234-5678:" to "1234-5678",
        )) {
            val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
            assertEquals(id, label, FolderAccess.label(tree))
        }
        // Elsewhere a colon means nothing.
        val other = DocumentsContract.buildTreeDocumentUri("no.such.app", "home:12")
        assertEquals("home:12", FolderAccess.label(other))
    }
}

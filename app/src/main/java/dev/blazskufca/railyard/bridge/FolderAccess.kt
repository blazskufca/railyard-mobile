package dev.blazskufca.railyard.bridge

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri

/**
 * The folders that the user picked (ACTION_OPEN_DOCUMENT_TREE) and that Android lets the app keep.
 * This asks the system, so it is not for the main thread.
 */
object FolderAccess {
    private const val TAG = "FolderAccess"
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private lateinit var resolver: ContentResolver

    fun init(context: Context) {
        resolver = context.contentResolver
    }

    /** Every folder that the app may read, and whether it may write there. */
    fun grants(): Map<String, Boolean> = resolver.persistedUriPermissions
        .filter { it.isReadPermission }
        .associate { it.uri.toString() to it.isWritePermission }

    /** Keeps the access to a folder that was just picked, read-only if that is all there is. */
    fun keep(tree: Uri) {
        for (flags in listOf(READ or WRITE, READ)) {
            try {
                return resolver.takePersistableUriPermission(tree, flags)
            } catch (e: SecurityException) {
                Log.w(TAG, "No lasting access to $tree with flags $flags", e)
            }
        }
    }

    fun release(tree: String) {
        try {
            resolver.releasePersistableUriPermission(tree.toUri(), READ or WRITE)
        } catch (_: SecurityException) {
            // The user took it back already.
        }
    }

    /** A name to show for the folder, such as "Documents/Work". */
    fun label(tree: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(tree)
        if (tree.authority != DEVICE_STORAGE) return displayName(tree, id) ?: id
        // Folders of the device have IDs such as "primary:Documents/Work" or "1234-5678:Photos".
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        return when {
            ':' !in id -> id
            volume == "home" -> "Documents/$path".trimEnd('/') // so named by Android 10 and older
            path.isEmpty() -> if (volume == "primary") "Internal storage" else volume
            volume == "primary" -> path
            else -> "$volume/$path"
        }
    }

    private fun displayName(tree: Uri, id: String): String? = try {
        resolver.query(
            DocumentsContract.buildDocumentUriUsingTree(tree, id),
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { // a provider may throw anything, and it is only a name
        Log.w(TAG, "$tree does not tell its name", e)
        null
    }
}

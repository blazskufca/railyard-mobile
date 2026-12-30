package dev.blazskufca.railyard.bridge

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.OsConstants.EACCES
import android.system.OsConstants.EEXIST
import android.system.OsConstants.EINVAL
import android.system.OsConstants.EIO
import android.system.OsConstants.EISDIR
import android.system.OsConstants.ENOENT
import android.system.OsConstants.ENOSYS
import android.system.OsConstants.ENOTDIR
import android.system.OsConstants.ENOTEMPTY
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.FileNotFoundException
import java.util.UUID

private const val TAG = "SafBridge"

/** The provider of the device's own storage, whose document IDs are paths. */
internal const val DEVICE_STORAGE = "com.android.externalstorage.documents"

/**
 * The other half of go/mobile/saf_fs.go: the folders that the user picked, through Android's Storage
 * Access Framework. That way the app needs no access to all files.
 *
 * Go calls this on threads of its own. For a file's contents it gets a file descriptor.
 */
object SafBridge {
    private const val RENAME_NOREPLACE = 1

    private lateinit var resolver: ContentResolver

    fun init(context: Context) {
        resolver = context.contentResolver
    }

    /** Answers with a [Reply] as JSON. Paths are relative to the tree, "." is itself. */
    fun call(op: String, treeUri: String, path: String, newPath: String, flags: Int): String {
        val reply = try {
            val tree = DocumentTree(resolver, treeUri.toUri())
            when (op) {
                "stat" -> Reply(stat = tree.get(path).toStat())
                "readdir" -> Reply(entries = tree.children(tree.getDirectory(path)).map { it.toEntry() })
                "mkdir" -> Reply().also { tree.create(path, Document.MIME_TYPE_DIR) }
                "unlink" -> Reply().also { tree.unlink(path) }
                "rmdir" -> Reply().also { tree.rmdir(path) }
                "rename" -> Reply().also { tree.rename(path, newPath, flags and RENAME_NOREPLACE == 0) }
                "statfs" -> Reply(statfs = statFs())
                else -> throw errno(ENOSYS)
            }
        } catch (e: Exception) {
            Reply(ok = false, errno = errnoOf(e, "$op $path"))
        }
        return BridgeJson.encodeToString(reply)
    }

    /**
     * Opens a file, or makes one that must not be there yet, and answers with a descriptor that is Go's
     * to close, or with -errno.
     */
    fun openFd(treeUri: String, path: String, mode: String, create: Boolean): Int = try {
        val tree = DocumentTree(resolver, treeUri.toUri())
        val file = if (create) tree.create(path, mimeType(path)) else tree.get(path)
        if (file.isDirectory) throw errno(EISDIR)
        val descriptor = try {
            resolver.openFileDescriptor(file.uri, mode)
        } catch (e: IllegalArgumentException) {
            // Some providers cannot open a file to read and write at once.
            if ('w' !in mode) throw e
            resolver.openFileDescriptor(file.uri, mode.removePrefix("r"))
        }
        descriptor?.detachFd() ?: throw errno(EIO)
    } catch (e: Exception) {
        -errnoOf(e, "open $path")
    }

    private fun errnoOf(e: Exception, what: String): Int = when (e) {
        is ErrnoException -> e.errno // the plain answer to a program's question
        is FileNotFoundException -> ENOENT
        else -> {
            Log.w(TAG, "$what failed", e)
            if (e is SecurityException) EACCES else EIO
        }
    }

    private fun mimeType(path: String): String {
        val name = path.substringAfterLast('/')
        // The name of a hidden file such as .json is not an extension.
        val extension = name.drop(1).substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    private fun statFs(): FileSystemStat = with(StatFs(Environment.getDataDirectory().path)) {
        FileSystemStat(blockSizeLong, blockCountLong, freeBlocksLong, availableBlocksLong)
    }

    // The JSON of saf_fs.go.

    @Serializable
    private class Reply(
        val ok: Boolean = true,
        val errno: Int = 0,
        val stat: FileStat? = null,
        val entries: List<Entry>? = null,
        val statfs: FileSystemStat? = null,
    )

    @Serializable
    private class FileStat(
        val ino: Long,
        @SerialName("is_dir") val isDirectory: Boolean,
        val writable: Boolean,
        val size: Long,
        @SerialName("mtime_ms") val modifiedMillis: Long,
    )

    @Serializable
    private class Entry(val name: String, val ino: Long, @SerialName("is_dir") val isDirectory: Boolean)

    @Serializable
    private class FileSystemStat(
        @SerialName("block_size") val blockSize: Long,
        val blocks: Long,
        @SerialName("blocks_free") val blocksFree: Long,
        @SerialName("blocks_available") val blocksAvailable: Long,
    )

    private fun DocumentFile.toStat() = FileStat(inode, isDirectory, isWritable, size, modifiedMillis)
    private fun DocumentFile.toEntry() = Entry(name, inode, isDirectory)
}

private fun errno(errno: Int) = ErrnoException("saf", errno)

/** A file or folder as its provider describes it. */
private class DocumentFile(
    val uri: Uri,
    val id: String,
    val name: String,
    val isDirectory: Boolean,
    val isWritable: Boolean,
    val size: Long,
    val modifiedMillis: Long,
) {
    /** Made of the ID (FNV-1a), as documents have no number. */
    val inode: Long
        get() {
            val hash = id.toByteArray().fold(-0x340d631b7bdddcdbL) { hash, byte ->
                (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
            }
            return (hash and Long.MAX_VALUE).coerceAtLeast(1)
        }
}

/** The files below a folder that the user picked, by path. Its functions throw [ErrnoException]. */
private class DocumentTree(private val resolver: ContentResolver, private val treeUri: Uri) {
    private val rootId = DocumentsContract.getTreeDocumentId(treeUri)

    fun find(path: String): DocumentFile? {
        val names = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (treeUri.authority == DEVICE_STORAGE) {
            // Here an ID is a path, which spares a search through each folder on the way.
            val separator = if (names.isEmpty() || rootId.endsWith(':')) "" else "/"
            return query(rootId + names.joinToString("/", prefix = separator))
        }
        return names.fold(query(rootId)) { folder, name ->
            if (folder?.isDirectory != true) return null
            children(folder).find { it.name == name }
        }
    }

    fun get(path: String): DocumentFile = find(path) ?: throw errno(ENOENT)

    fun getDirectory(path: String): DocumentFile =
        get(path).also { if (!it.isDirectory) throw errno(ENOTDIR) }

    fun children(folder: DocumentFile): List<DocumentFile> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folder.id)
        // Without an answer the folder must not look empty: it could be deleted for that.
        val cursor = resolver.query(uri, COLUMNS, null, null, null) ?: throw errno(EIO)
        return cursor.use { generateSequence { if (it.moveToNext()) it.toDocument() else null }.toList() }
    }

    fun create(path: String, mimeType: String): DocumentFile {
        if (find(path) != null) throw errno(EEXIST)
        val (parent, name) = split(path)
        val uri = DocumentsContract.createDocument(resolver, getDirectory(parent).uri, mimeType, name)
            ?: throw errno(EIO)
        val created = query(DocumentsContract.getDocumentId(uri)) ?: throw errno(EIO)
        if (created.name != name) {
            // Android's storage has no names such as "a:b" and made "a_b", which nobody asked for.
            delete(created)
            throw errno(EINVAL)
        }
        return created
    }

    fun unlink(path: String) {
        val file = get(path)
        if (file.isDirectory) throw errno(EISDIR)
        delete(file)
    }

    fun rmdir(path: String) {
        val folder = getDirectory(path)
        requireEmpty(folder)
        delete(folder)
    }

    /** Android cannot replace a file, so the old one steps aside and comes back if the rename fails. */
    fun rename(from: String, to: String, replace: Boolean) {
        val source = get(from)
        requireValidName(split(to).second)
        val target = find(to)
        if (target != null) {
            // One file under two spellings: Android's storage does not tell them apart.
            if (target.id.equals(source.id, ignoreCase = treeUri.authority == DEVICE_STORAGE)) {
                if (target.id != source.id) respell(source, split(to).second)
                return
            }
            if (!replace) throw errno(EEXIST)
            if (target.isDirectory && !source.isDirectory) throw errno(EISDIR)
            if (!target.isDirectory && source.isDirectory) throw errno(ENOTDIR)
            if (target.isDirectory) requireEmpty(target)
        }
        val aside = target?.let { setName(it.uri, temporaryName()) }
        try {
            move(source, from, to)
        } catch (e: Exception) {
            if (aside != null) undo { setName(aside, target.name) }
            throw e
        }
        try {
            aside?.let { DocumentsContract.deleteDocument(resolver, it) }
        } catch (e: Exception) {
            Log.w(TAG, "$aside stays behind", e) // the rename itself has worked
        }
    }

    private fun respell(source: DocumentFile, name: String) {
        val aside = setName(source.uri, temporaryName())
        try {
            setName(aside, name)
        } catch (e: Exception) {
            undo { setName(aside, source.name) }
            throw e
        }
    }

    private fun move(source: DocumentFile, from: String, to: String) {
        val (oldParent, _) = split(from)
        val (newParent, newName) = split(to)
        if (oldParent == newParent) {
            setName(source.uri, newName)
            return
        }
        val oldFolder = getDirectory(oldParent)
        val newFolder = getDirectory(newParent)
        // A file moves under the name that it has, and the new folder may have that one already.
        val isNameTaken = source.name != newName && find("$newParent/${source.name}") != null
        val start = if (isNameTaken) setName(source.uri, temporaryName()) else source.uri
        val moved = try {
            setFolder(start, oldFolder, newFolder)
        } catch (e: Exception) {
            if (isNameTaken) undo { setName(start, source.name) }
            throw e
        }
        if (source.name == newName) return
        try {
            setName(moved, newName)
        } catch (e: Exception) {
            undo {
                val back = setFolder(moved, newFolder, oldFolder)
                if (isNameTaken) setName(back, source.name)
            }
            throw e
        }
    }

    /** For after a failure, which is what the program is to hear of and not of one in here. */
    private inline fun undo(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "A file stays where a failed rename left it", e)
        }
    }

    /** Android's storage would silently put a "_" for these. [create] finds that out by itself. */
    private fun requireValidName(name: String) {
        if (treeUri.authority == DEVICE_STORAGE && name.any { it < ' ' || it in "\"*:<>?\\|\u007f" }) {
            throw errno(EINVAL)
        }
    }

    /** Answers with the document's new URI, as its ID may hold its name. */
    private fun setName(document: Uri, name: String): Uri =
        DocumentsContract.renameDocument(resolver, document, name) ?: throw errno(EIO)

    /** Answers with the document's new URI too. */
    private fun setFolder(document: Uri, from: DocumentFile, to: DocumentFile): Uri =
        DocumentsContract.moveDocument(resolver, document, from.uri, to.uri) ?: throw errno(EIO)

    private fun delete(document: DocumentFile) {
        if (!DocumentsContract.deleteDocument(resolver, document.uri)) throw errno(EIO)
    }

    /** Deleting a document takes all that is in it along. */
    private fun requireEmpty(folder: DocumentFile) {
        if (children(folder).isNotEmpty()) throw errno(ENOTEMPTY)
    }

    private fun query(id: String): DocumentFile? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        val cursor = try {
            resolver.query(uri, COLUMNS, null, null, null)
        } catch (e: IllegalArgumentException) {
            // How Android's storage says that a file is missing: it fails to tell whose child it is.
            if ("FileNotFoundException" in e.message.orEmpty()) return null
            throw e
        }
        return cursor?.use { if (it.moveToFirst()) it.toDocument() else null }
    }

    /** Reads a row of [COLUMNS]. What a provider does not know is null, which reads as 0. */
    private fun Cursor.toDocument(): DocumentFile {
        val id = getString(0)
        val isDirectory = getString(2) == Document.MIME_TYPE_DIR
        val writeFlag = if (isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        return DocumentFile(
            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
            id = id,
            name = getString(1).orEmpty(),
            isDirectory = isDirectory,
            isWritable = getInt(5) and writeFlag != 0,
            size = getLong(3),
            modifiedMillis = getLong(4),
        )
    }

    /** The parent's path and the name. */
    private fun split(path: String): Pair<String, String> {
        val clean = path.trim('/')
        if (clean.isEmpty() || clean == ".") throw errno(EINVAL)
        return clean.substringBeforeLast('/', ".") to clean.substringAfterLast('/')
    }

    private fun temporaryName() = ".railyard-${UUID.randomUUID()}"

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

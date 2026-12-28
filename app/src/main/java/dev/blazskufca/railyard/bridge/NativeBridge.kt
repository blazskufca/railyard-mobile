package dev.blazskufca.railyard.bridge

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement

/** The engine refused something. The message is for the user. */
open class BridgeException(override val message: String) : Exception(message)

/** Debian cannot boot before its image is downloaded. */
class NeedsImageException(message: String) : BridgeException(message)

/** The user cancelled an export or import. */
class TransferCancelledException(message: String) : BridgeException(message)

internal val BridgeJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * The Go engine in librailyard.so: go/mobile/bridge.go behind go/mobile/jni_bridge_android.c, which
 * finds the functions here by their names.
 *
 * Calls may wait for a disk or a guest, so they are not for the main thread.
 */
object NativeBridge {
    init {
        System.loadLibrary("railyard")
    }

    /** Hears from the engine, on threads of Go's. */
    interface Listener {
        fun onStateChanged()
        fun onConsoleData(kernelId: String, data: ByteArray)
        fun onDisplayEvent(kernelId: String, event: DisplayEvent, record: ByteArray?)
        fun onRequest(kernelId: String, isLink: Boolean, text: String)
        fun onDownloadProgress(progress: Double, done: Boolean, cancelled: Boolean, error: String?)
        fun onTransferProgress(progress: Double)
    }

    /** What happens to a kernel's display, in the order of the numbers in go/mobile/display.go. */
    enum class DisplayEvent { Wanted, Connected, Record, Closed }

    @Volatile
    var listener: Listener? = null

    // --- Kotlin -> Go ---

    fun init(dataDir: String): EngineInfo = decode(nativeInit(dataDir))
    fun list(): List<KernelInfo> = decode(nativeList())
    fun create(spec: KernelSpec): KernelInfo = decode(nativeCreate(encode(spec)))
    fun update(spec: KernelSpec) = check(nativeUpdate(encode(spec)))
    fun cloneName(name: String): String = decode(nativeCloneName(name))
    fun clone(id: String, name: String): KernelInfo = decode(nativeClone(id, name))
    fun start(id: String) = check(nativeStart(id))
    fun stop(id: String) = check(nativeStop(id))
    fun kill(id: String) = check(nativeKill(id))
    fun delete(id: String) = check(nativeDelete(id))
    fun resize(id: String, columns: Int, rows: Int) = nativeResize(id, columns, rows)
    fun type(id: String, keys: ByteArray) = nativeType(id, keys)
    fun subscribeConsole(id: String) = nativeSubscribeConsole(id)
    fun unsubscribeConsole(id: String) = nativeUnsubscribeConsole(id)
    fun openDisplay(id: String) = nativeOpenDisplay(id)
    fun sendDisplay(id: String, record: ByteArray) = nativeSendDisplay(id, record)
    fun closeDisplay(id: String) = nativeCloseDisplay(id)

    /** Writes a stopped kernel to an open file, which may take minutes. */
    fun exportKernel(id: String, fileDescriptor: Int) = check(nativeExport(id, fileDescriptor))

    /** Makes a kernel of what [exportKernel] wrote. */
    fun importKernel(fileDescriptor: Int): KernelInfo = decode(nativeImport(fileDescriptor))
    fun cancelTransfer() = nativeCancelTransfer()
    fun fetchImage() = nativeFetchImage()
    fun cancelFetch() = nativeCancelFetch()

    @Serializable
    private class Reply(
        val ok: Boolean,
        val error: String = "Unknown error",
        val code: String = "",
        val data: JsonElement = JsonNull,
    )

    private fun reply(json: String): JsonElement {
        val reply = BridgeJson.decodeFromString<Reply>(json)
        return when {
            reply.ok -> reply.data
            reply.code == "needs_image" -> throw NeedsImageException(reply.error)
            reply.code == "cancelled" -> throw TransferCancelledException(reply.error)
            else -> throw BridgeException(reply.error.replaceFirstChar(Char::uppercase))
        }
    }

    private inline fun <reified T> decode(json: String): T = BridgeJson.decodeFromJsonElement(reply(json))

    private fun check(json: String) {
        reply(json)
    }

    private fun encode(spec: KernelSpec): String = BridgeJson.encodeToString(spec)

    @JvmStatic private external fun nativeInit(dataDir: String): String
    @JvmStatic private external fun nativeList(): String
    @JvmStatic private external fun nativeCreate(specJson: String): String
    @JvmStatic private external fun nativeUpdate(specJson: String): String
    @JvmStatic private external fun nativeCloneName(name: String): String
    @JvmStatic private external fun nativeClone(id: String, name: String): String
    @JvmStatic private external fun nativeStart(id: String): String
    @JvmStatic private external fun nativeStop(id: String): String
    @JvmStatic private external fun nativeKill(id: String): String
    @JvmStatic private external fun nativeDelete(id: String): String
    @JvmStatic private external fun nativeResize(id: String, columns: Int, rows: Int)
    @JvmStatic private external fun nativeType(id: String, keys: ByteArray)
    @JvmStatic private external fun nativeSubscribeConsole(id: String)
    @JvmStatic private external fun nativeUnsubscribeConsole(id: String)
    @JvmStatic private external fun nativeOpenDisplay(id: String)
    @JvmStatic private external fun nativeSendDisplay(id: String, record: ByteArray)
    @JvmStatic private external fun nativeCloseDisplay(id: String)
    @JvmStatic private external fun nativeExport(id: String, fileDescriptor: Int): String
    @JvmStatic private external fun nativeImport(fileDescriptor: Int): String
    @JvmStatic private external fun nativeCancelTransfer()
    @JvmStatic private external fun nativeFetchImage()
    @JvmStatic private external fun nativeCancelFetch()

    // --- Go -> Kotlin: proguard-rules.pro keeps these ---

    @JvmStatic
    fun onStateChanged() {
        listener?.onStateChanged()
    }

    @JvmStatic
    fun onConsoleData(kernelId: String, data: ByteArray) {
        listener?.onConsoleData(kernelId, data)
    }

    @JvmStatic
    fun onDisplayEvent(kernelId: String, event: Int, record: ByteArray?) {
        listener?.onDisplayEvent(kernelId, DisplayEvent.entries[event], record)
    }

    @JvmStatic
    fun onRequest(kernelId: String, isLink: Boolean, text: ByteArray) {
        listener?.onRequest(kernelId, isLink, text.decodeToString())
    }

    @JvmStatic
    fun onDownloadProgress(progress: Double, done: Boolean, cancelled: Boolean, error: String?) {
        listener?.onDownloadProgress(progress, done, cancelled, error)
    }

    @JvmStatic
    fun onTransferProgress(progress: Double) {
        listener?.onTransferProgress(progress)
    }

    @JvmStatic
    fun safCall(op: String, treeUri: String, path1: String, path2: String, flags: Int): String =
        SafBridge.call(op, treeUri, path1, path2, flags)

    @JvmStatic
    fun safOpenFd(treeUri: String, relPath: String, mode: String, create: Boolean): Int =
        SafBridge.openFd(treeUri, relPath, mode, create)
}

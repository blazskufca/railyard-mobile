package dev.blazskufca.railyard.service

import android.os.Handler
import android.os.Looper
import dev.blazskufca.railyard.bridge.NativeBridge
import dev.blazskufca.railyard.bridge.NativeBridge.DisplayEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The way between a kernel's graphical programs and the page that shows their windows. The programs
 * live in the guest and go on without a page, so nothing is lost when the UI goes away.
 */
class DisplaySession(private val kernelId: String) {
    /** The page. It hears of everything on the main thread. */
    interface Viewer {
        fun onConnected()
        fun onRecord(record: ByteArray)
        fun onClosed()
    }

    private val mainThread = Handler(Looper.getMainLooper())

    /** One thread at a time, which keeps the records in order. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @Volatile
    private var viewer: Viewer? = null

    fun open(viewer: Viewer) {
        this.viewer = viewer
        scope.launch { NativeBridge.openDisplay(kernelId) }
    }

    /** Does nothing if another viewer took the place of [viewer]. */
    fun close(viewer: Viewer) {
        if (this.viewer !== viewer) return
        this.viewer = null
        scope.launch { NativeBridge.closeDisplay(kernelId) }
    }

    fun send(record: ByteArray) {
        scope.launch { NativeBridge.sendDisplay(kernelId, record) }
    }

    /** Called on a thread of Go's. */
    fun receive(event: DisplayEvent, record: ByteArray?) {
        val receiver = viewer ?: return
        mainThread.post {
            if (receiver !== viewer) return@post
            when (event) {
                DisplayEvent.Connected -> receiver.onConnected()
                DisplayEvent.Record -> record?.let(receiver::onRecord)
                DisplayEvent.Closed -> receiver.onClosed()
                DisplayEvent.Wanted -> {} // the engine's
            }
        }
    }
}

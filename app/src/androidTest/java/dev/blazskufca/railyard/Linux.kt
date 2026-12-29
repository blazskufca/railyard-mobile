package dev.blazskufca.railyard

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelInfo
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.bridge.NativeBridge
import dev.blazskufca.railyard.bridge.NetworkMode
import dev.blazskufca.railyard.service.EngineState
import dev.blazskufca.railyard.service.RailyardEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real kernels for a test, in the app's own engine. It also hears what the engine tells the app. */
class Linux : ExternalResource() {
    data class Request(val kernelId: String, val isLink: Boolean, val text: String)
    data class DownloadEnd(val cancelled: Boolean, val error: String?)

    val requests = LinkedBlockingQueue<Request>()
    val downloadEnds = LinkedBlockingQueue<DownloadEnd>()
    val transferProgress = CopyOnWriteArrayList<Double>()
    private val consoles = ConcurrentHashMap<String, ByteArrayOutputStream>()

    lateinit var defaults: Map<GuestType, KernelSpec>
        private set

    override fun before() {
        // The tests delete every kernel, so not in the app that has the user's.
        val app = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        check(app.endsWith(".e2e")) { "These tests are not for $app" }
        val state = await("the engine") { RailyardEngine.state.first { it != EngineState.Starting } }
        defaults = (state as? EngineState.Ready ?: error("The engine did not start: $state")).info.defaults
        deleteAll() // what a run that somebody stopped has left
        NativeBridge.listener = object : NativeBridge.Listener by RailyardEngine {
            override fun onConsoleData(kernelId: String, data: ByteArray) {
                console(kernelId).write(data)
                RailyardEngine.onConsoleData(kernelId, data)
            }

            override fun onRequest(kernelId: String, isLink: Boolean, text: String) {
                RailyardEngine.onRequest(kernelId, isLink, text)
                requests += Request(kernelId, isLink, text)
            }

            override fun onDownloadProgress(progress: Double, done: Boolean, cancelled: Boolean, error: String?) {
                RailyardEngine.onDownloadProgress(progress, done, cancelled, error)
                if (done) downloadEnds += DownloadEnd(cancelled, error)
            }

            override fun onTransferProgress(progress: Double) {
                RailyardEngine.onTransferProgress(progress)
                transferProgress += progress
            }
        }
    }

    override fun after() {
        NativeBridge.listener = RailyardEngine
        deleteAll()
    }

    /** Not those of the app's list, which is a moment behind what a test did without the app. */
    private fun deleteAll() = runBlocking { NativeBridge.list().forEach { RailyardEngine.delete(it) } }

    /** A small kernel that is not started. */
    fun create(name: String, change: (KernelSpec) -> KernelSpec = { it }): KernelInfo {
        val spec = defaults.getValue(GuestType.BusyBox).copy(name = name, memoryMiB = 128, network = NetworkMode.Off)
        return runBlocking { RailyardEngine.create(change(spec)) }
    }

    fun start(id: String) {
        runBlocking { RailyardEngine.start(id) }
        awaitState(id, KernelState.Running)
    }

    fun stop(id: String) {
        runBlocking { RailyardEngine.stop(id) }
        assertEquals("", awaitState(id, KernelState.Stopped).reason)
    }

    fun awaitState(id: String, state: KernelState): KernelInfo = await("$state", { output(id) }) {
        RailyardEngine.kernels.mapNotNull { kernels -> kernels.find { it.id == id } }.first {
            check(it.state != KernelState.Failed || state == KernelState.Failed) { "${it.reason}\n${output(id)}" }
            it.state == state
        }
    }

    fun output(id: String): String = console(id).toString("UTF-8")

    /** Types a command at the console, and returns what it printed and its exit status. */
    fun run(id: String, command: String): Pair<String, Int> {
        val from = output(id).length
        // The quotes keep the typed line, which the console echoes, from matching.
        NativeBridge.type(id, "echo BE''GIN; $command; echo EN''D $?\r".encodeToByteArray())
        val pattern = Regex("BEGIN\r\n(.*)END (\\d+)\r\n", RegexOption.DOT_MATCHES_ALL)
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT
        while (SystemClock.elapsedRealtime() < deadline) {
            pattern.find(output(id).drop(from))?.let {
                val (printed, status) = it.destructured
                return printed.replace(CURSOR_REPORT, "").replace("\r", "").trim() to status.toInt()
            }
            Thread.sleep(20)
        }
        throw AssertionError("\"$command\" did not end; console:\n${output(id)}")
    }

    /** What a command printed that has to work. */
    fun must(id: String, command: String): String {
        val (printed, status) = run(id, command)
        assertEquals("$command: $printed", 0, status)
        return printed
    }

    private fun console(id: String) = consoles.computeIfAbsent(id) { ByteArrayOutputStream() }
}

/**
 * What the app's terminal answers when the shell asks at its prompt where the cursor is. The console
 * echoes it among the output if the next command runs by then.
 */
private val CURSOR_REPORT = Regex("""\^\[\[\d+;\d+R""")

/** Long, as an emulator that shares two CPUs with its own graphics may take a while. */
const val TIMEOUT = 60_000L

fun <T : Any> await(what: String, details: () -> String = { "" }, block: suspend () -> T): T =
    runBlocking { withTimeoutOrNull(TIMEOUT) { block() } }
        ?: throw AssertionError("No $what after ${TIMEOUT / 1000} s\n${details()}")

fun <T : Any> LinkedBlockingQueue<T>.next(): T =
    poll(TIMEOUT, TimeUnit.MILLISECONDS) ?: throw AssertionError("Nothing came after ${TIMEOUT / 1000} s")

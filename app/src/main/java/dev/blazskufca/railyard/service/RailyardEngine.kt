package dev.blazskufca.railyard.service

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.edit
import dev.blazskufca.railyard.bridge.BridgeException
import dev.blazskufca.railyard.bridge.EngineInfo
import dev.blazskufca.railyard.bridge.FolderAccess
import dev.blazskufca.railyard.bridge.KernelInfo
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.bridge.NativeBridge
import dev.blazskufca.railyard.bridge.NeedsImageException
import dev.blazskufca.railyard.bridge.ShareSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

sealed interface EngineState {
    data object Starting : EngineState
    data class Ready(val info: EngineInfo) : EngineState
    data class Failed(val message: String) : EngineState
}

/** The Debian image on its way, and the kernels to start once it is here. */
data class Download(val progress: Float = 0f, val startWhenDone: Set<String> = emptySet())

/** A kernel on its way into a file or out of one. */
data class Transfer(val title: String, val progress: Float = 0f)

/**
 * What has to go on while the app is in the background.
 *
 * @property tasks what the app itself is doing, for the user
 * @property keepAwake whether the user wants kernels to run while the screen is off
 */
data class Work(val kernels: Int = 0, val tasks: List<String> = emptyList(), val keepAwake: Boolean = false) {
    val isAny: Boolean get() = kernels > 0 || tasks.isNotEmpty()

    /** Whether the phone must not sleep. Tasks end by themselves, so they do not ask the user. */
    val needsCpu: Boolean get() = tasks.isNotEmpty() || (kernels > 0 && keepAwake)
}

/**
 * The kernels and their terminals. They belong to the process and not to the UI, so they outlive
 * rotation, leaving the app and the Activity itself.
 *
 * Every suspend function here may be called from the main thread: the work is done on others.
 */
object RailyardEngine : NativeBridge.Listener {
    private const val TAG = "RailyardEngine"
    private const val KEEP_AWAKE = "keep_awake"
    private const val RUNNING = "running"
    private const val PROCESS = "process"
    private const val LOW_STORAGE = 1L shl 30

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private val preferences by lazy { appContext.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    private val _state = MutableStateFlow<EngineState>(EngineState.Starting)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _kernels = MutableStateFlow<List<KernelInfo>>(emptyList())
    val kernels: StateFlow<List<KernelInfo>> = _kernels.asStateFlow()

    private val _download = MutableStateFlow<Download?>(null)
    val download: StateFlow<Download?> = _download.asStateFlow()

    private val _transfer = MutableStateFlow<Transfer?>(null)
    val transfer: StateFlow<Transfer?> = _transfer.asStateFlow()

    private val _keepAwake = MutableStateFlow(false)

    /** Whether kernels go on while the screen is off, which takes more battery. */
    val keepAwake: StateFlow<Boolean> = _keepAwake.asStateFlow()

    private val _lowStorage = MutableStateFlow<Long?>(null)

    /** How many bytes of storage are free, if that is little. */
    val lowStorage: StateFlow<Long?> = _lowStorage.asStateFlow()

    private val _interruption = MutableStateFlow<Interruption?>(null)

    /** Set at the start if Android ended the app while kernels ran, until the user has decided about them. */
    val interruption: StateFlow<Interruption?> = _interruption.asStateFlow()

    val work: StateFlow<Work> = combine(download, transfer, kernels, keepAwake) { _, _, _, _ -> currentWork() }
        .stateIn(scope, SharingStarted.Eagerly, Work())

    /** What went wrong while nobody waited for an answer. */
    private val _errors = Channel<String>(Channel.BUFFERED)
    val errors: Flow<String> = _errors.receiveAsFlow()

    /** The IDs of kernels where a graphical program was started, to show its window. */
    private val _displayRequests = Channel<String>(Channel.BUFFERED)
    val displayRequests: Flow<String> = _displayRequests.receiveAsFlow()

    private val sessions = ConcurrentHashMap<String, TerminalSession>()
    private val displays = ConcurrentHashMap<String, DisplaySession>()
    private val refreshing = Mutex()
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

    fun init(context: Context) {
        appContext = context.applicationContext
        _keepAwake.value = preferences.getBoolean(KEEP_AWAKE, false)
        scope.launch {
            try {
                NativeBridge.listener = this@RailyardEngine // which loads the native library
                val dataDir = File(appContext.filesDir, "railyard").apply { mkdirs() }
                val info = NativeBridge.init(dataDir.absolutePath)
                val ran = preferences.getStringSet(RUNNING, null).orEmpty() // before refresh() replaces it
                if (ran.isNotEmpty()) {
                    _interruption.value = Interruption(ran, appContext.exitReason(preferences.getInt(PROCESS, 0)))
                }
                refresh()
                _state.value = EngineState.Ready(info)
            } catch (e: BridgeException) {
                Log.e(TAG, "The engine did not start", e)
                _state.value = EngineState.Failed(e.message)
            }
        }
        scope.launch { for (request in refreshRequests) refresh() }
        scope.launch { work.collect { ensureService() } }
    }

    /**
     * Runs the foreground service if there is work. The service ends by itself. Android may refuse
     * it while the app is in the background, so the Activity calls this when it appears.
     */
    fun ensureService() {
        if (work.value.isAny) KernelService.start(appContext)
    }

    /**
     * The download is read before the kernels. It ends once its kernels run, so there is always one or
     * the other, and the service does not end in between: Android would not let it start again.
     */
    private fun currentWork(): Work {
        val tasks = listOfNotNull(download.value?.let { "Downloading Debian" }, transfer.value?.title)
        return Work(kernels.value.count { it.state.isActive }, tasks, keepAwake.value)
    }

    fun setKeepAwake(keepAwake: Boolean) {
        _keepAwake.value = keepAwake
        preferences.edit { putBoolean(KEEP_AWAKE, keepAwake) }
    }

    fun dismissInterruption() {
        _interruption.value = null
    }

    @SuppressLint("UsableSpace") // the caches that Android could clear are of no use to a disk that grows
    fun checkStorage() {
        _lowStorage.value = appContext.filesDir.usableSpace.takeIf { it < LOW_STORAGE }
    }

    /** The kernel's terminal, made and connected at its first use. */
    fun session(kernelId: String): TerminalSession = sessions[kernelId] ?: synchronized(sessions) {
        sessions[kernelId] ?: TerminalSession(kernelId, appContext).also {
            sessions[kernelId] = it // before output arrives, which looks for it here
            NativeBridge.subscribeConsole(kernelId)
        }
    }

    fun display(kernelId: String): DisplaySession = displays.computeIfAbsent(kernelId, ::DisplaySession)

    suspend fun create(spec: KernelSpec): KernelInfo = change { NativeBridge.create(spec) }

    suspend fun update(spec: KernelSpec) {
        val old = kernels.value.find { it.id == spec.id }
        change { NativeBridge.update(spec) }
        releaseUnusedFolders(old?.spec?.shares.orEmpty())
    }

    suspend fun clone(kernel: KernelInfo): KernelInfo =
        change { NativeBridge.clone(kernel.id, NativeBridge.cloneName(kernel.name)) }

    /** Writes a stopped kernel with its disk to a document that the user made for it. */
    suspend fun export(kernel: KernelInfo, to: Uri) = transfer("Exporting ${kernel.name}") {
        try {
            openDocument(to, "wt") { NativeBridge.exportKernel(kernel.id, it) }
        } catch (e: BridgeException) {
            deleteDocument(to) // half a kernel is of no use
            throw e
        }
    }

    suspend fun import(from: Uri): KernelInfo =
        transfer("Importing a kernel") { openDocument(from, "r", NativeBridge::importKernel) }

    fun cancelTransfer() {
        scope.launch { NativeBridge.cancelTransfer() }
    }

    /** Goes on if the caller is gone, as the user left the app to have it done. */
    private suspend fun <T> transfer(title: String, block: () -> T): T {
        if (!_transfer.compareAndSet(null, Transfer(title))) {
            throw BridgeException("Another export or import is running")
        }
        return scope.async {
            try {
                block()
            } finally {
                _transfer.value = null
                refresh()
            }
        }.await()
    }

    private fun <T> openDocument(uri: Uri, mode: String, block: (fileDescriptor: Int) -> T): T = try {
        val file = appContext.contentResolver.openFileDescriptor(uri, mode) ?: throw IOException("no file")
        file.use { block(it.fd) }
    } catch (e: IOException) {
        Log.w(TAG, "Opening $uri failed", e)
        throw BridgeException("Android could not open the file")
    } catch (e: SecurityException) {
        Log.w(TAG, "Opening $uri failed", e)
        throw BridgeException("Android did not allow access to the file")
    }

    private fun deleteDocument(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(appContext.contentResolver, uri)
        } catch (e: Exception) { // a provider may throw anything, and it is only to tidy up
            Log.w(TAG, "Deleting $uri failed", e)
        }
    }

    /** Boots a kernel, or downloads the image that it needs and boots it then. */
    suspend fun start(id: String) = change {
        session(id) // before the first output
        _interruption.update { it?.copy(kernelIds = it.kernelIds - id) }
        try {
            NativeBridge.start(id)
        } catch (_: NeedsImageException) {
            _download.update { (it ?: Download()).run { copy(startWhenDone = startWhenDone + id) } }
            NativeBridge.fetchImage()
        }
    }

    suspend fun stop(id: String) = change { NativeBridge.stop(id) }

    suspend fun kill(id: String) = change { NativeBridge.kill(id) }

    /** Shuts a kernel down and removes it with its disk. That may take a while. */
    suspend fun delete(kernel: KernelInfo) {
        change { NativeBridge.delete(kernel.id) }
        displays.remove(kernel.id)
        sessions.remove(kernel.id)?.let {
            NativeBridge.unsubscribeConsole(it.kernelId)
            withContext(Dispatchers.Main) { it.close() }
        }
        releaseUnusedFolders(kernel.spec.shares)
    }

    fun stopAll() {
        for (kernel in kernels.value.filter { it.state.isActive }) {
            scope.launch {
                try {
                    stop(kernel.id)
                } catch (e: BridgeException) {
                    Log.w(TAG, "${kernel.name} did not stop", e) // it had stopped already
                }
            }
        }
    }

    fun cancelDownload() {
        scope.launch { NativeBridge.cancelFetch() }
    }

    private suspend fun <T> change(block: () -> T): T = withContext(Dispatchers.IO) {
        block().also { refresh() }
    }

    /** One at a time, so that an older list never replaces a newer one. */
    private suspend fun refresh() = refreshing.withLock {
        _kernels.value = NativeBridge.list()
        rememberRunning()
        checkStorage()
    }

    /** For the next start, in case Android ends the app. Nothing is written if nothing changed. */
    private fun rememberRunning() = preferences.edit {
        val running = kernels.value.filter { it.state == KernelState.Booting || it.state == KernelState.Running }
        putStringSet(RUNNING, running.map { it.id }.toSet())
        putInt(PROCESS, Process.myPid())
    }

    private suspend fun releaseUnusedFolders(shares: List<ShareSpec>) = withContext(Dispatchers.IO) {
        val used = kernels.value.flatMap { it.spec.shares }.map { it.host }
        shares.map { it.host }.filter { it !in used }.forEach(FolderAccess::release)
    }

    // --- NativeBridge.Listener, on Go's threads ---

    override fun onStateChanged() {
        refreshRequests.trySend(Unit)
    }

    override fun onConsoleData(kernelId: String, data: ByteArray) {
        sessions[kernelId]?.receive(data)
    }

    override fun onDisplayEvent(kernelId: String, event: NativeBridge.DisplayEvent, record: ByteArray?) {
        if (event == NativeBridge.DisplayEvent.Wanted) {
            _displayRequests.trySend(kernelId)
        } else {
            displays[kernelId]?.receive(event, record)
        }
    }

    override fun onRequest(kernelId: String, isLink: Boolean, text: String) {
        val kernel = kernels.value.find { it.id == kernelId } ?: return
        try {
            appContext.answerRequest(kernel, isLink, text)
        } catch (_: ActivityNotFoundException) {
            _errors.trySend("No app on this phone opens $text")
        }
    }

    override fun onTransferProgress(progress: Double) {
        _transfer.update { it?.copy(progress = progress.toFloat()) }
    }

    override fun onDownloadProgress(progress: Double, done: Boolean, cancelled: Boolean, error: String?) {
        if (!done) {
            _download.update { it?.copy(progress = progress.toFloat()) }
            return
        }
        val waiting = _download.getAndUpdate { it?.copy(startWhenDone = emptySet()) }?.startWhenDone.orEmpty()
        if (error != null) _errors.trySend(error)
        scope.launch {
            if (error == null && !cancelled) waiting.forEach { startWaiting(it) }
            // Not before the kernels run: see currentWork. One that came to wait meanwhile has a download of its own.
            _download.update { download -> download?.takeIf { it.startWhenDone.isNotEmpty() } }
        }
    }

    private suspend fun startWaiting(id: String) {
        if (kernels.value.none { it.id == id }) return // deleted meanwhile
        try {
            start(id)
        } catch (e: BridgeException) {
            _errors.trySend(e.message)
        }
    }
}

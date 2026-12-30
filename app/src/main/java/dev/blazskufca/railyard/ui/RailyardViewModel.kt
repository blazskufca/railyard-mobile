package dev.blazskufca.railyard.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.blazskufca.railyard.bridge.BridgeException
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelInfo
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.TransferCancelledException
import dev.blazskufca.railyard.service.EngineState
import dev.blazskufca.railyard.service.RailyardEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class DetailTab(val label: String) {
    Console("Console"), Display("Display"), Settings("Settings");

    companion object {
        /** BusyBox has no graphical programs, and no way to install some. */
        fun of(guest: GuestType) = entries.filter { it != Display || guest == GuestType.Debian }
    }
}

data class MainUiState(
    val engine: EngineState = EngineState.Starting,
    val kernels: List<KernelInfo> = emptyList(),
    val current: KernelInfo? = null,
)

class RailyardViewModel : ViewModel() {
    private val engine = RailyardEngine
    private val selectedId = MutableStateFlow<String?>(null)

    val uiState: StateFlow<MainUiState> =
        combine(engine.state, engine.kernels, selectedId) { state, kernels, id ->
            MainUiState(state, kernels, kernels.find { it.id == id } ?: kernels.firstOrNull())
        }.stateIn(viewModelScope, SharingStarted.Eagerly, MainUiState())

    val download = engine.download
    val transfer = engine.transfer
    val keepAwake = engine.keepAwake
    val lowStorage = engine.lowStorage
    val interruption = engine.interruption

    private val _tab = MutableStateFlow(DetailTab.Console)
    val tab: StateFlow<DetailTab> = _tab.asStateFlow()

    private val _fullscreen = MutableStateFlow(false)
    val fullscreen: StateFlow<Boolean> = _fullscreen.asStateFlow()

    private val runningActions = MutableStateFlow(0)
    val busy: StateFlow<Boolean> =
        runningActions.map { it > 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val notices = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = merge(notices.receiveAsFlow(), engine.errors)

    init {
        viewModelScope.launch {
            uiState.collect { if (it.current?.state?.isActive != true) _fullscreen.value = false }
        }
        viewModelScope.launch {
            engine.displayRequests.collect { if (it == uiState.value.current?.id) _tab.value = DetailTab.Display }
        }
    }

    fun select(id: String) {
        selectedId.value = id
    }

    fun setTab(tab: DetailTab) {
        _tab.value = tab
    }

    fun setFullscreen(fullscreen: Boolean) {
        _fullscreen.value = fullscreen
    }

    fun session(kernelId: String) = engine.session(kernelId)

    fun display(kernelId: String) = engine.display(kernelId)

    fun start(id: String) = act {
        engine.start(id)
        _tab.value = DetailTab.Console
    }

    fun stop(id: String) = act { engine.stop(id) }

    fun kill(id: String) = act { engine.kill(id) }

    fun clone(kernel: KernelInfo) = act {
        val copy = engine.clone(kernel)
        selectedId.value = copy.id
        notices.send("Cloned as ${copy.name}")
    }

    fun export(kernel: KernelInfo, to: Uri) = act(blocksOthers = false) {
        engine.export(kernel, to)
        notices.send("Exported ${kernel.name}")
    }

    fun import(from: Uri) = act(blocksOthers = false) {
        val kernel = engine.import(from)
        selectedId.value = kernel.id
        notices.send("Imported ${kernel.name}")
    }

    fun cancelTransfer() = engine.cancelTransfer()

    /** [onError] is only about the settings, which the user can correct. */
    fun create(spec: KernelSpec, onCreated: () -> Unit, onError: (String) -> Unit) = act {
        val kernel = try {
            engine.create(spec)
        } catch (e: BridgeException) {
            return@act onError(e.message)
        }
        selectedId.value = kernel.id
        _tab.value = DetailTab.Console
        onCreated()
        engine.start(kernel.id)
    }

    fun update(spec: KernelSpec, onError: (String) -> Unit) = act {
        try {
            engine.update(spec)
            notices.send("Settings saved")
        } catch (e: BridgeException) {
            onError(e.message)
        }
    }

    fun delete(kernel: KernelInfo) = act {
        val kernels = uiState.value.kernels
        val index = kernels.indexOfFirst { it.id == kernel.id }
        val next = (kernels.getOrNull(index + 1) ?: kernels.getOrNull(index - 1))?.id
        selectedId.value = next // before the kernel is gone, which would show the first one for a moment
        try {
            engine.delete(kernel)
        } catch (e: BridgeException) {
            selectedId.compareAndSet(next, kernel.id) // unless the user went on to another one
            throw e
        }
        notices.send("Deleted ${kernel.name}")
    }

    fun cancelDownload() = engine.cancelDownload()

    fun dismissInterruption() = engine.dismissInterruption()

    fun setKeepAwake(keepAwake: Boolean) = engine.setKeepAwake(keepAwake)

    /** @param blocksOthers whether the buttons wait for the end, which is not for what takes minutes */
    private fun act(blocksOthers: Boolean = true, action: suspend () -> Unit) {
        val count = if (blocksOthers) 1 else 0
        viewModelScope.launch {
            runningActions.update { it + count }
            try {
                action()
            } catch (_: TransferCancelledException) {
                // by the user, who needs no message about it
            } catch (e: BridgeException) {
                notices.send(e.message)
            } finally {
                runningActions.update { it - count }
            }
        }
    }
}

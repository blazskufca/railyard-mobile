package dev.blazskufca.railyard.bridge

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// What the Go engine sends and takes as JSON: see go/internal/vm/spec.go and manager.go.

@Serializable
enum class GuestType(val label: String) {
    @SerialName("busybox") BusyBox("BusyBox"),
    @SerialName("debian") Debian("Debian"),
}

@Serializable
enum class NetworkMode {
    @SerialName("host") Host,
    @SerialName("off") Off,
}

@Serializable
enum class KernelState(val label: String) {
    @SerialName("stopped") Stopped("Stopped"),
    @SerialName("booting") Booting("Booting"),
    @SerialName("running") Running("Running"),
    @SerialName("stopping") Stopping("Stopping"),
    @SerialName("failed") Failed("Failed"),

    /** For good, as its settings cannot be read. All that is left is to delete it. */
    @SerialName("broken") Broken("Damaged"),
    ;

    /** Whether a guest exists: its disk is in use. */
    val isActive: Boolean get() = this == Booting || this == Running || this == Stopping
}

/** A guest port that is published on this device's 127.0.0.1, or with [lan] for other devices too. */
@Immutable
@Serializable
data class PortSpec(val proto: String, val host: Int, val guest: Int, val lan: Boolean = false)

/** A folder of this device, as the URI of a document tree, that the guest mounts. */
@Immutable
@Serializable
data class ShareSpec(
    val host: String,
    val guest: String,
    val label: String = "",
    val writable: Boolean = false,
)

/** What the user chose for a kernel. */
@Immutable
@Serializable
data class KernelSpec(
    val id: String,
    val name: String,
    val guest: GuestType,
    @SerialName("memory_mib") val memoryMiB: Int,
    val cpus: Int,
    @SerialName("disk_gib") val diskGiB: Int,
    val network: NetworkMode = NetworkMode.Host,
    /** Whether the guest and this device reach each other's ports as localhost. */
    val localhost: Boolean = false,
    val ports: List<PortSpec> = emptyList(),
    val shares: List<ShareSpec> = emptyList(),
    /** Whose password Debian's console asks for, or empty for root without one. */
    val user: String = "",
    /** The kernel's own versions of the app's scripts, by name. */
    val scripts: Map<String, String> = emptyMap(),
    val created: String,
)

/** The settings with another text for a script. The app's own is left out, so that it goes on getting updates. */
fun KernelSpec.withScript(script: Script, text: String): KernelSpec =
    copy(scripts = if (text == script.text) scripts - script.name else scripts + (script.name to text))

/** How a guest uses its memory, in bytes. */
@Immutable
@Serializable
data class MemoryInfo(val total: Long, val available: Long) {
    val used: Long get() = (total - available).coerceAtLeast(0)
    val usedFraction: Float get() = if (total > 0) used.toFloat() / total else 0f
}

/** A kernel as it is now. */
@Immutable
@Serializable
data class KernelInfo(
    val spec: KernelSpec,
    val state: KernelState,
    /** Why it failed, or a note about how it stopped. */
    val reason: String = "",
    /** Known once a guest runs. */
    val memory: MemoryInfo? = null,
    @SerialName("disk_bytes") val diskBytes: Long = 0,
) {
    val id: String get() = spec.id
    val name: String get() = spec.name
}

/** One of the scripts that the app puts into a kernel at every start. */
@Immutable
@Serializable
data class Script(
    val name: String,
    /** Whether only Debian has it. */
    val debian: Boolean,
    /** What it does, and what stops working if it is broken. */
    val about: String,
    val text: String,
)

/** What the engine tells once, when it starts. */
@Immutable
@Serializable
data class EngineInfo(
    /** A new kernel's settings. */
    val defaults: Map<GuestType, KernelSpec>,
    /** How big the download of the Debian image is. */
    @SerialName("image_bytes") val imageBytes: Long,
    /** With less free storage than this, running kernels are shut down. */
    @SerialName("stop_space") val stopSpace: Long,
    val scripts: List<Script>,
)

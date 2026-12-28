package dev.blazskufca.railyard.bridge

import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < BINARY_UNITS.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.US, "%.1f %s", value, BINARY_UNITS[unit])
}

private val BINARY_UNITS = listOf("KiB", "MiB", "GiB", "TiB")

/** What [parsePorts] reads. */
fun formatPorts(ports: List<PortSpec>): String = ports.joinToString { port ->
    (if (port.lan) "lan:" else "") + "${port.host}:${port.guest}" + if (port.proto == "tcp") "" else "/${port.proto}"
}

/**
 * Reads ports as "8080:80, 5353:53/udp, lan:8022:22". A lone number is the same port on both sides.
 *
 * @throws IllegalArgumentException with a message for the user
 */
fun parsePorts(text: String): List<PortSpec> =
    text.split(',', ' ', '\n', '\t').filter { it.isNotEmpty() }.map { token ->
        val match = requireNotNull(PORT.matchEntire(token.lowercase(Locale.ROOT))) {
            "Port \"$token\" must look like 8080:80, 5353:53/udp or lan:8022:22"
        }
        val (lan, host, guest, proto) = match.destructured
        PortSpec(
            proto = proto.ifEmpty { "tcp" },
            host = parsePort(host, token),
            guest = parsePort(guest.ifEmpty { host }, token),
            lan = lan.isNotEmpty(),
        )
    }

private val PORT = Regex("""(lan:)?(\d+)(?::(\d+))?(?:/(tcp|udp))?""")

private fun parsePort(digits: String, token: String): Int =
    requireNotNull(digits.toIntOrNull()?.takeIf { it in 1..65535 }) {
        "Port \"$token\" must use port numbers 1–65535"
    }

/** A free path below /mnt that is named after the folder. */
fun suggestMountPoint(label: String, taken: Collection<String>): String {
    val name = label.substringAfterLast('/').substringAfterLast(':')
        .replace(Regex("[^A-Za-z0-9._-]"), "-")
        .trim('.', '-')
        .ifEmpty { "folder" }
    val candidates = sequenceOf("/mnt/$name") + generateSequence(2) { it + 1 }.map { "/mnt/$name-$it" }
    return candidates.first { it !in taken }
}

package dev.blazskufca.railyard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.NetworkMode
import dev.blazskufca.railyard.bridge.formatPorts
import dev.blazskufca.railyard.bridge.parsePorts
import dev.blazskufca.railyard.ui.theme.monospace

/** A kernel's settings while the user edits them. */
@Stable
class KernelFormState(private val original: KernelSpec) {
    var guest by mutableStateOf(original.guest)
    var name by mutableStateOf(original.name)
    var memory by mutableStateOf(original.memoryMiB.toString())
    var cpus by mutableStateOf(original.cpus.toString())
    var disk by mutableStateOf(original.diskGiB.toString())
    var network by mutableStateOf(original.network)
    var localhost by mutableStateOf(original.localhost)
    var ports by mutableStateOf(formatPorts(original.ports))
    var shares by mutableStateOf(original.shares)
    var user by mutableStateOf(original.user)

    /** What is wrong with the settings, for the user. */
    var error by mutableStateOf<String?>(null)

    /** Whether there is something to save, right or wrong. */
    val isChanged by derivedStateOf {
        try {
            toSpec() != original
        } catch (_: IllegalArgumentException) {
            true
        }
    }

    /** Hands over the new settings, or sets [error]. The engine checks them further. */
    fun submit(onValid: (KernelSpec) -> Unit) {
        error = null
        val spec = try {
            toSpec()
        } catch (e: IllegalArgumentException) {
            error = e.message
            return
        }
        onValid(spec)
    }

    private fun toSpec(): KernelSpec {
        require(name.isNotBlank()) { "Enter a name for the kernel." }
        return original.copy(
            guest = guest,
            name = name.trim(),
            memoryMiB = wholeNumber(memory),
            cpus = wholeNumber(cpus),
            diskGiB = wholeNumber(disk),
            network = network,
            localhost = localhost && network != NetworkMode.Off,
            ports = if (network == NetworkMode.Off) emptyList() else parsePorts(ports),
            shares = shares,
            user = user.trim(),
        )
    }

    private fun wholeNumber(text: String): Int =
        requireNotNull(text.toIntOrNull()) { "Memory, CPUs, and disk must be whole numbers." }
}

/** Stays in place below the form: what is wrong with it, and its buttons. */
@Composable
fun FormButtons(form: KernelFormState, modifier: Modifier = Modifier, buttons: @Composable RowScope.() -> Unit) {
    if (isCramped()) return
    Column(modifier) {
        HorizontalDivider()
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            form.error?.let { ErrorCard(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), content = buttons)
        }
    }
}

/** The settings that new and existing kernels have in common. */
@Composable
fun KernelFormFields(form: KernelFormState, enabled: Boolean) {
    LabeledSection("Resources") {
        // They fill a row by their weights, as many as it has room for: fewer if the text is large.
        val wanted = Modifier.widthIn(max = 84.dp * LocalDensity.current.fontScale)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NumberField("Memory", "MiB", form.memory, { form.memory = it }, enabled, wanted.weight(1.2f))
            NumberField("CPUs", "", form.cpus, { form.cpus = it }, enabled, wanted.weight(0.8f))
            NumberField("Disk", "GiB", form.disk, { form.disk = it }, enabled, wanted.weight(1f))
        }
    }
    LabeledSection("Network") {
        SwitchRow(
            title = "Internet & local network",
            checked = form.network == NetworkMode.Host,
            onCheckedChange = { form.network = if (it) NetworkMode.Host else NetworkMode.Off },
            enabled = enabled,
        )
        SwitchRow(
            title = "Share localhost with this phone",
            checked = form.localhost,
            onCheckedChange = { form.localhost = it },
            enabled = enabled && form.network != NetworkMode.Off,
            help = "Linux and the phone reach each other's ports as localhost. So every app on the phone can reach " +
                "Linux's private ports too, such as those of a database without a password.",
        )
        FormField(
            label = "Published ports",
            value = form.ports,
            onValueChange = { form.ports = it },
            enabled = enabled && form.network != NetworkMode.Off,
            placeholder = "8080:80, 5353:53/udp",
            help = "Optional. Only this phone reaches them. With lan: before it, as in lan:8022:22, a port is open to " +
                "every device on the Wi-Fi.",
        )
    }
    SharedFoldersSection(form.shares, enabled, onChange = { form.shares = it })
}

@Composable
fun NameField(form: KernelFormState, enabled: Boolean) {
    FormField(
        label = "Name",
        value = form.name,
        onValueChange = { form.name = it },
        enabled = enabled,
        placeholder = "dev-1",
        help = "Lowercase letters, digits, or dashes (also its hostname).",
    )
}

/** Only for Debian, as the other guest has no users. */
@Composable
fun UserField(form: KernelFormState, enabled: Boolean) {
    FormField(
        label = "Console user",
        value = form.user,
        onValueChange = { form.user = it },
        enabled = enabled,
        placeholder = "root",
        help = "Optional. The console asks for this user's password. Add the user in Linux first: " +
            "useradd -m -s /bin/bash NAME && passwd NAME",
    )
}

@Composable
private fun NumberField(
    label: String,
    unit: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier,
) {
    FormField(
        label = label,
        value = value,
        onValueChange = { onValueChange(it.filter(Char::isDigit)) },
        enabled = enabled,
        modifier = modifier,
        unit = unit,
        keyboardType = KeyboardType.Number,
    )
}

/** A field for something that Linux gets to see, which the keyboard must not correct. */
@Composable
fun FormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    unit: String = "",
    help: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label, maxLines = 1, softWrap = false) },
            placeholder = { Text(placeholder, fontFamily = FontFamily.Monospace) },
            suffix = { Text(unit) },
            textStyle = MaterialTheme.typography.bodyLarge.monospace(),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType),
            singleLine = true,
            enabled = enabled,
            shape = MaterialTheme.shapes.medium,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                // They are there to be read while the kernel runs.
                disabledTextColor = colors.onSurfaceVariant,
                disabledLabelColor = colors.onSurfaceVariant,
                disabledSuffixColor = colors.onSurfaceVariant,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (help.isNotEmpty()) HelpText(help, Modifier.padding(start = 16.dp, top = 4.dp))
    }
}

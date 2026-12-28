package dev.blazskufca.railyard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.NetworkMode
import dev.blazskufca.railyard.bridge.formatPorts
import dev.blazskufca.railyard.bridge.parsePorts

/** A kernel's settings while the user edits them. */
@Stable
class KernelFormState(private val original: KernelSpec) {
    var guest by mutableStateOf(original.guest)
    var name by mutableStateOf(original.name)
    var memory by mutableStateOf(original.memoryMiB.toString())
    var cpus by mutableStateOf(original.cpus.toString())
    var disk by mutableStateOf(original.diskGiB.toString())
    var network by mutableStateOf(original.network)
    var ports by mutableStateOf(formatPorts(original.ports))
    var shares by mutableStateOf(original.shares)
    var user by mutableStateOf(original.user)

    /** What is wrong with the settings, for the user. */
    var error by mutableStateOf<String?>(null)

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
            ports = if (network == NetworkMode.Off) emptyList() else parsePorts(ports),
            shares = shares,
            user = user.trim(),
        )
    }

    private fun wholeNumber(text: String): Int =
        requireNotNull(text.toIntOrNull()) { "Memory, CPUs, and disk must be whole numbers." }
}

/** The settings that new and existing kernels have in common. */
@Composable
fun KernelFormFields(form: KernelFormState, enabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Memory (MiB)", form.memory, { form.memory = it }, enabled, Modifier.weight(1f))
        NumberField("CPUs", form.cpus, { form.cpus = it }, enabled, Modifier.weight(0.7f))
        NumberField("Disk (GiB)", form.disk, { form.disk = it }, enabled, Modifier.weight(0.9f))
    }
    LabeledSection("Network") {
        ChoiceRow(NetworkMode.entries, form.network, { it.label }, { form.network = it }, enabled)
    }
    OutlinedTextField(
        value = form.ports,
        onValueChange = { form.ports = it },
        label = { Text("Published ports") },
        placeholder = { Text("8080:80, 5353:53/udp") },
        supportingText = { Text("Optional. Bound on 127.0.0.1 on this device.") },
        singleLine = true,
        enabled = enabled && form.network != NetworkMode.Off,
        modifier = Modifier.fillMaxWidth(),
    )
    SharedFoldersSection(form.shares, enabled, onChange = { form.shares = it })
}

@Composable
fun NameField(form: KernelFormState, enabled: Boolean) {
    OutlinedTextField(
        value = form.name,
        onValueChange = { form.name = it },
        label = { Text("Name") },
        placeholder = { Text("dev-1") },
        supportingText = { Text("Lowercase letters, digits, or dashes (also its hostname).") },
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Only for Debian, as the other guest has no users. */
@Composable
fun UserField(form: KernelFormState, enabled: Boolean) {
    OutlinedTextField(
        value = form.user,
        onValueChange = { form.user = it },
        label = { Text("Console user") },
        placeholder = { Text("root") },
        supportingText = {
            Text(
                "Optional. The console asks for this user's password. Add the user in Linux first: " +
                    "useradd -m -s /bin/bash NAME && passwd NAME",
            )
        },
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.filter(Char::isDigit)) },
        label = { Text(label, maxLines = 1) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        enabled = enabled,
        modifier = modifier,
    )
}

@Composable
fun <T> ChoiceRow(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    enabled: Boolean,
) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) {
                Text(label(option), maxLines = 1)
            }
        }
    }
}

@Composable
fun LabeledSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
fun MessageCard(
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
    }
}

@Composable
fun ErrorCard(text: String) = MessageCard(text, MaterialTheme.colorScheme.errorContainer)

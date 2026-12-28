package dev.blazskufca.railyard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.bridge.EngineInfo
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.formatBytes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateKernelSheet(
    engine: EngineInfo,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (spec: KernelSpec, onError: (String) -> Unit) -> Unit,
) {
    val form = remember { KernelFormState(engine.defaults.getValue(GuestType.BusyBox)) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background, // which its cards stand out from
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            Text(
                text = "New Linux kernel",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(start = 4.dp),
            )
            LabeledSection("General") { NameField(form, enabled = !busy) }
            LabeledSection("Guest OS") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .height(IntrinsicSize.Max)
                        .selectableGroup(),
                ) {
                    GuestType.entries.forEach { guest ->
                        GuestCard(
                            name = guest.label,
                            description = when (guest) {
                                GuestType.BusyBox -> "A small shell. Starts immediately."
                                GuestType.Debian ->
                                    "With apt. The first start downloads ${formatBytes(engine.imageBytes)}."
                            },
                            isSelected = guest == form.guest,
                            onClick = {
                                form.guest = guest
                                form.memory = engine.defaults.getValue(guest).memoryMiB.toString()
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
            KernelFormFields(form, enabled = !busy)
        }
        FormButtons(form) {
            OutlinedButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
            Button(
                onClick = { form.submit { spec -> onCreate(spec) { form.error = it } } },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                Text("Create & start")
            }
        }
    }
}

@Composable
private fun GuestCard(
    name: String,
    description: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = isSelected,
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) colors.primaryContainer else colors.surfaceContainerHighest,
        border = if (isSelected) BorderStroke(2.dp, colors.primary) else null,
        modifier = modifier.semantics { role = Role.RadioButton },
    ) {
        Column(Modifier.padding(12.dp), Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
    }
}

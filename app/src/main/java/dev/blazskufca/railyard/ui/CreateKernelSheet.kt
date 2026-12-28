package dev.blazskufca.railyard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            Text("New Linux kernel", style = MaterialTheme.typography.headlineSmall)
            NameField(form, enabled = !busy)
            LabeledSection("Guest OS") {
                ChoiceRow(
                    options = GuestType.entries,
                    selected = form.guest,
                    label = { it.label },
                    onSelect = {
                        form.guest = it
                        form.memory = engine.defaults.getValue(it).memoryMiB.toString()
                    },
                    enabled = !busy,
                )
                Text(
                    text = when (form.guest) {
                        GuestType.BusyBox -> "BusyBox shell — lightweight and starts immediately."
                        GuestType.Debian ->
                            "Debian with apt (first start downloads ${formatBytes(engine.imageBytes)})."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            KernelFormFields(form, enabled = !busy)
            form.error?.let { ErrorCard(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text("Cancel")
                }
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
}

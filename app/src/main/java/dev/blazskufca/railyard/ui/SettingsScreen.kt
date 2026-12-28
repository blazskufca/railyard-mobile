package dev.blazskufca.railyard.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.formatBytes

@Composable
fun SettingsScreen(
    spec: KernelSpec,
    isActive: Boolean,
    diskBytes: Long,
    busy: Boolean,
    canExport: Boolean,
    onSave: (spec: KernelSpec, onError: (String) -> Unit) -> Unit,
    onClone: () -> Unit,
    onExport: (to: Uri) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val form = remember(spec) { KernelFormState(spec) }
    val editable = !isActive && !busy
    // With this type Android leaves the name as it is.
    val exportPicker = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { file ->
        file?.let(onExport)
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(16.dp),
    ) {
        if (isActive) MessageCard("Stop the kernel to change its settings or shared folders.")
        NameField(form, editable)
        if (spec.guest == GuestType.Debian) UserField(form, editable)
        KernelFormFields(form, editable)
        form.error?.let { ErrorCard(it) }
        Button(
            onClick = { form.submit { new -> onSave(new) { form.error = it } } },
            enabled = editable,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Save changes")
        }

        HorizontalDivider()
        LabeledSection("Kernel management") {
            Text(
                text = "Guest: ${spec.guest.label}  ·  Disk used: ${formatBytes(diskBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onClone, enabled = editable, modifier = Modifier.weight(1f)) {
                    Text("Clone")
                }
                OutlinedButton(
                    onClick = { exportPicker.launch("${spec.name}.tar.zst") },
                    enabled = editable && canExport,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Export")
                }
                OutlinedButton(
                    onClick = onDelete,
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Delete")
                }
            }
            Text(
                text = "An export is one file with the settings and the disk, to keep or to import on another " +
                    "device. Published ports and shared folders are not in it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

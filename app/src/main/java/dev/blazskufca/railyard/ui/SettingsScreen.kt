package dev.blazskufca.railyard.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelInfo
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.bridge.formatBytes

@Composable
fun SettingsScreen(
    kernel: KernelInfo,
    busy: Boolean,
    canExport: Boolean,
    onSave: (spec: KernelSpec, onError: (String) -> Unit) -> Unit,
    onScripts: () -> Unit,
    onClone: () -> Unit,
    onExport: (to: Uri) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = kernel.spec
    val form = remember(spec) { KernelFormState(spec) }
    val isBroken = kernel.state == KernelState.Broken
    val canEdit = !kernel.state.isActive && !isBroken
    val enabled = canEdit && !busy
    // With this type Android leaves the name as it is.
    val exportPicker = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { file ->
        file?.let(onExport)
    }

    Column(modifier.fillMaxSize().imePadding()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
        ) {
            if (kernel.state.isActive) {
                MessageCard("Stop the kernel to change its settings or shared folders.", R.drawable.ic_lock)
            }
            if (isBroken) {
                ErrorCard("The settings of this kernel are damaged, so all you can do is delete it with its disk.")
            } else {
                LabeledSection("General") {
                    NameField(form, enabled)
                    if (spec.guest == GuestType.Debian) UserField(form, enabled)
                }
                KernelFormFields(form, enabled)
            }
            LabeledSection("Kernel management") {
                if (!isBroken) {
                    ActionRow(
                        icon = R.drawable.ic_terminal,
                        title = "Scripts",
                        help = "What the app itself runs in Linux, to read and to change.",
                        onClick = onScripts,
                        enabled = !busy && !form.isChanged, // a saved script would replace the form
                    )
                    ActionRow(
                        icon = R.drawable.ic_content_copy,
                        title = "Clone",
                        help = "A copy of the disk and the settings, without the published ports.",
                        onClick = onClone,
                        enabled = enabled,
                    )
                    ActionRow(
                        icon = R.drawable.ic_upload,
                        title = "Export",
                        help = "One file with the settings and the disk, to keep or to import on another device. " +
                            "Published ports, a shared localhost and shared folders are not in it.",
                        onClick = { exportPicker.launch("${spec.name}.tar.zst") },
                        enabled = enabled && canExport,
                    )
                }
                ActionRow(
                    icon = R.drawable.ic_delete,
                    title = "Delete",
                    help = "Its disk uses ${formatBytes(kernel.diskBytes)}.",
                    onClick = onDelete,
                    enabled = !busy,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        AnimatedVisibility(canEdit && form.isChanged) {
            FormButtons(form, Modifier.navigationBarsPadding()) {
                Button(
                    onClick = { form.submit { new -> onSave(new) { form.error = it } } },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save changes")
                }
            }
        }
    }
}

@Composable
private fun ActionRow(
    icon: Int,
    title: String,
    help: String,
    onClick: () -> Unit,
    enabled: Boolean,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(vertical = 4.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = color)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
            HelpText(help)
        }
    }
}

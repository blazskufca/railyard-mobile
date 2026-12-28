package dev.blazskufca.railyard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.GuestType
import dev.blazskufca.railyard.bridge.KernelInfo
import dev.blazskufca.railyard.bridge.KernelSpec
import dev.blazskufca.railyard.bridge.Script
import dev.blazskufca.railyard.bridge.withScript
import dev.blazskufca.railyard.ui.theme.monospace

/** The scripts that the app puts into a kernel, over the whole window. The one that is open is in an editor. */
@Composable
fun ScriptsScreen(
    kernel: KernelInfo,
    scripts: List<Script>,
    busy: Boolean,
    onSave: (spec: KernelSpec, onError: (String) -> Unit) -> Unit,
    onClose: () -> Unit,
) {
    var openName by rememberSaveable { mutableStateOf<String?>(null) }
    val open = scripts.find { it.name == openName }
    if (open != null) {
        ScriptEditor(kernel, open, busy, onSave, onClose = { openName = null })
        return
    }

    BackHandler(onBack = onClose)
    Scaffold(
        topBar = { ScriptsBar("Scripts of ${kernel.name}", onClose) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        LazyColumn(contentPadding = padding) {
            if (kernel.state.isActive) {
                item { MessageCard("Stop the kernel to change its scripts.", R.drawable.ic_lock, Modifier.padding(16.dp)) }
            }
            items(scripts.filter { !it.debian || kernel.spec.guest == GuestType.Debian }) { script ->
                ListItem(
                    onClick = { openName = script.name },
                    supportingContent = { Text(script.about, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        if (script.name in kernel.spec.scripts) {
                            Text("Changed", color = MaterialTheme.colorScheme.primary)
                        }
                    },
                ) {
                    Text(script.name, style = MaterialTheme.typography.bodyLarge.monospace())
                }
            }
        }
    }
}

@Composable
private fun ScriptEditor(
    kernel: KernelInfo,
    script: Script,
    busy: Boolean,
    onSave: (spec: KernelSpec, onError: (String) -> Unit) -> Unit,
    onClose: () -> Unit,
) {
    val saved = kernel.spec.scripts[script.name] ?: script.text
    var text by rememberSaveable { mutableStateOf(saved) }
    var error by remember(saved) { mutableStateOf<String?>(null) }
    var isAsking by rememberSaveable { mutableStateOf(false) }
    val canEdit = !kernel.state.isActive
    val onBack = { if (text == saved) onClose() else isAsking = true }

    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            if (!isCramped()) {
                ScriptsBar(script.name, onBack) {
                    TextButton({ text = script.text }, enabled = canEdit && text != script.text) { Text("Reset") }
                    TextButton(
                        onClick = { onSave(kernel.spec.withScript(script, text)) { error = it } },
                        enabled = canEdit && !busy && text != saved,
                    ) {
                        Text("Save")
                    }
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            if (!isCramped()) {
                val card = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                MessageCard(
                    "${script.about} Reset repairs it, as the scripts are not on the kernel's disk.",
                    R.drawable.ic_warning,
                    card,
                )
                error?.let { ErrorCard(it, card) }
            }
            ShellEditor(text, onTextChange = { text = it }, canEdit, Modifier.weight(1f).fillMaxWidth())
        }
    }
    if (isAsking) {
        ConfirmDialog(
            title = "Discard your changes?",
            text = "${script.name} has changes that are not saved.",
            confirmLabel = "Discard",
            dismissLabel = "Keep editing",
            onDismiss = { isAsking = false },
            onConfirm = onClose,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScriptsBar(title: String, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), contentDescription = "Close") }
        },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.monospace(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        actions = actions,
    )
}

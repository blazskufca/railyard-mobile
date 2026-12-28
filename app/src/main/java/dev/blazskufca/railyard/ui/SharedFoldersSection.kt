package dev.blazskufca.railyard.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.FolderAccess
import dev.blazskufca.railyard.bridge.ShareSpec
import dev.blazskufca.railyard.bridge.suggestMountPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_SHARES = 16

/** The folders that the guest mounts. The user picks each one, and the app gets no others. */
@Composable
fun SharedFoldersSection(shares: List<ShareSpec>, enabled: Boolean, onChange: (List<ShareSpec>) -> Unit) {
    val scope = rememberCoroutineScope()

    // The folders that Android lets the app read, and whether it may write there. Null until known.
    var grants by remember { mutableStateOf<Map<String, Boolean>?>(null) }
    LifecycleResumeEffect(Unit) {
        // The user may have been to the system's settings and taken one back.
        scope.launch { grants = withContext(Dispatchers.IO) { FolderAccess.grants() } }
        onPauseOrDispose {}
    }

    /** The share that gets another folder, or null to add one. */
    var replacedIndex by rememberSaveable { mutableStateOf<Int?>(null) }

    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { tree: Uri? ->
        if (tree == null) return@rememberLauncherForActivityResult
        val replaced = replacedIndex?.let(shares::getOrNull)
        scope.launch {
            val host = tree.toString()
            val label = withContext(Dispatchers.IO) {
                FolderAccess.keep(tree)
                grants = FolderAccess.grants()
                FolderAccess.label(tree)
            }
            val writable = grants?.get(host) == true
            onChange(
                if (replaced != null) {
                    val new = replaced.copy(host = host, label = label, writable = replaced.writable && writable)
                    shares.map { if (it === replaced) new else it }
                } else {
                    val mountPoint = suggestMountPoint(label, taken = shares.map { it.guest })
                    shares + ShareSpec(host, mountPoint, label, writable)
                },
            )
        }
    }

    LabeledSection("Shared folders") {
        Text(
            text = "Pick individual folders to mount in Linux. Android only grants Railyard access to the folders you choose.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        shares.forEachIndexed { index, share ->
            ShareCard(
                share = share,
                isGranted = grants?.containsKey(share.host) ?: true,
                canWrite = grants?.get(share.host) ?: share.writable,
                enabled = enabled,
                onChange = { new -> onChange(shares.mapIndexed { i, old -> if (i == index) new else old }) },
                onRemove = { onChange(shares.filterIndexed { i, _ -> i != index }) },
                onGrantAgain = {
                    replacedIndex = index
                    picker.launch(null)
                },
            )
        }
        OutlinedButton(
            onClick = {
                replacedIndex = null
                picker.launch(null)
            },
            enabled = enabled && shares.size < MAX_SHARES,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(painterResource(R.drawable.ic_create_new_folder), contentDescription = null, Modifier.size(18.dp))
            Text("Pick folder to share…", Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ShareCard(
    share: ShareSpec,
    isGranted: Boolean,
    canWrite: Boolean,
    enabled: Boolean,
    onChange: (ShareSpec) -> Unit,
    onRemove: () -> Unit,
    onGrantAgain: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painterResource(if (isGranted) R.drawable.ic_folder else R.drawable.ic_warning),
                    contentDescription = null,
                    tint = if (isGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = share.label.ifBlank { share.host },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!isGranted) {
                        Text(
                            text = "Folder permission revoked",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!isGranted && enabled) {
                    OutlinedButton(onClick = onGrantAgain) { Text("Re-grant") }
                }
                IconButton(onClick = onRemove, enabled = enabled) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = "Remove folder")
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(end = 8.dp),
            ) {
                OutlinedTextField(
                    value = share.guest,
                    onValueChange = { onChange(share.copy(guest = it)) },
                    label = { Text("Mount point") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                )
                val isWritable = share.writable && canWrite
                FilterChip(
                    selected = isWritable,
                    onClick = { onChange(share.copy(writable = !share.writable)) },
                    enabled = enabled && canWrite,
                    label = { Text(if (isWritable) "RW" else "RO") },
                    leadingIcon = {
                        Icon(
                            painterResource(if (isWritable) R.drawable.ic_lock_open else R.drawable.ic_lock),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }
    }
}

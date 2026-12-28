package dev.blazskufca.railyard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.EngineInfo
import dev.blazskufca.railyard.bridge.KernelInfo
import dev.blazskufca.railyard.bridge.KernelState
import dev.blazskufca.railyard.bridge.MemoryInfo
import dev.blazskufca.railyard.bridge.formatBytes
import dev.blazskufca.railyard.service.EngineState
import dev.blazskufca.railyard.ui.theme.StateColors
import dev.blazskufca.railyard.ui.theme.TerminalColors
import kotlinx.coroutines.launch

@Composable
fun MainScreen(viewModel: RailyardViewModel, onFullscreenChange: (Boolean) -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isFullscreen by viewModel.fullscreen.collectAsStateWithLifecycle()
    LaunchedEffect(isFullscreen) { onFullscreenChange(isFullscreen) }

    Surface(Modifier.fillMaxSize()) {
        when (val engine = uiState.engine) {
            EngineState.Starting -> {} // for a moment
            is EngineState.Failed -> CenteredMessage("Railyard cannot start", engine.message)
            is EngineState.Ready ->
                KernelsScreen(engine.info, uiState.kernels, uiState.current, isFullscreen, viewModel)
        }
    }
}

@Composable
private fun KernelsScreen(
    engine: EngineInfo,
    kernels: List<KernelInfo>,
    current: KernelInfo?,
    isFullscreen: Boolean,
    viewModel: RailyardViewModel,
) {
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val transfer by viewModel.transfer.collectAsStateWithLifecycle()
    val keepAwake by viewModel.keepAwake.collectAsStateWithLifecycle()
    val lowStorage by viewModel.lowStorage.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var isCreating by rememberSaveable { mutableStateOf(false) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val canStart = download == null && !busy && current?.state != KernelState.Broken
    val importPicker = rememberLauncherForActivityResult(OpenDocument()) { file -> file?.let(viewModel::import) }
    val onImport = { importPicker.launch(arrayOf("*/*")) } // Android knows no type for these files

    BackHandler(isFullscreen) { viewModel.setFullscreen(false) }
    // Messages wait while the app is in the background, where nobody would see them.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.messages.collect { snackbars.showSnackbar(it) }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !isFullscreen,
        drawerContent = {
            KernelDrawer(
                drawerState = drawerState,
                kernels = kernels,
                currentId = current?.id,
                onSelect = {
                    viewModel.select(it)
                    scope.launch { drawerState.close() }
                },
                onCreate = {
                    isCreating = true
                    scope.launch { drawerState.close() }
                },
                canImport = transfer == null,
                onImport = {
                    onImport()
                    scope.launch { drawerState.close() }
                },
                keepAwake = keepAwake,
                onKeepAwakeChange = viewModel::setKeepAwake,
            )
        },
    ) {
        Scaffold(
            topBar = {
                if (!isFullscreen) {
                    KernelTopBar(
                        kernel = current,
                        canStart = canStart,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onStart = viewModel::start,
                        onStop = viewModel::stop,
                        onKill = viewModel::kill,
                        onCreate = { isCreating = true },
                    )
                }
            },
            snackbarHost = {
                SnackbarHost(
                    snackbars,
                    Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
                )
            },
            containerColor = if (isFullscreen) TerminalColors.Background else MaterialTheme.colorScheme.background,
            // What is at the bottom goes behind the navigation bar, and minds it by itself.
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (!isFullscreen) {
                    NotificationBanner()
                    lowStorage?.let { StorageBanner(free = it, stopSpace = engine.stopSpace) }
                }
                download?.let {
                    val title = "Downloading Debian (${formatBytes(engine.imageBytes)})"
                    ProgressCard(title, it.progress, viewModel::cancelDownload)
                }
                transfer?.let { ProgressCard(it.title, it.progress, viewModel::cancelTransfer) }
                if (current == null) {
                    CenteredMessage(
                        title = "No Linux kernels yet",
                        text = "Create a BusyBox or Debian kernel to run Linux right inside this app.",
                        icon = R.drawable.ic_terminal,
                    ) {
                        Button(onClick = { isCreating = true }) {
                            Icon(painterResource(R.drawable.ic_add), contentDescription = null, Modifier.size(18.dp))
                            Text("New kernel", Modifier.padding(start = 8.dp))
                        }
                        TextButton(onImport, enabled = transfer == null) { Text("Import an exported kernel") }
                    }
                } else {
                    if (!isFullscreen) KernelStatus(current)
                    KernelTabs(
                        kernel = current,
                        busy = busy,
                        canStart = canStart,
                        canExport = transfer == null,
                        isFullscreen = isFullscreen,
                        viewModel = viewModel,
                        onDelete = { deletingId = current.id },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    if (isCreating) {
        CreateKernelSheet(
            engine = engine,
            busy = busy,
            onDismiss = { isCreating = false },
            onCreate = { spec, onError ->
                viewModel.create(spec, onCreated = { isCreating = false }, onError = onError)
            },
        )
    }
    kernels.find { it.id == deletingId }?.let { kernel ->
        DeleteDialog(
            kernel = kernel,
            onDismiss = { deletingId = null },
            onConfirm = {
                deletingId = null
                viewModel.delete(kernel)
            },
        )
    }
}

@Composable
private fun KernelDrawer(
    drawerState: DrawerState,
    kernels: List<KernelInfo>,
    currentId: String?,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    canImport: Boolean,
    onImport: () -> Unit,
    keepAwake: Boolean,
    onKeepAwakeChange: (Boolean) -> Unit,
) {
    ModalDrawerSheet(drawerState) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Text("Kernels", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onImport, enabled = canImport) { Text("Import") }
            FilledTonalButton(onClick = onCreate) {
                Icon(painterResource(R.drawable.ic_add), contentDescription = null, Modifier.size(18.dp))
                Text("New", Modifier.padding(start = 4.dp))
            }
        }
        HorizontalDivider()
        if (kernels.isEmpty()) {
            Text(
                text = "No kernels yet. Create one to boot Linux.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }
        LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp)) {
            items(kernels, key = { it.id }) { kernel ->
                NavigationDrawerItem(
                    label = { NameAndState(kernel) },
                    icon = { StateDot(kernel.state) },
                    selected = kernel.id == currentId,
                    onClick = { onSelect(kernel.id) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                )
            }
        }
        HorizontalDivider()
        KeepAwakeSwitch(keepAwake, onKeepAwakeChange)
    }
}

@Composable
private fun KeepAwakeSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Run while the screen is off", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Otherwise kernels pause when the phone sleeps. Uses more battery.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KernelTopBar(
    kernel: KernelInfo?,
    canStart: Boolean,
    onOpenDrawer: () -> Unit,
    onStart: (String) -> Unit,
    onStop: (String) -> Unit,
    onKill: (String) -> Unit,
    onCreate: () -> Unit,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onOpenDrawer) { Icon(painterResource(R.drawable.ic_menu), contentDescription = "Kernels") }
        },
        title = {
            if (kernel == null) {
                Text("Railyard")
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StateDot(kernel.state)
                    NameAndState(kernel)
                }
            }
        },
        actions = {
            if (kernel != null && kernel.state.isActive) {
                IconButton({ onStop(kernel.id) }, enabled = kernel.state != KernelState.Stopping) {
                    Icon(painterResource(R.drawable.ic_stop), contentDescription = "Stop kernel")
                }
                key(kernel.id) { KillButton(kernel.name, onKill = { onKill(kernel.id) }) }
            } else if (kernel != null) {
                IconButton({ onStart(kernel.id) }, enabled = canStart) {
                    Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = "Start kernel")
                }
            }
            IconButton(onCreate) { Icon(painterResource(R.drawable.ic_add), contentDescription = "New kernel") }
        },
    )
}

/** Asks first. The question goes away with the button, if the kernel stops meanwhile. */
@Composable
private fun KillButton(kernelName: String, onKill: () -> Unit) {
    var isAsking by rememberSaveable { mutableStateOf(false) }
    IconButton({ isAsking = true }) {
        Icon(
            painterResource(R.drawable.ic_power_settings_new),
            contentDescription = "Force kill kernel",
            tint = MaterialTheme.colorScheme.error,
        )
    }
    if (isAsking) {
        ConfirmDialog(
            title = "Force kill $kernelName?",
            text = "This is like pulling the plug: whatever Linux has not saved to its disk yet is lost. " +
                "The Stop button shuts it down cleanly.",
            confirmLabel = "Force kill",
            dismissLabel = "Cancel",
            onDismiss = { isAsking = false },
            onConfirm = {
                isAsking = false
                onKill()
            },
        )
    }
}

@Composable
private fun NameAndState(kernel: KernelInfo) {
    Column {
        Text(
            text = kernel.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (kernel.state == KernelState.Broken) {
                kernel.state.label // its guest is not known
            } else {
                "${kernel.spec.guest.label}  ·  ${kernel.state.label}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = LocalContentColor.current.copy(alpha = 0.8f),
            maxLines = 1,
        )
    }
}

@Composable
private fun StateDot(state: KernelState) {
    val color = when (state) {
        KernelState.Running -> StateColors.Good
        KernelState.Booting, KernelState.Stopping -> StateColors.Busy
        KernelState.Failed, KernelState.Broken -> StateColors.Bad
        KernelState.Stopped -> LocalContentColor.current.copy(alpha = 0.5f)
    }
    Box(Modifier.size(10.dp).background(color, CircleShape))
}

/** Asks for the notification that Android 13 and newer hide without a permission. */
@Composable
private fun NotificationBanner() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val permission = Manifest.permission.POST_NOTIFICATIONS
    val context = LocalContext.current
    var isNeeded by rememberSaveable {
        mutableStateOf(context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
    }
    // Whatever the answer is: Android does not let an app ask over and over.
    val request = rememberLauncherForActivityResult(RequestPermission()) { isNeeded = false }
    if (!isNeeded) return

    Card(
        colors = CardDefaults.cardColors(MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
            Icon(painterResource(R.drawable.ic_notifications), contentDescription = null, Modifier.size(20.dp))
            Text(
                text = "Allow notifications so running kernels show status in the background.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            TextButton(
                onClick = { request.launch(permission) },
                colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
            ) {
                Text("Allow")
            }
            IconButton(onClick = { isNeeded = false }) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = "Dismiss", Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun StorageBanner(free: Long, stopSpace: Long) {
    Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        ErrorCard(
            "This phone has only ${formatBytes(free)} of free storage. Below ${formatBytes(stopSpace)}, " +
                "running kernels are shut down to protect their disks.",
        )
    }
}

@Composable
private fun ProgressCard(title: String, progress: Float, onCancel: () -> Unit) {
    Card(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onCancel) { Text("Cancel") }
            }
            ProgressBar(progress, Modifier.fillMaxWidth())
        }
    }
}

/** Why the kernel stopped, or how much of its memory it uses. */
@Composable
private fun KernelStatus(kernel: KernelInfo) {
    if (kernel.reason.isNotEmpty()) {
        Text(
            text = kernel.reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    // From the start and not only once it is known, so that the console keeps its size.
    if (kernel.state.isActive) MemoryBar(kernel.memory)
}

@Composable
private fun MemoryBar(memory: MemoryInfo?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        ProgressBar(memory?.usedFraction ?: 0f, Modifier.weight(1f))
        Text(
            text = if (memory == null) "Memory" else "${formatBytes(memory.used)} / ${formatBytes(memory.total)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProgressBar(progress: Float, modifier: Modifier) {
    LinearProgressIndicator(
        progress = { progress },
        trackColor = MaterialTheme.colorScheme.outlineVariant,
        gapSize = 0.dp,
        drawStopIndicator = {},
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KernelTabs(
    kernel: KernelInfo,
    busy: Boolean,
    canStart: Boolean,
    canExport: Boolean,
    isFullscreen: Boolean,
    viewModel: RailyardViewModel,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected by viewModel.tab.collectAsStateWithLifecycle()
    val tabs = remember(kernel.spec.guest) { DetailTab.of(kernel.spec.guest) }
    val tab = if (selected in tabs) selected else DetailTab.Console
    if (!isFullscreen) {
        PrimaryTabRow(selectedTabIndex = tabs.indexOf(tab)) {
            tabs.forEach {
                Tab(selected = it == tab, onClick = { viewModel.setTab(it) }, text = { Text(it.label) })
            }
        }
    }

    // All pages stay composed: to build a terminal anew takes several frames. Swipes are the
    // terminal's, so only the tabs turn the page.
    val pager = rememberPagerState(initialPage = tabs.indexOf(tab)) { tabs.size }
    LaunchedEffect(tab, tabs) { pager.animateScrollToPage(tabs.indexOf(tab)) }
    HorizontalPager(
        state = pager,
        modifier = modifier,
        beyondViewportPageCount = tabs.size,
        userScrollEnabled = false,
        key = { tabs[it] },
    ) { page ->
        val id = kernel.id
        when (tabs[page]) {
            DetailTab.Console -> key(id) {
                ConsoleScreen(
                    session = remember { viewModel.session(id) },
                    state = kernel.state,
                    isVisible = tab == DetailTab.Console,
                    isFullscreen = isFullscreen,
                    canStart = canStart,
                    onToggleFullscreen = { viewModel.setFullscreen(!isFullscreen) },
                    onStart = { viewModel.start(id) },
                )
            }
            DetailTab.Display -> key(id) {
                DisplayScreen(
                    session = remember { viewModel.display(id) },
                    isRunning = kernel.state == KernelState.Running,
                    isVisible = tab == DetailTab.Display,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = { viewModel.setFullscreen(!isFullscreen) },
                )
            }
            DetailTab.Settings -> SettingsScreen(
                kernel = kernel,
                busy = busy,
                canExport = canExport,
                onSave = viewModel::update,
                onClone = { viewModel.clone(kernel) },
                onExport = { viewModel.export(kernel, it) },
                onDelete = onDelete,
            )
        }
    }
}

@Composable
private fun DeleteDialog(kernel: KernelInfo, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    ConfirmDialog(
        title = "Delete ${kernel.name}?",
        text = listOfNotNull(
            "Its disk (${formatBytes(kernel.diskBytes)}) will be permanently deleted.",
            "The kernel will be shut down first.".takeIf { kernel.state.isActive },
            "Your shared Android folders will not be modified.".takeIf { kernel.spec.shares.isNotEmpty() },
        ).joinToString(" "),
        confirmLabel = "Delete",
        dismissLabel = "Keep",
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

/** Asks about something that cannot be undone. */
@Composable
private fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    dismissLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        dismissButton = { OutlinedButton(onDismiss) { Text(dismissLabel) } },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(confirmLabel)
            }
        },
    )
}

@Composable
private fun CenteredMessage(title: String, text: String, icon: Int? = null, action: @Composable () -> Unit = {}) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        modifier = Modifier.fillMaxSize().padding(32.dp),
    ) {
        if (icon != null) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp),
            )
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action()
    }
}

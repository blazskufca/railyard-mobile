package dev.blazskufca.railyard.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import dev.blazskufca.railyard.bridge.formatBytes
import dev.blazskufca.railyard.service.EngineState
import dev.blazskufca.railyard.ui.theme.ConsoleTheme
import dev.blazskufca.railyard.ui.theme.TerminalColors
import dev.blazskufca.railyard.ui.theme.monospace
import kotlinx.coroutines.launch

@Composable
fun MainScreen(viewModel: RailyardViewModel, onHideBars: (Boolean) -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isFullscreen by viewModel.fullscreen.collectAsStateWithLifecycle()
    val hidesBars = isFullscreen || isCramped()
    LaunchedEffect(hidesBars) { onHideBars(hidesBars) }

    Surface(Modifier.fillMaxSize()) {
        when (val engine = uiState.engine) {
            EngineState.Starting -> {} // for a moment
            is EngineState.Failed -> CenteredMessage("Railyard cannot start", engine.message)
            is EngineState.Ready ->
                KernelsScreen(engine.info, uiState.kernels, uiState.current, isFullscreen, hidesBars, viewModel)
        }
    }
}

@Composable
private fun KernelsScreen(
    engine: EngineInfo,
    kernels: List<KernelInfo>,
    current: KernelInfo?,
    isFullscreen: Boolean,
    hidesBars: Boolean,
    viewModel: RailyardViewModel,
) {
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val transfer by viewModel.transfer.collectAsStateWithLifecycle()
    val keepAwake by viewModel.keepAwake.collectAsStateWithLifecycle()
    val lowStorage by viewModel.lowStorage.collectAsStateWithLifecycle()
    val interruption by viewModel.interruption.collectAsStateWithLifecycle()
    val selectedTab by viewModel.tab.collectAsStateWithLifecycle()
    val tabs = remember(current?.spec?.guest) { current?.let { DetailTab.of(it.spec.guest) }.orEmpty() }
    val tab = if (selectedTab in tabs) selectedTab else DetailTab.Console
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var isCreating by rememberSaveable { mutableStateOf(false) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var scriptsId by rememberSaveable { mutableStateOf<String?>(null) }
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
                if (!hidesBars) {
                    KernelHeader(
                        kernel = current,
                        tabs = tabs,
                        tab = tab,
                        onSelectTab = viewModel::setTab,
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
            // Also beside the console and the display, where a phone on its side has its camera.
            containerColor = if (current == null || tab == DetailTab.Settings) {
                MaterialTheme.colorScheme.background
            } else {
                TerminalColors.Background
            },
            // What is at the bottom goes behind the navigation bar, and minds it by itself.
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                NotificationBanner(isVisible = !hidesBars)
                if (!hidesBars) {
                    lowStorage?.let { StorageBanner(free = it, stopSpace = engine.stopSpace) }
                    interruption?.let { (ids, reason) ->
                        val interrupted = kernels.filter { it.id in ids }
                        if (interrupted.isNotEmpty()) InterruptionBanner(interrupted, reason, viewModel)
                    }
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
                    ) {
                        Button(onClick = { isCreating = true }) {
                            Icon(painterResource(R.drawable.ic_add), contentDescription = null, Modifier.size(18.dp))
                            Text("New kernel", Modifier.padding(start = 8.dp))
                        }
                        TextButton(onImport, enabled = transfer == null) { Text("Import an exported kernel") }
                    }
                } else {
                    if (current.reason.isNotEmpty()) ErrorCard(current.reason, Modifier.bannerPadding())
                    KernelPages(
                        kernel = current,
                        tabs = tabs,
                        tab = tab,
                        busy = busy,
                        canStart = canStart,
                        canExport = transfer == null,
                        isFullscreen = isFullscreen,
                        viewModel = viewModel,
                        onScripts = { scriptsId = current.id },
                        onDelete = { deletingId = current.id },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    kernels.find { it.id == scriptsId }?.let { kernel ->
        ScriptsScreen(kernel, engine.scripts, busy, onSave = viewModel::update, onClose = { scriptsId = null })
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
        FlowRow(
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, top = 16.dp, end = 16.dp, bottom = 8.dp),
        ) {
            Text("Kernels", style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onImport, enabled = canImport) { Text("Import") }
                Button(onCreate, contentPadding = PaddingValues(start = 16.dp, end = 20.dp)) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = null, Modifier.size(18.dp))
                    Text("New", Modifier.padding(start = 6.dp))
                }
            }
        }
        if (kernels.isEmpty()) {
            Text(
                text = "No kernels yet. Create one to boot Linux.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp),
            )
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            items(kernels, key = { it.id }) { kernel ->
                ListItem(
                    selected = kernel.id == currentId,
                    onClick = { onSelect(kernel.id) },
                    leadingContent = { StateDot(kernel.state) },
                    supportingContent = { Text(kernel.stateAndGuest) },
                    verticalAlignment = Alignment.CenterVertically,
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    KernelName(kernel)
                }
            }
        }
        HorizontalDivider()
        SwitchRow(
            title = "Run while the screen is off",
            // In a low window, large text would leave no room for the kernels.
            help = if (isWindowLow()) "" else "Otherwise kernels pause when the phone sleeps. Uses more battery.",
            checked = keepAwake,
            onCheckedChange = onKeepAwakeChange,
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
        )
    }
}

/** The kernel and what to do with it, and the tabs. The line below them tells how it is doing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KernelHeader(
    kernel: KernelInfo?,
    tabs: List<DetailTab>,
    tab: DetailTab,
    onSelectTab: (DetailTab) -> Unit,
    canStart: Boolean,
    onOpenDrawer: () -> Unit,
    onStart: (String) -> Unit,
    onStop: (String) -> Unit,
    onKill: (String) -> Unit,
    onCreate: () -> Unit,
) {
    val isOnItsSide = isOnItsSide()
    Surface {
        Column {
            TopAppBar(
                navigationIcon = {
                    IconButton(onOpenDrawer) {
                        Icon(painterResource(R.drawable.ic_menu), contentDescription = "Kernels")
                    }
                },
                title = { if (kernel == null) Text("Railyard") else NameAndState(kernel) },
                actions = {
                    if (kernel != null && isOnItsSide) TabsAndMemory(kernel, tabs, tab, onSelectTab)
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
                expandedHeight = if (isOnItsSide) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
            )
            if (kernel != null) {
                if (!isOnItsSide) TabsAndMemory(kernel, tabs, tab, onSelectTab, Modifier.fillMaxWidth())
                StatusLine(kernel)
            }
        }
    }
}

/** They share a line, or have one each if the text is large. */
@Composable
private fun TabsAndMemory(
    kernel: KernelInfo,
    tabs: List<DetailTab>,
    tab: DetailTab,
    onSelectTab: (DetailTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp),
    ) {
        Row(Modifier.selectableGroup()) {
            tabs.forEach { TabPill(it.label, isSelected = it == tab, onClick = { onSelectTab(it) }) }
        }
        if (kernel.state.isActive) MemoryUse(kernel)
    }
}

@Composable
private fun TabPill(label: String, isSelected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (isSelected) colors.primaryContainer else colors.primaryContainer.copy(alpha = 0f),
    )
    Surface(
        selected = isSelected,
        onClick = onClick,
        shape = CircleShape,
        color = background,
        contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
        modifier = Modifier.semantics { role = Role.Tab },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** Has its place and width from the start and not only once the use is known, so that the console keeps its size. */
@Composable
private fun MemoryUse(kernel: KernelInfo) {
    val total = kernel.memory?.let { it.total / MIB } ?: kernel.spec.memoryMiB.toLong()
    val used = kernel.memory?.let { it.used / MIB } ?: 0L
    Text(
        text = "${used.toString().padStart(total.toString().length)} / $total MiB",
        style = MaterialTheme.typography.labelSmall.monospace(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

private const val MIB = 1L shl 20

/** Shows how much of its memory a kernel uses, or moves while it starts or stops. */
@Composable
private fun StatusLine(kernel: KernelInfo) {
    val line = Modifier.fillMaxWidth().height(2.dp)
    if (kernel.state == KernelState.Booting || kernel.state == KernelState.Stopping) {
        LinearProgressIndicator(line, trackColor = MaterialTheme.colorScheme.outlineVariant, gapSize = 0.dp)
    } else {
        ProgressBar(kernel.memory?.usedFraction ?: 0f, line)
    }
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StateDot(kernel.state)
        Column {
            KernelName(kernel)
            Text(
                text = kernel.stateAndGuest,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun KernelName(kernel: KernelInfo) {
    Text(
        text = kernel.name,
        style = MaterialTheme.typography.titleMedium.monospace(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val KernelInfo.stateAndGuest: String
    get() = if (state == KernelState.Broken) {
        state.label // its guest is not known
    } else {
        "${state.label}  ·  ${spec.guest.label}"
    }

/** Asks for the notification that Android 13 and newer hide without a permission. */
@Composable
private fun NotificationBanner(isVisible: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val permission = Manifest.permission.POST_NOTIFICATIONS
    val context = LocalContext.current
    var isNeeded by rememberSaveable {
        mutableStateOf(context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
    }
    // Whatever the answer is: Android does not let an app ask over and over.
    val request = rememberLauncherForActivityResult(RequestPermission()) { isNeeded = false }
    if (!isNeeded || !isVisible) return

    MessageCard(
        text = "Allow notifications so running kernels show status in the background.",
        icon = R.drawable.ic_notifications,
        modifier = Modifier.bannerPadding(),
    ) {
        TextButton(onClick = { request.launch(permission) }) { Text("Allow") }
        DismissButton { isNeeded = false }
    }
}

@Composable
private fun DismissButton(onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(painterResource(R.drawable.ic_close), contentDescription = "Dismiss", Modifier.size(18.dp))
    }
}

@Composable
private fun StorageBanner(free: Long, stopSpace: Long) {
    ErrorCard(
        "This phone has only ${formatBytes(free)} of free storage. Below ${formatBytes(stopSpace)}, " +
            "running kernels are shut down to protect their disks.",
        Modifier.bannerPadding(),
    )
}

@Composable
private fun InterruptionBanner(kernels: List<KernelInfo>, reason: String?, viewModel: RailyardViewModel) {
    MessageCard(
        text = listOfNotNull("Android ended the app while it ran ${kernels.joinToString { it.name }}", reason)
            .joinToString(": ", postfix = "."),
        icon = R.drawable.ic_warning,
        modifier = Modifier.bannerPadding(),
    ) {
        TextButton(onClick = { kernels.forEach { viewModel.start(it.id) } }) { Text("Start again") }
        DismissButton(viewModel::dismissInterruption)
    }
}

private fun Modifier.bannerPadding() = padding(horizontal = 16.dp, vertical = 6.dp)

@Composable
private fun ProgressCard(title: String, progress: Float, onCancel: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.bannerPadding(),
    ) {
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

/** What the tabs show. */
@Composable
private fun KernelPages(
    kernel: KernelInfo,
    tabs: List<DetailTab>,
    tab: DetailTab,
    busy: Boolean,
    canStart: Boolean,
    canExport: Boolean,
    isFullscreen: Boolean,
    viewModel: RailyardViewModel,
    onScripts: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                ConsoleTheme {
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
            }
            DetailTab.Display -> key(id) {
                ConsoleTheme {
                    DisplayScreen(
                        session = remember { viewModel.display(id) },
                        isRunning = kernel.state == KernelState.Running,
                        isVisible = tab == DetailTab.Display,
                        isFullscreen = isFullscreen,
                        onToggleFullscreen = { viewModel.setFullscreen(!isFullscreen) },
                    )
                }
            }
            DetailTab.Settings -> Surface {
                SettingsScreen(
                    kernel = kernel,
                    busy = busy,
                    canExport = canExport,
                    onSave = viewModel::update,
                    onScripts = onScripts,
                    onClone = { viewModel.clone(kernel) },
                    onExport = { viewModel.export(kernel, it) },
                    onDelete = onDelete,
                )
            }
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
fun ConfirmDialog(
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

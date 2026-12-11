package org.ear.watches.ui.screens

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Surface
import org.ear.watches.ui.theme.WatchesTheme
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ear.watches.R
import org.ear.watches.WatchesApplication
import org.ear.watches.data.model.AppSettings
import org.ear.watches.data.model.StopwatchFilePayload
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.ear.watches.session.SharedSessionController
import org.ear.watches.ui.components.AddWatchButton
import org.ear.watches.ui.dialogs.AllStopwatchesDetailModal
import org.ear.watches.ui.components.GlobalControlBar
import org.ear.watches.ui.components.SharedWatchesBanner
import org.ear.watches.ui.components.StopwatchTile
import org.ear.watches.ui.dialogs.AboutDialog
import org.ear.watches.ui.dialogs.BatchAddDialog
import org.ear.watches.ui.dialogs.ClearAllStopwatchesDialog
import org.ear.watches.ui.dialogs.EditWatchDialog
import org.ear.watches.ui.dialogs.HelpDialog
import org.ear.watches.ui.dialogs.ImportConfirmDialog
import org.ear.watches.ui.dialogs.NameRunDialog
import org.ear.watches.ui.dialogs.SettingsDialog
import org.ear.watches.ui.dialogs.ShareFormatDialog
import org.ear.watches.ui.dialogs.SharedWatchesDialog
import org.ear.watches.ui.dialogs.StopwatchDetailModal
import org.ear.watches.ui.dialogs.UnexpectedExitDialog
import org.ear.watches.ui.viewmodel.StopwatchViewModel
import org.ear.watches.util.FeedbackManager
import org.ear.watches.util.RaceResultsFormatter
import org.ear.watches.util.ShareHelper

/**
 * The root Jetpack Compose screen that orchestrates the layout of the application.
 * Contains the [GlobalControlBar], the grid of [StopwatchTile]s, and manages the visibility of
 * various overlay dialogs (Settings, Add/Edit Watch, Reports).
 */
@Composable
fun MainStopwatchScreen(
    viewModel: StopwatchViewModel,
    modifier: Modifier = Modifier,
    feedbackManager: FeedbackManager? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val manager = feedbackManager ?: remember(context) { FeedbackManager(context) }
    val feedback = Feedback(manager, uiState.settings)
    val defaultPrefix = stringResource(R.string.default_athlete_prefix)
    val dialogs = remember { ScreenDialogs() }
    val gridState = rememberLazyGridState()
    val importLauncher = rememberImportLauncher(viewModel)
    val onAddWatch = { viewModel.addStopwatch(defaultNamePrefix = defaultPrefix) }

    ScrollToFocusedWatch(uiState, gridState)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopBar(
                uiState = uiState,
                viewModel = viewModel,
                feedback = feedback,
                dialogs = dialogs,
                onImport = { importLauncher.launch(IMPORT_MIME_TYPES) }
            )
        },
        floatingActionButton = { AddWatchButton(uiState, onAddWatch) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.stopwatches.isEmpty()) {
                EmptyState(
                    canEditWatches = uiState.canEditWatches,
                    onAddWatch = onAddWatch,
                    onBatchAdd = { dialogs.batchAdd = true }
                )
            } else {
                StopwatchGrid(uiState, viewModel, feedback, gridState, dialogs)
            }
        }
    }

    MainScreenDialogs(uiState, viewModel, dialogs)
}

private val IMPORT_MIME_TYPES = arrayOf("application/json", "*/*")

/** Which dialog the main screen shows; survives recomposition, not configuration changes. */
@Stable
private class ScreenDialogs {
    var editingWatch by mutableStateOf<StopwatchItem?>(null)
    var detailWatch by mutableStateOf<StopwatchItem?>(null)
    var namingRunOfWatchId by mutableStateOf<String?>(null)
    var nameAllRuns by mutableStateOf(false)
    var batchAdd by mutableStateOf(false)
    var clearAll by mutableStateOf(false)
    var settings by mutableStateOf(false)
    var sharedWatches by mutableStateOf(false)
    var help by mutableStateOf(false)
    var about by mutableStateOf(false)
    var shareFormat by mutableStateOf(false)
    var allDetails by mutableStateOf(false)
}

/** Sound and vibration for timing actions, with the current settings. */
private class Feedback(private val manager: FeedbackManager, settings: AppSettings) {
    private val sound = settings.soundEnabled
    private val haptics = settings.hapticsEnabled

    fun start() = manager.playStart(sound, haptics)
    fun stop() = manager.playStop(sound, haptics)
    fun lap() = manager.playLap(sound, haptics)
    fun reset() = manager.playReset(sound, haptics)
}

@Composable
private fun rememberImportLauncher(viewModel: StopwatchViewModel) = run {
    val context = LocalContext.current
    // Configuration-aware (e.g. language changes), unlike context.resources.
    val resources = LocalResources.current
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.loadBackupFromUri(
                context = context,
                uri = uri,
                onSuccess = { count -> showImportedToast(context, resources, count) },
                onError = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
            )
        }
    }
}

private fun showImportedToast(context: Context, resources: Resources, count: Int) {
    val text = resources.getQuantityString(R.plurals.import_success_toast, count, count)
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

/** Scrolls the grid to the focused watch whenever the focus moves. */
@Composable
private fun ScrollToFocusedWatch(uiState: StopwatchUiState, gridState: LazyGridState) {
    LaunchedEffect(uiState.activeFocusedWatchId) {
        val focusedId = uiState.activeFocusedWatchId ?: return@LaunchedEffect
        val index = uiState.stopwatches.indexOfFirst { it.id == focusedId }
        if (index >= 0) {
            gridState.animateScrollToItem(index)
        }
    }
}

@Composable
private fun TopBar(
    uiState: StopwatchUiState,
    viewModel: StopwatchViewModel,
    feedback: Feedback,
    dialogs: ScreenDialogs,
    onImport: () -> Unit
) {
    Column {
        GlobalControlBar(
            uiState = uiState,
            onStartAll = {
                viewModel.startAll()
                feedback.start()
            },
            onNameAllRuns = { dialogs.nameAllRuns = true },
            onStopAll = {
                viewModel.pauseAll()
                feedback.stop()
            },
            onResetAll = {
                viewModel.resetAll()
                feedback.reset()
            },
            onFullResetAll = {
                viewModel.resetAllFull()
                feedback.reset()
            },
            onBatchAdd = { dialogs.batchAdd = true },
            onOpenDetails = { dialogs.allDetails = true },
            onClearAll = { dialogs.clearAll = true },
            onImportWatches = onImport,
            onOpenSettings = { dialogs.settings = true },
            onOpenHelp = { dialogs.help = true },
            onOpenAbout = { dialogs.about = true },
            onToggleCompactTiles = viewModel::toggleCompactTiles
        )
        // Shared watches: code, role and connection at a glance; tap for details.
        if (uiState.session != null) {
            SharedWatchesBanner(
                controller = application().sharedSession,
                onClick = { dialogs.sharedWatches = true }
            )
        }
    }
}

@Composable
private fun application(): WatchesApplication = LocalContext.current.applicationContext as WatchesApplication

// ---- Empty state ------------------------------------------------------------------------------

@Composable
private fun EmptyState(canEditWatches: Boolean, onAddWatch: () -> Unit, onBatchAdd: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 400.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AppIconBadge()
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.empty_state_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            // Shared watches on a client: the host manages the list.
            val message = if (canEditWatches) R.string.empty_state_message else R.string.shared_waiting_for_host
            Text(
                text = stringResource(message),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (canEditWatches) {
                Spacer(modifier = Modifier.height(32.dp))
                AddWatchButtons(onAddWatch, onBatchAdd)
            }
        }
    }
}

@Preview(name = "Start screen", widthDp = 390, heightDp = 700, showBackground = true)
@Preview(
    name = "Start screen, dark",
    widthDp = 390,
    heightDp = 700,
    showBackground = true,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun EmptyStatePreview() {
    WatchesTheme(dynamicColor = false) {
        Surface {
            EmptyState(canEditWatches = true, onAddWatch = {}, onBatchAdd = {})
        }
    }
}

/** The app icon's stopwatch on a circle in the primary color. */
@Composable
private fun AppIconBadge() {
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_launcher_watches),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(96.dp)
        )
    }
}

@Composable
private fun AddWatchButtons(onAddWatch: () -> Unit, onBatchAdd: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(
            onClick = onAddWatch,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            ButtonLabel(Icons.Default.Add, stringResource(R.string.action_add_watch))
        }
        FilledTonalButton(
            onClick = onBatchAdd,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            ButtonLabel(Icons.Default.GroupAdd, stringResource(R.string.action_batch_add))
        }
    }
}

@Composable
private fun ButtonLabel(icon: ImageVector, text: String) {
    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(modifier = Modifier.width(8.dp))
    Text(text = text, maxLines = 1)
}

// ---- Grid of watches --------------------------------------------------------------------------

/** Callbacks of the tiles; created once per view model and feedback settings. */
private class TileActions(viewModel: StopwatchViewModel, feedback: Feedback, dialogs: ScreenDialogs) {
    val onStart = { id: String ->
        viewModel.startStopwatch(id)
        feedback.start()
    }
    val onPause = { id: String ->
        viewModel.pauseStopwatch(id)
        feedback.stop()
    }
    val onLap = { id: String ->
        viewModel.lapStopwatch(id)
        feedback.lap()
    }
    val onReset = { id: String ->
        viewModel.resetStopwatch(id)
        feedback.reset()
    }
    val onFullReset = { id: String ->
        viewModel.resetStopwatchFull(id)
        feedback.reset()
    }
    val onDelete = { id: String -> viewModel.deleteStopwatch(id) }
    val onSelectFocus = { id: String -> viewModel.setFocusedWatch(id) }
    val onToggleMinimized = { id: String -> viewModel.toggleMinimized(id) }
    val onNameRun = { id: String -> dialogs.namingRunOfWatchId = id }
    val onEdit = { watch: StopwatchItem -> dialogs.editingWatch = watch }
    val onOpenDetails = { watch: StopwatchItem -> dialogs.detailWatch = watch }
}

@Composable
private fun StopwatchGrid(
    uiState: StopwatchUiState,
    viewModel: StopwatchViewModel,
    feedback: Feedback,
    gridState: LazyGridState,
    dialogs: ScreenDialogs
) {
    val settings = uiState.settings
    val actions = remember(viewModel, settings.soundEnabled, settings.hapticsEnabled) {
        TileActions(viewModel, feedback, dialogs)
    }
    val drag = remember { TileDrag() }
    LaunchedEffect(settings.autoSortOption) {
        if (!settings.usesManualOrder) {
            drag.stop()
        }
    }
    // Minimized watches (at the end) can be neither dragged nor dropped onto.
    val visibleCount by rememberUpdatedState(uiState.visibleStopwatches.size)
    val haptic = LocalHapticFeedback.current
    val reorderModifier = remember(viewModel, gridState, drag) {
        Modifier.reorderByLongPressDrag(
            gridState = gridState,
            drag = drag,
            visibleCount = { visibleCount },
            onPickUp = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
            onMove = viewModel::reorderStopwatches
        )
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = 340.dp),
        // At the bottom room for the floating "Add watch" button, so it never covers a tile.
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(tileSpacing(settings)),
        verticalArrangement = Arrangement.spacedBy(tileSpacing(settings)),
        modifier = Modifier
            .fillMaxSize()
            .then(if (uiState.canReorderWatches) reorderModifier else Modifier)
    ) {
        itemsIndexed(
            items = uiState.stopwatches,
            key = { _, watch -> watch.id },
            contentType = { _, _ -> "stopwatch_tile" }
        ) { index, watch ->
            StopwatchTile(
                watch = watch,
                isFocused = watch.id == uiState.activeFocusedWatchId,
                timePrecision = settings.timePrecision,
                tickerFlow = viewModel.tickerFlow,
                autoSortOption = settings.autoSortOption,
                onStart = actions.onStart,
                onNameRun = actions.onNameRun.takeIf { uiState.canNameRuns },
                minimized = uiState.isMinimized(watch.id),
                compact = settings.compactTiles,
                onToggleMinimized = actions.onToggleMinimized,
                onPause = actions.onPause,
                onLap = actions.onLap,
                onReset = actions.onReset,
                onFullReset = actions.onFullReset,
                // Shared watches on a client: the host manages the list.
                onDelete = actions.onDelete.takeIf { uiState.canEditWatches },
                onEdit = actions.onEdit.takeIf { uiState.canEditWatches },
                onOpenDetails = actions.onOpenDetails,
                onSelectFocus = actions.onSelectFocus,
                modifier = if (index == drag.index) Modifier.liftedBy(drag.offset) else Modifier
            )
        }
    }
}

/** The tile being dragged, and how far it was dragged from its place. */
@Stable
private class TileDrag {
    var index by mutableStateOf<Int?>(null)
    var offset by mutableStateOf(Offset.Zero)

    fun pickUp(index: Int) {
        this.index = index
        offset = Offset.Zero
    }

    fun stop() {
        index = null
        offset = Offset.Zero
    }

    /**
     * Moves the dragged tile by [amount]; once its center is over another visible tile, the two
     * swap places ([onMove]) and the offset is corrected for the tile's new place.
     */
    fun moveBy(amount: Offset, gridState: LazyGridState, visibleCount: Int, onMove: (Int, Int) -> Unit) {
        val current = index ?: return
        offset += amount
        val items = gridState.layoutInfo.visibleItemsInfo
        val dragged = items.firstOrNull { it.index == current } ?: return
        val center = dragged.center() + offset
        val target = items.firstOrNull { it.index != current && it.index < visibleCount && it.contains(center) } ?: return
        onMove(current, target.index)
        offset -= target.topLeft() - dragged.topLeft()
        index = target.index
    }
}

private fun LazyGridItemInfo.topLeft() = Offset(offset.x.toFloat(), offset.y.toFloat())

private fun LazyGridItemInfo.center() = topLeft() + Offset(size.width / 2f, size.height / 2f)

private fun LazyGridItemInfo.contains(point: Offset): Boolean =
    point.x >= offset.x && point.x <= offset.x + size.width &&
        point.y >= offset.y && point.y <= offset.y + size.height

/** Space between the watches: less between compact rows. */
private fun tileSpacing(settings: AppSettings) = if (settings.compactTiles) 8.dp else 16.dp

/** Long press on a visible tile picks it up; dragging it over another tile reorders them. */
private fun Modifier.reorderByLongPressDrag(
    gridState: LazyGridState,
    drag: TileDrag,
    visibleCount: () -> Int,
    onPickUp: () -> Unit,
    onMove: (Int, Int) -> Unit
): Modifier = pointerInput(Unit) {
    detectDragGesturesAfterLongPress(
        onDragStart = { point ->
            val item = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.contains(point) }
            if (item != null && item.index < visibleCount()) {
                drag.pickUp(item.index)
                onPickUp()
            }
        },
        onDragEnd = drag::stop,
        onDragCancel = drag::stop,
        onDrag = { change, amount ->
            change.consume()
            drag.moveBy(amount, gridState, visibleCount(), onMove)
        }
    )
}

/** The dragged tile: above the others, slightly larger, following the finger. */
private fun Modifier.liftedBy(offset: Offset): Modifier =
    zIndex(1f).graphicsLayer {
        scaleX = 1.04f
        scaleY = 1.04f
        translationX = offset.x
        translationY = offset.y
        shadowElevation = 8.dp.toPx()
    }

// ---- Dialogs ----------------------------------------------------------------------------------

@Composable
private fun MainScreenDialogs(uiState: StopwatchUiState, viewModel: StopwatchViewModel, dialogs: ScreenDialogs) {
    WatchDialogs(uiState, viewModel, dialogs)
    RunNameDialogs(uiState, viewModel, dialogs)
    if (dialogs.settings) {
        SettingsDialogHost(uiState, viewModel, dialogs)
    }
    UnexpectedExitPrompt()
    if (uiState.settings.sharedWatchesEnabled) {
        EndedByHostNotice(application().sharedSession)
        if (dialogs.sharedWatches) {
            SharedWatchesDialogHost(uiState, viewModel, onDismiss = { dialogs.sharedWatches = false })
        }
    }
    if (dialogs.help || uiState.showHelpDialog) {
        HelpDialog(
            onDismiss = {
                dialogs.help = false
                viewModel.dismissHelpDialog()
            }
        )
    }
    if (dialogs.about || uiState.showAboutDialog) {
        AboutDialog(
            onDismiss = {
                dialogs.about = false
                viewModel.dismissAboutDialog()
            }
        )
    }
    if (dialogs.shareFormat) {
        ShareResultsDialog(uiState, onDone = { dialogs.shareFormat = false })
    }
    uiState.pendingImportPayload?.let { payload ->
        ImportDialog(payload, hasExistingWatches = uiState.stopwatches.isNotEmpty(), viewModel)
    }
}

/** Details, edit, batch add and "remove all". */
@Composable
private fun WatchDialogs(uiState: StopwatchUiState, viewModel: StopwatchViewModel, dialogs: ScreenDialogs) {
    dialogs.detailWatch?.let { opened ->
        // The live version of the watch (it may be running).
        val watch = uiState.watch(opened.id) ?: opened
        StopwatchDetailModal(
            watch = watch,
            settings = uiState.settings,
            tickerFlow = viewModel.tickerFlow,
            onDeleteRuns = { watchId -> viewModel.resetStopwatchFull(watchId) },
            onUpdateRunName = { watchId, runIndex, newName -> viewModel.updateRunName(watchId, runIndex, newName) },
            canRenameRuns = uiState.canNameRuns,
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) },
            onDismiss = { dialogs.detailWatch = null }
        )
    }
    if (dialogs.allDetails) {
        AllStopwatchesDetailModal(
            stopwatches = uiState.stopwatches,
            settings = uiState.settings,
            tickerFlow = viewModel.tickerFlow,
            hasRunData = uiState.hasRunData,
            canDeleteAllRuns = uiState.canDeleteAllRuns,
            onDeleteAllRuns = viewModel::resetAllFull,
            onShare = { dialogs.shareFormat = true },
            onUpdateRunName = { watchId, runIndex, newName -> viewModel.updateRunName(watchId, runIndex, newName) },
            canRenameRuns = uiState.canNameRuns,
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) },
            onDismiss = { dialogs.allDetails = false }
        )
    }
    dialogs.editingWatch?.let { watch ->
        EditWatchDialog(
            watch = watch,
            onConfirm = { id, newName, newColorHex ->
                viewModel.updateStopwatch(id, newName, newColorHex)
                dialogs.editingWatch = null
            },
            onDismiss = { dialogs.editingWatch = null }
        )
    }
    if (dialogs.batchAdd) {
        BatchAddDialog(
            proposedAthleteNames = uiState.settings.proposedAthleteNames,
            onConfirmBatchWithNames = { names ->
                viewModel.batchAddStopwatchesWithNames(names)
                dialogs.batchAdd = false
            },
            onConfirmBatchNumbered = { count, prefix ->
                viewModel.batchAddStopwatches(count, prefix)
                dialogs.batchAdd = false
            },
            onRemoveProposedName = { name -> viewModel.removeProposedAthleteName(name) },
            onDismiss = { dialogs.batchAdd = false }
        )
    }
    if (dialogs.clearAll) {
        ClearAllStopwatchesDialog(
            stopwatchCount = uiState.stopwatches.size,
            onConfirm = {
                viewModel.deleteAllStopwatches()
                dialogs.clearAll = false
            },
            onDismiss = { dialogs.clearAll = false }
        )
    }
}

/** Naming the run of one watch (long press on Start) or of all watches. */
@Composable
private fun RunNameDialogs(uiState: StopwatchUiState, viewModel: StopwatchViewModel, dialogs: ScreenDialogs) {
    dialogs.namingRunOfWatchId?.let { watchId ->
        val watch = uiState.watch(watchId)
        NameRunDialog(
            initialName = watch?.activeRun?.name ?: "",
            proposedRunNames = uiState.settings.proposedRunNames,
            onConfirm = { newName ->
                viewModel.updateActiveRunName(watchId, newName)
                dialogs.namingRunOfWatchId = null
            },
            onDismiss = { dialogs.namingRunOfWatchId = null },
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) }
        )
    }
    if (dialogs.nameAllRuns) {
        NameRunDialog(
            initialName = "",
            proposedRunNames = uiState.settings.proposedRunNames,
            onConfirm = { newName ->
                viewModel.updateAllActiveRunNames(newName)
                dialogs.nameAllRuns = false
            },
            onDismiss = { dialogs.nameAllRuns = false },
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) }
        )
    }
}

@Composable
private fun SettingsDialogHost(uiState: StopwatchUiState, viewModel: StopwatchViewModel, dialogs: ScreenDialogs) {
    val context = LocalContext.current
    val application = application()
    // Re-read after "delete", so the buttons follow.
    var diagnosticsVersion by remember { mutableIntStateOf(0) }
    val hasDiagnosticData = remember(diagnosticsVersion) { application.diagnostics.hasData() }
    SettingsDialog(
        settings = uiState.settings,
        onToggleSound = { viewModel.toggleSound() },
        onToggleHaptics = { viewModel.toggleHaptics() },
        onToggleHardwareKeys = { viewModel.toggleHardwareKeys() },
        onSetAutoSortOption = { viewModel.setAutoSortOption(it) },
        onToggleKeepScreenOn = { viewModel.toggleKeepScreenOn() },
        onToggleRunningNotification = { viewModel.toggleRunningNotification() },
        onToggleProminentNotification = { viewModel.toggleProminentRunningNotification() },
        onToggleSharedWatches = { viewModel.toggleSharedWatches() },
        onOpenSharedWatches = {
            dialogs.settings = false
            dialogs.sharedWatches = true
        },
        onToggleDiagnosticLog = { viewModel.toggleDiagnosticLog() },
        hasDiagnosticData = hasDiagnosticData,
        onSendDiagnostics = { application.diagnostics.shareReport(context, application.diagnosticInfo()) },
        onClearDiagnostics = {
            application.diagnostics.clear()
            diagnosticsVersion++
            Toast.makeText(context, R.string.diagnostics_cleared, Toast.LENGTH_SHORT).show()
        },
        onToggleDynamicColor = { viewModel.toggleDynamicColor() },
        onSetPrecision = { viewModel.setPrecision(it) },
        onLanguageSelected = { viewModel.setLanguage(it) },
        onSetThemeMode = { viewModel.setThemeMode(it) },
        onSetFontSizeScale = { viewModel.setFontSizeScale(it) },
        onResetSettingsToDefault = { viewModel.resetSettingsToDefault() },
        onDismiss = { dialogs.settings = false }
    )
}

/** The app crashed or froze last time: offer to send a report (once). */
@Composable
private fun UnexpectedExitPrompt() {
    val context = LocalContext.current
    val diagnostics = application().diagnostics
    val unexpectedExit by diagnostics.unexpectedExit.collectAsState()
    if (unexpectedExit != null) {
        val application = application()
        UnexpectedExitDialog(
            onSend = {
                diagnostics.dismissUnexpectedExit()
                diagnostics.shareReport(context, application.diagnosticInfo())
            },
            onDismiss = { diagnostics.dismissUnexpectedExit() }
        )
    }
}

/** The host ended shared watches this device had joined: say so once. */
@Composable
private fun EndedByHostNotice(controller: SharedSessionController) {
    val context = LocalContext.current
    val endedBy by controller.endedByHost.collectAsState()
    val notice = endedBy?.let { stringResource(R.string.shared_ended_by_host, it) }
    LaunchedEffect(notice) {
        if (notice != null) {
            Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
            controller.consumeEndedNotice()
        }
    }
}

@Composable
private fun SharedWatchesDialogHost(uiState: StopwatchUiState, viewModel: StopwatchViewModel, onDismiss: () -> Unit) {
    val application = application()
    SharedWatchesDialog(
        controller = application.sharedSession,
        localWatchCount = if (uiState.session != null) 0 else uiState.stopwatches.size,
        hostPermissions = application.sharedWatchesPermissions(joining = false),
        joinPermissions = application.sharedWatchesPermissions(joining = true),
        stationName = uiState.settings.stationName.ifBlank { Build.MODEL },
        onStationNameChange = viewModel::setStationName,
        onDismiss = onDismiss
    )
}

/** Share all results as text, CSV or backup file. */
@Composable
private fun ShareResultsDialog(uiState: StopwatchUiState, onDone: () -> Unit) {
    val context = LocalContext.current
    val watches = uiState.stopwatches
    val precision = uiState.settings.timePrecision
    ShareFormatDialog(
        onSelectText = {
            onDone()
            val report = RaceResultsFormatter.formatRaceResults(context = context, stopwatches = watches, precision = precision)
            ShareHelper.shareRaceResults(context, report)
        },
        onSelectCsv = {
            onDone()
            ShareHelper.shareRaceResultsCsv(context = context, stopwatches = watches, precision = precision)
        },
        onSelectBackup = {
            onDone()
            ShareHelper.shareStopwatchesBackup(context = context, stopwatches = watches)
        },
        onDismiss = onDone
    )
}

/** A backup file was opened: replace the watches or add to them. */
@Composable
private fun ImportDialog(payload: StopwatchFilePayload, hasExistingWatches: Boolean, viewModel: StopwatchViewModel) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val count = payload.stopwatches.size
    ImportConfirmDialog(
        stopwatchCount = count,
        hasExistingWatches = hasExistingWatches,
        onReplaceAll = {
            viewModel.confirmImportReplace()
            showImportedToast(context, resources, count)
        },
        onAppend = {
            viewModel.confirmImportAppend()
            showImportedToast(context, resources, count)
        },
        onDismiss = { viewModel.dismissPendingImport() }
    )
}

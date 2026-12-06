package org.ear.watches.ui.screens

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ear.watches.R
import org.ear.watches.data.model.AppAutoSortOption
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.ui.components.GlobalControlBar
import org.ear.watches.ui.components.SharedWatchesBanner
import org.ear.watches.ui.components.StopwatchTile
import org.ear.watches.WatchesApplication
import org.ear.watches.ui.dialogs.AboutDialog
import org.ear.watches.ui.dialogs.BatchAddDialog
import org.ear.watches.ui.dialogs.ClearAllStopwatchesDialog
import org.ear.watches.ui.dialogs.EditWatchDialog
import org.ear.watches.ui.dialogs.HelpDialog
import org.ear.watches.ui.dialogs.ImportConfirmDialog
import org.ear.watches.ui.dialogs.NameRunDialog
import org.ear.watches.ui.dialogs.SharedWatchesDialog
import org.ear.watches.ui.dialogs.SettingsDialog
import org.ear.watches.ui.dialogs.UnexpectedExitDialog
import org.ear.watches.ui.dialogs.ShareFormatDialog
import org.ear.watches.ui.dialogs.StopwatchDetailModal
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
    // Configuration-aware (e.g. language changes), unlike context.resources.
    val resources = LocalResources.current
    val defaultPrefix = stringResource(R.string.default_athlete_prefix)

    val haptics = feedbackManager ?: remember(context) { FeedbackManager(context) }
    val haptic = LocalHapticFeedback.current

    var editingWatchItem by remember { mutableStateOf<StopwatchItem?>(null) }
    var detailWatchItem by remember { mutableStateOf<StopwatchItem?>(null) }
    var showBatchAddDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showShareFormatDialog by remember { mutableStateOf(false) }
    var showClearAllDialog by remember { mutableStateOf(false) }
    var showSharedWatches by remember { mutableStateOf(false) }
    var namingSingleWatchId by remember { mutableStateOf<String?>(null) }
    var showNameAllDialog by remember { mutableStateOf(false) }

    var draggedIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    val lazyGridState = rememberLazyGridState()

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadBackupFromUri(
                context = context,
                uri = uri,
                onSuccess = { count ->
                    Toast.makeText(
                        context,
                        resources.getQuantityString(R.plurals.import_success_toast, count, count),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onError = { message ->
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    LaunchedEffect(uiState.settings.autoSortOption) {
        if (uiState.settings.autoSortOption != AppAutoSortOption.NONE) {
            draggedIndex = null
            dragOffset = Offset.Zero
        }
    }

    // Auto-Scroll Grid to Focused Tile
    LaunchedEffect(uiState.activeFocusedWatchId) {
        val focusedId = uiState.activeFocusedWatchId
        if (focusedId != null) {
            val index = uiState.stopwatches.indexOfFirst { it.id == focusedId }
            if (index >= 0) {
                lazyGridState.animateScrollToItem(index)
            }
        }
    }

    val currentDetailWatch = remember(detailWatchItem, uiState.stopwatches) {
        detailWatchItem?.let { item ->
            uiState.stopwatches.find { it.id == item.id } ?: item
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            Column {
                GlobalControlBar(
                    uiState = uiState,
                    onStartAll = {
                        viewModel.startAll()
                        haptics.playStart(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    },
                    onNameAllRuns = {
                        showNameAllDialog = true
                    },
                    onStopAll = {
                        viewModel.pauseAll()
                        haptics.playStop(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    },
                    onResetAll = {
                        viewModel.resetAll()
                        haptics.playReset(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    },
                    onFullResetAll = {
                        viewModel.resetAllFull()
                        haptics.playReset(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    },
                    onAddWatch = { viewModel.addStopwatch(defaultNamePrefix = defaultPrefix) },
                    onBatchAdd = { showBatchAddDialog = true },
                    onShareResults = { showShareFormatDialog = true },
                    onClearAll = { showClearAllDialog = true },
                    onImportWatches = {
                        importLauncher.launch(arrayOf("application/json", "*/*"))
                    },
                    onOpenSettings = { showSettingsDialog = true },
                    onOpenHelp = { showHelpDialog = true },
                    onOpenAbout = { showAboutDialog = true }
                )
                // Shared watches: code, role and connection at a glance; tap for details.
                if (uiState.session != null) {
                    val application = LocalContext.current.applicationContext as WatchesApplication
                    SharedWatchesBanner(
                        controller = application.sharedSession,
                        onClick = { showSharedWatches = true }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.stopwatches.isEmpty()) {
                // Empty State
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(0.9f),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.Timer,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.empty_state_title),
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(
                                    if (uiState.canEditWatches) R.string.empty_state_message else R.string.shared_waiting_for_host
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (uiState.canEditWatches) {
                                Spacer(modifier = Modifier.height(24.dp))
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Button(
                                        onClick = { viewModel.addStopwatch(defaultNamePrefix = defaultPrefix) },
                                        modifier = Modifier.fillMaxWidth(0.85f),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.action_add_watch),
                                            maxLines = 1
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = { showBatchAddDialog = true },
                                        modifier = Modifier.fillMaxWidth(0.85f),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.GroupAdd,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.action_batch_add),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Adaptive Tile Grid
                // Minimized watches (at the end) can be neither dragged nor dropped onto.
                val visibleCount by rememberUpdatedState(uiState.visibleStopwatches.size)
                val dragAndDropModifier = if (uiState.settings.autoSortOption == AppAutoSortOption.NONE && uiState.canEditWatches) {
                    remember(viewModel, haptics, lazyGridState) {
                        Modifier.pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { offset ->
                                    val hitItem = lazyGridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                        offset.x >= item.offset.x && offset.x <= (item.offset.x + item.size.width) &&
                                        offset.y >= item.offset.y && offset.y <= (item.offset.y + item.size.height)
                                    }
                                    if (hitItem != null && hitItem.index < visibleCount) {
                                        draggedIndex = hitItem.index
                                        dragOffset = Offset.Zero
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                                onDragEnd = {
                                    draggedIndex = null
                                    dragOffset = Offset.Zero
                                },
                                onDragCancel = {
                                    draggedIndex = null
                                    dragOffset = Offset.Zero
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    val currentIndex = draggedIndex ?: return@detectDragGesturesAfterLongPress
                                    dragOffset += dragAmount
                                    val visibleItems = lazyGridState.layoutInfo.visibleItemsInfo
                                    val currentItemInfo = visibleItems.firstOrNull { it.index == currentIndex } ?: return@detectDragGesturesAfterLongPress
                                    val draggedCenter = Offset(
                                        x = currentItemInfo.offset.x + currentItemInfo.size.width / 2f + dragOffset.x,
                                        y = currentItemInfo.offset.y + currentItemInfo.size.height / 2f + dragOffset.y
                                    )
                                    val targetItem = visibleItems.firstOrNull { item ->
                                        item.index != currentIndex && item.index < visibleCount &&
                                        draggedCenter.x >= item.offset.x && draggedCenter.x <= (item.offset.x + item.size.width) &&
                                        draggedCenter.y >= item.offset.y && draggedCenter.y <= (item.offset.y + item.size.height)
                                    }
                                    if (targetItem != null) {
                                        val targetIndex = targetItem.index
                                        viewModel.reorderStopwatches(currentIndex, targetIndex)
                                        dragOffset -= Offset(
                                            (targetItem.offset.x - currentItemInfo.offset.x).toFloat(),
                                            (targetItem.offset.y - currentItemInfo.offset.y).toFloat()
                                        )
                                        draggedIndex = targetIndex
                                    }
                                }
                            )
                        }
                    }
                } else {
                    Modifier
                }
                val gridModifier = Modifier.fillMaxSize().then(dragAndDropModifier)

                val onStartWatch = remember(viewModel, haptics, uiState.settings.soundEnabled, uiState.settings.hapticsEnabled) {
                    { id: String ->
                        viewModel.startStopwatch(id)
                        haptics.playStart(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    }
                }
                val onPauseWatch = remember(viewModel, haptics, uiState.settings.soundEnabled, uiState.settings.hapticsEnabled) {
                    { id: String ->
                        viewModel.pauseStopwatch(id)
                        haptics.playStop(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    }
                }
                val onLapWatch = remember(viewModel, haptics, uiState.settings.soundEnabled, uiState.settings.hapticsEnabled) {
                    { id: String ->
                        viewModel.lapStopwatch(id)
                        haptics.playLap(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    }
                }
                val onResetWatch = remember(viewModel, haptics, uiState.settings.soundEnabled, uiState.settings.hapticsEnabled) {
                    { id: String ->
                        viewModel.resetStopwatch(id)
                        haptics.playReset(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    }
                }
                val onFullResetWatch = remember(viewModel, haptics, uiState.settings.soundEnabled, uiState.settings.hapticsEnabled) {
                    { id: String ->
                        viewModel.resetStopwatchFull(id)
                        haptics.playReset(uiState.settings.soundEnabled, uiState.settings.hapticsEnabled)
                    }
                }
                val onDeleteWatch = remember(viewModel) { { id: String -> viewModel.deleteStopwatch(id) } }
                val onSelectFocusWatch = remember(viewModel) { { id: String -> viewModel.setFocusedWatch(id) } }
                val onToggleMinimizedWatch = remember(viewModel) { { id: String -> viewModel.toggleMinimized(id) } }
                val onNameRunWatch = remember { { id: String -> namingSingleWatchId = id } }
                val onEditWatch = remember { { item: StopwatchItem -> editingWatchItem = item } }
                val onOpenDetailsWatch = remember { { item: StopwatchItem -> detailWatchItem = item } }

                LazyVerticalGrid(
                    state = lazyGridState,
                    columns = GridCells.Adaptive(minSize = 340.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = gridModifier
                ) {
                    itemsIndexed(
                        items = uiState.stopwatches,
                        key = { _, watch -> watch.id },
                        contentType = { _, _ -> "stopwatch_tile" }
                    ) { index, watch ->
                        val isBeingDragged = index == draggedIndex
                        val tileModifier = if (isBeingDragged) {
                            Modifier
                                .zIndex(1f)
                                .graphicsLayer {
                                    scaleX = 1.04f
                                    scaleY = 1.04f
                                    translationX = dragOffset.x
                                    translationY = dragOffset.y
                                    shadowElevation = 8.dp.toPx()
                                }
                        } else {
                            Modifier
                        }

                        StopwatchTile(
                            watch = watch,
                            isFocused = watch.id == uiState.activeFocusedWatchId,
                            timePrecision = uiState.settings.timePrecision,
                            runningDisplayPrecision = uiState.settings.runningDisplayPrecision,
                            tickerFlow = viewModel.tickerFlow,
                            autoSortOption = uiState.settings.autoSortOption,
                            onStart = onStartWatch,
                            onNameRun = onNameRunWatch.takeIf { uiState.canNameRuns },
                            minimized = uiState.isMinimized(watch.id),
                            onToggleMinimized = onToggleMinimizedWatch,
                            onPause = onPauseWatch,
                            onLap = onLapWatch,
                            onReset = onResetWatch,
                            onFullReset = onFullResetWatch,
                            // Shared watches on a client: the host manages the list.
                            onDelete = onDeleteWatch.takeIf { uiState.canEditWatches },
                            onEdit = onEditWatch.takeIf { uiState.canEditWatches },
                            onOpenDetails = onOpenDetailsWatch,
                            onSelectFocus = onSelectFocusWatch,
                            modifier = tileModifier
                        )
                    }
                }
            }
        }
    }

    // Dialogs
    currentDetailWatch?.let { watch ->
        StopwatchDetailModal(
            watch = watch,
            settings = uiState.settings,
            tickerFlow = viewModel.tickerFlow,
            onDeleteRuns = { watchId -> viewModel.resetStopwatchFull(watchId) },
            onUpdateRunName = { watchId, runIndex, newName ->
                viewModel.updateRunName(watchId, runIndex, newName)
            },
            canRenameRuns = uiState.canNameRuns,
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) },
            onDismiss = { detailWatchItem = null }
        )
    }

    editingWatchItem?.let { watch ->
        EditWatchDialog(
            watch = watch,
            onConfirm = { id, newName, newColorHex ->
                viewModel.updateStopwatch(id, newName, newColorHex)
                editingWatchItem = null
            },
            onDismiss = { editingWatchItem = null }
        )
    }

    if (showBatchAddDialog) {
        BatchAddDialog(
            proposedAthleteNames = uiState.settings.proposedAthleteNames,
            onConfirmBatchWithNames = { names ->
                viewModel.batchAddStopwatchesWithNames(names)
                showBatchAddDialog = false
            },
            onConfirmBatchNumbered = { count, prefix ->
                viewModel.batchAddStopwatches(count, prefix)
                showBatchAddDialog = false
            },
            onRemoveProposedName = { name ->
                viewModel.removeProposedAthleteName(name)
            },
            onDismiss = { showBatchAddDialog = false }
        )
    }

    if (showClearAllDialog) {
        ClearAllStopwatchesDialog(
            stopwatchCount = uiState.stopwatches.size,
            onConfirm = {
                viewModel.deleteAllStopwatches()
                showClearAllDialog = false
            },
            onDismiss = { showClearAllDialog = false }
        )
    }

    if (showSettingsDialog) {
        val application = LocalContext.current.applicationContext as WatchesApplication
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
                showSettingsDialog = false
                showSharedWatches = true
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
            onSetRunningDisplayPrecision = { viewModel.setRunningDisplayPrecision(it) },
            onLanguageSelected = { viewModel.setLanguage(it) },
            onSetThemeMode = { viewModel.setThemeMode(it) },
            onSetFontSizeScale = { viewModel.setFontSizeScale(it) },
            onResetSettingsToDefault = { viewModel.resetSettingsToDefault() },
            onDismiss = { showSettingsDialog = false }
        )
    }

    // The app crashed or froze last time: offer to send a report (once).
    run {
        val application = LocalContext.current.applicationContext as WatchesApplication
        val unexpectedExit by application.diagnostics.unexpectedExit.collectAsState()
        if (unexpectedExit != null) {
            UnexpectedExitDialog(
                onSend = {
                    application.diagnostics.dismissUnexpectedExit()
                    application.diagnostics.shareReport(context, application.diagnosticInfo())
                },
                onDismiss = { application.diagnostics.dismissUnexpectedExit() }
            )
        }
    }

    // The host ended shared watches this device had joined: say so once.
    if (uiState.settings.sharedWatchesEnabled) {
        val controller = (LocalContext.current.applicationContext as WatchesApplication).sharedSession
        val endedBy by controller.endedByHost.collectAsState()
        val context = LocalContext.current
        val endedNotice = endedBy?.let { stringResource(R.string.shared_ended_by_host, it) }
        LaunchedEffect(endedNotice) {
            if (endedNotice != null) {
                Toast.makeText(context, endedNotice, Toast.LENGTH_LONG).show()
                controller.consumeEndedNotice()
            }
        }
    }

    if (showSharedWatches && uiState.settings.sharedWatchesEnabled) {
        val application = LocalContext.current.applicationContext as WatchesApplication
        SharedWatchesDialog(
            controller = application.sharedSession,
            localWatchCount = if (uiState.session != null) 0 else uiState.stopwatches.size,
            hostPermissions = application.sharedWatchesPermissions(joining = false),
            joinPermissions = application.sharedWatchesPermissions(joining = true),
            stationName = uiState.settings.stationName.ifBlank { Build.MODEL },
            onStationNameChange = viewModel::setStationName,
            onDismiss = { showSharedWatches = false }
        )
    }

    if (showHelpDialog || uiState.showHelpDialog) {
        HelpDialog(
            onDismiss = {
                showHelpDialog = false
                viewModel.dismissHelpDialog()
            }
        )
    }

    if (showAboutDialog || uiState.showAboutDialog) {
        AboutDialog(
            onDismiss = {
                showAboutDialog = false
                viewModel.dismissAboutDialog()
            }
        )
    }

    if (showShareFormatDialog) {
        ShareFormatDialog(
            onSelectText = {
                showShareFormatDialog = false
                val reportText = RaceResultsFormatter.formatRaceResults(
                    context = context,
                    stopwatches = uiState.stopwatches,
                    precision = uiState.settings.timePrecision
                )
                ShareHelper.shareRaceResults(context, reportText)
            },
            onSelectCsv = {
                showShareFormatDialog = false
                ShareHelper.shareRaceResultsCsv(
                    context = context,
                    stopwatches = uiState.stopwatches,
                    precision = uiState.settings.timePrecision
                )
            },
            onSelectBackup = {
                showShareFormatDialog = false
                ShareHelper.shareStopwatchesBackup(
                    context = context,
                    stopwatches = uiState.stopwatches
                )
            },
            onDismiss = { showShareFormatDialog = false }
        )
    }

    uiState.pendingImportPayload?.let { payload ->
        ImportConfirmDialog(
            stopwatchCount = payload.stopwatches.size,
            hasExistingWatches = uiState.stopwatches.isNotEmpty(),
            onReplaceAll = {
                val count = payload.stopwatches.size
                viewModel.confirmImportReplace()
                Toast.makeText(
                    context,
                    resources.getQuantityString(R.plurals.import_success_toast, count, count),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onAppend = {
                val count = payload.stopwatches.size
                viewModel.confirmImportAppend()
                Toast.makeText(
                    context,
                    resources.getQuantityString(R.plurals.import_success_toast, count, count),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { viewModel.dismissPendingImport() }
        )
    }

    namingSingleWatchId?.let { watchId ->
        val watch = uiState.stopwatches.find { it.id == watchId }
        val initialName = watch?.activeRun?.name ?: ""
        NameRunDialog(
            initialName = initialName,
            proposedRunNames = uiState.settings.proposedRunNames,
            onConfirm = { newName ->
                viewModel.updateActiveRunName(watchId, newName)
                namingSingleWatchId = null
            },
            onDismiss = { namingSingleWatchId = null },
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) }
        )
    }

    if (showNameAllDialog) {
        NameRunDialog(
            initialName = "",
            proposedRunNames = uiState.settings.proposedRunNames,
            onConfirm = { newName ->
                viewModel.updateAllActiveRunNames(newName)
                showNameAllDialog = false
            },
            onDismiss = { showNameAllDialog = false },
            onRemoveProposedRunName = { viewModel.removeProposedRunName(it) }
        )
    }
}

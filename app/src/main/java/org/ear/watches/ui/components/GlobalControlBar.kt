package org.ear.watches.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.ear.watches.R
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.ear.watches.ui.theme.WatchesTheme

private object GlobalControlBarDefaults {
    val ButtonHeight = 40.dp
    val ButtonIconSize = 18.dp
    val SummaryRowHeight = 52.dp
    val HorizontalPadding = 16.dp
    val Spacing = 8.dp
}

/**
 * The top of the main screen: the app bar (settings, and the less frequent actions behind ⋮) and,
 * when there are watches, a summary line with the actions for all watches (start, stop, reset).
 * Adding watches is done with the [AddWatchButtons] below the list.
 */
@Composable
fun GlobalControlBar(
    uiState: StopwatchUiState,
    onStartAll: () -> Unit,
    onStopAll: () -> Unit,
    onResetAll: () -> Unit,
    onFullResetAll: () -> Unit,
    onOpenDetails: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenAbout: () -> Unit,
    modifier: Modifier = Modifier,
    onNameAllRuns: () -> Unit = {},
    onImportWatches: () -> Unit = {},
    onClearAll: () -> Unit = {},
    onOpenSharedWatches: () -> Unit = {},
    onToggleCompactTiles: () -> Unit = {}
) {
    val hasWatches = uiState.stopwatches.isNotEmpty()
    val allStopped = !uiState.anyRunning

    Column(modifier = modifier.fillMaxWidth()) {
        AppBar(
            compactTiles = uiState.settings.compactTiles,
            onToggleCompactTiles = onToggleCompactTiles,
            onOpenSettings = onOpenSettings,
            menu = MainMenuActions(
                onOpenDetails = onOpenDetails,
                detailsEnabled = hasWatches,
                // Shared watches: clients may not change the list, and an import would replace
                // the shared watches.
                onImportWatches = onImportWatches.takeIf { uiState.canImport },
                importEnabled = allStopped,
                onOpenSharedWatches = onOpenSharedWatches,
                onClearAll = onClearAll.takeIf { uiState.canEditWatches },
                clearAllEnabled = hasWatches && allStopped,
                onOpenHelp = onOpenHelp,
                onOpenAbout = onOpenAbout
            )
        )

        if (hasWatches) {
            SummaryRow(
                uiState = uiState,
                onStartAll = onStartAll,
                onStopAll = onStopAll,
                onResetAll = onResetAll,
                onFullResetAll = onFullResetAll,
                onNameAllRuns = onNameAllRuns.takeIf { uiState.canNameRuns }
            )
        }
    }
}

/** The actions behind ⋮; an action without callback is left out. */
private class MainMenuActions(
    val onOpenDetails: () -> Unit,
    val detailsEnabled: Boolean,
    val onImportWatches: (() -> Unit)?,
    val importEnabled: Boolean,
    val onOpenSharedWatches: () -> Unit,
    val onClearAll: (() -> Unit)?,
    val clearAllEnabled: Boolean,
    val onOpenHelp: () -> Unit,
    val onOpenAbout: () -> Unit
)

@Composable
private fun AppBar(
    compactTiles: Boolean,
    onToggleCompactTiles: () -> Unit,
    onOpenSettings: () -> Unit,
    menu: MainMenuActions
) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.app_name),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        actions = {
            LayoutToggleButton(compactTiles = compactTiles, onToggle = onToggleCompactTiles)
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = stringResource(R.string.action_settings)
                )
            }
            MainMenu(menu)
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    )
}

/** Switches between wide tiles and compact rows; shows the layout it switches to. */
@Composable
private fun LayoutToggleButton(compactTiles: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle) {
        if (compactTiles) {
            Icon(imageVector = Icons.Default.ViewAgenda, contentDescription = stringResource(R.string.cd_wide_view))
        } else {
            Icon(imageVector = Icons.AutoMirrored.Filled.ViewList, contentDescription = stringResource(R.string.cd_compact_view))
        }
    }
}

@Composable
private fun MainMenu(actions: MainMenuActions) {
    var expanded by remember { mutableStateOf(false) }
    fun close(action: () -> Unit): () -> Unit = {
        expanded = false
        action()
    }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.cd_more_actions)
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_details)) },
                onClick = close(actions.onOpenDetails),
                enabled = actions.detailsEnabled
            )
            actions.onImportWatches?.let { onImport ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_import)) },
                    onClick = close(onImport),
                    enabled = actions.importEnabled
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.shared_title)) },
                onClick = close(actions.onOpenSharedWatches)
            )
            actions.onClearAll?.let { onClearAll ->
                ClearAllMenuItem(enabled = actions.clearAllEnabled, onClick = close(onClearAll))
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.cd_help)) },
                onClick = close(actions.onOpenHelp)
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_about)) },
                onClick = close(actions.onOpenAbout)
            )
        }
    }
}

@Composable
private fun ClearAllMenuItem(enabled: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            val color = if (enabled) MaterialTheme.colorScheme.error else Color.Unspecified
            Text(stringResource(R.string.action_clear_all), color = color)
        },
        onClick = onClick,
        enabled = enabled
    )
}

/**
 * "3 stopwatches · 2 running" and the buttons for all watches: Stop all while any is running,
 * otherwise Reset all and Start all.
 */
@Composable
private fun SummaryRow(
    uiState: StopwatchUiState,
    onStartAll: () -> Unit,
    onStopAll: () -> Unit,
    onResetAll: () -> Unit,
    onFullResetAll: () -> Unit,
    onNameAllRuns: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(GlobalControlBarDefaults.SummaryRowHeight)
            .padding(horizontal = GlobalControlBarDefaults.HorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(GlobalControlBarDefaults.Spacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = summaryText(uiState),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (!uiState.anyRunning) {
            GlobalResetButton(onResetAll = onResetAll, onFullResetAll = onFullResetAll)
        }
        GlobalStartStopButton(
            anyRunning = uiState.anyRunning,
            onStartAll = onStartAll,
            onStopAll = onStopAll,
            onNameAllRuns = onNameAllRuns
        )
    }
}

@Composable
private fun summaryText(uiState: StopwatchUiState): String {
    val count = uiState.stopwatches.size
    val watches = pluralStringResource(R.plurals.summary_watch_count, count, count)
    if (!uiState.anyRunning) {
        return watches
    }
    return "$watches · ${stringResource(R.string.summary_running_count, uiState.runningCount)}"
}

@Composable
private fun GlobalStartStopButton(
    anyRunning: Boolean,
    onStartAll: () -> Unit,
    onStopAll: () -> Unit,
    onNameAllRuns: (() -> Unit)?
) {
    val haptic = LocalHapticFeedback.current
    val pressModifier = Modifier.onStartInstantPressWithLongPressNaming(
        enabled = true,
        isRunning = anyRunning,
        onStart = onStartAll,
        onPause = onStopAll,
        onLongPressNameRun = onNameAllRuns,
        onLongPressHaptic = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    )
    if (anyRunning) {
        BarButton(
            text = stringResource(R.string.action_stop_all),
            icon = Icons.Default.Stop,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = pressModifier
        )
    } else {
        BarButton(
            text = stringResource(R.string.action_start_all),
            icon = Icons.Default.PlayArrow,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = pressModifier
        )
    }
}

/** Short press resets all runs; holding it clears the whole history (hinted by a tooltip). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlobalResetButton(onResetAll: () -> Unit, onFullResetAll: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = {
            PlainTooltip {
                Text(stringResource(R.string.hint_hold_to_reset_all))
            }
        },
        state = rememberTooltipState()
    ) {
        BarButton(
            text = stringResource(R.string.action_reset_all),
            icon = Icons.Default.Refresh,
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.onResetInstantPress(
                enabled = true,
                onReset = onResetAll,
                onFullReset = onFullResetAll,
                onLongPressHaptic = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            )
        )
    }
}

/** A pill button whose press handling (instant press, long press) comes with [modifier]. */
@Composable
private fun BarButton(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null
) {
    Surface(
        modifier = modifier.clip(CircleShape),
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Row(
            modifier = Modifier
                .height(GlobalControlBarDefaults.ButtonHeight)
                .padding(start = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The visible text labels the button.
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(GlobalControlBarDefaults.ButtonIconSize)
            )
            Spacer(modifier = Modifier.width(GlobalControlBarDefaults.Spacing))
            Text(text = text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/**
 * "Add watch" and "Batch add", floating at the bottom of the screen; not shown where the list cannot
 * be changed (shared watches on a client) or while the list is empty (the empty state has its own
 * buttons). Where the labels do not fit next to each other, "Batch add" is only an icon.
 */
@Composable
fun AddWatchButtons(uiState: StopwatchUiState, onAddWatch: () -> Unit, onBatchAdd: () -> Unit) {
    if (!uiState.canEditWatches || uiState.stopwatches.isEmpty()) {
        return
    }
    val addLabel = stringResource(R.string.action_add_watch)
    val batchLabel = stringResource(R.string.action_batch_add)
    Row(horizontalArrangement = Arrangement.spacedBy(AddButtonDefaults.Spacing)) {
        AddButton(
            label = batchLabel,
            icon = Icons.Default.GroupAdd,
            onClick = onBatchAdd,
            expanded = labelsFit(addLabel, batchLabel),
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
        AddButton(
            label = addLabel,
            icon = Icons.Default.Add,
            onClick = onAddWatch,
            expanded = true,
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    }
}

private object AddButtonDefaults {
    val Spacing = 8.dp

    /** Icon and paddings of an extended floating button, without its label. */
    val WidthWithoutLabel = 72.dp

    /** Between the buttons and the edges of the screen, on both sides together. */
    val ScreenMargins = 32.dp
}

@Composable
private fun labelsFit(vararg labels: String): Boolean {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val screenWidth = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) {
        val texts = labels.sumOf { measurer.measure(it, style, maxLines = 1).size.width }
        val rest = AddButtonDefaults.WidthWithoutLabel * labels.size +
            AddButtonDefaults.Spacing * (labels.size - 1) + AddButtonDefaults.ScreenMargins
        texts + rest.toPx() <= screenWidth
    }
}

@Composable
private fun AddButton(label: String, icon: ImageVector, onClick: () -> Unit, expanded: Boolean, containerColor: Color) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        expanded = expanded,
        icon = { Icon(imageVector = icon, contentDescription = null) },
        text = { Text(label, maxLines = 1) },
        containerColor = containerColor,
        // The button does not expose its text to accessibility services by itself.
        modifier = Modifier.semantics { contentDescription = label }
    )
}

@Preview(name = "Phone", widthDp = 360, showBackground = true)
@Composable
fun GlobalControlBarPreview() {
    WatchesTheme {
        GlobalControlBar(
            uiState = StopwatchUiState(
                stopwatches = listOf(StopwatchItem(id = "1", name = "Runner 1", pastelColorHex = 0xFFFFCDD2L))
            ),
            onStartAll = {},
            onStopAll = {},
            onResetAll = {},
            onFullResetAll = {},
            onOpenDetails = {},
            onOpenSettings = {},
            onOpenHelp = {},
            onOpenAbout = {},
            onImportWatches = {}
        )
    }
}

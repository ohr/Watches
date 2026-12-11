package org.ear.watches.ui.dialogs

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.AppSettings
import org.ear.watches.ui.components.withDimmedPlaceholders
import org.ear.watches.data.model.LapRecord
import org.ear.watches.data.model.Run
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.ui.theme.WatchesTheme
import org.ear.watches.util.ShareHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A detailed modal view for a single stopwatch, showing its full history of runs and laps.
 * Used for post-workout review, displaying calculated elapsed times and lap deltas.
 */
@Composable
fun StopwatchDetailModal(
    watch: StopwatchItem,
    settings: AppSettings,
    tickerFlow: StateFlow<Long>,
    onDeleteRuns: (String) -> Unit = {},
    onUpdateRunName: (watchId: String, runIndex: Int, newName: String) -> Unit = { _, _, _ -> },
    /** False during shared watches: run names are not shared between devices yet. */
    canRenameRuns: Boolean = true,
    onRemoveProposedRunName: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val timeFormatter = rememberClockTimeFormat(settings.timePrecision)
    val subsecondSeparator = stringResource(R.string.subsecond_separator)

    // Performance: the ticker is only read inside derivedStateOf blocks below, so a tick only
    // recomposes the live time texts (when their string changes), not the dialog or run cards.
    val tick = produceState(initialValue = SystemClock.elapsedRealtimeNanos(), watch.isRunning, tickerFlow) {
        if (watch.isRunning) {
            tickerFlow.collect { value = it }
        }
    }
    val precision = settings.timePrecision
    val formattedTotal = remember(watch, precision, subsecondSeparator) {
        derivedStateOf {
            val nowNanos = if (watch.isRunning) tick.value else 0L
            val totalMillis = watch.getTotalCumulativeMillis(nowNanos)
            TimeFormatter.formatTime(totalMillis, precision, subsecondSeparator, running = watch.isRunning)
        }
    }

    var showShareFormatDialog by remember { mutableStateOf(false) }
    var renamingRun by remember { mutableStateOf<Run?>(null) }

    val effectiveRuns = watch.effectiveRuns

    // Wide: the lap table needs room, especially in landscape.
    Dialog(onDismissRequest = onDismiss, properties = WideDialogProperties) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .wideDialogWidth()
                .fillMaxHeight(0.85f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                // Fixed Header (Top): Watch Name, Pastel color badge, Close (X) icon button
                StopwatchDetailHeader(
                    name = watch.name,
                    pastelColorHex = watch.pastelColorHex,
                    onDismiss = onDismiss
                )

                // Scrollable Middle Panel
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Total Cumulative Time across all runs
                    item {
                        TotalCumulativeCard(formattedTotal = { formattedTotal.value })
                    }

                    // Run Sessions Section
                    if (effectiveRuns.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.report_laps_none),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        items(effectiveRuns) { run ->
                            RunCard(
                                run = run,
                                watch = watch,
                                settings = settings,
                                tick = tick,
                                timeFormatter = timeFormatter,
                                subsecondSeparator = subsecondSeparator,
                                onRenameRun = if (canRenameRuns) ({ renamingRun = run }) else null
                            )
                        }
                    }
                }

                // Fixed Footer (Bottom): "Close", "Delete Runs", and "Share" buttons
                StopwatchDetailFooter(
                    hasRunData = watch.hasRunData,
                    canDeleteRuns = watch.canDeleteRuns,
                    onDismiss = onDismiss,
                    onDeleteRuns = { onDeleteRuns(watch.id) },
                    onShare = { showShareFormatDialog = true }
                )
            }
        }
    }

    if (showShareFormatDialog) {
        ShareFormatDialog(
            onSelectText = {
                showShareFormatDialog = false
                ShareHelper.shareSingleStopwatchResults(context, watch, settings.timePrecision, SystemClock.elapsedRealtimeNanos())
            },
            onSelectCsv = {
                showShareFormatDialog = false
                ShareHelper.shareSingleStopwatchResultsCsv(context, watch, settings.timePrecision, SystemClock.elapsedRealtimeNanos())
            },
            onSelectBackup = {
                showShareFormatDialog = false
                ShareHelper.shareStopwatchesBackup(context, listOf(watch))
            },
            onDismiss = { showShareFormatDialog = false }
        )
    }

    renamingRun?.let { sessionToRename ->
        NameRunDialog(
            initialName = sessionToRename.name ?: "",
            proposedRunNames = settings.proposedRunNames,
            onConfirm = { newName ->
                onUpdateRunName(watch.id, sessionToRename.runIndex, newName)
                renamingRun = null
            },
            onDismiss = { renamingRun = null },
            onRemoveProposedRunName = onRemoveProposedRunName
        )
    }
}

/**
 * The details of all watches at once (from the main menu): each watch with its total and its
 * runs, and at the bottom Close, Delete all (the runs of all watches; the watches stay) and Share.
 */
@Composable
fun AllStopwatchesDetailModal(
    stopwatches: List<StopwatchItem>,
    settings: AppSettings,
    tickerFlow: StateFlow<Long>,
    hasRunData: Boolean,
    canDeleteAllRuns: Boolean,
    onDeleteAllRuns: () -> Unit,
    onShare: () -> Unit,
    onUpdateRunName: (watchId: String, runIndex: Int, newName: String) -> Unit,
    canRenameRuns: Boolean,
    onRemoveProposedRunName: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val timeFormatter = rememberClockTimeFormat(settings.timePrecision)
    val subsecondSeparator = stringResource(R.string.subsecond_separator)
    val anyRunning = stopwatches.any { it.isRunning }
    val tick = produceState(initialValue = SystemClock.elapsedRealtimeNanos(), anyRunning, tickerFlow) {
        if (anyRunning) {
            tickerFlow.collect { value = it }
        }
    }
    var renaming by remember { mutableStateOf<Pair<StopwatchItem, Run>?>(null) }
    var confirmingDeleteAll by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss, properties = WideDialogProperties) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .wideDialogWidth()
                .fillMaxHeight(0.85f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                AllStopwatchesDetailHeader(onDismiss = onDismiss)
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    stopwatches.forEach { watch ->
                        item(key = watch.id) {
                            WatchSectionHeader(watch, settings.timePrecision, subsecondSeparator, tick)
                        }
                        if (watch.effectiveRuns.isEmpty()) {
                            item(key = "${watch.id}-none") {
                                NoLapsText()
                            }
                        }
                        items(watch.effectiveRuns, key = { run -> "${watch.id}-${run.runIndex}" }) { run ->
                            RunCard(
                                run = run,
                                watch = watch,
                                settings = settings,
                                tick = tick,
                                timeFormatter = timeFormatter,
                                subsecondSeparator = subsecondSeparator,
                                onRenameRun = if (canRenameRuns) ({ renaming = watch to run }) else null
                            )
                        }
                    }
                }
                StopwatchDetailFooter(
                    hasRunData = hasRunData,
                    canDeleteRuns = canDeleteAllRuns,
                    onDismiss = onDismiss,
                    onDeleteRuns = { confirmingDeleteAll = true },
                    onShare = onShare,
                    deleteLabel = stringResource(R.string.btn_delete_all_runs)
                )
            }
        }
    }

    if (confirmingDeleteAll) {
        DeleteAllRunsDialog(
            onConfirm = {
                confirmingDeleteAll = false
                onDeleteAllRuns()
            },
            onDismiss = { confirmingDeleteAll = false }
        )
    }

    renaming?.let { [watch, run] ->
        NameRunDialog(
            initialName = run.name ?: "",
            proposedRunNames = settings.proposedRunNames,
            onConfirm = { newName ->
                onUpdateRunName(watch.id, run.runIndex, newName)
                renaming = null
            },
            onDismiss = { renaming = null },
            onRemoveProposedRunName = onRemoveProposedRunName
        )
    }
}

/** Deleting the runs of all watches clears the whole history, so it is confirmed first. */
@Composable
private fun DeleteAllRunsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Default.Delete, contentDescription = null) },
        title = { Text(stringResource(R.string.dialog_delete_all_runs_title)) },
        text = { Text(stringResource(R.string.dialog_delete_all_runs_message)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Text(stringResource(R.string.btn_delete_all_runs))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.btn_cancel))
            }
        }
    )
}

@Composable
private fun AllStopwatchesDetailHeader(onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.details_all_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
            Icon(imageVector = Icons.Default.Close, contentDescription = stringResource(R.string.cd_close_details))
        }
    }
}

/** A watch's name (with its color) and its total over all runs. */
@Composable
private fun WatchSectionHeader(
    watch: StopwatchItem,
    precision: AppPrecision,
    subsecondSeparator: String,
    tick: State<Long>
) {
    val formattedTotal = remember(watch, precision, subsecondSeparator) {
        derivedStateOf {
            val nowNanos = if (watch.isRunning) tick.value else 0L
            TimeFormatter.formatTime(watch.getTotalCumulativeMillis(nowNanos), precision, subsecondSeparator, running = watch.isRunning)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(Color(watch.pastelColorHex))
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = watch.name,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        LiveText(
            text = { formattedTotal.value },
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        )
    }
}

@Composable
private fun NoLapsText() {
    Text(
        text = stringResource(R.string.report_laps_none),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun StopwatchDetailHeader(
    name: String,
    pastelColorHex: Long,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color(pastelColorHex))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.cd_close_details)
            )
        }
    }
}

@Composable
private fun TotalCumulativeCard(
    formattedTotal: () -> String,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.label_total_all_runs),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
            LiveText(
                text = formattedTotal,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            )
        }
    }
}

@Composable
private fun RunCard(
    run: Run,
    watch: StopwatchItem,
    settings: AppSettings,
    tick: State<Long>,
    timeFormatter: ClockTimeFormat,
    subsecondSeparator: String,
    onRenameRun: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val isLiveRun = watch.isLiveRun(run)
    val precision = settings.timePrecision
    val running = watch.isTiming(run)
    val formattedRunDuration = remember(run, watch, isLiveRun, precision, subsecondSeparator) {
        derivedStateOf {
            // Only the live run reads the ticker; finished runs never update.
            val runDurationMillis = if (isLiveRun) watch.getElapsedMillis(tick.value) else run.accumulatedMillis
            TimeFormatter.formatTime(runDurationMillis, precision, subsecondSeparator, running)
        }
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RunHeader(run, onRenameRun, duration = { formattedRunDuration.value })
            RunTimesRow(
                start = run.startTimeText(timeFormatter),
                end = runEndText(run, timeFormatter, isLive = isLiveRun)
            )
            RunStations(run)
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            LapTable(run, settings.timePrecision, subsecondSeparator)
        }
    }
}

/** Clock times (a run's start and end) in the precision of the results. */
private class ClockTimeFormat(locale: Locale, private val precision: AppPrecision, private val subsecondSeparator: String) {
    private val seconds = SimpleDateFormat("HH:mm:ss", locale)

    fun format(millis: Long): String = seconds.format(Date(millis)) + TimeFormatter.formatFraction(millis, precision, subsecondSeparator)
}

@Composable
private fun rememberClockTimeFormat(precision: AppPrecision): ClockTimeFormat {
    val locale = LocalLocale.current.platformLocale
    val subsecondSeparator = stringResource(R.string.subsecond_separator)
    return remember(locale, precision, subsecondSeparator) { ClockTimeFormat(locale, precision, subsecondSeparator) }
}

private fun Run.startTimeText(timeFormatter: ClockTimeFormat): String =
    startedAtMillis?.let { timeFormatter.format(it) } ?: "-"

/** The end time of a finished run, "running" for the run in progress, else "-". */
@Composable
private fun runEndText(run: Run, timeFormatter: ClockTimeFormat, isLive: Boolean): String {
    val endedAt = run.endedAtMillis
    return when {
        endedAt != null -> timeFormatter.format(endedAt)
        isLive -> stringResource(R.string.status_running)
        else -> "-"
    }
}

/** Run name (with rename button) and its duration. */
@Composable
private fun RunHeader(run: Run, onRenameRun: (() -> Unit)?, duration: () -> String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = run.getDisplayName(stringResource(R.string.label_run, run.runIndex)),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (onRenameRun != null) {
                IconButton(onClick = onRenameRun, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(R.string.cd_edit_run_name),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        LiveText(
            text = duration,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RunTimesRow(start: String, end: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        RunInfoText("${stringResource(R.string.label_start_time)}: $start")
        RunInfoText("${stringResource(R.string.label_end_time)}: $end")
    }
}

/** Shared watches: which stations started and stopped this run (nothing otherwise). */
@Composable
private fun RunStations(run: Run) {
    val stations = listOfNotNull(
        run.startedBy?.let { stringResource(R.string.detail_started_by, it) },
        run.stoppedBy?.let { stringResource(R.string.detail_stopped_by, it) }
    )
    if (stations.isNotEmpty()) {
        RunInfoText(stations.joinToString(" · "))
    }
}

@Composable
private fun RunInfoText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun LapTable(run: Run, precision: AppPrecision, subsecondSeparator: String) {
    if (run.laps.isEmpty()) {
        Text(
            text = stringResource(R.string.report_laps_none),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // Shared watches: with enough room the station gets its own column, otherwise a second
        // line under the lap.
        val hasStations = run.hasLapSourceInfo
        val stationColumn = hasStations && maxWidth >= STATION_COLUMN_MIN_WIDTH
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            LapTableHeaderRow(stationColumn = stationColumn)
            run.laps.forEachIndexed { index, lap ->
                LapRowItem(
                    lap = lap,
                    deltaMillis = run.lapDeltaMillis(index),
                    precision = precision,
                    subsecondSeparator = subsecondSeparator,
                    stationColumn = stationColumn
                )
            }
        }
    }
}

@Composable
private fun LapTableHeaderRow(stationColumn: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.header_lap_num),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.weight(0.15f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.header_lap_time),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.weight(0.30f),
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.header_total_time),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.weight(0.30f),
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.header_pace_delta),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.weight(0.25f),
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (stationColumn) {
            Text(
                text = stringResource(R.string.header_station),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier
                    .weight(STATION_WEIGHT)
                    .padding(start = 12.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LapRowItem(
    lap: LapRecord,
    deltaMillis: Long?,
    precision: AppPrecision,
    subsecondSeparator: String,
    stationColumn: Boolean,
    modifier: Modifier = Modifier
) {
    // Shared watches: the station that took the lap, and whether its time is still provisional.
    val source = listOfNotNull(lap.sourceStation, if (lap.provisional) stringResource(R.string.label_provisional) else null)
        .joinToString(" · ")
    val deltaText = if (deltaMillis != null) {
        TimeFormatter.formatDeltaTime(deltaMillis, precision, subsecondSeparator)
    } else {
        "-"
    }
    val deltaColor = when {
        deltaMillis != null && deltaMillis < 0 -> Color(0xFF2E7D32)
        deltaMillis != null && deltaMillis > 0 -> Color(0xFFD32F2F)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = lap.lapNumber.toString(),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace
                ),
                modifier = Modifier.weight(0.15f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = TimeFormatter.formatTime(lap.lapTimeMillis, precision, subsecondSeparator),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace
                ),
                modifier = Modifier.weight(0.30f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = TimeFormatter.formatTime(lap.totalTimeMillis, precision, subsecondSeparator),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace
                ),
                modifier = Modifier.weight(0.30f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = deltaText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (deltaMillis != null && deltaMillis != 0L) FontWeight.Bold else FontWeight.Normal,
                    color = deltaColor
                ),
                modifier = Modifier.weight(0.25f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (stationColumn) {
                Text(
                    text = source,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(STATION_WEIGHT)
                        .padding(start = 12.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (source.isNotEmpty() && !stationColumn) {
            Text(
                text = source,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StopwatchDetailFooter(
    hasRunData: Boolean,
    canDeleteRuns: Boolean,
    onDismiss: () -> Unit,
    onDeleteRuns: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    deleteLabel: String = stringResource(R.string.btn_delete_runs)
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val hasMultipleButtons = hasRunData || canDeleteRuns

        OutlinedButton(
            onClick = onDismiss,
            modifier = if (hasMultipleButtons) Modifier.weight(1f) else Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
        ) {
            Text(
                text = stringResource(R.string.btn_close),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (canDeleteRuns) {
            FilledTonalButton(
                onClick = onDeleteRuns,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.cd_delete_runs),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = deleteLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (hasRunData) {
            Button(
                onClick = onShare,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.btn_share),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun StopwatchDetailModalPreview() {
    WatchesTheme {
        StopwatchDetailModal(
            watch = StopwatchItem(
                name = "Runner Alpha",
                pastelColorHex = 0xFF90CAF9L,
                runs = listOf(
                    Run(
                        runIndex = 1,
                        startTimeNanos = 1_000_000_000L,
                        endTimeNanos = 16_000_000_000L,
                        accumulatedNanos = 15_000_000_000L,
                        startTimeMillis = 1700000000000L,
                        laps = listOf(LapRecord(1, 15_000_000_000L, 15_000_000_000L))
                    ),
                    Run(
                        runIndex = 2,
                        startTimeNanos = 16_000_000_000L,
                        endTimeNanos = 46_200_000_000L,
                        accumulatedNanos = 30_200_000_000L,
                        startTimeMillis = 1700000015000L,
                        laps = listOf(LapRecord(1, 30_200_000_000L, 30_200_000_000L))
                    )
                )
            ),
            settings = AppSettings(
                timePrecision = AppPrecision.HUNDREDTHS
            ),
            tickerFlow = MutableStateFlow(1700000045200L),
            onDismiss = {}
        )
    }
}

/**
 * Text whose content changes frequently (running times). Reading [text] here keeps the
 * recomposition to this single Text instead of the enclosing card or dialog.
 */
@Composable
private fun LiveText(
    text: () -> String,
    style: TextStyle,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Clip
) {
    val color = style.color.takeOrElse { LocalContentColor.current }
    Text(text = text().withDimmedPlaceholders(color), style = style, maxLines = maxLines, overflow = overflow)
}

/** From this table width on, the station of each lap gets its own column. */
private val STATION_COLUMN_MIN_WIDTH = 480.dp
private const val STATION_WEIGHT = 0.35f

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.AppSettings
import org.ear.watches.data.model.LapRecord
import org.ear.watches.data.model.Run
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.ui.theme.WatchesTheme
import org.ear.watches.util.ShareHelper
import java.text.SimpleDateFormat
import java.util.Date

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
    onRemoveProposedSessionName: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val timeFormatter = remember(locale) { SimpleDateFormat("HH:mm:ss", locale) }
    val subsecondSeparator = stringResource(R.string.subsecond_separator)

    // Performance: the ticker is only read inside derivedStateOf blocks below, so a tick only
    // recomposes the live time texts (when their string changes), not the dialog or run cards.
    val tick = produceState(initialValue = SystemClock.elapsedRealtimeNanos(), watch.isRunning, tickerFlow) {
        if (watch.isRunning) {
            tickerFlow.collect { value = it }
        }
    }
    val totalPrecision = if (watch.isRunning) settings.runningDisplayPrecision else settings.timePrecision
    val formattedTotal = remember(watch, totalPrecision, subsecondSeparator) {
        derivedStateOf {
            val nowNanos = if (watch.isRunning) tick.value else 0L
            TimeFormatter.formatTime(watch.getTotalCumulativeMillis(nowNanos), totalPrecision, subsecondSeparator)
        }
    }

    var showShareFormatDialog by remember { mutableStateOf(false) }
    var renamingRun by remember { mutableStateOf<Run?>(null) }

    val effectiveRuns = watch.runs.filter { it.isStarted || it.isFinished || it.accumulatedNanos > 0L || it.laps.isNotEmpty() }
    val hasRunData = watch.runs.any { it.laps.isNotEmpty() || it.accumulatedNanos > 0L || it.isFinished }
    val canDeleteRuns = !watch.isRunning && watch.runs.isNotEmpty()

    // Not the platform's dialog width: that is narrow in landscape, where the lap table needs room.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = MAX_DIALOG_WIDTH)
                .fillMaxWidth()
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
                                effectiveRunsCount = effectiveRuns.size,
                                timeFormatter = timeFormatter,
                                subsecondSeparator = subsecondSeparator,
                                onRenameRun = if (canRenameRuns) ({ renamingRun = run }) else null
                            )
                        }
                    }
                }

                // Fixed Footer (Bottom): "Close", "Delete Runs", and "Share" buttons
                StopwatchDetailFooter(
                    hasRunData = hasRunData,
                    canDeleteRuns = canDeleteRuns,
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
        NameSessionDialog(
            initialName = sessionToRename.name ?: "",
            proposedSessionNames = settings.proposedSessionNames,
            onConfirm = { newName ->
                onUpdateRunName(watch.id, sessionToRename.runIndex, newName)
                renamingRun = null
            },
            onDismiss = { renamingRun = null },
            onRemoveProposedSessionName = onRemoveProposedSessionName
        )
    }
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
    effectiveRunsCount: Int,
    timeFormatter: SimpleDateFormat,
    subsecondSeparator: String,
    onRenameRun: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val runStartString = if (run.startTimeMillis > 0L) {
        timeFormatter.format(Date(run.startTimeMillis))
    } else {
        "-"
    }
    val runEndString = if (run.isFinished) {
        if (run.startTimeMillis > 0L) {
            timeFormatter.format(Date(run.startTimeMillis + run.accumulatedMillis))
        } else {
            "-"
        }
    } else if (watch.isRunning && run.runIndex == effectiveRunsCount) {
        stringResource(R.string.status_running)
    } else {
        "-"
    }
    val isLiveRun = run.isRunning && watch.isRunning && run.runIndex == effectiveRunsCount
    val isRunActive = watch.isRunning && run.isRunning
    val runPrecision = if (isRunActive) settings.runningDisplayPrecision else settings.timePrecision
    val formattedRunDuration = remember(run, watch, isLiveRun, runPrecision, subsecondSeparator) {
        derivedStateOf {
            // Only the live run reads the ticker; finished runs never update.
            val runDurationMillis = if (isLiveRun) watch.getElapsedMillis(tick.value) else run.accumulatedMillis
            TimeFormatter.formatTime(runDurationMillis, runPrecision, subsecondSeparator)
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
            // Header: Session name, duration & edit button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    val fallbackRunName = stringResource(R.string.label_run, run.runIndex)
                    Text(
                        text = run.getDisplayName(fallbackRunName),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (onRenameRun != null) {
                        IconButton(
                            onClick = onRenameRun,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = stringResource(R.string.cd_edit_session_name),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                LiveText(
                    text = { formattedRunDuration.value },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${stringResource(R.string.label_start_time)}: $runStartString",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${stringResource(R.string.label_end_time)}: $runEndString",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Shared watches: which stations started and stopped this run.
            val stations = listOfNotNull(
                run.startedBy?.let { stringResource(R.string.detail_started_by, it) },
                run.stoppedBy?.let { stringResource(R.string.detail_stopped_by, it) }
            )
            if (stations.isNotEmpty()) {
                Text(
                    text = stations.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // Laps table
            if (run.laps.isEmpty()) {
                Text(
                    text = stringResource(R.string.report_laps_none),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    // Shared watches: with enough room the station gets its own column, otherwise
                    // a second line under the lap.
                    val hasStations = run.laps.any { it.sourceStation != null || it.provisional }
                    val stationColumn = hasStations && maxWidth >= STATION_COLUMN_MIN_WIDTH
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LapTableHeaderRow(stationColumn = stationColumn)

                        run.laps.forEachIndexed { index, lap ->
                            val deltaMillis = lap.lapDeltaMillis ?: if (index > 0) lap.lapTimeMillis - run.laps[index - 1].lapTimeMillis else null
                            LapRowItem(
                                lap = lap,
                                deltaMillis = deltaMillis,
                                precision = settings.timePrecision,
                                subsecondSeparator = subsecondSeparator,
                                stationColumn = stationColumn
                            )
                        }
                    }
                }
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
    modifier: Modifier = Modifier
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
                    text = stringResource(R.string.btn_delete_runs),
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
                runningDisplayPrecision = AppPrecision.TENTHS,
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
    Text(text = text(), style = style, maxLines = maxLines, overflow = overflow)
}

/** Wide enough for the detail dialog on tablets and phones in landscape, not wider. */
private val MAX_DIALOG_WIDTH = 900.dp

/** From this table width on, the station of each lap gets its own column. */
private val STATION_COLUMN_MIN_WIDTH = 480.dp
private const val STATION_WEIGHT = 0.35f

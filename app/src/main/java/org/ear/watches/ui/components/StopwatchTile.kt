package org.ear.watches.ui.components

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppAutoSortOption
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.LapHold
import org.ear.watches.data.model.LapRecord
import org.ear.watches.data.model.Run
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.ui.theme.WatchesTheme
import kotlin.time.Duration

/**
 * A reusable UI component that displays the state and controls for a single stopwatch.
 * Shows the current elapsed time, lap controls, play/pause buttons, and handles selection
 * state for volume key focus.
 */
@Composable
fun StopwatchTile(
    watch: StopwatchItem,
    timePrecision: AppPrecision,
    tickerFlow: StateFlow<Long>,
    onStart: (String) -> Unit,
    onPause: (String) -> Unit,
    onLap: (String) -> Unit,
    onReset: (String) -> Unit,
    onDelete: ((String) -> Unit)?,
    onEdit: ((StopwatchItem) -> Unit)?,
    onOpenDetails: (StopwatchItem) -> Unit,
    onSelectFocus: (String) -> Unit,
    modifier: Modifier = Modifier,
    isFocused: Boolean = false,
    onFullReset: (String) -> Unit = onReset,
    onNameRun: ((String) -> Unit)? = {},
    autoSortOption: AppAutoSortOption = AppAutoSortOption.NONE,
    /** Shown as the title row only (with the current time); see [onToggleMinimized]. */
    minimized: Boolean = false,
    onToggleMinimized: ((String) -> Unit)? = null,
    /** A compact row instead of the wide tile (a minimized watch looks the same in both). */
    compact: Boolean = false,
    /** How long a lap just taken shows (see [LapHold]). */
    lapHold: Duration = Duration.ZERO
) {
    var showCurrentLapTime by rememberSaveable { mutableStateOf(false) }
    val subsecondSeparator = stringResource(R.string.subsecond_separator)
    val tick = rememberTick(watch, tickerFlow)
    val formattedTime = rememberFormattedTime(watch, tick, showCurrentLapTime, timePrecision, subsecondSeparator, lapHold)
    val holdsLap by remember(watch, tick, lapHold) { derivedStateOf { watch.heldLap(tick.value, lapHold) != null } }
    val shownLapNumber = if (holdsLap) watch.currentRunLaps.size else watch.currentLapNumber
    // Minimized: the time of the current run in the title row, running or stopped (not after a reset).
    val headerTime: (() -> String)? = if (minimized && watch.hasTimeInCurrentRun) {
        { formattedTime.value }
    } else {
        null
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(watch.id, minimized) {
                // A minimized watch cannot have the focus.
                if (!minimized) {
                    detectTapGestures(
                        onTap = { onSelectFocus(watch.id) }
                    )
                }
            },
        shape = if (compact) CompactRowDefaults.Shape else StopwatchTileDefaults.CardShape,
        colors = CardDefaults.cardColors(
            containerColor = tileContainerColor(watch.pastelColorHex),
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        border = BorderStroke(StopwatchTileDefaults.FocusBorderWidth, animatedFocusBorderColor(isFocused && !minimized))
    ) {
        if (compact && !minimized) {
            CompactStopwatchRow(
                watch = watch,
                isFocused = isFocused,
                formattedTime = { formattedTime.value },
                showCurrentLapTime = showCurrentLapTime,
                shownLapNumber = shownLapNumber,
                onToggleLapDisplay = { showCurrentLapTime = !showCurrentLapTime },
                timePrecision = timePrecision,
                subsecondSeparator = subsecondSeparator,
                timing = TimingActions(onStart, onPause, onLap, onReset, onFullReset, onNameRun),
                menu = WatchMenuActions(
                    watch = watch,
                    onEdit = onEdit,
                    onOpenDetails = onOpenDetails,
                    onDelete = onDelete,
                    onMinimize = onToggleMinimized?.let { toggle -> { toggle(watch.id) } }
                )
            )
            return@Card
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = StopwatchTileDefaults.TilePadding,
                    end = StopwatchTileDefaults.TilePadding / 2,
                    top = StopwatchTileDefaults.TilePadding / 2,
                    bottom = if (minimized) StopwatchTileDefaults.TilePadding / 2 else StopwatchTileDefaults.TilePadding
                )
        ) {
            StopwatchTileHeader(
                watch = watch,
                isFocused = isFocused && !minimized,
                onEdit = onEdit,
                onOpenDetails = onOpenDetails,
                onDelete = onDelete,
                minimized = minimized,
                onToggleMinimized = onToggleMinimized?.let { toggle -> { toggle(watch.id) } },
                time = headerTime
            )
            if (minimized) return@Column

            Column(modifier = Modifier.padding(end = StopwatchTileDefaults.TilePadding / 2)) {
                StopwatchTimeDisplay(
                    formattedTime = { formattedTime.value },
                    secondLine = rememberSecondTimeLine(
                        watch, tick, showCurrentLapTime, shownLapNumber, timePrecision, subsecondSeparator, lapHold
                    ),
                    recentLaps = watch.recentLaps(StopwatchTileDefaults.RECENT_LAP_COUNT),
                    timePrecision = timePrecision,
                    subsecondSeparator = subsecondSeparator,
                    onToggleLapDisplay = { showCurrentLapTime = !showCurrentLapTime }
                )

                Spacer(modifier = Modifier.height(StopwatchTileDefaults.ElementSpacing))

                StopwatchActionControls(
                    watch = watch,
                    onStart = onStart,
                    onPause = onPause,
                    onLap = onLap,
                    onReset = onReset,
                    onFullReset = onFullReset,
                    onNameRun = onNameRun
                )
            }
        }
    }
}

/**
 * The line under the big time: the lap in progress once there are laps, or the total while the
 * big time shows the lap ([showCurrentLapTime]); `null` when there is nothing to add.
 */
@Composable
private fun rememberSecondTimeLine(
    watch: StopwatchItem,
    tick: State<Long>,
    showCurrentLapTime: Boolean,
    shownLapNumber: Int,
    precision: AppPrecision,
    subsecondSeparator: String,
    lapHold: Duration
): SecondTimeLine? {
    val otherTime = rememberFormattedTime(watch, tick, !showCurrentLapTime, precision, subsecondSeparator, lapHold)
    val label = if (showCurrentLapTime) {
        stringResource(R.string.label_total_time)
    } else {
        stringResource(R.string.label_lap_in_progress, shownLapNumber)
    }
    if (!showCurrentLapTime && watch.currentRunLaps.isEmpty()) {
        return null
    }
    return SecondTimeLine(label) { otherTime.value }
}

/** The time to show a running watch at; stopped watches do not collect the ticker at all. */
@Composable
private fun rememberTick(watch: StopwatchItem, tickerFlow: StateFlow<Long>): State<Long> =
    produceState(initialValue = SystemClock.elapsedRealtimeNanos(), watch.isRunning, tickerFlow) {
        if (watch.isRunning) {
            tickerFlow.collect { value = it }
        }
    }

/**
 * The displayed time: total, or since the last lap ([showCurrentLapTime]). For [lapHold] after a
 * lap both stand still at that lap.
 *
 * Performance: the ticker fires up to 60x/s. It is deliberately NOT read in the tile's body (that
 * would re-run the whole tile on every tick). Only the derived time string reads it, and
 * derivedStateOf notifies its single reader (the time Text) only when the displayed string
 * actually changes.
 */
@Composable
private fun rememberFormattedTime(
    watch: StopwatchItem,
    tick: State<Long>,
    showCurrentLapTime: Boolean,
    precision: AppPrecision,
    subsecondSeparator: String,
    lapHold: Duration
): State<String> = remember(watch, tick, showCurrentLapTime, precision, subsecondSeparator, lapHold) {
    derivedStateOf {
        val nowNanos = if (watch.isRunning) tick.value else 0L
        val heldLap = watch.heldLap(nowNanos, lapHold)
        if (heldLap != null) {
            val millis = if (showCurrentLapTime) heldLap.lapTimeMillis else heldLap.totalTimeMillis
            TimeFormatter.formatTime(millis, precision, subsecondSeparator)
        } else {
            val millis = displayedMillis(watch, nowNanos, showCurrentLapTime)
            TimeFormatter.formatTime(millis, precision, subsecondSeparator, running = watch.isRunning)
        }
    }
}

private fun displayedMillis(watch: StopwatchItem, nowNanos: Long, sinceLastLap: Boolean): Long =
    if (sinceLastLap) watch.getMillisSinceLastLap(nowNanos) else watch.getElapsedMillis(nowNanos)

/** The focus outline in the primary color, faded in and out; transparent without focus. */
@Composable
private fun animatedFocusBorderColor(isFocused: Boolean): Color {
    val color by animateColorAsState(
        targetValue = if (isFocused) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "focusBorderColor"
    )
    return color
}

@Preview(showBackground = true)
@Composable
fun StopwatchTilePreview() {
    WatchesTheme {
        Box(modifier = Modifier.padding(16.dp)) {
            StopwatchTile(
                isFocused = true,
                watch = StopwatchItem(
                    name = "Runner 1",
                    pastelColorHex = 0xFF90CAF9L,
                    isRunning = true,
                    runs = listOf(
                        Run(
                            runIndex = 1,
                            startTimeNanos = 0L,
                            startTimeMillis = 0L,
                            laps = listOf(
                                LapRecord(1, 12_400_000_000L, 12_400_000_000L)
                            )
                        )
                    )
                ),
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = kotlinx.coroutines.flow.MutableStateFlow(15_000_000_000L),
                onStart = {},
                onPause = {},
                onLap = {},
                onReset = {},
                onFullReset = {},
                onDelete = {},
                onEdit = {},
                onOpenDetails = {},
                onSelectFocus = {}
            )
        }
    }
}

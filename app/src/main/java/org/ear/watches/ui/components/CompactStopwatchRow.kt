package org.ear.watches.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.ui.theme.TimeTypography

internal object CompactRowDefaults {
    val Shape = RoundedCornerShape(16.dp)
    val MinHeight = 72.dp
    val MainButtonSize = 48.dp
    val SecondaryButtonSize = 40.dp
}

/** The timing callbacks of a watch. */
internal class TimingActions(
    val onStart: (String) -> Unit,
    val onPause: (String) -> Unit,
    val onLap: (String) -> Unit,
    val onReset: (String) -> Unit,
    val onFullReset: (String) -> Unit,
    val onNameRun: ((String) -> Unit)?
)

/**
 * A watch as one compact row: color stripe, name and last lap, time, and round buttons (Stop and
 * Lap while running, Reset and Start while stopped). Tapping the name opens the watch's menu,
 * tapping the time swaps lap time and total, as on the wide tile.
 */
@Composable
internal fun CompactStopwatchRow(
    watch: StopwatchItem,
    isFocused: Boolean,
    formattedTime: () -> String,
    showCurrentLapTime: Boolean,
    shownLapNumber: Int,
    onToggleLapDisplay: () -> Unit,
    timePrecision: AppPrecision,
    subsecondSeparator: String,
    timing: TimingActions,
    menu: WatchMenuActions
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = CompactRowDefaults.MinHeight)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(StopwatchTileDefaults.ElementSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ColorStripe(Color(watch.pastelColorHex))
        Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
            NameWithMenu(watch = watch, isFocused = isFocused, menu = menu)
            CompactLapInfo(
                watch = watch,
                showCurrentLapTime = showCurrentLapTime,
                shownLapNumber = shownLapNumber,
                timePrecision = timePrecision,
                subsecondSeparator = subsecondSeparator
            )
        }
        LiveTimeText(
            text = formattedTime,
            style = TimeTypography.medium,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = stringResource(R.string.cd_toggle_time_display), onClick = onToggleLapDisplay)
                .padding(horizontal = 4.dp, vertical = 8.dp)
        )
        CompactButtons(watch, timing)
    }
}

@Composable
private fun ColorStripe(color: Color) {
    Box(
        modifier = Modifier
            .width(4.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(color)
    )
}

/** The name opens the watch's menu (there is no room for ⋮ in a row). */
@Composable
private fun NameWithMenu(watch: StopwatchItem, isFocused: Boolean, menu: WatchMenuActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = stringResource(R.string.cd_more_options, watch.name)) { expanded = true },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = watch.name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (isFocused) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = stringResource(R.string.badge_focus),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        WatchMenuDropdown(expanded = expanded, onDismiss = { expanded = false }, actions = menu)
    }
}

/**
 * Under the name: the last lap and its time; "Lap n" in the primary color
 * while the time shows the lap in progress (or the one just taken). Empty (but keeping its height) before the first lap.
 */
@Composable
private fun CompactLapInfo(
    watch: StopwatchItem,
    showCurrentLapTime: Boolean,
    shownLapNumber: Int,
    timePrecision: AppPrecision,
    subsecondSeparator: String
) {
    val style = TimeTypography.lapList
    val lastLap = watch.lastLap
    when {
        showCurrentLapTime -> Text(
            text = stringResource(R.string.label_lap_in_progress, shownLapNumber),
            style = style,
            color = MaterialTheme.colorScheme.primary
        )
        lastLap != null -> {
            // No difference to the lap before: there is no room for it in a row.
            val lapTime = TimeFormatter.formatCompactTime(lastLap.lapTimeMillis, timePrecision, subsecondSeparator)
            Text(
                text = "${stringResource(R.string.label_lap_in_progress, lastLap.lapNumber)} · $lapTime",
                style = style,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        else -> Text(text = "", style = style)
    }
}

@Composable
private fun CompactButtons(watch: StopwatchItem, timing: TimingActions) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(StopwatchTileDefaults.ElementSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val startStop = Modifier.startStopGesture(watch, timing.onStart, timing.onPause, timing.onNameRun)
        if (watch.isRunning) {
            TileIconButton(
                label = stringResource(R.string.btn_stop),
                icon = Icons.Default.Stop,
                style = TileButtonStyle.TONAL,
                size = CompactRowDefaults.SecondaryButtonSize,
                modifier = startStop
            )
            TileIconButton(
                label = stringResource(R.string.btn_lap),
                icon = Icons.Default.Timer,
                style = TileButtonStyle.FILLED,
                size = CompactRowDefaults.MainButtonSize,
                modifier = Modifier.lapGesture(watch, timing.onLap)
            )
        } else {
            TileIconButton(
                label = stringResource(R.string.btn_reset),
                icon = Icons.Default.Refresh,
                style = TileButtonStyle.OUTLINED,
                size = CompactRowDefaults.SecondaryButtonSize,
                modifier = Modifier.resetGesture(watch, timing.onReset, timing.onFullReset)
            )
            TileIconButton(
                label = stringResource(R.string.btn_start),
                icon = Icons.Default.PlayArrow,
                style = TileButtonStyle.FILLED,
                size = CompactRowDefaults.MainButtonSize,
                modifier = startStop
            )
        }
    }
}

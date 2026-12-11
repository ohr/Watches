package org.ear.watches.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.LapRecord
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.ui.theme.LocalWatchesColors
import org.ear.watches.ui.theme.TimeTypography

internal object StopwatchTileDefaults {
    val CardShape = RoundedCornerShape(24.dp)
    val FocusBorderWidth = 2.dp
    val TilePadding = 16.dp
    val HeaderHeight = 40.dp
    val ColorDotSize = 10.dp
    val ElementSpacing = 8.dp
    val ActionButtonHeight = 48.dp
    val ActionButtonIconSize = 18.dp
    const val RECENT_LAP_COUNT = 3
}

/** The tile's background: the surface with a little of the watch's own color mixed in. */
@Composable
internal fun tileContainerColor(watchColorHex: Long): Color =
    lerp(MaterialTheme.colorScheme.surface, Color(watchColorHex), LocalWatchesColors.current.tileTint)

@Composable
internal fun StopwatchTileHeader(
    watch: StopwatchItem,
    isFocused: Boolean,
    onEdit: ((StopwatchItem) -> Unit)?,
    onOpenDetails: (StopwatchItem) -> Unit,
    onDelete: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    minimized: Boolean = false,
    onToggleMinimized: (() -> Unit)? = null,
    /** Minimized: the current time (running or stopped), shown in the title row. */
    time: (() -> String)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(StopwatchTileDefaults.HeaderHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TileTitle(watch = watch, onEdit = onEdit, modifier = Modifier.weight(1f))

        if (time != null) {
            LiveTimeText(
                text = time,
                style = TimeTypography.medium,
                modifier = Modifier.padding(horizontal = StopwatchTileDefaults.ElementSpacing)
            )
        }
        if (isFocused) {
            FocusLabel()
        }
        if (minimized && onToggleMinimized != null) {
            IconButton(onClick = onToggleMinimized) {
                Icon(
                    imageVector = Icons.Default.UnfoldMore,
                    contentDescription = stringResource(R.string.cd_expand_watch)
                )
            }
        }
        WatchMenu(
            WatchMenuActions(
                watch = watch,
                onEdit = onEdit,
                onOpenDetails = onOpenDetails,
                // Minimized: no deleting from the title row, and it is already minimized.
                onDelete = onDelete.takeUnless { minimized },
                onMinimize = onToggleMinimized.takeUnless { minimized }
            )
        )
    }
}

/** A text that reads its (ticking) value itself, so only it recomposes on each tick. */
@Composable
internal fun LiveTimeText(
    text: () -> String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current
) {
    Text(text = text().withDimmedPlaceholders(color), style = style, color = color, maxLines = 1, modifier = modifier)
}

/** Color dot, name and (when there are several runs or it is named) the current run. */
@Composable
private fun TileTitle(watch: StopwatchItem, onEdit: ((StopwatchItem) -> Unit)?, modifier: Modifier = Modifier) {
    // Without onEdit (shared watches on a client) the watch cannot be renamed.
    val clickModifier = if (onEdit != null) {
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = stringResource(R.string.cd_edit_watch)) { onEdit(watch) }
    } else {
        Modifier
    }
    Row(
        modifier = modifier.then(clickModifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StopwatchTileDefaults.ElementSpacing)
    ) {
        Box(
            modifier = Modifier
                .size(StopwatchTileDefaults.ColorDotSize)
                .clip(CircleShape)
                .background(Color(watch.pastelColorHex))
        )
        Text(
            text = watch.name,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (watch.namesCurrentRunInTitle) {
            CurrentRunLabel(watch)
        }
    }
}

@Composable
private fun CurrentRunLabel(watch: StopwatchItem) {
    val run = watch.activeRun ?: return
    val fallback = stringResource(R.string.label_run, run.runIndex)
    Text(
        text = "· ${run.getDisplayName(fallback)}",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** The watch with the focus is the one the volume keys control. */
@Composable
internal fun FocusLabel() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(start = StopwatchTileDefaults.ElementSpacing)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = stringResource(R.string.badge_focus),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/** The watch's less frequent actions; an action without callback is left out. */
internal class WatchMenuActions(
    val watch: StopwatchItem,
    val onEdit: ((StopwatchItem) -> Unit)?,
    val onOpenDetails: (StopwatchItem) -> Unit,
    val onDelete: ((String) -> Unit)?,
    val onMinimize: (() -> Unit)?
)

/** The menu behind ⋮ (wide tiles). */
@Composable
private fun WatchMenu(actions: WatchMenuActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.cd_more_options, actions.watch.name),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        WatchMenuDropdown(expanded = expanded, onDismiss = { expanded = false }, actions = actions)
    }
}

/** The watch's menu, anchored at the composable around it. */
@Composable
internal fun WatchMenuDropdown(expanded: Boolean, onDismiss: () -> Unit, actions: WatchMenuActions) {
    val watch = actions.watch
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        fun close(action: () -> Unit): () -> Unit = {
            onDismiss()
            action()
        }
        actions.onEdit?.let { onEdit ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_edit_watch)) },
                onClick = close { onEdit(watch) }
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_details)) },
            onClick = close { actions.onOpenDetails(watch) }
        )
        actions.onMinimize?.let { onMinimize ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_minimize)) },
                onClick = close(onMinimize)
            )
        }
        actions.onDelete?.let { onDelete ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_delete), color = MaterialTheme.colorScheme.error) },
                onClick = close { onDelete(watch.id) }
            )
        }
    }
}

/**
 * The time area: the big time with a second line below it, and the last laps on the right. The
 * lap list always keeps its width (also before the first lap), and the time grows to fill the
 * rest, so there is no gap in between and the time does not change size when the first lap comes.
 */
@Composable
internal fun StopwatchTimeDisplay(
    formattedTime: () -> String,
    secondLine: SecondTimeLine?,
    recentLaps: List<LapRecord>,
    timePrecision: AppPrecision,
    subsecondSeparator: String,
    onToggleLapDisplay: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(StopwatchTileDefaults.ElementSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClickLabel = stringResource(R.string.cd_toggle_time_display), onClick = onToggleLapDisplay),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FillingTimeText(text = formattedTime)
            if (secondLine != null) {
                SecondTimeLineText(secondLine)
            } else {
                // Keeps the line's height, so the tile does not grow when the first lap is taken.
                Text(text = "", style = TimeTypography.small)
            }
        }
        Box(
            modifier = Modifier.widthIn(min = lapListWidth(timePrecision, subsecondSeparator)),
            contentAlignment = Alignment.CenterEnd
        ) {
            if (recentLaps.isNotEmpty()) {
                RecentLapList(laps = recentLaps, precision = timePrecision, subsecondSeparator = subsecondSeparator)
            }
        }
    }
}

/**
 * The big time, as large as the width allows (within [TimeTypography.largeMin] and
 * [TimeTypography.largeMax]); reads its ticking value itself, so only it recomposes on each tick.
 */
@Composable
private fun FillingTimeText(text: () -> String) {
    val color = LocalContentColor.current
    BasicText(
        text = text().withDimmedPlaceholders(color),
        style = TimeTypography.large.copy(color = color),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(
            minFontSize = TimeTypography.largeMin,
            maxFontSize = TimeTypography.largeMax,
            stepSize = 1.sp
        )
    )
}

/** The width of a full lap list (two-digit lap numbers, a lap over a minute, a delta in seconds). */
@Composable
private fun lapListWidth(precision: AppPrecision, subsecondSeparator: String): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = TimeTypography.lapList.copy(fontWeight = FontWeight.SemiBold)
    val samples = listOf(
        "00",
        TimeFormatter.formatCompactTime(SAMPLE_LAP_MILLIS, precision, subsecondSeparator),
        TimeFormatter.formatDeltaTime(SAMPLE_DELTA_MILLIS, precision, subsecondSeparator)
    )
    val textWidth = samples.sumOf { measurer.measure(it, style).size.width }
    return with(density) { textWidth.toDp() } + StopwatchTileDefaults.ElementSpacing * (samples.size - 1)
}

private const val SAMPLE_LAP_MILLIS = 65_000L
private const val SAMPLE_DELTA_MILLIS = 9_990L

/** The time not shown big: the lap in progress, or the total while the lap time is big. */
internal class SecondTimeLine(val label: String, val time: () -> String)

@Composable
private fun SecondTimeLineText(line: SecondTimeLine) {
    Row {
        Text(
            text = "${line.label} · ",
            style = TimeTypography.small,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LiveTimeText(text = line.time, style = TimeTypography.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The last laps, newest first: number, lap time and the difference to the lap before. Laid out
 * as three right-aligned columns so the numbers line up at any text size.
 */
@Composable
private fun RecentLapList(laps: List<LapRecord>, precision: AppPrecision, subsecondSeparator: String) {
    val style = TimeTypography.lapList
    Row(horizontalArrangement = Arrangement.spacedBy(StopwatchTileDefaults.ElementSpacing)) {
        Column(horizontalAlignment = Alignment.End) {
            laps.forEach { lap ->
                Text(text = lap.lapNumber.toString(), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            laps.forEachIndexed { index, lap ->
                Text(
                    text = TimeFormatter.formatCompactTime(lap.lapTimeMillis, precision, subsecondSeparator),
                    style = if (index == 0) style.copy(fontWeight = FontWeight.SemiBold) else style
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            laps.forEachIndexed { index, lap ->
                LapDeltaText(lap = lap, bold = index == 0, precision = precision, subsecondSeparator = subsecondSeparator)
            }
        }
    }
}

@Composable
internal fun LapDeltaText(lap: LapRecord, bold: Boolean, precision: AppPrecision, subsecondSeparator: String) {
    val style = if (bold) TimeTypography.lapList.copy(fontWeight = FontWeight.SemiBold) else TimeTypography.lapList
    val delta = lap.lapDeltaMillis
    if (delta == null) {
        // The first lap has nothing to compare with; keep the row height.
        Text(text = "", style = style)
        return
    }
    val paceColors = LocalWatchesColors.current
    val [color, description] = when {
        delta < 0 -> paceColors.paceFaster to stringResource(R.string.cd_pace_faster)
        delta > 0 -> paceColors.paceSlower to stringResource(R.string.cd_pace_slower)
        else -> MaterialTheme.colorScheme.onSurfaceVariant to null
    }
    val text = TimeFormatter.formatDeltaTime(delta, precision, subsecondSeparator)
    Text(
        text = text,
        style = style,
        color = color,
        modifier = if (description != null) {
            Modifier.semantics { contentDescription = "$description $text" }
        } else {
            Modifier
        }
    )
}

/**
 * The buttons that apply right now: Stop and Lap while running, Reset and Start while stopped.
 * Start continues the current run; a new run comes only after Reset.
 */
@Composable
internal fun StopwatchActionControls(
    watch: StopwatchItem,
    onStart: (String) -> Unit,
    onPause: (String) -> Unit,
    onLap: (String) -> Unit,
    onReset: (String) -> Unit,
    onFullReset: (String) -> Unit,
    onNameRun: ((String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(StopwatchTileDefaults.ElementSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (watch.isRunning) {
            TileStartStopButton(watch, onStart, onPause, onNameRun, Modifier.weight(1f))
            TileLapButton(watch, onLap, Modifier.weight(2f))
        } else {
            TileResetButton(watch, onReset, onFullReset, Modifier.weight(1f))
            TileStartStopButton(watch, onStart, onPause, onNameRun, Modifier.weight(2f))
        }
    }
}

/** How strongly a tile button stands out: the main action filled, the other one quieter. */
internal enum class TileButtonStyle { FILLED, TONAL, OUTLINED }

private class TileButtonColors(val container: Color, val content: Color, val border: BorderStroke?)

@Composable
private fun TileButtonStyle.colors(): TileButtonColors {
    val scheme = MaterialTheme.colorScheme
    return when (this) {
        TileButtonStyle.FILLED -> TileButtonColors(scheme.primary, scheme.onPrimary, null)
        TileButtonStyle.TONAL -> TileButtonColors(scheme.secondaryContainer, scheme.onSecondaryContainer, null)
        TileButtonStyle.OUTLINED -> TileButtonColors(Color.Transparent, scheme.onSurfaceVariant, BorderStroke(1.dp, scheme.outline))
    }
}

@Composable
private fun TileActionButton(
    text: String,
    icon: ImageVector,
    style: TileButtonStyle,
    gestureModifier: Modifier,
    modifier: Modifier = Modifier
) {
    val colors = style.colors()
    Surface(
        modifier = modifier
            .clip(CircleShape)
            .then(gestureModifier),
        color = colors.container,
        contentColor = colors.content,
        shape = CircleShape,
        border = colors.border
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(StopwatchTileDefaults.ActionButtonHeight)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The visible text labels the button.
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(StopwatchTileDefaults.ActionButtonIconSize)
            )
            Spacer(modifier = Modifier.width(StopwatchTileDefaults.ElementSpacing))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A round button with only an icon ([label] is read out), for compact rows. */
@Composable
internal fun TileIconButton(
    label: String,
    icon: ImageVector,
    style: TileButtonStyle,
    size: Dp,
    gestureModifier: Modifier
) {
    val colors = style.colors()
    Surface(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .then(gestureModifier),
        color = colors.container,
        contentColor = colors.content,
        shape = CircleShape,
        border = colors.border
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(StopwatchTileDefaults.ActionButtonIconSize)
            )
        }
    }
}

/** Start or stop on touch down; a long press on Start names the run (without [onNameRun]: just starts). */
@Composable
internal fun startStopGesture(
    watch: StopwatchItem,
    onStart: (String) -> Unit,
    onPause: (String) -> Unit,
    onNameRun: ((String) -> Unit)?
): Modifier {
    val haptic = LocalHapticFeedback.current
    return Modifier.onStartInstantPressWithLongPressNaming(
        enabled = true,
        isRunning = watch.isRunning,
        onStart = { onStart(watch.id) },
        onPause = { onPause(watch.id) },
        onLongPressNameRun = onNameRun?.let { name -> { name(watch.id) } },
        onLongPressHaptic = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    )
}

/** A lap on touch down. */
@Composable
internal fun lapGesture(watch: StopwatchItem, onLap: (String) -> Unit): Modifier =
    Modifier.onInstantPress(enabled = true) { onLap(watch.id) }

/** Reset on a short press, clearing the whole history on a long press. */
@Composable
internal fun resetGesture(watch: StopwatchItem, onReset: (String) -> Unit, onFullReset: (String) -> Unit): Modifier {
    val haptic = LocalHapticFeedback.current
    return Modifier.onResetInstantPress(
        enabled = true,
        onReset = { onReset(watch.id) },
        onFullReset = { onFullReset(watch.id) },
        onLongPressHaptic = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    )
}

@Composable
private fun TileStartStopButton(
    watch: StopwatchItem,
    onStart: (String) -> Unit,
    onPause: (String) -> Unit,
    onNameRun: ((String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val gestureModifier = startStopGesture(watch, onStart, onPause, onNameRun)
    if (watch.isRunning) {
        TileActionButton(
            text = stringResource(R.string.btn_stop),
            icon = Icons.Default.Pause,
            style = TileButtonStyle.TONAL,
            gestureModifier = gestureModifier,
            modifier = modifier
        )
    } else {
        TileActionButton(
            text = stringResource(R.string.btn_start),
            icon = Icons.Default.PlayArrow,
            style = TileButtonStyle.FILLED,
            gestureModifier = gestureModifier,
            modifier = modifier
        )
    }
}

@Composable
private fun TileLapButton(
    watch: StopwatchItem,
    onLap: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    TileActionButton(
        text = stringResource(R.string.btn_lap),
        icon = Icons.Default.Flag,
        style = TileButtonStyle.FILLED,
        gestureModifier = lapGesture(watch, onLap),
        modifier = modifier
    )
}

@Composable
private fun TileResetButton(
    watch: StopwatchItem,
    onReset: (String) -> Unit,
    onFullReset: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    TileActionButton(
        text = stringResource(R.string.btn_reset),
        icon = Icons.Default.Refresh,
        style = TileButtonStyle.OUTLINED,
        gestureModifier = resetGesture(watch, onReset, onFullReset),
        modifier = modifier
    )
}

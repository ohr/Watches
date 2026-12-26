package org.ear.watches.wear

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.remote.WristState
import org.ear.watches.remote.WristWatch
import org.ear.watches.session.timeline.SessionEvent.Type

@Composable
fun AthleteListScreen(
    state: WristState,
    onOpen: (id: String) -> Unit,
    onAction: (Type, ids: List<String>, atNanos: Long) -> Unit
) {
    if (state.watches.isEmpty()) {
        EmptyList(state)
        return
    }
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val now by rememberNow(state.anyRunning, AppPrecision.SECONDS)
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize()
        ) {
            if (!state.isConnected) {
                item { ConnectionText(state) }
            }
            if (state.watches.size > 1 && state.stoppedWatchIds.isNotEmpty()) {
                item { StartAllButton { atNanos -> onAction(Type.START, state.stoppedWatchIds, atNanos) } }
            }
            items(state.watches, key = { it.id }) { watch ->
                AthleteButton(watch, now, state.precision, onClick = { onOpen(watch.id) })
            }
        }
    }
}

@Composable
private fun EmptyList(state: WristState) {
    val text = if (state.isLoaded) R.string.no_athletes else R.string.open_phone_app
    Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(text), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Says that the phone is out of range, and how many actions wait for it. */
@Composable
fun ConnectionText(state: WristState, modifier: Modifier = Modifier) {
    val text = if (state.waitingActions > 0) {
        stringResource(R.string.actions_waiting, state.waitingActions)
    } else {
        stringResource(R.string.phone_not_connected)
    }
    Text(text, modifier, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun StartAllButton(onStart: (atNanos: Long) -> Unit) {
    val touchTime = rememberTouchTime()
    Button(
        onClick = { onStart(touchTime.orNow()) },
        modifier = Modifier.fillMaxWidth().rememberTouchTime(touchTime),
        label = { Text(stringResource(R.string.start_all), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
    )
}

@Composable
private fun AthleteButton(watch: WristWatch, nowNanos: Long, precision: AppPrecision, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.filledTonalButtonColors(contentColor = Color(watch.timing.colorHex)),
        label = { Text(watch.timing.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = { Text(timeText(watch, nowNanos, precision), style = TimeStyles.list) }
    )
}
